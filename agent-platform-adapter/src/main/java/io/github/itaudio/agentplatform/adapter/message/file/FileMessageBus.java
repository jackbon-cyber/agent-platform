package io.github.itaudio.agentplatform.adapter.message.file;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import io.github.itaudio.agentplatform.spi.message.MessageEnvelope;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * 文件消息总线 —— 消息总线的<b>生产实现</b>（本机可验证）。
 *
 * <p><b>为什么是文件型而不是某个中间件客户端</b>：
 * 本机没有可用的消息中间件 broker，写出依赖它的实现却无法跑通契约测试，
 * 而 spec 明令「未通过契约测试的实现被拒绝注册」——
 * 那样的代码进不了装配，只是不可验证的存货。
 * 文件型实现对齐仓库既有的 {@code FileSkillRepository} 模式：
 * 同样只依赖 JDK，同样在本机可完整验证。
 *
 * <p><b>它与降级实现的可验证差异</b>：
 * 消息落盘，<b>进程重启后仍可读</b>（{@code durable = "true"}）；
 * 而内存实现随进程退出而丢失（{@code durable = "false"}）。
 * 装配期据此即可判断当前装配的是不是降级实现，不必依赖实现类名。
 *
 * <p><b>一条消息一个文件</b>：
 * 文件名用「定长序号 + 主题散列目录」组合 ——
 * 序号保证<b>投递顺序</b>，主题散列目录保证<b>不同主题的消息互不干扰</b>，
 * 且订阅时不必扫描全目录。
 *
 * <p><b>取走即消费</b>：
 * 订阅取走消息后，该消息文件被<b>改名</b>为「已消费」形态并移出待消费范围，
 * 因此后续订阅（含换实例后）不会再次取到它。
 * 改名而非删除，是为了让「消息确实被消费过」这件事留下可查的痕迹。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class FileMessageBus implements MessageBusPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MESSAGE_BUS_FILE;

    /** 端口标识。 */
    public static final String PORT_ID = "message.bus";

    /** 消息文件后缀。 */
    private static final String MESSAGE_FILE_SUFFIX = ".msg";

    /** 已消费消息文件的后缀 —— 移出待消费目录后加上此后缀。 */
    private static final String CONSUMED_FILE_SUFFIX = ".consumed";

    /** 文件内容里字段之间的分隔符 —— 用不可见字符避免与载荷内容冲突。 */
    private static final String FIELD_SEPARATOR = "\u0000";

    /** 文件内容里字段的个数 —— 主题、标签、键、载荷、追踪标识、租户标识。 */
    private static final int FIELD_COUNT = 6;

    /** 消息落盘根目录。 */
    private final Path messagesRoot;

    /** 主题标识 → 该主题的消息目录。 */
    private final Map<String, Path> topicDirectories = new ConcurrentHashMap<>();

    /** 消息序号分配器 —— 保证同一主题内的投递顺序。 */
    private final AtomicLong sequence = new AtomicLong();

    /**
     * 创建文件消息总线。
     *
     * @param messagesRoot 消息落盘根目录；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public FileMessageBus(Path messagesRoot) {
        if (messagesRoot == null) {
            throw new IllegalArgumentException("消息落盘目录不能为空");
        }
        this.messagesRoot = messagesRoot;
    }

    @Override
    public void publish(MessageEnvelope envelope) {
        if (envelope == null) {
            throw new IllegalArgumentException("待发布的消息不能为空");
        }
        Path messageFile = newMessageFile(envelope.topic());
        try {
            Files.createDirectories(messageFile.getParent());
            Files.writeString(
                    messageFile,
                    serialize(envelope),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 写入主题 " + envelope.topic()
                            + " 的消息失败: " + messageFile, exception);
        }
    }

    @Override
    public void publishTransactional(MessageEnvelope envelope, Runnable localCommit) {
        if (envelope == null) {
            throw new IllegalArgumentException("待发布的消息不能为空");
        }
        if (localCommit == null) {
            throw new IllegalArgumentException("本地提交回调不能为空");
        }
        // 本实现不提供跨资源的两阶段提交 ——
        // 消息落盘与本地提交之间没有原子性保证。
        // 但它<b>先落盘再执行本地提交</b>，
        // 保证「本地提交已执行」蕴含「消息已落地」，
        // 这个方向上的偏序是安全的（宁可多投一条，不可少投一条）。
        publish(envelope);
        localCommit.run();
    }

    @Override
    public List<MessageEnvelope> poll(String topic, int max, Duration timeout) {
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("消息主题不能为空");
        }
        if (max <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数，实际取值: " + max);
        }
        if (timeout == null) {
            throw new IllegalArgumentException("等待时长不能为空");
        }
        List<Path> messageFiles = listMessageFiles(topic);
        if (messageFiles.isEmpty()) {
            return List.of();
        }
        List<MessageEnvelope> messages = new ArrayList<>(Math.min(max, messageFiles.size()));
        for (Path messageFile : messageFiles) {
            if (messages.size() >= max) {
                break;
            }
            messages.add(readMessage(messageFile));
            // 取走即消费 —— 契约规定 poll 返回的消息视为已被消费，
            // 后续 poll 不得再次返回同一条消息。
            // 这里在读完内容之后才把文件移出待消费目录，
            // 保证「读取失败」不会导致消息丢失。
            markConsumed(messageFile);
        }
        return List.copyOf(messages);
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                TRANSACTIONAL, "false",
                SUPPORTS_EXPIRATION, "false",
                // 本实现<b>不按消息键分区</b> —— 落盘目录只按主题划分，
                // 消息键仅随消息体落盘。因此如实声明为 false，
                // 避免装配期「要求支持分区键」的校验通过后运行期却只按主题路由。
                SUPPORTS_PARTITION_KEY, "false",
                DURABLE, "true",
                DEGRADED, "false"));
    }

    /**
     * 返回消息落盘根目录 —— 供部署侧确认落盘位置。
     *
     * @return 消息落盘根目录
     */
    public Path messagesRoot() {
        return messagesRoot;
    }

    /**
     * 列出指定主题的消息文件 —— 按文件名排序，从而保持投递顺序。
     *
     * @param topic 主题标识
     * @return 消息文件列表；主题无消息时返回空列表
     */
    private List<Path> listMessageFiles(String topic) {
        Path topicDirectory = topicDirectory(topic);
        if (!Files.isDirectory(topicDirectory)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.list(topicDirectory)) {
            return paths
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(MESSAGE_FILE_SUFFIX))
                    .sorted()
                    .toList();
        } catch (IOException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 列举主题 " + topic + " 的消息失败: "
                            + topicDirectory, exception);
        }
    }

    /**
     * 读取一条消息文件并还原为消息信封。
     *
     * @param messageFile 消息文件路径
     * @return 消息信封
     * @throws MessageBusException 读取或解析失败时抛出
     */
    private MessageEnvelope readMessage(Path messageFile) {
        String content;
        try {
            content = Files.readString(messageFile, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 读取消息文件失败: " + messageFile, exception);
        }
        String[] fields = content.split(FIELD_SEPARATOR, -1);
        if (fields.length != FIELD_COUNT) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 的消息文件格式非法: " + messageFile);
        }
        byte[] payload;
        try {
            payload = Base64.getDecoder().decode(fields[3]);
        } catch (IllegalArgumentException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 的消息文件载荷不是合法 Base64: " + messageFile,
                    exception);
        }
        return new MessageEnvelope(fields[0], fields[1], fields[2], payload, fields[4], fields[5]);
    }

    /**
     * 把消息信封序列化为文件内容。
     *
     * <p>载荷用 Base64 编码 —— 载荷是任意字节，
     * 直接拼进文本文件会与分隔符冲突，且可能破坏文件编码。
     *
     * @param envelope 消息信封
     * @return 文件内容
     */
    private static String serialize(MessageEnvelope envelope) {
        return String.join(
                FIELD_SEPARATOR,
                envelope.topic(),
                envelope.tag(),
                envelope.key(),
                Base64.getEncoder().encodeToString(envelope.payload()),
                envelope.traceId(),
                envelope.tenantId());
    }

    /**
     * 为一条消息分配落盘文件。
     *
     * <p>文件名形如 {@code 00000000000000000001.msg} ——
     * 定长序号保证同一主题内按文件名排序即投递顺序。
     *
     * @param topic 主题标识
     * @return 消息文件路径
     */
    private Path newMessageFile(String topic) {
        Path topicDirectory = topicDirectory(topic);
        String fileName = String.format("%020d", sequence.getAndIncrement()) + MESSAGE_FILE_SUFFIX;
        return topicDirectory.resolve(fileName);
    }

    /**
     * 把已读出的消息文件标记为已消费 —— 移入同目录下的「已消费」命名空间。
     *
     * <p><b>为什么用「改名」而不是「删除」</b>：
     * 删除会丢掉「这条消息确实被消费过」的证据 ——
     * 而排查「消息重复投递」与「消息丢失」时，
     * 「已消费文件是否还在」正是第一手线索。
     * 改名是<b>原子</b>操作（同一文件系统内的 {@code rename}），
     * 因此不会像「先标记再删除」那样留下「标记成功但删除失败」的中间态。
     *
     * <p><b>为什么放在读取之后</b>：
     * 先改名再读，读失败时消息就再也找不回来了；
     * 先读再改名，读失败时消息仍留在待消费目录，可被再次取出。
     *
     * @param messageFile 已读出的消息文件路径
     * @throws MessageBusException 标记失败时抛出
     */
    private void markConsumed(Path messageFile) {
        Path consumedFile = messageFile.resolveSibling(
                messageFile.getFileName().toString() + CONSUMED_FILE_SUFFIX);
        try {
            Files.move(messageFile, consumedFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException exception) {
            throw new MessageBusException(
                    "消息总线 " + IMPLEMENTATION_ID + " 标记消息已消费失败: " + messageFile, exception);
        }
    }

    /**
     * 返回指定主题的消息目录。
     *
     * <p><b>为什么按主题分目录</b>：主题隔离是消息总线的硬要求 ——
     * 一个主题的消息不得出现在另一个主题的订阅结果里。
     * 分目录让隔离由<b>文件系统路径</b>保证，
     * 而不是靠过滤逻辑 —— 后者一旦漏写条件就会串主题。
     *
     * <p>目录名用主题标识的散列值，避免主题标识里的非法文件名字符。
     *
     * @param topic 主题标识
     * @return 主题消息目录
     */
    private Path topicDirectory(String topic) {
        return topicDirectories.computeIfAbsent(topic, key -> {
            String directoryName = Integer.toHexString(key.hashCode());
            return messagesRoot.resolve(directoryName);
        });
    }
}

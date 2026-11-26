package io.github.itaudio.agentplatform.spi.message;

import java.util.Arrays;
import java.util.Objects;

/**
 * 消息信封 —— 第 3 层消息总线的载荷载体。
 *
 * <p><b>载荷是 {@code byte[]}，不是字符串</b>：消息总线要承载任意形态的载荷
 * （JSON、Protobuf、二进制附件），把它固定成字符串会让每个实现都得再做一次编解码，
 * 而且编解码语义会被总线实现而非业务方决定 —— 换总线就换了编解码行为。
 * 固定为字节数组后，编解码归业务方，总线只负责搬运。
 *
 * <p><b>为什么必须用 {@link Arrays#equals(byte[], byte[])} 比较载荷</b>：
 * record 生成的 {@code equals} 对数组分量走<b>引用比较</b>（{@link Object#equals(Object)}），
 * 因此两个「内容相同但数组实例不同」的信封<b>不相等</b> ——
 * {@code assertThat(actual).isEqualTo(expected)} 会失败，而失败原因与载荷内容无关。
 * <b>本 record 因此覆盖了 {@code equals} 与 {@code hashCode}</b>，
 * 改为按<b>内容</b>比较载荷 ——
 * 于是「信封是值对象」这一语义在 {@code equals} 上得到了兑现，
 * 契约测试与调用方可以直接用 {@code isEqualTo} 断言整个信封。
 * {@link #samePayload(MessageEnvelope)} 是语义更明确的简写，
 * 用于只想比较载荷、其余字段无关的场景。
 *
 * <p><b>为什么不回退到 record 默认的 {@code equals}</b>：
 * 消息信封是值对象 —— 载荷内容相同的两个信封本就是同一个消息的两个副本，
 * 对它们做引用比较属于把实现细节（数组实例）误当成语义。
 * 覆盖后的 {@code equals} 与 {@code hashCode} 使用<b>同一套操作数</b>
 * （{@code Arrays.equals} 对 {@code Arrays.hashCode}，
 * 其余字段 {@code Objects.equals} 对 {@code Objects.hash}），
 * 因此「相等蕴含哈希相等」成立，{@code HashMap} / {@code HashSet} 语义正确。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型 ——
 * 不出现消息中间件客户端类型、序列化框架类型或任何框架类型。
 *
 * @param topic    主题标识；不可为空白
 * @param tag      标签；用于同一主题下的子分类；缺省时视为空串
 * @param key      消息键；用于分区与去重；缺省时视为空串
 * @param payload  载荷字节；不可为 {@code null}
 * @param traceId  追踪标识；用于跨系统串联同一次调用；缺省时视为空串
 * @param tenantId 租户标识；用于多租户隔离；缺省时视为空串
 */
public record MessageEnvelope(
        String topic,
        String tag,
        String key,
        byte[] payload,
        String traceId,
        String tenantId) {

    /**
     * 规范化构造：校验必填字段、补齐可选字段并复制载荷。
     *
     * <p><b>为什么复制载荷数组</b>：调用方若持有载荷数组的引用并在其后修改内容，
     * 已入队的消息内容会被悄然改写 —— 而「已发布的消息不可变」是消息总线的<b>基本预期</b>，
     * 违反它会让「重试时消息内容与首次一致」这类保证无从谈起。
     * 因此构造时复制一份，实现方拿到的是快照。
     *
     * @throws IllegalArgumentException 主题为空白或载荷为 {@code null} 时抛出
     */
    public MessageEnvelope {
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("消息主题不能为空");
        }
        if (payload == null) {
            throw new IllegalArgumentException("消息载荷不能为空");
        }
        topic = topic.trim();
        tag = tag == null ? "" : tag;
        key = key == null ? "" : key;
        traceId = traceId == null ? "" : traceId;
        tenantId = tenantId == null ? "" : tenantId;
        payload = payload.clone();
    }

    /**
     * 判断两个信封的载荷<b>内容</b>是否相同。
     *
     * <p>供契约测试与需要「只比较载荷、其余字段无关」的调用方使用 ——
     * 本 record 的 {@code equals} 已按内容比较载荷，
     * 因此「比较整个信封」时直接用 {@code equals} 即可；
     * 本方法是语义更明确的简写。
     *
     * @param other 待比较的信封；不可为 {@code null}
     * @return 载荷内容相同返回 {@code true}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public boolean samePayload(MessageEnvelope other) {
        if (other == null) {
            throw new IllegalArgumentException("待比较的信封不能为空");
        }
        return Arrays.equals(payload, other.payload);
    }

    /**
     * 读取载荷副本。
     *
     * <p><b>为什么给副本</b>：record 的访问器直接暴露内部数组，
     * 调用方拿到后修改就会改写信封内容，破坏「已入队消息不可变」这一基本预期。
     *
     * @return 载荷字节副本
     */
    @Override
    public byte[] payload() {
        return payload.clone();
    }

    /**
     * 判断本信封是否属于指定主题。
     *
     * @param topic 主题标识
     * @return 主题一致返回 {@code true}
     */
    public boolean onTopic(String topic) {
        return this.topic.equals(topic);
    }

    /**
     * 判断两个信封的全部字段（含载荷内容）是否一致。
     *
     * <p><b>为什么覆盖 record 的 {@code equals}</b>：
     * record 生成的 {@code equals} 对 {@code payload} 走引用比较，
     * 会让「同一批消息的两个副本」被判为不等 ——
     * 那不是数组的语义问题，而是让契约测试无法用最直白的方式断言。
     * 此处改为内容比较，与 {@link #samePayload(MessageEnvelope)} 的口径一致。
     *
     * @param other 待比较的信封
     * @return 全部字段一致返回 {@code true}
     */
    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof MessageEnvelope envelope)) {
            return false;
        }
        return Objects.equals(topic, envelope.topic)
                && Objects.equals(tag, envelope.tag)
                && Objects.equals(key, envelope.key)
                && Arrays.equals(payload, envelope.payload)
                && Objects.equals(traceId, envelope.traceId)
                && Objects.equals(tenantId, envelope.tenantId);
    }

    /**
     * 返回与本信封内容一致的哈希码。
     *
     * <p>必须与 {@link #equals(Object)} 保持同一口径 ——
     * 否则载荷内容相同的两个信封会落到不同的哈希桶，
     * 把信封放进 {@code HashMap} 后再取出会「找不到」。
     *
     * @return 哈希码
     */
    @Override
    public int hashCode() {
        return Objects.hash(topic, tag, key, Arrays.hashCode(payload), traceId, tenantId);
    }
}

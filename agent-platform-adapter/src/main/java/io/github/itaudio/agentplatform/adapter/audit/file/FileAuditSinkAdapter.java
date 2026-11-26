package io.github.itaudio.agentplatform.adapter.audit.file;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.audit.AuditSinkPort;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 文件审计落地适配器 —— 审计落地端口的<b>生产实现</b>。
 *
 * <p><b>为什么以文件为生产落地</b>：
 * 审计数据的核心诉求是「不可篡改 + 可查」，
 * 而追加写的文件天然满足前者 ——
 * 没有 UPDATE/DELETE 路径，记录一旦写下就留在那里。
 * 数据库型落地另有其价值（多实例共享、可检索），
 * 但它需要一套 schema 与连接管理，
 * 而「先把审计写下来」这件事用文件就能完成。
 *
 * <p><b>只追加，不可修改</b>：
 * 本类没有 update / delete 方法 ——
 * 业务方想改审计记录也改不了，这是结构性保证。
 *
 * <p><b>归档是「移动到另一个文件」而不是「删除」</b>：
 * 被归档的事件写入归档文件后仍可查 ——
 * 活动文件变小以保证写入性能，归档文件保存全量历史。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class FileAuditSinkAdapter implements AuditSinkPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.AUDIT_SINK_FILE;

    /** 端口标识。 */
    public static final String PORT_ID = AuditSinkPort.PORT_ID;

    /** 活动区文件路径。 */
    private final Path activeFile;

    /** 归档区文件路径。 */
    private final Path archiveFile;

    /**
     * 以文件路径构造。
     *
     * @param activeFile 活动区文件路径；不可为 {@code null}
     * @param archiveFile 归档区文件路径；不可为 {@code null}
     * @throws IllegalArgumentException 路径为空时抛出
     */
    public FileAuditSinkAdapter(Path activeFile, Path archiveFile) {
        if (activeFile == null) {
            throw new IllegalArgumentException("活动区文件路径不能为空");
        }
        if (archiveFile == null) {
            throw new IllegalArgumentException("归档区文件路径不能为空");
        }
        this.activeFile = activeFile;
        this.archiveFile = archiveFile;
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "false"));
    }

    @Override
    public void append(AuditEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("审计事件不能为空");
        }
        appendLine(activeFile, event);
    }

    @Override
    public List<AuditEvent> search(
            String actor, String target, AuditAction action, Instant from, Instant to) {
        return matching(readAll(activeFile), actor, target, action, from, to);
    }

    @Override
    public long count() {
        return readAll(activeFile).size();
    }

    @Override
    public int archiveBefore(Instant before) {
        if (before == null) {
            throw new IllegalArgumentException("归档水位线不能为空");
        }
        List<AuditEvent> active = readAll(activeFile);
        List<AuditEvent> toArchive = new ArrayList<>();
        List<AuditEvent> retained = new ArrayList<>();
        for (AuditEvent event : active) {
            if (event.occurredAt().isBefore(before)) {
                toArchive.add(event);
            } else {
                retained.add(event);
            }
        }
        if (toArchive.isEmpty()) {
            return 0;
        }
        for (AuditEvent event : toArchive) {
            appendLine(archiveFile, event);
        }
        rewrite(activeFile, retained);
        return toArchive.size();
    }

    @Override
    public List<AuditEvent> searchArchived(
            String actor, String target, AuditAction action, Instant from, Instant to) {
        return matching(readAll(archiveFile), actor, target, action, from, to);
    }

    @Override
    public long archivedCount() {
        return readAll(archiveFile).size();
    }

    /**
     * 把审计事件追加写入文件。
     *
     * @param file  文件路径
     * @param event 审计事件
     */
    private static void appendLine(Path file, AuditEvent event) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, encode(event) + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND);
        } catch (IOException exception) {
            throw new AuditSinkException(
                    "文件审计落地适配器 " + IMPLEMENTATION_ID + " 追加审计事件失败: " + file,
                    exception);
        }
    }

    /**
     * 重写文件内容 —— 只在归档时使用。
     *
     * @param file    文件路径
     * @param events  保留的事件
     */
    private static void rewrite(Path file, List<AuditEvent> events) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            StringBuilder builder = new StringBuilder();
            for (AuditEvent event : events) {
                builder.append(encode(event)).append(System.lineSeparator());
            }
            Files.writeString(file, builder.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException exception) {
            throw new AuditSinkException(
                    "文件审计落地适配器 " + IMPLEMENTATION_ID + " 重写审计文件失败: " + file,
                    exception);
        }
    }

    /**
     * 读取文件中的全部审计事件。
     *
     * @param file 文件路径
     * @return 事件列表
     */
    private static List<AuditEvent> readAll(Path file) {
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        List<AuditEvent> events = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                events.add(decode(trimmed));
            }
        } catch (IOException exception) {
            throw new AuditSinkException(
                    "文件审计落地适配器 " + IMPLEMENTATION_ID + " 读取审计文件失败: " + file,
                    exception);
        }
        return events;
    }

    /**
     * 把审计事件编码为一行文本。
     *
     * <p><b>字段用制表符分隔</b>：
     * 细节字段本身可能含任意文本（含空格与逗号），
     * 用制表符分隔并在写入时把制表符与换行转义掉，
     * 才能保证「一行一条记录」不被细节内容打破。
     *
     * @param event 审计事件
     * @return 编码文本
     */
    private static String encode(AuditEvent event) {
        return String.join("\t",
                escape(event.tenantId()),
                escape(event.actor()),
                event.action().name(),
                escape(event.target()),
                event.result().name(),
                escape(event.detail()),
                event.occurredAt().toString());
    }

    /**
     * 把一行文本解码为审计事件。
     *
     * @param line 编码文本
     * @return 审计事件
     * @throws AuditSinkException 记录格式非法时抛出
     */
    private static AuditEvent decode(String line) {
        String[] parts = line.split("\t", -1);
        if (parts.length < 7) {
            throw new AuditSinkException("审计记录格式非法: " + line);
        }
        try {
            return new AuditEvent(
                    unescape(parts[0]),
                    unescape(parts[1]),
                    AuditAction.valueOf(parts[2]),
                    unescape(parts[3]),
                    io.github.itaudio.agentplatform.spi.governance.AuditResult.valueOf(parts[4]),
                    unescape(parts[5]),
                    Instant.parse(parts[6]));
        } catch (IllegalArgumentException exception) {
            throw new AuditSinkException("审计记录内容非法: " + line, exception);
        }
    }

    /**
     * 转义字段中的分隔符与换行。
     *
     * @param raw 原始文本
     * @return 转义后文本
     */
    private static String escape(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("\\", "\\\\")
                .replace("\t", "\\t")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }

    /**
     * 还原字段中的分隔符与换行。
     *
     * @param raw 转义后文本
     * @return 原始文本
     */
    private static String unescape(String raw) {
        StringBuilder builder = new StringBuilder(raw.length());
        for (int index = 0; index < raw.length(); index++) {
            char character = raw.charAt(index);
            if (character != '\\' || index + 1 >= raw.length()) {
                builder.append(character);
                continue;
            }
            char next = raw.charAt(index + 1);
            switch (next) {
                case 't' -> builder.append('\t');
                case 'n' -> builder.append('\n');
                case 'r' -> builder.append('\r');
                case '\\' -> builder.append('\\');
                default -> builder.append(next);
            }
            index++;
        }
        return builder.toString();
    }

    /**
     * 按条件过滤事件列表并按时间升序返回。
     *
     * @param events 事件列表
     * @param actor  操作主体；不限时为 {@code null}
     * @param target 目标对象；不限时为 {@code null}
     * @param action 动作类型；不限时为 {@code null}
     * @param from   起始时刻（含）；不限时为 {@code null}
     * @param to     结束时刻（含）；不限时为 {@code null}
     * @return 命中事件列表
     */
    private static List<AuditEvent> matching(
            List<AuditEvent> events,
            String actor,
            String target,
            AuditAction action,
            Instant from,
            Instant to) {
        List<AuditEvent> result = new ArrayList<>();
        for (AuditEvent event : events) {
            if (actor != null && !actor.isBlank() && !actor.equals(event.actor())) {
                continue;
            }
            if (target != null && !target.isBlank() && !target.equals(event.target())) {
                continue;
            }
            if (action != null && action != event.action()) {
                continue;
            }
            if (from != null && event.occurredAt().isBefore(from)) {
                continue;
            }
            if (to != null && event.occurredAt().isAfter(to)) {
                continue;
            }
            result.add(event);
        }
        result.sort(Comparator.comparing(AuditEvent::occurredAt)
                .thenComparing(AuditEvent::target));
        return List.copyOf(result);
    }
}

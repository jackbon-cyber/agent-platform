package io.github.itaudio.agentplatform.core.capability.tracing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 链路记录的 JSONL 落盘与读取。
 *
 * <p><b>为什么是 JSONL 而不是 JSON 数组</b>：一次运行的链路数据是
 * <b>持续追加</b>的。JSONL 每行一条记录，追加写入不需重写整个文件，
 * 崩溃时最多丢最后一行（而 JSON 数组会丢掉整个文件）；
 * 查询时按行流式扫描即可，无需把全部数据读进内存。
 *
 * <p><b>落盘前的脱敏</b>：{@link #write(TraceRecord)} 在序列化<b>之前</b>
 * 调用 {@link CredentialRedactor#redact(Object)} ——
 * 凭据不得出现在链路数据中，这条规则由写入路径<b>强制</b>，
 * 而非依赖调用方自觉。
 *
 * <p><b>线程安全</b>：写入与读取共用<b>同一把读写锁</b>（写锁独占、读锁共享），
 * 保证追加不交错、读取不看到半行。
 *
 * <p><b>为什么是同一把锁而不是两把</b>：两把<b>不同</b>的锁互不排斥 ——
 * 并发写入与读取时，读者可能读到写了一半的 JSONL 行，
 * 而 {@link #parse(String)} 对半行只能解析失败并跳过，
 * 表现为「少了一条链路记录」而非报错，排查时极难定位。
 * 读写锁让「写」与「读」互斥，读写之间则可并发。
 *
 * <p><b>损坏行不静默吞</b>：解析失败的行会被<b>计数</b>并可通过
 * {@link #parseFailureCount()} 观测 —— 一行坏数据不会毁掉整次回放，
 * 但也不会凭空消失。
 */
public final class JsonlTraceWriter {

    /** 落盘文件路径。 */
    private final Path file;

    /** JSON 序列化器。 */
    private final ObjectMapper objectMapper;

    /**
     * 读写锁 —— <b>写锁独占、读锁共享</b>。
     *
     * <p>用同一把锁（而非「写锁 + 读锁」两把）保证：
     * 读取不会看到写了一半的行。
     */
    private final java.util.concurrent.locks.ReentrantReadWriteLock lock =
            new java.util.concurrent.locks.ReentrantReadWriteLock();

    /** 损坏行计数 —— 解析失败的行数，供观测。 */
    private final java.util.concurrent.atomic.AtomicLong parseFailures =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * 以默认路径创建写入器。
     *
     * @param file 落盘文件路径
     * @throws IllegalArgumentException 路径为 {@code null} 时抛出
     */
    public JsonlTraceWriter(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("链路数据文件路径不能为空");
        }
        this.file = file;
        this.objectMapper = new ObjectMapper()
                .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);
    }

    /**
     * 返回落盘文件路径。
     *
     * @return 文件路径
     */
    public Path file() {
        return file;
    }

    /**
     * 追加写入一条链路记录。
     *
     * @param record 链路记录
     * @throws IllegalArgumentException 记录为 {@code null} 时抛出
     * @throws UncheckedIOException 落盘失败时抛出
     */
    public void write(TraceRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("链路记录不能为空");
        }
        Object redactedAttributes = CredentialRedactor.redact(record.attributes());
        String line;
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("sessionId", record.sessionId());
            payload.put("runId", record.runId());
            payload.put("kind", record.kind().name());
            payload.put("timestamp", record.timestamp().toString());
            payload.put("attributes", redactedAttributes);
            line = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("链路记录序列化失败: " + exception.getMessage(), exception);
        }

        lock.writeLock().lock();
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(
                    file,
                    line + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException exception) {
            throw new UncheckedIOException("链路数据落盘失败: " + file, exception);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 按会话标识读取链路记录。
     *
     * @param sessionId 会话标识
     * @return 该会话的链路记录，按写入顺序
     * @throws IllegalArgumentException 会话标识为空白时抛出
     */
    public List<TraceRecord> readBySession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("会话标识不能为空");
        }
        List<TraceRecord> records = new ArrayList<>();
        lock.readLock().lock();
        try {
            if (!Files.exists(file)) {
                return records;
            }
            List<String> lines;
            try {
                lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            } catch (IOException exception) {
                throw new UncheckedIOException("链路数据读取失败: " + file, exception);
            }
            for (String line : lines) {
                if (line == null || line.isBlank()) {
                    continue;
                }
                TraceRecord record = parse(line);
                if (record != null && sessionId.equals(record.sessionId())) {
                    records.add(record);
                }
            }
        } finally {
            lock.readLock().unlock();
        }
        return records;
    }

    /**
     * 读取全部链路记录。
     *
     * @return 全部链路记录，按写入顺序
     */
    public List<TraceRecord> readAll() {
        List<TraceRecord> records = new ArrayList<>();
        lock.readLock().lock();
        try {
            if (!Files.exists(file)) {
                return records;
            }
            List<String> lines;
            try {
                lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            } catch (IOException exception) {
                throw new UncheckedIOException("链路数据读取失败: " + file, exception);
            }
            for (String line : lines) {
                if (line == null || line.isBlank()) {
                    continue;
                }
                TraceRecord record = parse(line);
                if (record != null) {
                    records.add(record);
                }
            }
        } finally {
            lock.readLock().unlock();
        }
        return records;
    }

    /**
     * 返回累计解析失败的行数。
     *
     * <p><b>为什么要计数而不是静默跳过</b>：损坏行被跳过时，
     * 表现为「少了一条链路记录」而非报错 —— 排查时极难定位。
     * 计数让「读到的记录数少于写入数」这件事<b>可被观测</b>。
     *
     * @return 解析失败的行数
     */
    public long parseFailureCount() {
        return parseFailures.get();
    }

    /**
     * 解析一行 JSONL。
     *
     * @param line 行文本
     * @return 链路记录；解析失败时返回 {@code null}（跳过损坏行，不让一行坏数据毁掉整次回放）
     */
    private TraceRecord parse(String line) {
        try {
            Map<String, Object> payload = objectMapper.readValue(line, new TypeReference<>() {
            });
            Object attributes = payload.get("attributes");
            @SuppressWarnings("unchecked")
            Map<String, Object> attributeMap =
                    attributes instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
            return TraceRecord.builder()
                    .sessionId(String.valueOf(payload.get("sessionId")))
                    .runId(String.valueOf(payload.get("runId")))
                    .kind(TraceRecord.Kind.valueOf(String.valueOf(payload.get("kind"))))
                    .timestamp(Instant.parse(String.valueOf(payload.get("timestamp"))))
                    .attributes(attributeMap)
                    .build();
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            // 损坏行不毁掉整次回放 —— 但要留下痕迹，否则表现为「少了一条记录」而无法定位。
            parseFailures.incrementAndGet();
            return null;
        }
    }
}

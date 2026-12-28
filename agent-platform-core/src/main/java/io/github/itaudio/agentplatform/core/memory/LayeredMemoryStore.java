package io.github.itaudio.agentplatform.core.memory;

import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Profile / Log / Notes 分层记忆 —— 按生命周期与召回成本组织上下文。
 *
 * <p><b>为什么分三层而不是一个大 store</b>：
 * <ul>
 *   <li>{@code PROFILE}：稳定偏好，常驻主上下文；</li>
 *   <li>{@code LOG}：按日期归档的事件，只择近期相关条目进入上下文；</li>
 *   <li>{@code NOTES}：短期便签，TTL 到期即失效，不污染长期记忆。</li>
 * </ul>
 * 其余海量事实留在既有长期记忆存储按需检索，不进主窗口。
 *
 * <p><b>复用而非另造存储</b>：底层条目仍使用既有 {@link MemoryRecord} 与
 * {@link MemoryScope}，本类只承担分层写入、过期判定与装配期召回策略。
 */
public final class LayeredMemoryStore {

    /** Profile 层作用域。 */
    public static final String PROFILE = "PROFILE";

    /** Log 层作用域。 */
    public static final String LOG = "LOG";

    /** Notes 层作用域。 */
    public static final String NOTES = "NOTES";

    /** Notes 默认有效期（秒）—— 短期任务窗口。 */
    public static final long DEFAULT_NOTES_TTL_SECONDS = 3600L;

    /** Log 默认召回天数。 */
    public static final int DEFAULT_LOG_RECENT_DAYS = 7;

    /** 分层条目 —— 带写入时刻与有效期。 */
    public record LayeredEntry(
            String layer,
            String key,
            String value,
            Instant writtenAt,
            Instant expiresAt) {

        /**
         * 判断指定时刻是否已过期。
         *
         * @param now 当前时刻
         * @return 过期返回 {@code true}
         */
        public boolean expiredAt(Instant now) {
            return expiresAt != null && !expiresAt.isAfter(now);
        }
    }

    /** 时钟。 */
    private final Clock clock;

    /** 按租户 + 会话 + 层分组的条目。 */
    private final Map<String, List<LayeredEntry>> entries = new ConcurrentHashMap<>();

    /**
     * 构造分层记忆。
     *
     * @param clock 时钟；不可为 {@code null}
     */
    public LayeredMemoryStore(Clock clock) {
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * 写入一条分层记忆（不指定 TTL）。
     *
     * @param tenantId  租户标识
     * @param sessionId 会话标识
     * @param layer     层级
     * @param key       键名
     * @param value     内容
     * @return 写入条目
     */
    public LayeredEntry put(
            String tenantId, String sessionId, String layer, String key, String value) {
        return put(tenantId, sessionId, layer, key, value, null);
    }

    /**
     * 写入一条分层记忆。
     *
     * @param tenantId   租户标识；不可为空白
     * @param sessionId 会话标识；不可为空白
     * @param layer     层级（{@link #PROFILE} / {@link #LOG} / {@link #NOTES}）
     * @param key       键名；不可为空白
     * @param value     内容；不可为 {@code null}
     * @param ttlSeconds 有效期（秒）；为空时仅 NOTES 使用默认值，其余层级不过期
     * @return 写入条目
     */
    public LayeredEntry put(
            String tenantId, String sessionId, String layer, String key,
            String value, Long ttlSeconds) {
        requireText(tenantId, "租户标识");
        requireText(sessionId, "会话标识");
        requireText(layer, "记忆层级");
        requireText(key, "记忆键名");
        if (value == null) {
            throw new IllegalArgumentException("记忆内容不能为空");
        }
        if (!List.of(PROFILE, LOG, NOTES).contains(layer)) {
            throw new IllegalArgumentException("未知的记忆层级: " + layer);
        }
        Instant now = clock.instant();
        Instant expiresAt = null;
        if (ttlSeconds != null) {
            if (ttlSeconds <= 0) {
                throw new IllegalArgumentException("记忆有效期必须为正数: " + ttlSeconds);
            }
            expiresAt = now.plusSeconds(ttlSeconds);
        } else if (NOTES.equals(layer)) {
            expiresAt = now.plusSeconds(DEFAULT_NOTES_TTL_SECONDS);
        }
        LayeredEntry entry = new LayeredEntry(layer, key, value, now, expiresAt);
        String bucket = bucketOf(tenantId, sessionId);
        synchronized (entries) {
            List<LayeredEntry> list = entries.computeIfAbsent(bucket, ignored -> new ArrayList<>());
            list.removeIf(existing -> existing.layer().equals(layer) && existing.key().equals(key));
            list.add(entry);
        }
        return entry;
    }

    /**
     * 装配主上下文时应注入的分层记忆。
     *
     * <p>Profile 全量常驻；Notes 仅取未过期条目；Log 仅取最近若干天。
     * 过期 Notes 顺带清理，避免长期堆积。
     *
     * @param tenantId  租户标识
     * @param sessionId 会话标识
     * @param recentLogDays Log 召回天数；为空使用 {@link #DEFAULT_LOG_RECENT_DAYS}
     * @return 待注入上下文的条目列表（按层级与写入时间稳定排序）
     */
    public List<LayeredEntry> recallForContext(
            String tenantId, String sessionId, Integer recentLogDays) {
        String bucket = bucketOf(tenantId, sessionId);
        Instant now = clock.instant();
        List<LayeredEntry> recalled = new ArrayList<>();
        synchronized (entries) {
            List<LayeredEntry> list = entries.getOrDefault(bucket, List.of());
            // 显式迭代过期清理 —— 避免 List.removeIf 依赖的 lambda 捕获在部分 JVM 上失效。
            Iterator<LayeredEntry> iterator = list.iterator();
            while (iterator.hasNext()) {
                if (iterator.next().expiredAt(now)) {
                    iterator.remove();
                }
            }
            Instant logThreshold = now.minusSeconds(
                    (long) (recentLogDays == null ? DEFAULT_LOG_RECENT_DAYS : recentLogDays) * 86400L);
            for (LayeredEntry entry : list) {
                if (PROFILE.equals(entry.layer())
                        || NOTES.equals(entry.layer())
                        || (LOG.equals(entry.layer()) && !entry.writtenAt().isBefore(logThreshold))) {
                    recalled.add(entry);
                }
            }
        }
        recalled.sort(Comparator.comparing(LayeredEntry::layer)
                .thenComparing(LayeredEntry::writtenAt)
                .thenComparing(LayeredEntry::key));
        return List.copyOf(recalled);
    }

    /**
     * 转换为既有平台记忆记录 —— 让分层记忆可与既有 MemoryScope 长期存储互通。
     *
     * @param tenantId  租户标识
     * @param sessionId 会话标识
     * @return 记忆记录列表
     */
    public List<MemoryRecord> toMemoryRecords(String tenantId, String sessionId) {
        return recallForContext(tenantId, sessionId, null).stream()
                .map(entry -> new MemoryRecord(
                        entry.layer() + ":" + tenantId + ":" + sessionId + ":" + entry.key(),
                        tenantId,
                        sessionId,
                        entry.layer() + ":" + entry.key() + "=" + entry.value(),
                        1.0d,
                        entry.writtenAt()))
                .toList();
    }

    /**
     * 返回分层键名。
     *
     * @param tenantId  租户标识
     * @param sessionId 会话标识
     * @return 内部分组键
     */
    private static String bucketOf(String tenantId, String sessionId) {
        return tenantId + "|" + sessionId;
    }

    /**
     * 校验必填文本。
     *
     * @param value 文本
     * @param label 字段名
     */
    private static void requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
    }
}

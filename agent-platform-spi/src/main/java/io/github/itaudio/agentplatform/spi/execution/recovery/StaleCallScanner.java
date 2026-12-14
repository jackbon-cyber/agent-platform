package io.github.itaudio.agentplatform.spi.execution.recovery;

import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.store.ExecutionStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 超期调用扫描器 —— <b>只分流，不重放</b>。
 *
 * <p><b>为什么不在这里重放</b>：
 * 重放是否安全取决于外部世界（对方到底收到没有），
 * 而那是查证器与人的判断。让后台线程直接重放，
 * 等于把「可能重复扣费」的判断藏进一个没人看着的循环里。
 *
 * <p>扫描只回答：<b>有哪些调用需要谁来过问</b>。
 */
public final class StaleCallScanner {

    /** 执行存储。 */
    private final ExecutionStore store;

    /**
     * 构造扫描器。
     *
     * @param store 执行存储；不可为 {@code null}
     */
    public StaleCallScanner(ExecutionStore store) {
        if (store == null) {
            throw new IllegalArgumentException("执行存储不能为空");
        }
        this.store = store;
    }

    /**
     * 扫描需要恢复关注的调用并分流。
     *
     * <p><b>两个来源缺一不可</b>：
     * <ul>
     *   <li>超期且未完成（{@link ExecutionStore#listStaleCalls}）—— 可能卡住了；</li>
     *   <li>超时或未知（{@link ExecutionStore#listCallsNeedingProbe}）—— 必须查证。</li>
     * </ul>
     * 只扫前者会漏掉「不超期但结果未知」的调用，它们永远不会被人发现。
     *
     * @param now   当前时刻（判断是否超期）
     * @param limit 每个来源最多扫描条数
     * @return 按类别分组的扫描结果
     */
    public ScanResult scan(Instant now, int limit) {
        if (now == null) {
            throw new IllegalArgumentException("当前时刻不能为空");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("扫描上限必须为正: " + limit);
        }
        Map<StaleCallKind, List<ToolCallRecord>> grouped = new EnumMap<>(StaleCallKind.class);
        for (StaleCallKind kind : StaleCallKind.values()) {
            grouped.put(kind, new ArrayList<>());
        }
        // 按流水标识去重：同一调用可能同时超期且未知。
        Map<String, ToolCallRecord> candidates = new LinkedHashMap<>();
        List<ToolCallRecord> stale = store.listStaleCalls(now, limit);
        for (ToolCallRecord record : stale) {
            candidates.put(record.recordId(), record);
        }
        for (ToolCallRecord record : store.listCallsNeedingProbe(limit)) {
            candidates.putIfAbsent(record.recordId(), record);
        }
        for (ToolCallRecord record : candidates.values()) {
            grouped.get(StaleCallKind.of(record)).add(record);
        }
        return new ScanResult(grouped, candidates.size(), limit);
    }

    /**
     * 扫描结果。
     *
     * @param groupedByKind 按类别分组
     * @param scanned       扫描条数
     * @param limit         扫描上限
     */
    public record ScanResult(
            Map<StaleCallKind, List<ToolCallRecord>> groupedByKind, int scanned, int limit) {

        /**
         * 构造并冻结分组（对外不可变）。
         */
        public ScanResult {
            Map<StaleCallKind, List<ToolCallRecord>> frozen = new EnumMap<>(StaleCallKind.class);
            groupedByKind.forEach((kind, records) -> frozen.put(kind, List.copyOf(records)));
            groupedByKind = frozen;
        }

        /**
         * 取某一类别的调用。
         *
         * @param kind 类别
         * @return 调用列表（不可变）
         */
        public List<ToolCallRecord> of(StaleCallKind kind) {
            return groupedByKind.getOrDefault(kind, List.of());
        }

        /**
         * 是否触到扫描上限（还有积压）。
         *
         * @return 触到上限返回 {@code true}
         */
        public boolean truncated() {
            return scanned >= limit;
        }
    }
}

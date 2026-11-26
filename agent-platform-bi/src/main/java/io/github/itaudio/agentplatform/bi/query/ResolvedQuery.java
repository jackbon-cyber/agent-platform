package io.github.itaudio.agentplatform.bi.query;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 已解析的取数请求 —— 指标、维度、过滤条件与物理表。
 *
 * <p><b>为什么它是「已解析」而不是「原始输入」</b>：
 * 取数链路有两个阶段：<b>解析</b>（自然语言 → 语义对象）与<b>生成</b>（语义对象 → SQL）。
 * 中间这道「语义对象」就是本 record ——
 * 它是自然语言与 SQL 之间的<b>唯一</b>通道。
 * 没有它，SQL 生成器就得去猜自然语言的含义，
 * 于是「模型的不确定性」直接流进数据库 —— 那正是要避免的。
 *
 * @param metricId       指标标识；不可为空白
 * @param dimensionIds   维度标识清单；不可为 {@code null}
 * @param filters        过滤条件（维度标识 → 取值）；不可为 {@code null}
 * @param physicalTables 物理表清单；不可为 {@code null}
 */
public record ResolvedQuery(
        String metricId,
        List<String> dimensionIds,
        Map<String, String> filters,
        List<String> physicalTables) {

    /**
     * 规范化构造：校验必填项并冻结集合。
     *
     * @throws IllegalArgumentException 任一必填项缺失或非法时抛出
     */
    public ResolvedQuery {
        if (metricId == null || metricId.isBlank()) {
            throw new IllegalArgumentException("指标标识不能为空");
        }
        metricId = metricId.trim();
        dimensionIds = dimensionIds == null ? List.of() : List.copyOf(dimensionIds);
        filters = filters == null
                ? Map.of()
                : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(filters));
        physicalTables = physicalTables == null ? List.of() : List.copyOf(physicalTables);
    }

    /**
     * 取数请求 —— 解析前的输入。
     *
     * <p><b>为什么槽位分成两组</b>：
     * spec 规定的槽位合并优先级是
     * 「本次显式输入 &gt; 前轮澄清答案 &gt; 历史推断」。
     * 本 record 只承载前两级（显式输入、已确认），
     * 历史推断由调用方在更早阶段处理掉 ——
     * 优先级必须由一个地方裁决，散在两处必然漂移。
     *
     * @param metricId      指标标识；不可为空白
     * @param dimensionIds  本次使用的维度标识清单；不可为 {@code null}
     * @param explicitSlots 本次显式输入的槽位（维度标识 → 取值）；不可为 {@code null}
     * @param confirmedSlots 会话内已确认的槽位（前轮澄清答案）；不可为 {@code null}
     */
    public record Request(
            String metricId,
            List<String> dimensionIds,
            Map<String, String> explicitSlots,
            Map<String, String> confirmedSlots) {

        /**
         * 规范化构造：校验必填项并冻结集合。
         *
         * @throws IllegalArgumentException 任一必填项缺失或非法时抛出
         */
        public Request {
            if (metricId == null || metricId.isBlank()) {
                throw new IllegalArgumentException("指标标识不能为空");
            }
            metricId = metricId.trim();
            dimensionIds = dimensionIds == null ? List.of() : List.copyOf(dimensionIds);
            explicitSlots = explicitSlots == null
                    ? Map.of()
                    : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(explicitSlots));
            confirmedSlots = confirmedSlots == null
                    ? Map.of()
                    : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(confirmedSlots));
        }

        /**
         * 按优先级合并槽位 —— 本次显式输入优先于会话内已确认。
         *
         * @return 合并后的槽位映射
         */
        public Map<String, String> mergeSlots() {
            Map<String, String> merged = new LinkedHashMap<>(confirmedSlots);
            merged.putAll(explicitSlots);
            return java.util.Collections.unmodifiableMap(merged);
        }
    }
}

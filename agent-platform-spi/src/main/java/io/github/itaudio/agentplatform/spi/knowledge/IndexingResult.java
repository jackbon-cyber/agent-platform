package io.github.itaudio.agentplatform.spi.knowledge;

import java.util.List;

/**
 * 索引结果摘要 —— 一次索引或重建操作的结果。
 *
 * <p><b>为什么必须显式报告失败明细</b>：
 * 批量摄取若只返回一个「成功 N 条」，失败的那几条就<b>消失了</b> ——
 * 业务方无从知道「某条知识没进去」，
 * 而这个问题往往在很久以后（用户问起那条知识时）才被发现。
 * 因此失败明细是<b>契约的必填部分</b>，
 * 实现不得以「部分成功」为由把它吞掉。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param succeededCount 成功条数；不得为负
 * @param failures       失败明细；不可为 {@code null}，无失败时为空列表
 */
public record IndexingResult(int succeededCount, List<IndexingFailure> failures) {

    /**
     * 规范化构造：校验成功条数并冻结失败明细。
     *
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public IndexingResult {
        if (succeededCount < 0) {
            throw new IllegalArgumentException("成功条数不得为负，实际取值: " + succeededCount);
        }
        failures = failures == null ? List.of() : List.copyOf(failures);
    }

    /**
     * 判断本次操作是否<b>全部成功</b>。
     *
     * <p>调用方可据此决定是否需要重试或告警 ——
     * 把这个判断放在结果对象里，
     * 免得每个调用方都要自己比较「成功数 vs 失败数」。
     *
     * @return 全部成功返回 {@code true}
     */
    public boolean fullySucceeded() {
        return failures.isEmpty();
    }

    /**
     * 一条索引失败明细。
     *
     * <p><b>为什么失败也要带来源标识</b>：
     * 没有来源标识，失败明细只告诉你「有 N 条失败了」，
     * 业务方仍不知道是哪几条 ——
     * 定位成本原封不动地留在了人工排查里。
     *
     * @param sourceId 来源标识；不可为空白
     * @param reason   失败原因；不可为空白
     */
    public record IndexingFailure(String sourceId, String reason) {

        /**
         * 规范化构造：校验必填字段。
         *
         * @throws IllegalArgumentException 参数非法时抛出
         */
        public IndexingFailure {
            if (sourceId == null || sourceId.isBlank()) {
                throw new IllegalArgumentException("失败明细的来源标识不能为空");
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("失败原因不能为空: " + sourceId);
            }
        }
    }
}

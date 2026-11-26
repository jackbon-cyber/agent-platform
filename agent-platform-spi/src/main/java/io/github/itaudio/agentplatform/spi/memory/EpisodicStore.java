package io.github.itaudio.agentplatform.spi.memory;

import java.util.List;

/**
 * 情景记忆存储契约 —— 可替换的技术栈接口。
 *
 * <p><b>作用域过滤由存储层保证（R-T5-1）</b>：与 {@link LongTermStore} 同理，
 * 本契约的<b>全部方法都不接受</b> {@code tenantId} / {@code ownerKey} 参数。
 * 作用域由存储实现内部经注入的 {@link ScopeResolver} 取得并强制过滤。
 *
 * <p><b>只负责存取与原始权重（R-T5-3）</b>：本契约<b>不做衰减</b>、<b>不做归并</b>。
 * 衰减（{@code DecayPolicy}）与归并（{@code ConsolidationService}）是
 * <b>平台策略</b>，由 core 实现并作用于存储返回的记录。
 * 理由：若把衰减写进存储契约，mem0 这类外部记忆服务就得各自实现一遍衰减算法，
 * 衰减语义就会随存储漂移；而「平台策略」的定义恰好就是「作用于存储结果的策略」。
 *
 * <p><b>技术栈可替换（R-T5-2）</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体技术栈类型（记忆框架 SDK / HTTP 客户端 / 数据库类型）。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface EpisodicStore {

    /**
     * 追加一条情景记忆。
     *
     * @param content 情景内容；不可为 {@code null}
     * @return 写入后的情景（含实现生成的标识与发生时间）
     * @throws IllegalArgumentException 内容为 {@code null} 时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    Episode append(String content);

    /**
     * 追加一条情景记忆并带显式初始权重。
     *
     * @param content 情景内容；不可为 {@code null}
     * @param weight  初始权重，取值区间 {@code [0, 1]}
     * @return 写入后的情景
     * @throws IllegalArgumentException 内容为 {@code null} 或权重非法时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    Episode append(String content, double weight);

    /**
     * 召回情景记忆。
     *
     * <p><b>实现必须强制按当前作用域过滤</b>，且<b>默认不返回已归档的情景</b> ——
     * 归档表示「退出活跃召回集但保留内容可追溯」。
     *
     * @param query 检索词；不可为空白
     * @param topK  返回条数上限；必须为正整数
     * @return 命中的情景，按相关度降序；无命中时返回空列表
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    List<Episode> recall(String query, int topK);

    /**
     * 列出当前作用域下的全部活跃情景。
     *
     * @return 活跃情景列表；无记录时返回空列表
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    List<Episode> all();

    /**
     * 查询已归档的情景 —— 供审计与追溯使用。
     *
     * <p>归档表示「退出活跃召回集但保留内容可追溯」（spec 明确要求），
     * 若契约上没有查询入口，「保留」就只剩存储实现内部的私有旁路，
     * 面向 {@link EpisodicStore} 编程的调用方无从追溯。
     * 本方法把归档追溯变成<b>契约能力</b>。
     *
     * <p><b>作用域仍由存储层保证（R-T5-1）</b>：本方法<b>不</b>接受
     * {@code tenantId} / {@code ownerKey} 参数。
     *
     * @param topK 返回条数上限；必须为正整数
     * @return 当前作用域下已归档的情景列表；无归档记录时返回空列表
     * @throws IllegalArgumentException {@code topK} 非正数时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    List<Episode> archived(int topK);

    /**
     * 归档一条情景 —— 令其退出活跃召回集，但<b>保留内容可追溯</b>。
     *
     * @param id 情景标识；不可为空白
     * @return 是否确实归档了一条情景
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    boolean archive(String id);
}

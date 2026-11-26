package io.github.itaudio.agentplatform.bi.semantic;

import java.util.List;
import java.util.Optional;

/**
 * 语义层 —— 业务语义到物理结构的映射契约。
 *
 * <p><b>为什么语义层是接口而不是一个类</b>：
 * 本期有两���实现来源 ——
 * 阶段一的<b>手工实现</b>（先跑通真实语义）与
 * 阶段三的<b>本体生成实现</b>（由本体反向抽取后重新生成）。
 * 两者的行为必须可逐条比对（openspec 4.7 要求「生成物与手工实现在行为上一致」），
 * 而比对的前提是它们<b>对同一组问题给出同一组答案</b> ——
 * 也就是共享同一个契约。
 *
 * <p><b>为什么废弃的定义仍在契约里</b>：
 * 废弃（{@code deprecated}）不等于删除。
 * 历史上按旧口径出的报表仍需可解释，
 * 且「废弃字段不出现在 SQL 中」这条约束要求语义层<b>知道</b>哪些字段已废弃 ——
 * 把它从契约里抹掉，这条约束就没有执行的地方。
 */
public interface SemanticLayer {

    /**
     * 按标识取指标。
     *
     * @param metricId 指标标识；不可为 {@code null}
     * @return 指标定义；未登记时返回空
     */
    Optional<MetricDefinition> metric(String metricId);

    /**
     * 取某主题域下的全部维度。
     *
     * @param subjectDomain 主题域；不可为 {@code null}
     * @return 维度定义列表；无匹配时返回空列表
     */
    List<DimensionDefinition> dimensionsOf(String subjectDomain);

    /**
     * 取全部可用指标。
     *
     * <p><b>为什么「可用」不等于「全部」</b>：
     * 语义层里可以存在**已废弃**的指标 —— 它们不出现在生成的 SQL 里，
     * 但仍保留在语义层中（否则「废弃」这个事实就无从表达，
     * 也无法做「这个口径曾经存在」的追溯）。
     * 本方法返回的是<b>参与生成的</b>那些。
     *
     * @return 可用指标定义列表
     */
    List<MetricDefinition> availableMetrics();

    /**
     * 取全部可用维度。
     *
     * @return 可用维度定义列表
     */
    List<DimensionDefinition> availableDimensions();

    /**
     * 按标识取维度。
     *
     * <p><b>为什么按标识取维度是契约的一部分</b>：
     * 取数链路的解析器拿到的是<b>维度标识</b>（来自意图识别的槽位），
     * 它需要据此判断「该维度是否已登记」以及「该维度的列在哪张表」。
     * 若契约只有「按主题域取维度」，解析器就只能靠遍历所有主题域来反查 ——
     * 既低效，又暗示「主题域清单」是公开可枚举的（它不是）。
     *
     * @param dimensionId 维度标识；不可为 {@code null}
     * @return 维度定义；未登记时返回空
     */
    Optional<DimensionDefinition> dimension(String dimensionId);

    /**
     * 把维度标识解析为它们依赖的物理表。
     *
     * <p><b>为什么是「解析」而不是「查表」</b>：
     * 一个维度可能来自多张表（跨表维度），
     * 取数链路需要的是<b>表清单</b>，而不是维度的定义。
     *
     * @param dimensionIds 维度标识列表；不可为 {@code null}
     * @return 物理表标识列表（去重，保持首次出现顺序）；未登记的维度不产生条目
     */
    List<String> resolvePhysicalTables(List<String> dimensionIds);

    /**
     * 取某主题域下的全部实体映射。
     *
     * @param subjectDomain 主题域；不可为 {@code null}
     * @return 实体映射列表；无匹配时返回空列表
     */
    List<EntityMapping> entitiesOf(String subjectDomain);

    /**
     * 取语义层的口径版本标识。
     *
     * <p>取数结果必须能回答「这个数字用的是哪版口径」，
     * 因此每个语义层实例都要能报出自己的版本。
     *
     * @return 口径版本；不可为空白
     */
    String caliberVersion();
}

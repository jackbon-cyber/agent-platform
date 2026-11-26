package io.github.itaudio.agentplatform.bi.semantic;

import java.util.List;

/**
 * 维度定义 —— 一个业务切分角度。
 *
 * <p><b>为什么把「值域来源」与「列所在表」拆成两组字段</b>：
 * 这两件事看起来都叫「来源表」，但回答的是<b>不同的问题</b>：
 * <ul>
 *   <li><b>列所在表</b>（{@code sourceTable} / {@code sourceField}）回答
 *       「这个维度在 SQL 里取自哪张表的哪个字段」—— 取数链路生成 SQL 时要用；</li>
 *   <li><b>值域来源</b>（{@code values} 或 {@code valueDomainTable} / {@code valueDomainField}）
 *       回答「用户说的『华东区』是不是一个真实存在的值」—— 过滤条件校验时要用。</li>
 * </ul>
 * 两者<b>可以同时存在</b>：例如「大区」列在 {@code sales_order.region} 上，
 * 而它的值域由本体枚举给出（{@code values}）。
 * 若把两者塞进同一组字段，就被迫二选一 ——
 * 而现实中「列在订单表上、值域由主数据维护」才是最常见的情形。
 *
 * <p><b>为什么值域必须「可枚举」或「绑定来源表」二选一</b>：
 * 若两者皆无，取数链路就无从判断
 * 「用户说的『华东区』是否是一个真实存在的值」——
 * 那只能靠模型猜，而模型猜错时给出的是一个<b>看起来合理但错误</b>的过滤值。
 *
 * @param dimensionId      维度标识；不可为空白
 * @param name             维度显示名；不可为空白
 * @param subjectDomain    所属主题域；不可为空白
 * @param sourceTable      列所在物理表；不可为空白
 * @param sourceField      列所在物理字段；不可为空白
 * @param values           可枚举的值域；不可为 {@code null}（可为空列表）
 * @param valueDomainTable 值域来源表；可为空（当且仅当值域可枚举）
 * @param valueDomainField 值域来源字段；可为空（当且仅当值域可枚举）
 * @param deprecated       是否已废弃；废弃维度不进入语义层的可用集合
 */
public record DimensionDefinition(
        String dimensionId,
        String name,
        String subjectDomain,
        String sourceTable,
        String sourceField,
        List<String> values,
        String valueDomainTable,
        String valueDomainField,
        boolean deprecated) {

    /**
     * 规范化构造：校验必填项并冻结集合。
     *
     * @throws IllegalArgumentException 任一必填项缺失或非法时抛出
     */
    public DimensionDefinition {
        if (dimensionId == null || dimensionId.isBlank()) {
            throw new IllegalArgumentException("维度标识不能为空");
        }
        dimensionId = dimensionId.trim();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("维度显示名不能为空");
        }
        name = name.trim();
        if (subjectDomain == null || subjectDomain.isBlank()) {
            throw new IllegalArgumentException("维度所属主题域不能为空");
        }
        subjectDomain = subjectDomain.trim();
        if (sourceTable == null || sourceTable.isBlank()) {
            throw new IllegalArgumentException("维度列所在的物理表不能为空");
        }
        sourceTable = sourceTable.trim();
        if (sourceField == null || sourceField.isBlank()) {
            throw new IllegalArgumentException("维度列所在的物理字段不能为空");
        }
        sourceField = sourceField.trim();
        values = values == null ? List.of() : List.copyOf(values);
    }

    /**
     * 判断该维度的值域来源。
     *
     * <p>两种取值互斥：可枚举（本体给出全部值）或绑定来源表（数据给出值域）。
     * 两者都缺失即为非法 —— 由校验器报告，因为只有校验器知道
     * 「这个维度的值域是否另有出处」。
     *
     * @return 值域来源类型
     */
    public ValueDomainSource valueDomainSource() {
        boolean enumerable = !values.isEmpty();
        boolean boundToTable = valueDomainTable != null && !valueDomainTable.isBlank()
                && valueDomainField != null && !valueDomainField.isBlank();
        if (enumerable && boundToTable) {
            return ValueDomainSource.BOTH;
        }
        if (enumerable) {
            return ValueDomainSource.ENUMERABLE;
        }
        if (boundToTable) {
            return ValueDomainSource.BOUND_TO_TABLE;
        }
        return ValueDomainSource.NONE;
    }

    /**
     * 维度值域的来源类型。
     */
    public enum ValueDomainSource {
        /** 值域由本体枚举给出。 */
        ENUMERABLE,
        /** 值域由物理表的某个字段给出。 */
        BOUND_TO_TABLE,
        /** 两者都有 —— 非法，必须择一。 */
        BOTH,
        /** 值域既不可枚举也未绑定来源表 —— 非法。 */
        NONE
    }
}

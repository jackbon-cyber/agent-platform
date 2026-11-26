package io.github.itaudio.agentplatform.spi.memory;

import java.util.List;
import java.util.Optional;

/**
 * 长期记忆存储契约 —— 可替换的技术栈接口。
 *
 * <p><b>作用域过滤由存储层保证（R-T5-1）</b>：本契约的<b>全部方法都不接受</b>
 * {@code tenantId} / {@code ownerKey} 参数。
 * 作用域由存储实现内部经注入的 {@link ScopeResolver} 取得，
 * 实现必须把它强制附加到每一条查询与删除条件上。
 *
 * <p>这不是签名风格问题，而是安全边界问题：
 * <ul>
 *   <li>若作用域是入参，调用方就可能忘记传、传错、或传空 ——
 *       越权读取不会被系统阻止，只会被「没人传错」这种运气保护；</li>
 *   <li>spec 明令「检索 SHALL 强制作用域过滤且 SHALL NOT 依赖调用方自觉传入过滤参数」；</li>
 *   <li>本契约因此<b>没有</b>「按指定主体检索」的方法 ——
 *       想按别的主体读记忆，唯一路径是先切换 {@link ScopeResolver} 的当前作用域。</li>
 * </ul>
 *
 * <p><b>技术栈可替换（R-T5-2）</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体技术栈类型（数据库 / 驱动 / 向量库 / 记忆框架 SDK）。
 * 换存储只需换一个实现类，调用方与契约都不变。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface LongTermStore {

    /**
     * 写入一条长期记忆。
     *
     * <p>归属信息取自当前作用域，实现必须把作用域写入记录 ——
     * 否则记录将无法被后续的作用域过滤检索到。
     *
     * @param content 记忆内容；不可为 {@code null}
     * @return 写入后的记录（含实现生成的标识与创建时间）
     * @throws IllegalArgumentException 内容为 {@code null} 时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    MemoryRecord remember(String content);

    /**
     * 写入一条长期记忆并带显式权重。
     *
     * @param content 记忆内容；不可为 {@code null}
     * @param weight  权重，取值区间 {@code [0, 1]}
     * @return 写入后的记录
     * @throws IllegalArgumentException 内容为 {@code null} 或权重非法时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    MemoryRecord remember(String content, double weight);

    /**
     * 检索长期记忆。
     *
     * <p><b>实现必须强制按当前作用域过滤</b> ——
     * 调用方没有传入过滤条件的机会，也不需要传入。
     *
     * @param query 检索词；不可为空白
     * @param topK  返回条数上限；必须为正整数
     * @return 命中的记忆记录，按相关度降序；无命中时返回空列表
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    List<MemoryRecord> search(String query, int topK);

    /**
     * 按标识读取一条长期记忆。
     *
     * <p>实现必须同时校验该记录属于当前作用域 ——
     * 读不到别的主体的记录，与检索不到同等重要。
     *
     * @param id 记录标识；不可为空白
     * @return 记录；不存在或不属于当前作用域时返回空
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    Optional<MemoryRecord> find(String id);

    /**
     * 遗忘一条长期记忆（软删除）。
     *
     * <p>「遗忘」是<b>可追溯</b>的移除：实现保留记录以便审计，
     * 只是让它不再出现在检索结果中。
     *
     * @param id 记录标识；不可为空白
     * @return 是否确实移除了一条记录
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    boolean forget(String id);

    /**
     * 查询已归档的长期记忆 —— 供审计与追溯使用。
     *
     * <p><b>为什么在契约上</b>：{@link #forget(String)} 与 {@link #consolidate(List)}
     * 都是<b>软删除</b>（记录保留、可追溯），
     * 而「软删除」若无查询入口就只剩一句自述 —— 调用方面向 {@link LongTermStore}
     * 编程时根本拿不到归档内容。本方法把归档追溯变成<b>契约能力</b>，
     * 而不是具体实现类型的私有旁路。
     *
     * <p><b>作用域仍由存储层保证（R-T5-1）</b>：本方法<b>不</b>接受
     * {@code tenantId} / {@code ownerKey} 参数，
     * 实现必须把当前作用域强制附加到归档查询条件上。
     *
     * @param topK 返回条数上限；必须为正整数
     * @return 当前作用域下已归档的记录列表；无归档记录时返回空列表
     * @throws IllegalArgumentException {@code topK} 非正数时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    List<MemoryRecord> archived(int topK);

    /**
     * 归并长期记忆 —— 把若干条相近的记忆合并为一条。
     *
     * <p>实现必须<b>保留全部原始内容</b>：合并后的记录不得丢失任何一条原始记忆的信息。
     *
     * @param ids 待归并的记录标识；不可为空，且每项不可为空白
     * @return 归并后的记录；无可归并的记录时返回空
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    Optional<MemoryRecord> consolidate(List<String> ids);
}

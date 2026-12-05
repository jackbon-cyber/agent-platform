package io.github.itaudio.agentplatform.spi.mindstate;

import java.util.List;

/**
 * 溯源端口 —— 心智状态与支撑它的原始证据之间的<b>双向映射</b>。
 *
 * <p><b>为什么溯源要独立成一张映射存储</b>：
 * 心智状态与情景证据分属两处存储（判断与证据必须分开），
 * 它们之间的关系只能是<b>外键式的映射</b>。
 * 把映射塞进状态记录里，就得让状态存储认识证据存储 ——
 * 两层就此互相认识，「分开存」的收益立刻消失。
 *
 * <p><b>为什么映射必须双向可查</b>：
 * <ul>
 *   <li>正向（状态 → 证据）：「这条判断是从哪句话得出的」——
 *       没有它，判断无法回查，纠正也无从下手；</li>
 *   <li>反向（证据 → 状态）：「这句原始对话支撑了哪些判断」——
 *       没有它，原始对话被删除或更正后，
 *       依赖它的状态就会变成指向不存在事件的<b>悬空引用</b>。</li>
 * </ul>
 * 只做单向的映射，悬空引用是必然结果而不是意外。
 *
 * <p><b>为什么删除证据要连带清理映射</b>：
 * spec 明令「原始事件被删除时，依赖它的状态 SHALL 被一并清理或标记为失去支撑，
 * SHALL NOT 留下指向不存在事件的悬空引用」。
 * 本端口提供 {@link #unlink(String)} 与 {@link #evidenceIdsOf(String)} /
 * {@link #stateIdsOf(String)} 两个方向，
 * 让实现能把「删证据」与「清映射」做成<b>同一次操作</b>。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface ProvenancePort {

    /** 端口标识。 */
    String PORT_ID = "memory.provenance";

    /**
     * 建立一条溯源关系 —— 该状态由该原始证据支撑。
     *
     * <p><b>实现必须幂等</b>：重复登记同一条关系不得产生重复条目，
     * 也不得因已存在而报错 ——
     * 溯源登记发生在状态提炼流程里，天然可能重试。
     *
     * @param stateId    心智状态标识；不可为空白
     * @param evidenceId 原始证据标识；不可为空白
     * @throws IllegalArgumentException 任一标识为空白时抛出
     */
    void link(String stateId, String evidenceId);

    /**
     * 解除一条原始证据的全部溯源关系 —— 证据被删除或失效时调用。
     *
     * <p><b>为什么按证据整体解除而不是按关系解除</b>：
     * 证据消失时，依赖它的关系<b>全部</b>失效 ——
     * 逐条解除需要调用方先查出全部关联状态，
     * 而那次查询本身在证据已删之后就不可靠了。
     *
     * <p><b>实现必须幂等</b>：证据本就无关联关系时不得报错。
     *
     * @param evidenceId 原始证据标识；不可为空白
     * @throws IllegalArgumentException 标识为空白时抛出
     */
    void unlink(String evidenceId);

    /**
     * 查询支撑某条状态的原始证据标识。
     *
     * @param stateId 心智状态标识；不可为空白
     * @return 证据标识列表；无关联证据时返回空列表
     * @throws IllegalArgumentException 标识为空白时抛出
     */
    List<String> evidenceIdsOf(String stateId);

    /**
     * 查询由某条原始证据支撑的心智状态标识。
     *
     * @param evidenceId 原始证据标识；不可为空白
     * @return 状态标识列表；无关联状态时返回空列表
     * @throws IllegalArgumentException 标识为空白时抛出
     */
    List<String> stateIdsOf(String evidenceId);
}

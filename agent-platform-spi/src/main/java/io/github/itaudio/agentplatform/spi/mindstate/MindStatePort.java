package io.github.itaudio.agentplatform.spi.mindstate;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;
import java.util.Optional;

/**
 * 心智状态存储端口 —— 第五层记忆（<b>推断出的判断</b>）的可插拔边界。
 *
 * <p><b>为什么心智状态要独立成一层、独立成端口</b>：
 * 判断与证据是两种东西。
 * 情景记忆承载<b>原始事件</b>，客观、不可变；
 * 心智状态承载<b>系统对人的推断</b>，可错、可纠正、可归档。
 * 若两者混存，「这条判断错了」就逼着人去动原始记录 ——
 * 而原始记录恰恰是最不该动的东西。
 * 分开存，错的时候只改判断，证据保持原样、随时可回查重算。
 *
 * <p><b>更新是「覆盖当前取值 + 归档旧取值」，不是物理删除</b>：
 * 状态会演进，但演进<b>不能抹掉历史</b> ——
 * 否则「当初为什么这么判断」就再也回答不了。
 * 因此 {@link #upsert(MindStateRecord)} 的语义是覆盖当前值并归档旧值，
 * {@link #archive(String)} 与 {@link #archived(int)} 把归档做成<b>契约能力</b>而非实现细节。
 *
 * <p><b>作用域由存储层强制附加</b>（R-T5-1，与语义记忆端口同一口径）：
 * 本端口<b>没有</b>「按指定主体检索」的方法 ——
 * 想按别的主体读心智状态，唯一路径是先切换作用域解析器的当前作用域。
 * 作用域若是入参，越权就只靠「没人传错」保护。
 * 心智状态记的是「对某个人的判断」，它一旦跨用户可见就是隐私事故，
 * 所以这条纪律在本层比在别的层更不可让步。
 *
 * <p><b>纠正与删除是契约的一部分，不是可选功能</b>：
 * spec 明令「SHALL NOT 把推断当作不可更改的事实固化」——
 * 推断可以是错的，因此纠正入口与删除入口必须落在契约上，
 * 而不能只存在于某个实现的私有旁路里。
 *
 * <p><b>能力必须如实声明</b>：装配期据此判定「所选实现是否满足智能体定义的要求」，
 * 满足不了就在<b>装配期</b>失败，而不是等到运行期表现为「状态更新悄悄没生效」。
 * 能力维度键名见本接口上的常量
 * （{@link #SUPPORTED_DIMENSION_COUNT}、{@link #SUPPORTS_CONFIDENCE_UPDATE}、
 * {@link #SUPPORTS_EVIDENCE_RECOMPUTATION}、{@link #DEGRADED}）。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型与平台自身的端口能力类型。
 */
public interface MindStatePort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "memory.mindstate";

    /**
     * 能力维度键名 —— 声明本实现支持的状态维度数。
     *
     * <p>取值为十进制字符串（如 {@code "5"}）；未声明即「没说」，不等于「不支持」。
     */
    String SUPPORTED_DIMENSION_COUNT = "supportedDimensionCount";

    /**
     * 能力维度键名 —— 声明本实现是否支持置信度更新。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 不支持置信度更新的实现必须如实声明 {@code "false"} ——
     * 谎称支持会让调用方以为置信度已刷新，
     * 于是按旧置信度排序的判断仍然生效，而调用方毫不知情。
     */
    String SUPPORTS_CONFIDENCE_UPDATE = "supportsConfidenceUpdate";

    /**
     * 能力维度键名 —— 声明本实现是否支持按证据重算。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 不支持重算的实现必须如实声明 {@code "false"} ——
     * 谎称支持会让调用方以为原始证据被更正后，
     * 由它推导的状态会自动重算，而旧判断会一直留在库里。
     */
    String SUPPORTS_EVIDENCE_RECOMPUTATION = "supportsEvidenceRecomputation";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p><b>为什么指向平台级常量而不是自己定义一个字面量</b>：
     * 降级快照与降级指标都是<b>跨端口</b>的 ——
     * 各端口自带一份字面量，键名迟早漂移，
     * 于是「这个实现是不是降级的」没有统一判据，
     * 装配期与运行期各认一套，降级事实就在快照里被漏记。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 写入或更新一条心智状态。
     *
     * <p><b>实现语义</b>：同一条状态被再次写入时，
     * 新取值成为该维度的<b>当前取值</b>，旧取值被<b>归档</b>（而非删除）。
     * 语义等价的重复表述 SHALL 命中同一状态而不产生重复 ——
     * 状态的幂等键是<b>语义指纹</b>（维度 + 归一化取值），不是调用方给的标识。
     *
     * <p><b>归属由存储层强制附加</b>：实现必须把当前作用域写入记录，
     * 否则记录将无法被后续的作用域过滤检索到。
     *
     * @param record 待写入的状态；不可为 {@code null}
     * @return 写入后的状态（含实现归一化后的字段）
     * @throws IllegalArgumentException 记录为 {@code null} 时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    MindStateRecord upsert(MindStateRecord record);

    /**
     * 按维度查询当前活跃的心智状态。
     *
     * <p><b>实现必须强制按当前作用域过滤</b> ——
     * 调用方没有传入过滤条件的机会，也不需要传入。
     *
     * <p><b>实现 SHALL 经 {@link MindStateDimension#fromLabel(String)} 解析维度标签</b>：
     * 未知标签 SHALL 抛 {@link IllegalArgumentException}，
     * SHALL NOT 返回空列表冒充「该维度无记录」。
     * 空列表与「标签写错了」在调用方眼里长得一模一样 ——
     * 调用方无法区分「这个维度真的没有状态」与「我拼错了维度名」，
     * 于是拼错的一方会静静地把状态当成不存在。
     * 抛出来则让拼错当场暴露，而不是等到某天状态莫名其妙「丢了」。
     *
     * <p><b>排序由实现负责</b>：结果 SHALL 按发生时间<b>倒序</b>，
     * 调用方不得依赖自行排序。
     *
     * @param dimension 维度标签；不可为空白，且必须是已知标签
     * @return 该维度下当前作用域内的活跃状态；无命中时返回空列表
     * @throws IllegalArgumentException 维度为空白或不是已知标签时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    List<MindStateRecord> byDimension(String dimension);

    /**
     * 按标识读取一条心智状态。
     *
     * <p>实现必须同时校验该状态属于当前作用域 ——
     * 读不到别的主体的状态，与检索不到同等重要。
     *
     * @param id 状态标识；不可为空白
     * @return 状态；不存在或不属于当前作用域时返回空
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    Optional<MindStateRecord> find(String id);

    /**
     * 查询已归档的心智状态 —— 供审计与追溯使用。
     *
     * <p><b>为什么在契约上</b>：归档是「覆盖加归档」更新策略的另一半 ——
     * 若旧取值没有查询入口，「更新不丢历史」就只剩一句自述。
     * 本方法把归档追溯变成<b>契约能力</b>，
     * 而不是具体实现类型的私有旁路。
     *
     * <p><b>作用域仍由存储层保证</b>：本方法<b>不</b>接受作用域参数，
     * 实现必须把当前作用域强制附加到归档查询条件上。
     *
     * @param topK 返回条数上限；必须为正整数
     * @return 当前作用域下已归档的状态列表；无归档状态时返回空列表
     * @throws IllegalArgumentException {@code topK} 非正数时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    List<MindStateRecord> archived(int topK);

    /**
     * 归档一条心智状态 —— 让它退出活跃查询集但<b>保留内容</b>。
     *
     * <p>归档不是删除：内容仍可回查、可审计。
     *
     * @param id 状态标识；不可为空白
     * @return 是否确实归档了一条状态
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    boolean archive(String id);

    /**
     * 纠正一条心智状态 —— 记录纠正者并把它标记为已纠正。
     *
     * <p><b>为什么纠正者要落在契约上</b>：
     * 纠正是<b>伦理底线</b>而不是可选功能 ——
     * 用户指出「这条判断不对」时，系统必须能把它标记出来，
     * 且后续使用这条状态时<b>看得见</b>它被纠正过。
     * 没有纠正者，事后无法追责；没有标记，错误判断会继续以同样的可信度被采信。
     *
     * @param id          状态标识；不可为空白
     * @param correctedBy 纠正者标识；不可为空白
     * @return 是否确实纠正了一条状态
     * @throws IllegalArgumentException 标识或纠正者为空白时抛出
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    boolean correct(String id, String correctedBy);

    /**
     * 删除当前作用域下的全部心智状态。
     *
     * <p><b>删除须同时清理溯源映射</b>，SHALL NOT 留下指向已删状态的悬空引用。
     *
     * @return 是否确实删除了状态；当前作用域下本就没有状态时返回 {@code false}
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    boolean deleteAll();

    /**
     * 返回本实现声明的能力维度。
     *
     * <p><b>必须如实声明</b>：
     * 装配期据此判定所选实现是否满足智能体定义的要求；
     * 降级实现必须声明 {@link PortCapability#DEGRADED} 为 {@code "true"}，
     * 且<b>不得</b>声明 {@link PortCapability#VECTOR_DIMENSION}。
     *
     * @return 能力维度；不可为 {@code null}
     */
    @Override
    PortCapability capability();
}

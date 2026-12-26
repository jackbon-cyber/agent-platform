package io.github.itaudio.agentplatform.spi.governance;

import java.time.Instant;

/**
 * 会话实体 —— 一次智能体交互的上下文载体。
 *
 * <p>会话<b>关联到具体的智能体与版本</b>：即便智能体后续发布了新版本，
 * 既有会话仍绑定在它创建时的那一版上 —— 否则"续用"续的就不是同一件事了。
 *
 * <p><b>状态机</b>：{@link SessionState#ACTIVE} 是唯一的非终态，
 * 可转为任一终态。终止是<b>单向</b>的：进入终态后拒绝新输入，且不再回到活跃。
 *
 * <p><b>两个「版本」不是一回事</b>：
 * <ul>
 *   <li>{@code version} —— <b>智能体</b>的版本（发布物标识，字符串）；</li>
 *   <li>{@code revision} —— <b>本会话实体</b>的乐观锁版本（每次状态迁移递增）。
 *       更新时必须匹配当前值，否则拒绝写入。</li>
 * </ul>
 * 若两者同名，评审时「版本冲突」与「智能体升级」将无法区分。
 *
 * @param tenantId     租户标识
 * @param sessionId    会话标识（全局唯一）
 * @param agentName    绑定的智能体名称
 * @param version      绑定的智能体版本
 * @param userId       发起会话的主体标识
 * @param state        会话状态
 * @param createdAt    创建时刻
 * @param terminatedAt 终止时刻；未终止时为 {@code null}
 * @param revision     乐观锁版本，从 {@value #INITIAL_REVISION} 开始
 */
public record AgentSession(
        String tenantId,
        String sessionId,
        String agentName,
        String version,
        String userId,
        SessionState state,
        Instant createdAt,
        Instant terminatedAt,
        long revision) {

    /** 新建会话的初始乐观锁版本。 */
    public static final long INITIAL_REVISION = 0L;

    /**
     * 构造并校验会话实体。
     *
     * @param tenantId      租户标识
     * @param sessionId     会话标识
     * @param agentName     智能体名称
     * @param version       智能体版本
     * @param userId        主体标识
     * @param state         会话状态
     * @param createdAt     创建时刻
     * @param terminatedAt  终止时刻
     * @param revision      乐观锁版本
     * @throws IllegalArgumentException 必填项缺失或版本为负时抛出
     */
    public AgentSession {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("会话标识不能为空");
        }
        if (agentName == null || agentName.isBlank()) {
            throw new IllegalArgumentException("会话绑定的智能体名称不能为空");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("会话绑定的智能体版本不能为空");
        }
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("会话主体标识不能为空");
        }
        if (state == null) {
            throw new IllegalArgumentException("会话状态不能为空");
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("会话创建时刻不能为空");
        }
        if (revision < 0) {
            throw new IllegalArgumentException("乐观锁版本不能为负: " + revision);
        }
    }

    /**
     * 是否为终态会话。
     *
     * <p>终态会话拒绝新增指令与工具调用，迟到的结果只能追加审计事实。
     *
     * @return 终态返回 {@code true}
     */
    public boolean isTerminal() {
        return state.isTerminal();
    }

    /**
     * 产出一个已终止的副本。
     *
     * <p>保留 {@code TERMINATED} 的历史语义；需要区分完成/失败/取消时，
     * 使用 {@link #withState(SessionState, Instant)}。
     *
     * @param terminatedAt 终止时刻
     * @return 终止后的会话实体
     */
    public AgentSession terminatedCopy(Instant terminatedAt) {
        return withState(SessionState.TERMINATED, terminatedAt);
    }

    /**
     * 产出一个迁移到指定状态的副本，乐观锁版本递增一。
     *
     * <p><b>不做状态机校验</b>：合法性由调用方（会话管理器 / 存储实现）
     * 依据当前状态判定，本方法只负责产出新值 ——
     * 把规则放进实体会让「非法迁移要抛异常」与「如何构造新值」耦合在一起。
     *
     * @param targetState  目标状态
     * @param terminatedAt 若目标为终态则为终止时刻，否则可为 {@code null}
     * @return 迁移后的会话实体
     * @throws IllegalArgumentException 目标状态为空，或从终态再迁移时抛出
     */
    public AgentSession withState(SessionState targetState, Instant terminatedAt) {
        if (targetState == null) {
            throw new IllegalArgumentException("目标状态不能为空");
        }
        if (isTerminal()) {
            throw new IllegalStateException(
                    "会话已处于终态 " + state + "，不可再迁移到 " + targetState);
        }
        Instant terminalAt = targetState.isTerminal() ? terminatedAt : null;
        return new AgentSession(
                tenantId, sessionId, agentName, version, userId,
                targetState, createdAt, terminalAt, revision + 1);
    }
}

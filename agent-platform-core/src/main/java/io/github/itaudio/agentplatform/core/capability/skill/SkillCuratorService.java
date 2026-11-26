package io.github.itaudio.agentplatform.core.capability.skill;

import io.github.itaudio.agentplatform.spi.skill.SkillApproval;
import io.github.itaudio.agentplatform.spi.skill.SkillCandidate;
import io.github.itaudio.agentplatform.spi.skill.SkillCandidateStatus;
import io.github.itaudio.agentplatform.spi.skill.SkillPromotion;
import io.github.itaudio.agentplatform.spi.skill.SkillScanResult;
import io.github.itaudio.agentplatform.spi.skill.SkillScanner;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 技能治理服务 —— 安全扫描闸门 + 人工审批闸门 + 晋升记录。
 *
 * <p><b>平台策略与技术栈执行分离（R-T5-3 同源原则）</b>：
 * 本服务负责<b>平台语义</b>—— 何时扫描、扫描未通过怎么办、
 * 何时要求人工审批、审批结论如何记录；
 * 「怎么扫」由注入的 {@link SkillScanner} 负责。
 * 换扫描器只换实现类，本服务与技能能力均不变。
 *
 * <p><b>两道闸门都是硬闸门</b>：
 * <ol>
 *   <li><b>安全扫描闸门</b>：扫描未通过的候选 SHALL NOT 被晋升；</li>
 *   <li><b>人工审批闸门</b>：待审批的候选 SHALL NOT 被自动晋升，
 *       SHALL NOT 进入可用技能集。</li>
 * </ol>
 * 二者的判定都发生在<b>能力自身</b>，而不是依赖调用方自觉检查状态。
 *
 * <p><b>每一步都留痕</b>：晋升记录含<b>来源、扫描结论与时间</b>；
 * 审批记录含<b>审批人与时间</b>。扫描未通过与审批拒绝同样留痕 ——
 * spec 明确要求「记录中包含扫描未通过的结论」「审批记录包含拒绝结论」。
 *
 * <p><b>无内置扫描器时不静默放行</b>：未注入扫描器<b>且</b>扫描未被关闭时，
 * 晋升入口抛<b>可定位的明确错误</b>，而不是默认放行 ——
 * 默认放行等于没有扫描。
 *
 * <p><b>「扫描关闭」与「未提供扫描器」可区分</b>：前者是配置意图
 * （{@code scanEnabled=false}），后者是部署缺失 ——
 * 两种情况给出<b>不同</b>的错误信息，避免用户被指向错误方向。
 */
public final class SkillCuratorService {

    /**
     * 安全扫描器 —— 可为空（<b>扫描被显式关闭</b>时晋升入口拒绝执行）。
     *
     * <p><b>不是 final</b>：扫描是否启用是<b>配置</b>，装配期按配置刷新 ——
     * 若在构造时固定，配置写了也不生效。
     */
    private volatile SkillScanner scanner;

    /**
     * 扫描是否被<b>显式关闭</b>。
     *
     * <p><b>为什么要单独记一个标志</b>：「扫描被配置关闭」与
     * 「未提供可用的扫描器」是<b>两种不同的故障</b>，错误信息必须可区分 ——
     * 否则用户看到「未提供扫描器」会去注册扫描器，
     * 而真实原因是自己把 {@code scanEnabled} 关了。
     */
    private volatile boolean scanDisabled;

    /** 时钟 —— 晋升时间与审批时间的来源。 */
    private final Clock clock;

    /**
     * 是否要求人工审批。
     *
     * <p><b>不是 final</b>：同上 —— 它是配置，装配期按配置刷新。
     */
    private volatile boolean approvalRequired;

    /** 晋升记录 —— 按处理先后排列。 */
    private final List<SkillPromotion> promotions = new ArrayList<>();

    /** 候选技能标识 → 其当前治理状态。 */
    private final Map<String, SkillCandidateStatus> statuses = new LinkedHashMap<>();

    /**
     * 以给定扫描器与时钟创建。
     *
     * @param scanner          安全扫描器；可为空（此时晋升入口拒绝执行并给出明确错误）
     * @param clock            时钟；不可为 {@code null}
     * @param approvalRequired 是否要求人工审批
     * @throws IllegalArgumentException 时钟为 {@code null} 时抛出
     */
    public SkillCuratorService(SkillScanner scanner, Clock clock, boolean approvalRequired) {
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.scanner = scanner;
        this.clock = clock;
        this.approvalRequired = approvalRequired;
    }

    /**
     * 重新配置治理闸门 —— 装配期按配置刷新。
     *
     * <p><b>为什么可重新配置</b>：{@code requireApproval} 与 {@code scanEnabled}
     * 是<b>配置</b>，装配期才知道取值。
     * 若它们在构造时固定，配置写了也不生效。
     *
     * @param scanner          生效的安全扫描器；可为 {@code null}（扫描被显式关闭）
     * @param approvalRequired 是否要求人工审批
     */
    public void configure(SkillScanner scanner, boolean approvalRequired) {
        this.scanner = scanner;
        this.scanDisabled = scanner == null;
        this.approvalRequired = approvalRequired;
    }

    /**
     * 判断当前是否要求人工审批。
     *
     * @return 要求人工审批返回 {@code true}
     */
    public boolean approvalRequired() {
        return approvalRequired;
    }

    /**
     * 对候选技能执行晋升处理 —— <b>安全扫描闸门 + 人工审批闸门</b>。
     *
     * <p><b>处理顺序不可颠倒</b>：
     * <ol>
     *   <li><b>先扫描</b>：扫描未通过 → 状态置为 {@link SkillCandidateStatus#SCAN_FAILED}，
     *       <b>不晋升</b>，留痕（来源、扫描结论、时间）；</li>
     *   <li><b>后审批</b>：扫描通过且要求人工审批 → 状态置为
     *       {@link SkillCandidateStatus#PENDING_APPROVAL}，
     *       <b>不晋升</b>（待审批不进入可用技能集）；</li>
     *   <li>扫描通过且不要求审批 → 状态置为
     *       {@link SkillCandidateStatus#APPROVED}，<b>晋升</b>。</li>
     * </ol>
     *
     * <p><b>没有扫描器就不晋升</b>：未注入扫描器时抛
     * {@link IllegalStateException} 并指明「未提供安全扫描器」——
     * SHALL NOT 静默放行。
     *
     * @param candidate 待晋升的候选技能；不可为 {@code null}
     * @return 晋升记录（含状态、扫描结论与时间）
     * @throws IllegalArgumentException 候选为 {@code null} 时抛出
     * @throws IllegalStateException 未提供安全扫描器时抛出
     */
    public SkillPromotion promote(SkillCandidate candidate) {
        if (candidate == null) {
            throw new IllegalArgumentException("候选技能不能为空");
        }
        if (scanner == null) {
            // 「扫描被配置关闭」与「未提供扫描器」是两种不同的故障 ——
            // 错误信息必须可区分，否则用户会被指向错误方向。
            if (scanDisabled) {
                throw new IllegalStateException(
                        "技能晋升被拒绝：安全扫描已被配置显式关闭"
                                + "（配置项 scanEnabled=false）——"
                                + "平台按配置不执行扫描，候选技能不得晋升（不静默放行）");
            }
            throw new IllegalStateException(
                    "技能晋升缺少安全扫描器：未提供可用的安全扫描实现，"
                            + "候选技能不得晋升（不静默放行）");
        }
        if (!scanner.available()) {
            throw new IllegalStateException(
                    "技能安全扫描器在当前环境不可用: " + scanner.id()
                            + "（候选技能不得晋升，不静默放行）");
        }

        SkillScanResult scanResult = scanner.scan(candidate);
        Instant now = Instant.now(clock);

        // 闸门一：安全扫描。扫描未通过 → 不晋升。
        if (!scanResult.passed()) {
            SkillPromotion record = new SkillPromotion(
                    candidate.skillId(),
                    candidate.source(),
                    SkillCandidateStatus.SCAN_FAILED,
                    scanResult,
                    null,
                    now);
            recordPromotion(record, candidate);
            return record;
        }

        // 闸门二：人工审批。待审批 → 不晋升。
        if (approvalRequired) {
            SkillPromotion record = new SkillPromotion(
                    candidate.skillId(),
                    candidate.source(),
                    SkillCandidateStatus.PENDING_APPROVAL,
                    scanResult,
                    null,
                    now);
            recordPromotion(record, candidate);
            return record;
        }

        SkillPromotion record = new SkillPromotion(
                candidate.skillId(),
                candidate.source(),
                SkillCandidateStatus.APPROVED,
                scanResult,
                null,
                now);
        recordPromotion(record, candidate);
        return record;
    }

    /**
     * 记录一次人工审批结论 —— <b>审批闸门</b>。
     *
     * <p><b>只有待审批的候选能被审批</b>：
     * 其它状态的候选（如扫描未通过）被审批时抛
     * {@link IllegalArgumentException} 并指明当前状态 ——
     * 否则「审批通过」就能绕过安全扫描闸门。
     *
     * <p><b>审批结论含审批人与时间</b>，并写入晋升记录。
     *
     * @param candidate 待审批的候选技能；不可为 {@code null}
     * @param approval  审批结论；不可为 {@code null}
     * @return 审批后的晋升记录
     * @throws IllegalArgumentException 候选为 {@code null}、审批结论为 {@code null}
     *                                  或候选当前不处于待审批状态时抛出
     */
    public SkillPromotion approve(SkillCandidate candidate, SkillApproval approval) {
        if (candidate == null) {
            throw new IllegalArgumentException("候选技能不能为空");
        }
        if (approval == null) {
            throw new IllegalArgumentException("审批结论不能为空");
        }
        String key = candidate.skillId();
        SkillCandidateStatus current = statuses.get(key);
        if (current != SkillCandidateStatus.PENDING_APPROVAL) {
            throw new IllegalArgumentException(
                    "候选技能 " + key + " 当前状态为 " + current
                            + "，仅处于待审批状态的候选可被审批");
        }
        SkillCandidateStatus next = approval.decision()
                ? SkillCandidateStatus.APPROVED
                : SkillCandidateStatus.REJECTED;
        SkillPromotion record = new SkillPromotion(
                candidate.skillId(),
                candidate.source(),
                next,
                // 审批记录沿用扫描结论 —— 扫描结论是晋升记录的必要组成部分。
                lastScanResultOf(candidate),
                approval,
                Instant.now(clock));
        recordPromotion(record, candidate);
        return record;
    }

    /**
     * 返回候选技能的当前治理状态。
     *
     * @param skillId 技能标识；不可为空白
     * @return 当前状态；从未处理过该候选时返回 {@code null}
     * @throws IllegalArgumentException 技能标识为空白时抛出
     */
    public SkillCandidateStatus statusOf(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            throw new IllegalArgumentException("技能标识不能为空");
        }
        return statuses.get(skillId);
    }

    /**
     * 返回全部晋升记录。
     *
     * @return 晋升记录的不可变副本
     */
    public List<SkillPromotion> promotions() {
        synchronized (promotions) {
            return List.copyOf(promotions);
        }
    }

    /**
     * 返回某技能的晋升记录。
     *
     * @param skillId 技能标识；不可为空白
     * @return 该技能的晋升记录列表（按处理先后）；从未处理过时返回空列表
     * @throws IllegalArgumentException 技能标识为空白时抛出
     */
    public List<SkillPromotion> promotionsOf(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            throw new IllegalArgumentException("技能标识不能为空");
        }
        synchronized (promotions) {
            List<SkillPromotion> matched = new ArrayList<>();
            for (SkillPromotion promotion : promotions) {
                if (promotion.skillId().equals(skillId)) {
                    matched.add(promotion);
                }
            }
            return List.copyOf(matched);
        }
    }

    /**
     * 记录一次晋升处理 —— 更新候选状态并追加晋升记录。
     *
     * @param record    晋升记录；不可为 {@code null}
     * @param candidate 候选技能；不可为 {@code null}
     */
    private void recordPromotion(SkillPromotion record, SkillCandidate candidate) {
        statuses.put(candidate.skillId(), record.status());
        synchronized (promotions) {
            promotions.add(record);
        }
    }

    /**
     * 取出该候选最近一次扫描结论 —— 供审批时补全晋升记录。
     *
     * <p>扫描结论在晋升时就已记录，审批只是追加结论而不重扫 ——
     * 否则「审批通过」会绕过一次扫描。
     *
     * @param candidate 候选技能
     * @return 最近一次的扫描结论；找不到时抛 {@link IllegalStateException}
     */
    private SkillScanResult lastScanResultOf(SkillCandidate candidate) {
        List<SkillPromotion> history = promotionsOf(candidate.skillId());
        for (int index = history.size() - 1; index >= 0; index--) {
            SkillPromotion promotion = history.get(index);
            if (promotion.scanResult() != null) {
                return promotion.scanResult();
            }
        }
        throw new IllegalStateException(
                "候选技能 " + candidate.skillId() + " 没有扫描记录，无法审批");
    }
}

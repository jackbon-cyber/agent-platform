package io.github.itaudio.agentplatform.spi.loop;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 证据准入清单 —— 每个状态各自需要哪些证据字段。
 *
 * <p><b>为什么每个状态的证据清单不同</b>：
 * 证据的作用是证明「这次状态变化凭什么成立」。
 * 「问题已发现」要证明的是失败事实；「修复已交付」要证明的是版本事实；
 * 「复验未通过」要证明的是<b>与首次失败不同</b>。
 * 用一份通用清单会让准入退化成形式检查。
 *
 * <p><b>为什么 {@link LoopState#REOPEN} 强制要求对比证据</b>：
 * 文章的原话是「复验发现问题时，附上对比证据而不是一句『还是不行』」。
 * 没有对比证据，就无法区分「修复没生效」「修错了地方」「原结论本就不成立」——
 * 这三种情况的正确处置完全不同。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class EvidenceRequirements {

    /**
     * 失败取证 —— FIND 线产出，{@link LoopState#TODO} 准入所需。
     */
    public static final List<String> FAILURE_EVIDENCE = List.of(
            "failureStep",
            "expectedResult",
            "actualResult",
            "environment",
            "buildVersion",
            "artifactRef",
            "failureCategory");

    /**
     * 修复交付 —— FIX 线产出，{@link LoopState#DONE} 准入所需。
     */
    public static final List<String> DELIVERY_EVIDENCE = List.of(
            "fixBranch",
            "fixCommit",
            "deployedBuild",
            "targetBuild",
            "selfTestResult");

    /**
     * 复验通过 —— VERIFY 线产出，{@link LoopState#RESOLVE} 准入所需。
     */
    public static final List<String> VERIFY_EVIDENCE = List.of(
            "verifyBuild",
            "executionRecord",
            "artifactRef",
            "originFailureRef");

    /**
     * 复验未通过 —— VERIFY 线产出，{@link LoopState#REOPEN} 准入所需。
     */
    public static final List<String> REOPEN_EVIDENCE = List.of(
            "newFailureStep",
            "reproducePath",
            "comparisonRef",
            "verifyBuild");

    /**
     * 条件不足 —— VERIFY 线产出，{@link LoopState#BLOCK} 准入所需。
     */
    public static final List<String> BLOCK_EVIDENCE = List.of(
            "missingCondition",
            "releaseCondition",
            "affectedScope");

    /**
     * 非缺陷 —— BUSINESS 角色产出，{@link LoopState#REJECT} 准入所需。
     */
    public static final List<String> REJECT_EVIDENCE = List.of(
            "adjudicator",
            "businessRule",
            "judgmentBasis");

    /**
     * 各状态的必填证据清单。
     */
    private static final Map<LoopState, List<String>> REQUIREMENTS = buildRequirements();

    /**
     * 构造各状态的证据清单映射。
     *
     * @return 不可变的映射
     */
    private static Map<LoopState, List<String>> buildRequirements() {
        Map<LoopState, List<String>> requirements = new EnumMap<>(LoopState.class);
        requirements.put(LoopState.TODO, FAILURE_EVIDENCE);
        requirements.put(LoopState.DONE, DELIVERY_EVIDENCE);
        requirements.put(LoopState.RESOLVE, VERIFY_EVIDENCE);
        requirements.put(LoopState.REOPEN, REOPEN_EVIDENCE);
        requirements.put(LoopState.BLOCK, BLOCK_EVIDENCE);
        requirements.put(LoopState.REJECT, REJECT_EVIDENCE);
        return Collections.unmodifiableMap(requirements);
    }

    /**
     * 私有构造函数 —— 本类是纯规则容器，不应被实例化。
     */
    private EvidenceRequirements() {
    }

    /**
     * 返回指定状态的必填证据字段清单。
     *
     * @param state 状态；不可为 {@code null}
     * @return 必填字段名列表；不可变
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public static List<String> requiredFor(LoopState state) {
        if (state == null) {
            throw new IllegalArgumentException("状态不能为空");
        }
        return REQUIREMENTS.get(state);
    }
}

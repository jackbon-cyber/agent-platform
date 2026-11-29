package io.github.itaudio.agentplatform.core.capability.loop;

import io.github.itaudio.agentplatform.spi.loop.EvidenceBundle;
import io.github.itaudio.agentplatform.spi.loop.EvidenceRequirements;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import java.util.List;

/**
 * 守卫二 —— 证据准入。
 *
 * <p><b>为什么证据是准入条件而不是事后补录的材料</b>：
 * 若证据可以事后补，缺证据就不阻塞任何流程，
 * 证据链会退化成「多填了几个字段」而已。
 * 缺证据则状态推不动 —— 这才是「准入」的含义。
 *
 * <p><b>为什么同时校验缺失与多余</b>：
 * 只查缺失会让「拿 DONE 状态的证据去做 TODO 状态的准入」通过 ——
 * 字段齐全但语义不对。多余字段检查让证据集合<b>与状态匹配</b>。
 *
 * <p><b>失败时如何处理</b>：
 * 本守卫只做判定并抛异常，<b>不做任何写入</b>。
 * 写入由调用方在全部守卫通过后才执行 ——
 * 这保证了「被拒绝的流转不产生任何状态记录」。
 */
public final class EvidenceAdmissionGuard {

    /**
     * 校验证据包是否满足目标状态的准入要求。
     *
     * @param target   目标状态；不可为 {@code null}
     * @param evidence 证据包；不可为 {@code null}
     * @throws IllegalArgumentException 证据缺失、超出该状态清单或参数非法时抛出
     */
    public void checkAdmission(LoopState target, EvidenceBundle evidence) {
        if (target == null) {
            throw new IllegalArgumentException("目标状态不能为空");
        }
        if (evidence == null) {
            throw new IllegalArgumentException("证据包不能为空");
        }
        List<String> required = EvidenceRequirements.requiredFor(target);
        List<String> missing = evidence.missingFields(required);
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(
                    "进入状态 " + target.id() + " 的证据不完整，缺失字段: " + missing
                            + "；该状态要求: " + required);
        }
        List<String> extra = evidence.extraFields(required);
        if (!extra.isEmpty()) {
            throw new IllegalArgumentException(
                    "进入状态 " + target.id() + " 的证据包含不属于该状态的字段: " + extra
                            + "；该状态只接受: " + required);
        }
    }
}

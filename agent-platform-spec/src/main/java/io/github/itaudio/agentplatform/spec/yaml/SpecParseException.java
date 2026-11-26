package io.github.itaudio.agentplatform.spec.yaml;

import io.github.itaudio.agentplatform.spec.SpecViolation;
import java.util.List;

/**
 * YAML 解析失败。
 *
 * <p><b>失败路径不留残留</b>：本异常只在<b>全部</b>校验完成后抛出，
 * 携带<b>完整</b>的违规列表；解析过程中不产出任何中间结果
 * （既不返回半成品 {@code AgentSpec}，也不向调用方暴露部分构造的字段）。
 *
 * <p><b>定位信息</b>：每个违规项带字段路径、行号与列号（1 起始）。
 */
public final class SpecParseException extends RuntimeException {

    /** 全部违规项。 */
    private final List<SpecViolation> violations;

    /**
     * 构造解析异常。
     *
     * @param message    异常摘要
     * @param violations 全部违规项
     */
    public SpecParseException(String message, List<SpecViolation> violations) {
        super(message);
        this.violations = violations == null ? List.of() : List.copyOf(violations);
    }

    /**
     * 返回全部违规项。
     *
     * @return 违规项列表
     */
    public List<SpecViolation> violations() {
        return violations;
    }
}
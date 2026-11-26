package io.github.itaudio.agentplatform.spec;

import java.util.List;

/**
 * 规格校验失败。
 */
public final class SpecValidationException extends RuntimeException {

    private final List<SpecViolation> violations;

    public SpecValidationException(String message, List<SpecViolation> violations) {
        super(message);
        this.violations = List.copyOf(violations);
    }

    public List<SpecViolation> violations() {
        return violations;
    }
}

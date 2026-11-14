package com.company.bj.agent.platform.spi.capability;

/**
 * 能力审计记录。
 */
public interface CapabilityAudit {

    void record(String action, String detail);

    default void record(String action) {
        record(action, "");
    }
}

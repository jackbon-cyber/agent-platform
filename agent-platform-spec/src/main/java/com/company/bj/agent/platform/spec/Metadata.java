package com.company.bj.agent.platform.spec;

/**
 * 智能体元数据。
 */
public record Metadata(
        String name,
        String version,
        String description,
        String owner) {
}

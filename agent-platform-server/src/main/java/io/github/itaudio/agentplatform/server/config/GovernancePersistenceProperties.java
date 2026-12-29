// d:\myproject\agent-platform\agent-platform-server\src\main\java\io\github\itaudio\agentplatform\server\config\GovernancePersistenceProperties.java
package io.github.itaudio.agentplatform.server.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 治理存储持久化配置 —— 前缀 {@code agent-platform.persistence}。
 *
 * <p><b>配置键要么真生效，要么不登记</b>：{@code jdbc-url} 非空时审计、凭据与审批存储
 * 切到 JDBC 实现；为空时回退内存实现（降级可见于装配结果类型）。
 *
 * @param jdbcUrl  JDBC URL；为空时使用内存实现
 * @param username 数据库用户名
 * @param password 数据库密码
 */
@ConfigurationProperties(prefix = "agent-platform.persistence")
public record GovernancePersistenceProperties(
        String jdbcUrl,
        String username,
        String password) {

    /**
     * 是否配置了 JDBC 数据源。
     *
     * @return URL 非空返回 {@code true}
     */
    public boolean jdbcConfigured() {
        return jdbcUrl != null && !jdbcUrl.isBlank();
    }
}

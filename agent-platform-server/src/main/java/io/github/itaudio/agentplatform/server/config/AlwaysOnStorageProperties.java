package io.github.itaudio.agentplatform.server.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 常驻 Agent P0 主链路存储配置 —— 前缀 {@code agent-platform.always-on}。
 *
 * <p><b>配置键要么真生效，要么不登记</b>：{@code jdbc-url} 非空时三个存储端口
 * 全部切到 PostgreSQL 实现；其余三项是连接凭据，同样在连接工厂中被实际读取。
 *
 * @param jdbcUrl  PostgreSQL JDBC URL；为空时使用内存实现
 * @param username 数据库用户名
 * @param password 数据库密码
 */
@ConfigurationProperties(prefix = AlwaysOnStorageConfiguration.PREFIX)
public record AlwaysOnStorageProperties(
        String jdbcUrl,
        String username,
        String password) {
}

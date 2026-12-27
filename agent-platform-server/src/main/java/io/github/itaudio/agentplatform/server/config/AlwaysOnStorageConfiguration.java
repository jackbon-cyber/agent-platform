package io.github.itaudio.agentplatform.server.config;

import io.github.itaudio.agentplatform.adapter.alwayson.postgres.PgInboundEventStore;
import io.github.itaudio.agentplatform.adapter.alwayson.postgres.PgTurnLeaseStore;
import io.github.itaudio.agentplatform.adapter.alwayson.postgres.PgUserDeliveryStore;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventStore;
import io.github.itaudio.agentplatform.spi.inbound.TurnLeaseStore;
import io.github.itaudio.agentplatform.spi.inbound.UserDeliveryStore;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 常驻 Agent P0 主链路存储装配 —— 内存与 PostgreSQL 按配置切换。
 *
 * <p><b>为什么走独立配置类</b>：保持了现有内存 Bean 的零配置默认行为，
 * 同时让部署环境在配置 {@code agent-platform.always-on.jdbc-url} 后
 * 真正使用 V7 迁移建立的三张表；{@code driver} / {@code username} / {@code password}
 * 只是连接参数，不是「登记了却不生效」的开关。
 *
 * <p><b>为什么用 JDBC 直连而非 DataSource 自动配置</b>：
 * server 模块不引入 Spring JDBC / Hikari 依赖，
 * 连接工厂复用 adapter 既有的 {@link PgVectorLongTermStore.ConnectionProvider} 形状，
 * 每个操作短连接会话，与既有 Pg 适配器实现一致。
 */
@Configuration(proxyBeanMethods = false)
public class AlwaysOnStorageConfiguration {

    /** P0 存储配置前缀。 */
    public static final String PREFIX = "agent-platform.always-on";

    /**
     * 是否配置了 PostgreSQL JDBC URL。
     *
     * @param properties 配置属性
     * @return URL 非空返回 {@code true}
     */
    static boolean jdbcConfigured(AlwaysOnStorageProperties properties) {
        return properties != null && properties.jdbcUrl() != null
                && !properties.jdbcUrl().isBlank();
    }

    /**
     * 渠道事件去重存储。
     *
     * @param properties     配置属性
     * @param tenantResolver 租户解析器
     * @return 事件存储
     */
    @Bean
    @ConditionalOnMissingBean(InboundEventStore.class)
    public InboundEventStore inboundEventStore(
            AlwaysOnStorageProperties properties, TenantResolver tenantResolver) {
        if (jdbcConfigured(properties)) {
            return new PgInboundEventStore(provider(properties), tenantResolver);
        }
        return new io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryInboundEventStore();
    }

    /**
     * Turn 租约存储。
     *
     * @param properties     配置属性
     * @param tenantResolver 租户解析器
     * @return 租约存储
     */
    @Bean
    @ConditionalOnMissingBean(TurnLeaseStore.class)
    public TurnLeaseStore turnLeaseStore(
            AlwaysOnStorageProperties properties, TenantResolver tenantResolver) {
        if (jdbcConfigured(properties)) {
            return new PgTurnLeaseStore(provider(properties), tenantResolver);
        }
        return new io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryTurnLeaseStore();
    }

    /**
     * 单一对外出口投递存储。
     *
     * @param properties     配置属性
     * @param tenantResolver 租户解析器
     * @return 投递存储
     */
    @Bean
    @ConditionalOnMissingBean(UserDeliveryStore.class)
    public UserDeliveryStore userDeliveryStore(
            AlwaysOnStorageProperties properties, TenantResolver tenantResolver) {
        if (jdbcConfigured(properties)) {
            return new PgUserDeliveryStore(provider(properties), tenantResolver);
        }
        return new io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryUserDeliveryStore();
    }

    /**
     * 构造 JDBC 连接工厂。
     *
     * @param properties 配置属性
     * @return 连接工厂
     */
    private static PgVectorLongTermStore.ConnectionProvider provider(
            AlwaysOnStorageProperties properties) {
        return () -> {
            try {
                return DriverManager.getConnection(
                        properties.jdbcUrl(), properties.username(), properties.password());
            } catch (SQLException exception) {
                throw new IllegalStateException("获取常驻 Agent P0 数据库连接失败", exception);
            }
        };
    }
}

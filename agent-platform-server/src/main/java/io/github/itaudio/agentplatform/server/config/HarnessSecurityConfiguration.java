package io.github.itaudio.agentplatform.server.config;

import io.github.itaudio.agentplatform.server.security.HarnessInvocationInterceptor;
import io.github.itaudio.agentplatform.server.security.HarnessInvocationInterceptor.InvocationTokenPolicy;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 阶段 3 HTTP 执行入口的安全接线。
 *
 * <p><b>只保护新入口</b>：既有治理面端点契约与行为不变，
 * 但执行入口一旦开启就必须验签；密钥未配置直接拒绝启动（fail-closed）。
 *
 * <p><b>为什么用 {@code @Value("${...:}")}</b>：缺失密钥时由
 * {@link InvocationTokenPolicy} 抛出可定位错误，而不是 Spring 启动期裸报
 * 「无法解析占位符」，便于运维直接看到要配置哪个键。
 */
@Configuration
public class HarnessSecurityConfiguration implements WebMvcConfigurer {

    /** 阶段 3 HTTP 执行入口路径。 */
    public static final String INVOKE_PATH = "/api/v1/agents/invoke";

    /** 阶段 3 执行证据路径。 */
    public static final String EVIDENCE_PATH = "/api/v1/agents/invoke/evidence/**";

    /** 执行入口签名策略。 */
    private final InvocationTokenPolicy policy;

    /** 执行入口拦截器。 */
    private final HarnessInvocationInterceptor interceptor;

    /**
     * 构造安全配置。
     *
     * @param signingKey HMAC 签名密钥；空白即 fail-closed
     */
    public HarnessSecurityConfiguration(
            @Value("${agent-platform.security.hmac-key:}") String signingKey) {
        this.policy = new InvocationTokenPolicy(signingKey);
        this.interceptor = new HarnessInvocationInterceptor(policy);
    }

    /**
     * 暴露签名策略供集成方与测试签发令牌。
     *
     * @return 签名策略
     */
    @Bean
    public InvocationTokenPolicy invocationTokenPolicy() {
        return policy;
    }

    /**
     * 覆盖执行入口的租户解析器 —— 只信任已验签声明里的租户。
     *
     * <p><b>为什么必须覆盖</b>：平台全部存储 SPI 的租户过滤都取自
     * {@link TenantResolver#currentTenant()}；若这里仍用固定的默认租户，
     * 验签出的租户声明就不会传导到注册中心与审计，跨租户隔离形同虚设。
     *
     * @return 由 HMAC 声明驱动的租户解析器
     */
    @Bean
    public TenantResolver platformTenantResolver(PlatformServerProperties properties) {
        return new RequestClaimTenantResolver(properties.tenantIdOrDefault());
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor)
                .addPathPatterns(List.of(INVOKE_PATH, EVIDENCE_PATH));
    }

    /** 从已验签请求属性读取租户；未走签名入口时回退配置默认租户。 */
    private static final class RequestClaimTenantResolver implements TenantResolver {

        /** 默认租户标识。 */
        private final String defaultTenant;

        /**
         * 构造解析器。
         *
         * @param defaultTenant 默认租户标识
         */
        private RequestClaimTenantResolver(String defaultTenant) {
            this.defaultTenant = defaultTenant;
        }

        @Override
        public String currentTenant() {
            return currentServletRequest()
                    .map(request -> request.getAttribute(
                            HarnessInvocationInterceptor.CLAIMS_ATTRIBUTE))
                    .filter(claims -> claims instanceof Map<?, ?>)
                    .map(claims -> (Map<?, ?>) claims)
                    .map(claims -> claims.get("tenant"))
                    .map(String::valueOf)
                    .filter(tenant -> !tenant.isBlank())
                    .orElse(defaultTenant);
        }

        /**
         * 取当前请求的 Servlet 对象；无请求上下文时返回空。
         *
         * @return 请求对象
         */
        private static Optional<HttpServletRequest> currentServletRequest() {
            RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
            if (attributes instanceof ServletRequestAttributes requestAttributes) {
                return Optional.ofNullable(requestAttributes.getRequest());
            }
            return Optional.empty();
        }
    }
}

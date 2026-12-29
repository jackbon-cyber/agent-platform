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
import org.springframework.context.annotation.Primary;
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

    /** 执行入口路径。 */
    public static final String INVOKE_PATH = "/api/v1/agents/invoke";

    /** 执行入口及其证据、签名定义发布子路径。 */
    public static final String INVOKE_SUBPATHS = "/api/v1/agents/invoke/**";

    /** 阶段 3 执行证据路径。 */
    public static final String EVIDENCE_PATH = "/api/v1/agents/invoke/evidence/**";

    /** 评估运行时路径（与执行入口同等验签）。 */
    public static final String EVAL_PATH = "/api/v1/eval/run";

    /** 评估运行时路径模式。 */
    public static final String EVAL_SUBPATHS = "/api/v1/eval/**";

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
     * <p><b>为什么不另起 Bean 名</b>：{@code PlatformServerConfiguration}
     * 已声明 {@code platformTenantResolver}，且不允许 Bean 定义覆盖；
     * 本配置用 {@code @Primary} 覆盖其<b>类型候选</b>，
     * 保持全局只有一个租户解析事实来源，同时不改动既有配置类签名。
     *
     * @return 由 HMAC 声明驱动的租户解析器
     */
    @Bean
    @Primary
    public TenantResolver harnessClaimTenantResolver(PlatformServerProperties properties) {
        return new RequestClaimTenantResolver(properties.tenantIdOrDefault(), policy);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor)
                .addPathPatterns(List.of(INVOKE_SUBPATHS, EVAL_SUBPATHS));
    }

    /** 从已验签请求属性或令牌头读取租户；无有效签名时回退配置默认租户。 */
    private static final class RequestClaimTenantResolver implements TenantResolver {

        /** 默认租户标识。 */
        private final String defaultTenant;

        /** 签名令牌策略。 */
        private final InvocationTokenPolicy policy;

        /**
         * 构造解析器。
         *
         * @param defaultTenant 默认租户标识
         * @param policy        签名令牌策略
         */
        private RequestClaimTenantResolver(
                String defaultTenant, InvocationTokenPolicy policy) {
            this.defaultTenant = defaultTenant;
            this.policy = policy;
        }

        /**
         * 解析当前租户。
         *
         * <p><b>为什么还要校验令牌头</b>：拦截器只保护执行入口，治理面端点（如审计检索）
         * 不设置 {@link HarnessInvocationInterceptor#CLAIMS_ATTRIBUTE}。
         * 对令牌头做 HMAC 验签后再取租户，让已签名的治理请求也落在自身租户上下文；
         * 无效令牌一律回落默认租户，不会越权读取其它租户数据。
         *
         * @return 当前租户标识
         */
        @Override
        public String currentTenant() {
            return currentServletRequest()
                    .map(this::claimTenant)
                    .filter(tenant -> !tenant.isBlank())
                    .orElse(defaultTenant);
        }

        /**
         * 从请求中解析已验签的租户声明。
         *
         * @param request 当前请求
         * @return 租户标识；无有效声明时返回空串
         */
        private String claimTenant(HttpServletRequest request) {
            Object claims = request.getAttribute(HarnessInvocationInterceptor.CLAIMS_ATTRIBUTE);
            if (claims instanceof Map<?, ?> map && map.get("tenant") != null) {
                return String.valueOf(map.get("tenant"));
            }
            String token = request.getHeader(HarnessInvocationInterceptor.TOKEN_HEADER);
            if (token == null || token.isBlank()) {
                return "";
            }
            try {
                return policy.verify(token).getOrDefault("tenant", "");
            } catch (SecurityException exception) {
                return "";
            }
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

package io.github.itaudio.agentplatform.server.security;

import io.github.itaudio.agentplatform.server.web.ApiError;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 阶段 3 HTTP 执行入口的 HMAC 签名令牌拦截器。
 *
 * <p><b>为什么要鉴权</b>：{@code POST /api/v1/agents/invoke} 会驱动真实模型与知识访问；
 * 明文租户头可被任意伪造，服务端只信任从签名令牌解出的声明，
 * 并用它覆盖请求体中的租户字段。与阶段 1/2 鉴权语义同构。
 *
 * <p><b>与既有治理端点的边界</b>：只拦截 {@code /api/v1/agents/invoke}
 * 及其证据端点，不改变既有治理面 REST 契约；密钥缺失时拒绝启动（fail-closed）。
 */
@Component
public final class HarnessInvocationInterceptor implements HandlerInterceptor {

    /** 令牌请求头。 */
    public static final String TOKEN_HEADER = "X-Auth-Token";

    /** 已验证声明的请求属性名。 */
    public static final String CLAIMS_ATTRIBUTE = "harness.auth.claims";

    /** 允许发起执行的角色集合。 */
    private static final Set<String> INVOKER_ROLES = Set.of("editor", "admin", "order_operator");

    /** 签名算法常量。 */
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    /** 令牌分隔符。 */
    private static final String TOKEN_SEPARATOR = ".";

    private final InvocationTokenPolicy policy;

    /**
     * 构造拦截器。
     *
     * @param policy 签名令牌策略
     */
    public HarnessInvocationInterceptor(InvocationTokenPolicy policy) {
        this.policy = policy;
    }

    /**
     * 暴露签名策略供安全配置注册为 Bean。
     *
     * @return 签名策略
     */
    public InvocationTokenPolicy policy() {
        return policy;
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if ("OPTIONS".equals(request.getMethod())) {
            return true;
        }
        try {
            Map<String, String> claims = policy.verify(request.getHeader(TOKEN_HEADER));
            if (!INVOKER_ROLES.contains(claims.get("role"))) {
                writeError(response, HttpStatus.FORBIDDEN, ApiError.CODE_PERMISSION_DENIED,
                        "当前角色无权发起智能体执行");
                return false;
            }
            request.setAttribute(CLAIMS_ATTRIBUTE, claims);
            return true;
        } catch (SecurityException exception) {
            writeError(response, HttpStatus.UNAUTHORIZED, ApiError.CODE_UNAUTHORIZED,
                    "缺少有效身份令牌");
            return false;
        }
    }

    /**
     * 取已验证声明中的租户标识。
     *
     * @param request 请求对象
     * @return 租户标识
     * @throws SecurityException 请求未通过验签时抛出
     */
    public static String tenantOf(HttpServletRequest request) {
        Object claims = request.getAttribute(CLAIMS_ATTRIBUTE);
        if (!(claims instanceof Map<?, ?> map)) {
            throw new SecurityException("请求未通过身份令牌验证");
        }
        return String.valueOf(map.get("tenant"));
    }

    /**
     * 取已验证声明中的主体标识。
     *
     * @param request 请求对象
     * @return 主体标识
     * @throws SecurityException 请求未通过验签时抛出
     */
    public static String actorOf(HttpServletRequest request) {
        Object claims = request.getAttribute(CLAIMS_ATTRIBUTE);
        if (!(claims instanceof Map<?, ?> map)) {
            throw new SecurityException("请求未通过身份令牌验证");
        }
        return String.valueOf(map.get("actor"));
    }

    /**
     * 写统一格式的鉴权错误响应，不泄露目标智能体信息。
     *
     * @param response 响应对象
     * @param status   HTTP 状态
     * @param code     稳定错误码
     * @param message  人类可读说明
     * @throws IOException 写响应失败时抛出
     */
    private static void writeError(
            HttpServletResponse response, HttpStatus status, String code, String message)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        String body = "{\"code\":\"" + code + "\",\"message\":\"" + message
                + "\",\"target\":null,\"at\":\""
                + java.time.Instant.now() + "\"}";
        response.getWriter().write(body);
    }

    /** HMAC 签名令牌策略 —— 签名密钥缺失即拒绝启动。 */
    public static final class InvocationTokenPolicy {

        private final byte[] signingKey;

        /**
         * 构造签名策略。
         *
         * @param signingKey HMAC 密钥；空白即 fail-closed
         */
        public InvocationTokenPolicy(String signingKey) {
            if (signingKey == null || signingKey.isBlank()) {
                throw new IllegalArgumentException(
                        "agent-platform.security.hmac-key 未配置，HTTP 执行入口拒绝启动");
            }
            this.signingKey = signingKey.getBytes(StandardCharsets.UTF_8);
        }

        /**
         * 签发令牌 —— 供集成方与测试使用。
         *
         * @param actor 主体
         * @param role  角色
         * @param tenant 租户
         * @return 签名令牌
         */
        public String issue(String actor, String role, String tenant) {
            String payload = actor + TOKEN_SEPARATOR + role + TOKEN_SEPARATOR + tenant;
            return payload + TOKEN_SEPARATOR + sign(payload);
        }

        /**
         * 验证令牌并返回声明。
         *
         * @param token 待验证令牌
         * @return 声明 Map；签名无效时抛安全异常
         * @throws SecurityException 令牌缺失、格式错误或签名不匹配时抛出
         */
        public Map<String, String> verify(String token) {
            if (token == null || token.isBlank()) {
                throw new SecurityException("缺少有效身份令牌");
            }
            String[] parts = token.split("\\.", -1);
            if (parts.length != 4) {
                throw new SecurityException("身份令牌格式无效");
            }
            String expected = sign(parts[0] + TOKEN_SEPARATOR + parts[1] + TOKEN_SEPARATOR + parts[2]);
            if (!MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8), parts[3].getBytes(StandardCharsets.UTF_8))) {
                throw new SecurityException("身份令牌签名无效");
            }
            return Map.of("actor", parts[0], "role", parts[1], "tenant", parts[2]);
        }

        private String sign(String payload) {
            try {
                Mac mac = Mac.getInstance(HMAC_ALGORITHM);
                mac.init(new SecretKeySpec(signingKey, HMAC_ALGORITHM));
                return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
            } catch (Exception exception) {
                throw new IllegalStateException("HMAC 签名算法不可用", exception);
            }
        }
    }
}

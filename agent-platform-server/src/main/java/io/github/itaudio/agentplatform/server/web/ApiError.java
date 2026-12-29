package io.github.itaudio.agentplatform.server.web;

import java.time.Instant;

/**
 * 统一错误响应体 —— 平台 REST API 的<b>可区分错误</b>载体。
 *
 * <p><b>为什么要统一</b>：调用方需要据此区分不同失败原因
 * （参数错、找不到、已终止、被拒绝），而不是去解析错误消息文本。
 *
 * @param code    错误码（稳定标识，见各接口文档）
 * @param message 错误消息（人类可读）
 * @param target  出错的目标对象标识
 * @param at      发生时刻
 */
public record ApiError(String code, String message, String target, Instant at) {

    /** 参数非法。 */
    public static final String CODE_INVALID_ARGUMENT = "INVALID_ARGUMENT";

    /** 资源不存在。 */
    public static final String CODE_NOT_FOUND = "NOT_FOUND";

    /** 会话已终止。 */
    public static final String CODE_SESSION_TERMINATED = "SESSION_TERMINATED";

    /** 会话被占用。 */
    public static final String CODE_SESSION_BUSY = "SESSION_BUSY";

    /** 状态冲突（如回滚目标不存在）。 */
    public static final String CODE_CONFLICT = "CONFLICT";

    /** 内部错误。 */
    public static final String CODE_INTERNAL = "INTERNAL_ERROR";

    /** 身份令牌缺失或签名无效（401）。 */
    public static final String CODE_UNAUTHORIZED = "UNAUTHORIZED";

    /** 角色或租户无权执行（403）。 */
    public static final String CODE_PERMISSION_DENIED = "PERMISSION_DENIED";

    /**
     * 构造错误响应体。
     *
     * @param code    错误码
     * @param message 错误消息
     * @param target  目标对象标识
     * @return 错误响应体
     */
    public static ApiError of(String code, String message, String target) {
        return new ApiError(code, message, target, Instant.now());
    }
}

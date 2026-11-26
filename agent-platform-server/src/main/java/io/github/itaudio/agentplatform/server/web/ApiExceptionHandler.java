package io.github.itaudio.agentplatform.server.web;

import io.github.itaudio.agentplatform.runtime.session.SessionBusyException;
import io.github.itaudio.agentplatform.runtime.session.SessionNotFoundException;
import io.github.itaudio.agentplatform.runtime.session.SessionTerminatedException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * REST API 的统一异常处理。
 *
 * <p><b>每类失败都有独立错误码</b>：调用方据此区分
 * "会话已终止"与"会话不存在"与"会话正被占用" ——
 * 三者的处置方式完全不同。
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    /**
     * 参数非法。
     *
     * @param exception 异常
     * @return 错误响应
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleInvalidArgument(IllegalArgumentException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiError.of(ApiError.CODE_INVALID_ARGUMENT, exception.getMessage(), null));
    }

    /**
     * 会话不存在。
     *
     * @param exception 异常
     * @return 错误响应
     */
    @ExceptionHandler(SessionNotFoundException.class)
    public ResponseEntity<ApiError> handleSessionNotFound(SessionNotFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of(ApiError.CODE_NOT_FOUND, exception.getMessage(), null));
    }

    /**
     * 会话已终止 —— 拒绝新输入。
     *
     * @param exception 异常
     * @return 错误响应
     */
    @ExceptionHandler(SessionTerminatedException.class)
    public ResponseEntity<ApiError> handleSessionTerminated(SessionTerminatedException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiError.of(ApiError.CODE_SESSION_TERMINATED, exception.getMessage(), null));
    }

    /**
     * 会话被占用 —— 并发请求被拒绝。
     *
     * @param exception 异常
     * @return 错误响应
     */
    @ExceptionHandler(SessionBusyException.class)
    public ResponseEntity<ApiError> handleSessionBusy(SessionBusyException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiError.of(ApiError.CODE_SESSION_BUSY, exception.getMessage(), null));
    }

    /**
     * 状态冲突。
     *
     * @param exception 异常
     * @return 错误响应
     */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiError> handleConflict(IllegalStateException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiError.of(ApiError.CODE_CONFLICT, exception.getMessage(), null));
    }

    /**
     * 兜底异常。
     *
     * @param exception 异常
     * @return 错误响应
     */
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ApiError> handleInternal(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ApiError.of(
                ApiError.CODE_INTERNAL,
                exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage(),
                null));
    }
}

package io.github.itaudio.agentplatform.spi.execution.store;

/**
 * 幂等键已被占用。
 *
 * <p><b>它不是错误，而是一次成功的拦截</b>：说明同一个逻辑步骤已经登记过，
 * 调用方应当取回既有记录并返回它的结果，而不是再真实调用一次外部接口。
 *
 * <p>这就是「重复调度不产生重复副作用」的落点 ——
 * 队列重投、Worker 重启、人工重试都会走到这里。
 */
public class IdempotencyKeyConflictException extends RuntimeException {

    /** 冲突的幂等键。 */
    private final String idempotencyKey;

    /**
     * 构造冲突异常。
     *
     * @param idempotencyKey 冲突的幂等键
     */
    public IdempotencyKeyConflictException(String idempotencyKey) {
        super("幂等键已存在，取回既有记录而非重复调用: " + idempotencyKey);
        this.idempotencyKey = idempotencyKey;
    }

    /**
     * 冲突的幂等键。
     *
     * @return 幂等键
     */
    public String idempotencyKey() {
        return idempotencyKey;
    }
}

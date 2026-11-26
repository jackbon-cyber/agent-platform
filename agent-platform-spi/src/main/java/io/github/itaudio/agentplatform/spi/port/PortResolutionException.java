package io.github.itaudio.agentplatform.spi.port;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 端口解析失败异常 —— 端口<b>选不出</b>可用实现时抛出。
 *
 * <p><b>为什么它必须携带诊断载荷</b>：端口解析失败发生在<b>装配期</b>，
 * 那时的报错信息是唯一可用的线索。若只给一句「解析失败」，
 * 运维就得回源码里逐个实现排查 —— 而装配期失败本应<b>一次性说清</b>：
 * 是哪个端口、试了哪些实现、每个实现为什么不行。
 *
 * <p><b>异常不吞掉原因</b>：每个候选实现的失败原因都保留在
 * {@link #failureReasons()} 中，消息里也会一并呈现。
 *
 * <p><b>零技术栈</b>：本异常只携带字符串信息。
 */
public class PortResolutionException extends RuntimeException {

    /** 解析失败的端口标识。 */
    private final String portId;

    /** 已尝试的实现标识，按尝试顺序。 */
    private final List<String> attemptedImplementationIds;

    /** 各实现标识 → 其失败原因。 */
    private final Map<String, String> failureReasons;

    /**
     * 以端口标识、已尝试实现清单与失败原因构造。
     *
     * @param portId                 解析失败的端口标识；不可为空白
     * @param attemptedImplementationIds 已尝试的实现标识；不可为 {@code null}
     * @param failureReasons         各实现的失败原因；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PortResolutionException(
            String portId,
            List<String> attemptedImplementationIds,
            Map<String, String> failureReasons) {
        super(buildMessage(portId, attemptedImplementationIds, failureReasons));
        if (portId == null || portId.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        this.portId = portId;
        this.attemptedImplementationIds = attemptedImplementationIds == null
                ? List.of()
                : List.copyOf(attemptedImplementationIds);
        this.failureReasons = failureReasons == null
                ? Map.of()
                : Map.copyOf(new LinkedHashMap<>(failureReasons));
    }

    /**
     * 返回解析失败的端口标识。
     *
     * @return 端口标识
     */
    public String portId() {
        return portId;
    }

    /**
     * 返回已尝试的实现标识，按尝试顺序。
     *
     * @return 实现标识列表
     */
    public List<String> attemptedImplementationIds() {
        return attemptedImplementationIds;
    }

    /**
     * 返回各实现标识 → 失败原因的映射。
     *
     * @return 失败原因映射
     */
    public Map<String, String> failureReasons() {
        return failureReasons;
    }

    /**
     * 拼装错误消息 —— 把端口、已尝试实现与各自原因一并写进消息。
     *
     * <p><b>为什么消息要自带全部诊断信息</b>：装配期的异常往往被上层
     * 框架吞进一行日志摘要；诊断信息只存在于字段里就等于没有。
     *
     * @param portId                    端口标识
     * @param attemptedImplementationIds 已尝试的实现标识
     * @param failureReasons            失败原因映射
     * @return 错误消息
     */
    private static String buildMessage(
            String portId,
            List<String> attemptedImplementationIds,
            Map<String, String> failureReasons) {
        StringBuilder message = new StringBuilder("端口解析失败: ").append(portId);
        if (attemptedImplementationIds == null || attemptedImplementationIds.isEmpty()) {
            return message.append("（没有可用候选实现）").toString();
        }
        message.append("，已尝试的实现: ").append(attemptedImplementationIds);
        if (failureReasons == null || failureReasons.isEmpty()) {
            return message.toString();
        }
        message.append("，各实现失败原因: ");
        boolean first = true;
        for (Map.Entry<String, String> entry : failureReasons.entrySet()) {
            if (!first) {
                message.append("; ");
            }
            message.append(entry.getKey()).append(" → ").append(entry.getValue());
            first = false;
        }
        return message.toString();
    }
}

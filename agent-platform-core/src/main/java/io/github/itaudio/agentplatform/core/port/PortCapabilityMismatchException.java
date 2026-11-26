package io.github.itaudio.agentplatform.core.port;

/**
 * 端口能力不匹配异常 —— 所选实现的能力维度<b>不满足</b>定义声明的要求时抛出。
 *
 * <p><b>为什么它必须带上四样信息</b>：端口标识、能力维度名、期望值、实际值 ——
 * 少了任何一样，运维就得自己去猜是哪个端口、哪个维度、差在哪。
 * 装配期的异常往往被上层框架压成一行日志摘要，
 * 诊断信息只存在于字段里就等于没有，所以消息里也一并呈现。
 *
 * <p><b>为什么在装配期抛而不是运行期</b>：能力维度不匹配若推迟到运行期，
 * 症状会表现为「检索结果莫名其妙为空」—— 离病因极远。
 */
public class PortCapabilityMismatchException extends RuntimeException {

    /** 能力不匹配的端口标识。 */
    private final String portId;

    /** 能力维度名。 */
    private final String dimension;

    /** 定义要求的取值。 */
    private final String expected;

    /** 实现实际声明的取值；实现未声明该维度时为 {@code null}。 */
    private final String actual;

    /**
     * 以端口标识、能力维度名、期望值与实际值构造。
     *
     * @param portId    端口标识；不可为空白
     * @param dimension 能力维度名；不可为空白
     * @param expected  定义要求的取值；不可为 {@code null}
     * @param actual    实现实际声明的取值；可为 {@code null}（表示未声明该维度）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PortCapabilityMismatchException(
            String portId, String dimension, String expected, String actual) {
        super(buildMessage(portId, dimension, expected, actual));
        if (portId == null || portId.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        if (dimension == null || dimension.isBlank()) {
            throw new IllegalArgumentException("能力维度名不能为空");
        }
        if (expected == null) {
            throw new IllegalArgumentException("能力维度期望值不能为空");
        }
        this.portId = portId;
        this.dimension = dimension;
        this.expected = expected;
        this.actual = actual;
    }

    /**
     * 返回能力不匹配的端口标识。
     *
     * @return 端口标识
     */
    public String portId() {
        return portId;
    }

    /**
     * 返回能力维度名。
     *
     * @return 能力维度名
     */
    public String dimension() {
        return dimension;
    }

    /**
     * 返回定义要求的取值。
     *
     * @return 期望值
     */
    public String expected() {
        return expected;
    }

    /**
     * 返回实现实际声明的取值。
     *
     * @return 实际值；实现未声明该维度时返回 {@code null}
     */
    public String actual() {
        return actual;
    }

    /**
     * 拼装错误消息 —— 把端口、能力维度、期望值与实际值一并写进消息。
     *
     * @param portId    端口标识
     * @param dimension 能力维度名
     * @param expected  期望值
     * @param actual    实际值
     * @return 错误消息
     */
    private static String buildMessage(
            String portId, String dimension, String expected, String actual) {
        return "端口能力校验失败: 端口 " + portId
                + " 的能力维度 " + dimension
                + " 期望值 " + expected
                + "，实现实际声明值 " + (actual == null ? "未声明" : actual)
                + "（装配期失败 —— 能力不匹配若推迟到运行期，症状会远离病因）";
    }
}

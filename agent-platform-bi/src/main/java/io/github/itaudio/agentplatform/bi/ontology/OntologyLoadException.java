package io.github.itaudio.agentplatform.bi.ontology;

/**
 * 本体加载异常 —— 携带文件路径与行号。
 *
 * <p><b>为什么加载期错误要带行号</b>：
 * 本体是手写 YAML。加载期的错误（未知字段、必填项缺失、枚举取值非法）
 * 都是**作者写错了**——作者需要立刻知道是哪一行。
 * 校验期的错误（引用不成立、跨主题域依赖）则需要一次性聚合，
 * 两者的报告形态不同，所以分成两个异常类型：
 * 本类用于加载期（遇错即抛），{@code ValidationResult} 用于校验期（聚合）。
 */
public class OntologyLoadException extends RuntimeException {

    /**
     * 行号无法定位时的哨兵值。
     */
    public static final int UNKNOWN_LINE = 0;

    /** 出问题的文件路径。 */
    private final String filePath;

    /** 出问题的行号（1 起始）。 */
    private final int line;

    /**
     * 构造异常。
     *
     * @param filePath 文件路径；不可为空白
     * @param line     行号（1 起始，无法定位时为 {@link #UNKNOWN_LINE}）
     * @param message  问题描述；不可为空白
     */
    public OntologyLoadException(String filePath, int line, String message) {
        this(filePath, line, message, null);
    }

    /**
     * 构造异常。
     *
     * @param filePath 文件路径；不可为空白
     * @param line     行号（1 起始，无法定位时为 {@link #UNKNOWN_LINE}）
     * @param message  问题描述；不可为空白
     * @param cause    原始异常；可为 {@code null}
     */
    public OntologyLoadException(String filePath, int line, String message, Throwable cause) {
        super(render(filePath, line, message), cause);
        this.filePath = filePath;
        this.line = line;
    }

    /**
     * 渲染异常消息。
     *
     * @param filePath 文件路径
     * @param line     行号
     * @param message  问题描述
     * @return 渲染后的消息
     */
    private static String render(String filePath, int line, String message) {
        String location = line == UNKNOWN_LINE ? filePath : filePath + ":" + line;
        return location + " - " + message;
    }

    /**
     * 取文件路径。
     *
     * @return 文件路径
     */
    public String filePath() {
        return filePath;
    }

    /**
     * 取行号。
     *
     * @return 行号（1 起始）
     */
    public int line() {
        return line;
    }
}

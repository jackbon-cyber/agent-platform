package io.github.itaudio.agentplatform.spi.mindstate;

/**
 * 心智状态的<b>维度</b> —— 状态按它组织成组。
 *
 * <p><b>为什么是枚举而不是自由字符串</b>：
 * 维度是<b>存储层的分组键</b>，状态按维度查询、按维度分组。
 * 若维度是自由字符串，同一个维度会同时出现 {@code "emotion"}、{@code "EMOTION"}、
 * {@code "情绪"} 三种写法 —— 分组随即失效，
 * 而分组失效是<b>静默</b>的：状态还在库里，只是按维度查不出来。
 * 枚举把「拼写漂移」从运行期挪到编译期。
 *
 * <p><b>为什么标签是英文小写下划线</b>：
 * {@link #label()} 是<b>跨仓对齐的稳定标识</b> ——
 * 底座与应用侧各有一份枚举实现（两仓不引入 jar 依赖），
 * 靠契约对齐文档里的 {@code dimensions} 列表逐项比对。
 * 标签一旦改了，两边的对齐校验就会红 —— 那正是它该红的时候。
 *
 * <p><b>为什么只有五个维度</b>：
 * 五个维度覆盖「情绪、关系、偏好、转折、信任」——
 * 它们是<b>关系型</b>判断，即「此刻该如何理解这个人」。
 * 事实型知识（外部世界是什么）不属于这一层，
 * 它归知识库 —— 混入会让推断污染事实，且无法回查纠正。
 *
 * <p><b>零技术栈</b>：本枚举只用 JDK 类型。
 */
public enum MindStateDimension {

    /** 情绪维度 —— 当下这个人的情绪状态。 */
    EMOTION("emotion"),

    /** 关系维度 —— 智能体与这个人之间的关系定位。 */
    RELATIONSHIP("relationship"),

    /** 偏好维度 —— 这个人的稳定偏好与忌讳。 */
    PREFERENCE("preference"),

    /** 转折点维度 —— 关系或状态发生关键转折的事件。 */
    TURNING_POINT("turning_point"),

    /** 信任维度 —— 这个人对智能体的信任程度。 */
    TRUST("trust");

    /** 稳定标签 —— 存储层与跨仓对齐使用的英文标识。 */
    private final String label;

    MindStateDimension(String label) {
        this.label = label;
    }

    /**
     * 返回该维度的稳定标签。
     *
     * @return 英文标签；不可为空白
     */
    public String label() {
        return label;
    }

    /**
     * 按标签解析维度。
     *
     * <p><b>为什么需要它</b>：
     * 存储层以标签形式持久化维度，读回时必须能把标签解析回枚举成员。
     * 解析失败就<b>显式失败</b>，而不是静默回落到某个「默认维度」——
     * 静默回落会让一条状态出现在错误的分组里，且无从排查。
     *
     * @param label 待解析的标签；不可为空白
     * @return 匹配的维度成员
     * @throws IllegalArgumentException 标签为空白或无匹配成员时抛出
     */
    public static MindStateDimension fromLabel(String label) {
        if (label == null || label.isBlank()) {
            throw new IllegalArgumentException("状态维度标签不能为空");
        }
        String normalized = label.trim();
        for (MindStateDimension dimension : values()) {
            if (dimension.label.equals(normalized)) {
                return dimension;
            }
        }
        throw new IllegalArgumentException("未知的状态维度标签: " + normalized);
    }
}

package io.github.itaudio.agentplatform.spi.eval;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

/**
 * 评估数据集端口 —— 第 14 层（评估体系）的可插拔边界。
 *
 * <p><b>「数据集」与「判定器」是两个端口而不是一个</b>：
 * 数据集回答「拿什么考」，判定器回答「怎么打分」。
 * 两者组合方式极多 —— 内置数据集配外部基准判定器、
 * 外部数据集配自定义判定器 ——
 * 合成一个端口会让组合数变成乘法。
 * 分成两个端口后，组合数变成加法：两个独立维度自由组合。
 *
 * <p><b>「版本」是数据集的一等概念</b>：
 * 评估结果必须能回答「这是用哪个版本的数据集跑出来的」——
 * 否则两次分数无法比较，一次「模型变好了」可能只是数据集换了。
 * 因此 {@link #currentVersion()} 与 {@link #version(String)} 是一等方法。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface EvalDatasetPort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "eval.dataset";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 返回本实现的标识。
     *
     * @return 实现标识；不可为空白
     */
    String id();

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 加载指定版本的数据集。
     *
     * <p><b>版本号为空表示加载当前版本</b> ——
     * 调用方绝大多数时候不关心版本（要的是「现在的数据」），
     * 显式传版本是复现历史评估结果时的例外。
     *
     * @param version 数据集版本；为空表示当前版本
     * @return 数据集；版本不存在时返回空
     * @throws EvalDatasetException 加载失败时抛出（错误须可定位）
     */
    Optional<EvalDataset> load(String version);

    /**
     * 读取当前生效的数据集版本号。
     *
     * @return 当前版本号；无任何数据集时返回空
     * @throws EvalDatasetException 读取失败时抛出（错误须可定位）
     */
    Optional<String> currentVersion();

    /**
     * 列出全部可用版本号，按版本序号升序。
     *
     * @return 版本号列表；无版本时返回空列表
     * @throws EvalDatasetException 读取失败时抛出（错误须可定位）
     */
    List<String> versions();

    /**
     * 返回当前生效的数据集。
     *
     * @return 数据集；无任何数据集时返回空
     * @throws EvalDatasetException 读取失败时抛出（错误须可定位）
     */
    default Optional<EvalDataset> current() {
        return load(null);
    }

    /**
     * 写入或更新指定版本的数据集。
     *
     * <p><b>为什么写入是端口的一等方法</b>：
     * 失败案例沉淀成 Eval 样本（内循环）需要有明确的落点，
     * 否则样本只能停留在内存里，跨进程不可见。
     * 同版本再次写入按样本标识合并，不覆盖既有样本。
     *
     * @param dataset 数据集；不可为 {@code null}
     * @throws EvalDatasetException 写入失败时抛出（错误须可定位）
     */
    default void save(EvalDataset dataset) {
        throw new EvalDatasetException("当前实现不支持写入评估数据集: " + id());
    }

    /**
     * 评估数据集端口的失败异常。
     *
     * <p><b>零技术栈</b>：本异常类型只携带字符串信息。
     */
    class EvalDatasetException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位
         */
        public EvalDatasetException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public EvalDatasetException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * 评估数据集 —— 一组带期望答案的评估样本。
     *
     * <p><b>样本以列表承载、以迭代器暴露</b>：
     * 大型数据集（全量回归集常有几万条）一次性物化成列表会直接吃掉堆内存，
     * 而评估过程是逐条流式消费的 ——
     * {@link #samples()} 返回迭代器，让「逐条消费、按需加载」成为可能。
     *
     * @param version 数据集版本；不可为空白
     * @param sampleList 样本列表；缺省时视为空列表
     */
    record EvalDataset(String version, List<EvalSample> sampleList) {

        /**
         * 规范化构造：校验版本号并冻结样本列表。
         *
         * @throws IllegalArgumentException 版本号为空白时抛出
         */
        public EvalDataset {
            if (version == null || version.isBlank()) {
                throw new IllegalArgumentException("评估数据集版本不能为空");
            }
            version = version.trim();
            sampleList = sampleList == null ? List.of() : List.copyOf(sampleList);
        }

        /**
         * 构造一个不含样本内容的数据集描述。
         *
         * <p><b>用途</b>：让「只关心样本规模统计」的场景
         * 不必为每个样本构造完整对象。
         *
         * @param version     数据集版本；不可为空白
         * @param sampleCount 样本总数；不可为负
         * @return 数据集描述
         * @throws IllegalArgumentException 版本号为空白或样本数为负时抛出
         */
        public static EvalDataset ofCount(String version, int sampleCount) {
            if (sampleCount < 0) {
                throw new IllegalArgumentException("评估样本总数不能为负数: " + sampleCount);
            }
            return new EvalDataset(version, List.of());
        }

        /**
         * 返回样本总数。
         *
         * @return 样本总数
         */
        public int sampleCount() {
            return sampleList.size();
        }

        /**
         * 遍历样本。
         *
         * @return 样本迭代器；不可为 {@code null}
         */
        public Iterator<EvalSample> samples() {
            return sampleList.iterator();
        }
    }

    /**
     * 评估样本 —— 一条待评估的输入与其期望结果。
     *
     * @param sampleId    样本标识；不可为空白
     * @param input       待评估的输入；不可为 {@code null}
     * @param expected    期望结果；可为 {@code null}（开放题，无标准答案）
     * @param metadata    样本元数据；缺省时视为空映射
     */
    record EvalSample(
            String sampleId,
            String input,
            String expected,
            java.util.Map<String, String> metadata) {

        /**
         * 规范化构造：校验必填字段并冻结元数据映射。
         *
         * @throws IllegalArgumentException 样本标识为空白或输入为 {@code null} 时抛出
         */
        public EvalSample {
            if (sampleId == null || sampleId.isBlank()) {
                throw new IllegalArgumentException("评估样本标识不能为空");
            }
            if (input == null) {
                throw new IllegalArgumentException("评估样本输入不能为空");
            }
            sampleId = sampleId.trim();
            metadata = metadata == null ? java.util.Map.of() : java.util.Map.copyOf(metadata);
        }

        /**
         * 判断本样本是否为<b>开放题</b>（无标准答案）。
         *
         * <p><b>为什么要有这个概念</b>：
         * 无标准答案的样本只能用<b>判定器主观打分</b>，
         * 不能用<b>精确匹配</b>打分 ——
         * 两种打分方式混在一起算平均分是没有意义的。
         *
         * @return 是开放题返回 {@code true}
         */
        public boolean openEnded() {
            return expected == null;
        }
    }
}

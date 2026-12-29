package io.github.itaudio.agentplatform.adapter.eval.local;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内置评估数据集适配器 —— 评估数据集端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现</b>：spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 外部基准数据集不可用时平台 SHALL 使用降级实现而非直接失败。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"} ——
 * 装配期据此知道当前装配的是降级实现，
 * 装配快照据此记录降级事实，降级因此<b>不静默</b>。
 *
 * <p><b>样本以迭代器暴露</b>：
 * 大型回归集一次性物化成列表会吃满堆内存，
 * 而评估过程是逐条流式消费的 ——
 * 本实现返回的是<b>惰性视图</b>，不复制样本。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class LocalEvalDatasetAdapter implements EvalDatasetPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.EVAL_DATASET_LOCAL;

    /** 端口标识。 */
    public static final String PORT_ID = EvalDatasetPort.PORT_ID;

    /** 内置数据集的版本号。 */
    public static final String BUILT_IN_VERSION = "builtin-1";

    /** 版本号 → 该版本的数据集。 */
    private final Map<String, EvalDataset> datasets = new LinkedHashMap<>();

    /** 当前生效的版本号。 */
    private String currentVersion;

    /**
     * 构造内置数据集适配器，并装入一个最小可用的内置数据集。
     *
     * <p><b>为什么内置数据集不能是空的</b>：
     * 一个没有任何样本的降级实现，评估跑起来会「全部通过」——
     * 那是一个比失败更危险的结果。
     * 降级实现必须给出<b>至少一个真实样本</b>，
     * 让「评估通过」这件事仍然有内容。
     */
    public LocalEvalDatasetAdapter() {
        EvalDataset builtIn = new EvalDataset(BUILT_IN_VERSION, List.of(
                new EvalSample(
                        "builtin-sample-1",
                        "ping",
                        "pong",
                        Map.of("tag", "builtin"))));
        datasets.put(BUILT_IN_VERSION, builtIn);
        currentVersion = BUILT_IN_VERSION;
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "true"));
    }

    @Override
    public java.util.Optional<EvalDataset> load(String version) {
        if (version == null || version.isBlank()) {
            return java.util.Optional.ofNullable(datasets.get(currentVersion));
        }
        return java.util.Optional.ofNullable(datasets.get(version.trim()));
    }

    @Override
    public java.util.Optional<String> currentVersion() {
        return java.util.Optional.ofNullable(currentVersion);
    }

    @Override
    public List<String> versions() {
        return List.copyOf(datasets.keySet());
    }

    @Override
    public void save(EvalDataset dataset) {
        if (dataset == null) {
            throw new IllegalArgumentException("评估数据集不能为空");
        }
        // 按样本标识合并，保留既有样本的版本归因：
        // 同一失败在后续模型版本再次出现时，首次归因不能被覆盖。
        Map<String, EvalSample> merged = new LinkedHashMap<>();
        EvalDataset existing = datasets.get(dataset.version());
        if (existing != null) {
            for (EvalSample sample : existing.sampleList()) {
                merged.put(sample.sampleId(), sample);
            }
        }
        for (EvalSample sample : dataset.sampleList()) {
            merged.putIfAbsent(sample.sampleId(), sample);
        }
        datasets.put(dataset.version(), new EvalDataset(dataset.version(), new ArrayList<>(merged.values())));
        if (currentVersion == null) {
            currentVersion = dataset.version();
        }
    }

    /**
     * 装入一个数据集版本。
     *
     * <p><b>为什么这个方法存在</b>：
     * 降级实现也需要能被外部补充内容 ——
     * 比如把业务方提供的历史问答对导入进来。
     * 没有它，内置数据集就是一个写死的常量。
     *
     * @param dataset 数据集；不可为 {@code null}
     */
    public void install(EvalDataset dataset) {
        if (dataset == null) {
            throw new IllegalArgumentException("评估数据集不能为空");
        }
        datasets.put(dataset.version(), dataset);
        if (currentVersion == null) {
            currentVersion = dataset.version();
        }
    }

    /**
     * 设定当前生效的版本号。
     *
     * @param version 版本号；不可为空白且必须已装入
     * @throws IllegalArgumentException 版本号为空白或未装入时抛出
     */
    public void activate(String version) {
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("版本号不能为空");
        }
        String trimmed = version.trim();
        if (!datasets.containsKey(trimmed)) {
            throw new IllegalArgumentException("版本尚未装入: " + trimmed);
        }
        currentVersion = trimmed;
    }
}

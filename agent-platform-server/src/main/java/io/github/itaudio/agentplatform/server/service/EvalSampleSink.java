package io.github.itaudio.agentplatform.server.service;

import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort.EvalDataset;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort.EvalSample;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.observability.EvalSampleFactory;
import io.github.itaudio.agentplatform.spi.observability.RedactionPolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Eval 飞轮沉淀器 —— 把「可确认失败」转成带版本归因的数据集样本。
 *
 * <p><b>只沉淀可比较的失败</b>：{@link ToolCallStatus#FAILED} 与
 * {@link ToolCallStatus#CANCELLED} 才有确定结论；
 * {@code UNKNOWN} / {@code TIMEOUT} / {@code RUNNING} 一律跳过，
 * 否则回归集会因「把不知道当成期望值」而永远通过。
 *
 * <p><b>版本归因是样本元数据的一部分</b>：模型版本与提示词摘要随样本写入，
 * 下次评估才能回答「这次通过率下降是换了模型，还是改了提示词」。
 * 不记原文，只记可比较的标识与摘要。
 *
 * <p><b>复用而非另造样本模型</b>：输入/实际文本的脱敏沿用
 * {@link EvalSampleFactory}，数据集落盘走既有 {@link EvalDatasetPort}。
 */
public final class EvalSampleSink {

    /** 元数据键：模型版本。 */
    public static final String MODEL_VERSION_KEY = "modelVersionId";

    /** 元数据键：提示词版本。 */
    public static final String PROMPT_VERSION_KEY = "promptVersionId";

    /** 元数据键：失败状态。 */
    public static final String STATUS_KEY = "status";

    private EvalSampleSink() {
    }

    /**
     * 将调用流水中的可比较失败沉淀到评估数据集。
     *
     * @param datasetPort     评估数据集端口；不可为 {@code null}
     * @param datasetVersion  数据集版本；为空使用当前版本，当前版本不存在时以 {@code v1} 创建
     * @param calls           调用流水；不可为 {@code null}
     * @param modelVersionId  模型版本标识
     * @param promptVersionId 提示词版本标识
     * @return 实际写入的样本列表；无失败时为 {@code null}
     */
    public static List<EvalSample> recordFailures(
            EvalDatasetPort datasetPort,
            String datasetVersion,
            List<ToolCallRecord> calls,
            String modelVersionId,
            String promptVersionId) {
        if (datasetPort == null) {
            throw new IllegalArgumentException("评估数据集端口不能为空");
        }
        if (calls == null) {
            throw new IllegalArgumentException("调用流水不能为空");
        }
        List<io.github.itaudio.agentplatform.spi.observability.EvalSample> observed =
                EvalSampleFactory.fromCalls(calls, RedactionPolicy.defaults());
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put(MODEL_VERSION_KEY, modelVersionId);
        attributes.put(PROMPT_VERSION_KEY, promptVersionId);
        List<EvalSample> failures = new ArrayList<>();
        for (io.github.itaudio.agentplatform.spi.observability.EvalSample sample : observed) {
            if (sample.failureReason() == null) {
                continue;
            }
            Map<String, String> metadata = new LinkedHashMap<>(attributes);
            metadata.put(STATUS_KEY, statusOf(calls, sample));
            failures.add(new EvalSample(sample.sampleId(), sample.input(), "", metadata));
        }
        if (failures.isEmpty()) {
            return List.of();
        }
        String target = resolveVersion(datasetPort, datasetVersion);
        EvalDataset current = datasetPort.load(target).orElseGet(
                () -> new EvalDataset(target, List.of()));
        Map<String, EvalSample> merged = new LinkedHashMap<>();
        for (EvalSample existing : current.sampleList()) {
            merged.put(existing.sampleId(), existing);
        }
        // 同一失败样本重复出现时保留先前的版本归因：
        // 覆盖会让「首次发现问题的模型/提示词版本」丢失。
        for (EvalSample failure : failures) {
            merged.putIfAbsent(failure.sampleId(), failure);
        }
        datasetPort.save(new EvalDataset(target, new ArrayList<>(merged.values())));
        return List.copyOf(failures);
    }

    /**
     * 解析目标数据集版本。
     *
     * @param datasetPort    评估数据集端口
     * @param datasetVersion 指定版本；为空使用当前版本
     * @return 数据集版本
     */
    private static String resolveVersion(EvalDatasetPort datasetPort, String datasetVersion) {
        if (datasetVersion != null && !datasetVersion.isBlank()) {
            return datasetVersion.trim();
        }
        Optional<String> current = datasetPort.currentVersion();
        return current.isPresent() ? current.get() : "v1";
    }

    /**
     * 读取样本对应的调用状态。
     *
     * @param calls  调用流水
     * @param sample 脱敏后的样本
     * @return 状态名称；找不到时为空串
     */
    private static String statusOf(
            List<ToolCallRecord> calls,
            io.github.itaudio.agentplatform.spi.observability.EvalSample sample) {
        String recordId = sample.sampleId().startsWith("sample-")
                ? sample.sampleId().substring("sample-".length()) : sample.sampleId();
        for (ToolCallRecord call : calls) {
            if (call.recordId().equals(recordId)) {
                return call.status().name();
            }
        }
        return "";
    }
}

package io.github.itaudio.agentplatform.core.capability.loop;

/**
 * 失败观察 —— 分类的输入。
 *
 * <p><b>为什么分类是规则而不是让模型自由判断</b>：
 * 分类决定分流，让模型自由判断就意味着分类不可复现 ——
 * 同一个失败两次可能被分成两类，统计口径随即失效。
 * 把分类做成基于可观察事实的规则，结论才稳定可审计。
 *
 * @param failedStep        失败发生的步骤；不可为空白
 * @param exceptionType     异常类型名；可为 {@code null}（无异常信息）
 * @param errorMessage      错误消息；可为 {@code null}
 * @param configurationRelated 是否涉及配置；不可为 {@code null}
 * @param environmentBlocked    是否被环境条件阻塞（如缺账号、缺授权）；不可为 {@code null}
 */
public record FailureObservation(String failedStep,
                                 String exceptionType,
                                 String errorMessage,
                                 Boolean configurationRelated,
                                 Boolean environmentBlocked) {

    /**
     * 构造失败观察。
     *
     * @param failedStep           失败步骤；不可为空白
     * @param exceptionType        异常类型名；可为 {@code null}
     * @param errorMessage         错误消息；可为 {@code null}
     * @param configurationRelated 是否涉及配置；不可为 {@code null}
     * @param environmentBlocked   是否被环境条件阻塞；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public FailureObservation {
        if (failedStep == null || failedStep.isBlank()) {
            throw new IllegalArgumentException("失败步骤不能为空");
        }
        if (configurationRelated == null || environmentBlocked == null) {
            throw new IllegalArgumentException("配置相关与环境阻塞标记不能为 null");
        }
    }
}

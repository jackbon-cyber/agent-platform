package io.github.itaudio.agentplatform.core.capability.loop;

/**
 * 失败分类器 —— 把失败观察映射为失败分类。
 *
 * <p><b>分类顺序为什么是这样</b>：
 * 条件缺失优先于其他分类 —— 因为「环境不具备」时，
 * 观察到的错误往往也只是它的表征（连不上、拿不到授权）。
 * 先判它，才不会把条件问题误分类成代码缺陷。
 *
 * <p><b>为什么脚本失效优先于代码缺陷</b>：
 * 脚本失效的特征是「异常来自测试代码本身」。
 * 若不先排除它，脚本的定位缺陷会被算成产品的代码缺陷。
 *
 * <p><b>为什么配置异常与代码缺陷用组合条件区分</b>：
 * 配置相关的失败往往带特定异常特征。
 * 但若只看「是否提到 config」，会把「代码里硬编码了配置路径」误判成配置问题，
 * 而那其实是代码缺陷。所以用「异常特征 + 配置相关」的组合来判定。
 */
public final class FailureClassifier {

    /**
     * 脚本失效的异常特征 —— 来自测试代码自身的异常。
     */
    private static final java.util.List<String> SCRIPT_INVALID_MARKERS = java.util.List.of(
            "NoSuchElementException",
            "StaleElementReferenceException",
            "ElementNotInteractableException",
            "TimeoutException");

    /**
     * 配置相关的异常特征。
     */
    private static final java.util.List<String> CONFIG_MARKERS = java.util.List.of(
            "config",
            "property",
            "environment",
            "yaml",
            "profile");

    /**
     * 对失败观察做分类。
     *
     * @param observation 失败观察；不可为 {@code null}
     * @return 失败分类；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public FailureCategory classify(FailureObservation observation) {
        if (observation == null) {
            throw new IllegalArgumentException("失败观察不能为空");
        }
        String exceptionType = observation.exceptionType() == null
                ? "" : observation.exceptionType();
        String errorMessage = observation.errorMessage() == null
                ? "" : observation.errorMessage();

        // 第一优先：环境条件不具备 —— 此时观察到的错误只是它的表征
        if (observation.environmentBlocked()) {
            return FailureCategory.CONDITION_MISSING;
        }
        // 第二优先：脚本自身失效 —— 定位缺陷不该算成产品缺陷
        if (containsAny(exceptionType, SCRIPT_INVALID_MARKERS)) {
            return FailureCategory.SCRIPT_INVALID;
        }
        // 第三：配置异常 —— 需要异常特征与配置相关两个信号同时成立
        if (observation.configurationRelated() && containsAny(errorMessage, CONFIG_MARKERS)) {
            return FailureCategory.CONFIG_ERROR;
        }
        // 其余归为代码缺陷
        return FailureCategory.CODE_DEFECT;
    }

    /**
     * 判断文本是否包含任一标记。
     *
     * @param text    待检查文本；不可为 {@code null}
     * @param markers 标记列表；不可为 {@code null}
     * @return 命中任一标记时返回 {@code true}
     */
    private static boolean containsAny(String text, java.util.List<String> markers) {
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        for (String marker : markers) {
            if (lower.contains(marker.toLowerCase(java.util.Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }
}

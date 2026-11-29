package io.github.itaudio.agentplatform.core.capability.loop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 失败分类的测试。
 *
 * <p>分类决定分流，因此每类都必须有确定的结果 —— 分类不可复现，
 * 统计口径随即失效。
 */
class FailureClassifierTest {

    private final FailureClassifier classifier = new FailureClassifier();

    @Test
    @DisplayName("条件缺失优先于其他分类 —— 环境不具备时错误只是表征")
    void 条件缺失优先于其他分类() {
        FailureCategory category = classifier.classify(
                new FailureObservation("步骤一", "NoSuchElementException",
                        "找不到元素", true, true));
        assertEquals(FailureCategory.CONDITION_MISSING, category);
        assertTrue(category.blocksProgress());
        assertFalse(category.requiresCodeFix());
    }

    @Test
    @DisplayName("脚本失效不计入研发修复队列")
    void 脚本失效不计入研发修复队列() {
        FailureCategory category = classifier.classify(
                new FailureObservation("步骤一", "StaleElementReferenceException",
                        "stale element", false, false));
        assertEquals(FailureCategory.SCRIPT_INVALID, category);
        assertFalse(category.requiresCodeFix());
        assertFalse(category.blocksProgress());
    }

    @Test
    @DisplayName("配置异常需要配置相关与错误消息特征同时成立")
    void 配置异常需要双重信号() {
        FailureCategory 双重命中 = classifier.classify(
                new FailureObservation("步骤二", "IllegalStateException",
                        "missing configuration property", true, false));
        assertEquals(FailureCategory.CONFIG_ERROR, 双重命中);

        FailureCategory 仅配置标记 = classifier.classify(
                new FailureObservation("步骤二", "IllegalStateException",
                        "断言失败", true, false));
        assertEquals(FailureCategory.CODE_DEFECT, 仅配置标记,
                "仅凭「配置相关」不足以判为配置异常 —— 硬编码配置路径其实是代码缺陷");
    }

    @Test
    @DisplayName("其余归为代码缺陷")
    void 其余归为代码缺陷() {
        FailureCategory category = classifier.classify(
                new FailureObservation("步骤三", "NullPointerException",
                        "空指针", false, false));
        assertEquals(FailureCategory.CODE_DEFECT, category);
        assertTrue(category.requiresCodeFix());
    }

    @Test
    @DisplayName("分类对同一输入稳定可复现")
    void 分类对同一输入稳定可复现() {
        FailureObservation observation = new FailureObservation(
                "步骤三", "NullPointerException", "空指针", false, false);
        FailureCategory 首次 = classifier.classify(observation);
        for (int i = 0; i < 10; i++) {
            assertEquals(首次, classifier.classify(observation),
                    "同一输入的分类必须稳定，否则统计口径失效");
        }
    }

    @Test
    @DisplayName("异常类型与错误消息为 null 时不抛错")
    void 异常类型与错误消息为null时不抛错() {
        FailureCategory category = classifier.classify(
                new FailureObservation("步骤一", null, null, false, false));
        assertEquals(FailureCategory.CODE_DEFECT, category);
    }

    @Test
    @DisplayName("参数非法时抛错")
    void 参数非法时抛错() {
        assertThrows(IllegalArgumentException.class, () -> classifier.classify(null));
        assertThrows(IllegalArgumentException.class,
                () -> new FailureObservation(" ", null, null, false, false));
        assertThrows(IllegalArgumentException.class,
                () -> new FailureObservation("步骤一", null, null, null, false));
    }

    @Test
    @DisplayName("四类分类的标识稳定")
    void 四类分类的标识稳定() {
        assertEquals("CODE_DEFECT", FailureCategory.CODE_DEFECT.id());
        assertEquals("SCRIPT_INVALID", FailureCategory.SCRIPT_INVALID.id());
        assertEquals("CONFIG_ERROR", FailureCategory.CONFIG_ERROR.id());
        assertEquals("CONDITION_MISSING", FailureCategory.CONDITION_MISSING.id());
        assertEquals(4, FailureCategory.values().length);
    }
}

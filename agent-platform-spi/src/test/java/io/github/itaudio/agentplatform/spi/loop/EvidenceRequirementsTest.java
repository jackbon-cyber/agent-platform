package io.github.itaudio.agentplatform.spi.loop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 证据准入与版本绑定的契约测试。
 *
 * <p>重点覆盖两类容易漏的失效模式：
 * ① 字段存在但值为空白 —— 「有字段」不等于「有内容」；
 * ② 版本三元组只填了一半 —— 被当作「一致」而放行。
 */
class EvidenceRequirementsTest {

    @Test
    @DisplayName("完整的失败取证满足 todo 的准入")
    void 完整的失败取证满足todo的准入() {
        EvidenceBundle bundle = 完整失败取证();
        List<String> required = EvidenceRequirements.requiredFor(LoopState.TODO);
        assertTrue(bundle.satisfies(required));
        assertTrue(bundle.missingFields(required).isEmpty());
    }

    @Test
    @DisplayName("字段存在但值为空串时视为缺失 —— 有字段不等于有内容")
    void 字段存在但值为空串时视为缺失() {
        EvidenceBundle bundle = EvidenceBundle.of("FIND", Instant.now())
                .with("failureStep", "")
                .with("expectedResult", "页面显示库存 12");
        List<String> required = EvidenceRequirements.requiredFor(LoopState.TODO);
        assertFalse(bundle.satisfies(required));
        assertTrue(bundle.missingFields(required).contains("failureStep"),
                "空串字段应被报为缺失");
    }

    @Test
    @DisplayName("字段存在但值为纯空白时视为缺失")
    void 字段存在但值为纯空白时视为缺失() {
        EvidenceBundle bundle = EvidenceBundle.of("FIND", Instant.now())
                .with("failureStep", "   \t  ");
        List<String> required = EvidenceRequirements.requiredFor(LoopState.TODO);
        assertFalse(bundle.satisfies(required));
        assertTrue(bundle.missingFields(required).contains("failureStep"));
    }

    @Test
    @DisplayName("缺失字段清单指明缺了哪几个 —— 错误信息可定位")
    void 缺失字段清单指明缺了哪几个() {
        EvidenceBundle bundle = EvidenceBundle.of("FIND", Instant.now())
                .with("failureStep", "步骤三")
                .with("expectedResult", "期望");
        List<String> missing = bundle.missingFields(
                EvidenceRequirements.requiredFor(LoopState.TODO));
        assertTrue(missing.contains("actualResult"));
        assertTrue(missing.contains("environment"));
        assertTrue(missing.contains("buildVersion"));
        assertTrue(missing.contains("artifactRef"));
        assertTrue(missing.contains("failureCategory"));
        assertFalse(missing.contains("failureStep"));
    }

    @Test
    @DisplayName("多余字段被报出 —— 证据集合须与状态匹配")
    void 多余字段被报出() {
        EvidenceBundle bundle = 完整失败取证().with("unrelatedField", "x");
        List<String> extra = bundle.extraFields(
                EvidenceRequirements.requiredFor(LoopState.TODO));
        assertEquals(List.of("unrelatedField"), extra);
    }

    @Test
    @DisplayName("各状态的证据清单互不相同 —— 避免准入退化成形式检查")
    void 各状态的证据清单互不相同() {
        List<List<String>> all = List.of(
                EvidenceRequirements.requiredFor(LoopState.TODO),
                EvidenceRequirements.requiredFor(LoopState.DONE),
                EvidenceRequirements.requiredFor(LoopState.RESOLVE),
                EvidenceRequirements.requiredFor(LoopState.REOPEN),
                EvidenceRequirements.requiredFor(LoopState.BLOCK),
                EvidenceRequirements.requiredFor(LoopState.REJECT));
        for (int i = 0; i < all.size(); i++) {
            for (int j = i + 1; j < all.size(); j++) {
                assertFalse(all.get(i).equals(all.get(j)),
                        "状态 " + i + " 与 " + j + " 的证据清单不应相同");
            }
        }
    }

    @Test
    @DisplayName("reopen 强制要求与首次失败的对比证据")
    void reopen强制要求对比证据() {
        List<String> required = EvidenceRequirements.requiredFor(LoopState.REOPEN);
        assertTrue(required.contains("comparisonRef"),
                "reopen 必须要求对比证据");
        assertTrue(required.contains("newFailureStep"));
        assertTrue(required.contains("reproducePath"));
    }

    @Test
    @DisplayName("证据包不可变 —— with 返回新实例")
    void 证据包不可变() {
        EvidenceBundle original = EvidenceBundle.of("FIND");
        EvidenceBundle extended = original.with("failureStep", "步骤一");
        assertTrue(original.fields().isEmpty());
        assertEquals(1, extended.fields().size());
        assertThrows(UnsupportedOperationException.class,
                () -> original.fields().put("x", "y"));
    }

    @Test
    @DisplayName("证据包记录采集方与采集时间")
    void 证据包记录采集方与采集时间() {
        Instant at = Instant.parse("2026-11-29T10:00:00Z");
        EvidenceBundle bundle = EvidenceBundle.of("FIND", at);
        assertEquals("FIND", bundle.collectedBy());
        assertEquals(at, bundle.collectedAt());
    }

    @Test
    @DisplayName("采集方为空时构造失败")
    void 采集方为空时构造失败() {
        assertThrows(IllegalArgumentException.class, () -> EvidenceBundle.of("  "));
        assertThrows(IllegalArgumentException.class,
                () -> EvidenceBundle.of("FIND", null));
    }

    @Test
    @DisplayName("版本绑定：目标构建与部署构建一致才算通过")
    void 版本绑定一致才算通过() {
        VersionBinding 一致 = new VersionBinding("c1", "build-42", "build-42", "staging");
        assertTrue(一致.buildsMatch());
        assertEquals(4, 一致.boundCount());
    }

    @Test
    @DisplayName("版本绑定：不一致时 buildsMatch 为 false")
    void 版本绑定不一致时为false() {
        VersionBinding 不一致 = new VersionBinding("c1", "build-42", "build-41", null);
        assertFalse(不一致.buildsMatch());
    }

    @Test
    @DisplayName("版本绑定：只填一半时不算一致 —— 不能被当作「两个都没填」放过")
    void 版本绑定只填一半时不算一致() {
        assertFalse(new VersionBinding("c1", "build-42", null, null).buildsMatch(),
                "有目标构建无部署构建应视为不一致");
        assertFalse(new VersionBinding("c1", null, "build-41", null).buildsMatch(),
                "有部署构建无目标构建应视为不一致");
        assertTrue(new VersionBinding("c1", null, null, null).buildsMatch(),
                "两者都未设置才是真的一致");
    }

    @Test
    @DisplayName("版本绑定：空白值归一化为 null")
    void 版本绑定空白值归一化为null() {
        VersionBinding binding = new VersionBinding("  ", "", "\t", "  staging  ");
        assertNull(binding.codeCommit());
        assertNull(binding.targetBuild());
        assertNull(binding.deployedBuild());
        assertEquals("staging", binding.verifyEnvironment());
    }

    @Test
    @DisplayName("withAll 追加多个字段")
    void withAll追加多个字段() {
        EvidenceBundle bundle = EvidenceBundle.of("FIND")
                .withAll(Map.of("failureStep", "步骤一", "expectedResult", "期望"));
        assertEquals(2, bundle.fields().size());
        assertThrows(IllegalArgumentException.class,
                () -> bundle.withAll(null));
    }

    /**
     * 构造一份完整的失败取证。
     *
     * @return 满足 todo 准入的证据包
     */
    private static EvidenceBundle 完整失败取证() {
        return EvidenceBundle.of("FIND")
                .with("failureStep", "步骤三：提交订单")
                .with("expectedResult", "页面显示下单成功")
                .with("actualResult", "页面显示库存不足")
                .with("environment", "chrome-windows")
                .with("buildVersion", "build-41")
                .with("artifactRef", "screenshot-001.png")
                .with("failureCategory", "CODE_DEFECT");
    }
}

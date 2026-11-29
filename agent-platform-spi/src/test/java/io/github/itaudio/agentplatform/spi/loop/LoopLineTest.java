package io.github.itaudio.agentplatform.spi.loop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 业务线与推进角色的区分测试。
 *
 * <p><b>为什么这两个概念要分开</b>：
 * {@link LoopRole} 持有<b>状态推进权</b>，{@link LoopLine} 承担<b>业务职责</b>。
 * ASSET 线把跑通路径转为资产候选，但它<b>不推进任务项状态</b> ——
 * spec 明确「ASSET SHALL NOT 参与问题判定」。
 * 若把它们混在一个枚举里，就不得不给 ASSET 编造一个推进权集合，
 * 或者为它开特例分支 —— 两种都会破坏枚举的语义一致性。
 */
class LoopLineTest {

    @Test
    @DisplayName("四条业务 Loop 各自有推进角色")
    void 四条业务Loop各自有推进角色() {
        assertEquals(LoopRole.FIND, LoopLine.FIND.advanceRole());
        assertEquals(LoopRole.FIX, LoopLine.FIX.advanceRole());
        assertEquals(LoopRole.VERIFY, LoopLine.VERIFY.advanceRole());
    }

    @Test
    @DisplayName("资产沉淀线不推进任务项状态")
    void 资产沉淀线不推进任务项状态() {
        assertNull(LoopLine.ASSET.advanceRole());
        assertFalse(LoopLine.ASSET.advancesTaskState());
    }

    @Test
    @DisplayName("资产沉淀线不在推进权矩阵里 —— 不参与问题判定")
    void 资产沉淀线不在推进权矩阵里() {
        // 推进权矩阵的角色集合里没有 ASSET 对应的角色
        for (LoopRole role : LoopRole.values()) {
            assertFalse(LoopLine.ASSET.id().equals(role.id()));
        }
    }

    @Test
    @DisplayName("业务裁定线是旁路出口 —— 有推进权但不属于四条业务 Loop")
    void 业务裁定线是旁路出口() {
        assertTrue(LoopLine.BUSINESS_ADJUDICATION.advancesTaskState());
        assertEquals(LoopRole.BUSINESS, LoopLine.BUSINESS_ADJUDICATION.advanceRole());
    }

    @Test
    @DisplayName("业务线标识稳定")
    void 业务线标识稳定() {
        assertEquals("find", LoopLine.FIND.id());
        assertEquals("fix", LoopLine.FIX.id());
        assertEquals("verify", LoopLine.VERIFY.id());
        assertEquals("asset", LoopLine.ASSET.id());
        assertEquals("business_adjudication", LoopLine.BUSINESS_ADJUDICATION.id());
    }
}

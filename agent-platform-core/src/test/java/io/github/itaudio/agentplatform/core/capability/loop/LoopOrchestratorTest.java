package io.github.itaudio.agentplatform.core.capability.loop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.itaudio.agentplatform.spi.loop.EvidenceBundle;
import io.github.itaudio.agentplatform.spi.loop.LoopLine;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import io.github.itaudio.agentplatform.spi.loop.VersionBinding;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 闭环编排的测试。
 *
 * <p>重点验证「任务表是唯一真源」：消息丢失后，
 * 轮询必须能发现待处理的任务项。
 */
class LoopOrchestratorTest {

    /**
     * 内存任务表 —— 只用于本测试。
     */
    private static final class InMemoryTaskTable implements LoopTaskTablePort {

        private final Map<String, List<LoopStateRecord>> records =
                new java.util.concurrent.ConcurrentHashMap<>();

        @Override
        public void appendStateRecord(String taskId, LoopStateRecord record) {
            records.computeIfAbsent(taskId, key -> new ArrayList<>()).add(record);
        }

        @Override
        public List<LoopStateRecord> trajectory(String taskId) {
            return List.copyOf(records.getOrDefault(taskId, List.of()));
        }

        @Override
        public LoopStateRecord currentState(String taskId) {
            List<LoopStateRecord> list = records.getOrDefault(taskId, List.of());
            return list.isEmpty() ? null : list.get(list.size() - 1);
        }

        @Override
        public List<String> findTasks(LoopState state, LoopRole role) {
            // 按「当前状态」匹配 —— 当前状态即最新一条记录。
            // 若按「历史上出现过该状态」匹配，任务项一旦流转过就永远会被捞出来，
            // 待办清单会不断重复捞取已流转走的任务项。
            List<String> result = new ArrayList<>();
            for (Map.Entry<String, List<LoopStateRecord>> entry : records.entrySet()) {
                List<LoopStateRecord> list = entry.getValue();
                if (list.isEmpty()) {
                    continue;
                }
                LoopStateRecord latest = list.get(list.size() - 1);
                boolean stateMatch = state == null || latest.state() == state;
                boolean roleMatch = role == null || latest.role() == role;
                if (stateMatch && roleMatch) {
                    result.add(entry.getKey());
                }
            }
            return result;
        }

        @Override
        public void bindVersion(String taskId, VersionBinding binding) {
        }

        @Override
        public VersionBinding versionBinding(String taskId) {
            return null;
        }

        @Override
        public PortCapability capability() {
            return new PortCapability(Map.of(PortCapability.DEGRADED, "false"));
        }
    }

    @Test
    @DisplayName("接手业务线由状态派生 —— todo 交修复，done 交复验")
    void 接手业务线由状态派生() {
        LoopOrchestrator orchestrator = new LoopOrchestrator(
                new LoopTaskTableService(new InMemoryTaskTable()));
        assertEquals(LoopLine.FIX, orchestrator.handoffLineFor(LoopState.TODO));
        assertEquals(LoopLine.VERIFY, orchestrator.handoffLineFor(LoopState.DONE));
        assertEquals(LoopLine.ASSET, orchestrator.handoffLineFor(LoopState.RESOLVE));
        assertEquals(LoopLine.FIX, orchestrator.handoffLineFor(LoopState.REOPEN));
        assertEquals(LoopLine.BUSINESS_ADJUDICATION, orchestrator.handoffLineFor(LoopState.BLOCK));
    }

    @Test
    @DisplayName("资产沉淀线不推进任务项状态 —— 它是旁路不是状态流转的一环")
    void 资产沉淀线不推进任务项状态() {
        assertFalse(LoopLine.ASSET.advancesTaskState());
        assertNull(LoopLine.ASSET.advanceRole());
        // ASSET 不在推进权矩阵里 —— 不参与问题判定
        for (LoopState target : LoopState.values()) {
            assertFalse(io.github.itaudio.agentplatform.spi.loop.LoopStateMachine
                    .canAdvance(LoopRole.FIND, target) && LoopLine.ASSET.advancesTaskState(),
                    "资产沉淀线不应有状态推进权");
        }
    }

    @Test
    @DisplayName("业务裁定线有推进权但不属于四条业务 Loop")
    void 业务裁定线有推进权但不属于四条业务Loop() {
        assertTrue(LoopLine.BUSINESS_ADJUDICATION.advancesTaskState());
        assertEquals(LoopRole.BUSINESS, LoopLine.BUSINESS_ADJUDICATION.advanceRole());
        // 四条业务 Loop 是 FIND / FIX / VERIFY / ASSET；
        // 业务裁定是旁路出口，不在这条闭环链路上，故业务线共 5 条。
        assertEquals(4, io.github.itaudio.agentplatform.spi.loop.LoopLine.values().length - 1);
    }

    @Test
    @DisplayName("消息丢失后靠轮询能发现待处理任务项")
    void 消息丢失后靠轮询能发现待处理任务项() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopOrchestrator orchestrator = new LoopOrchestrator(new LoopTaskTableService(table));
        orchestrator.advance("t1", LoopRole.FIND, LoopState.TODO,
                完整失败取证(), 新版本());
        // 没有任何消息发送，模拟消息丢失
        List<String> 待办 = orchestrator.pollPending(LoopState.TODO, LoopRole.FIND);
        assertEquals(List.of("t1"), 待办,
                "消息丢失时轮询必须能发现待处理任务项");
    }

    @Test
    @DisplayName("轮询按状态与角色过滤")
    void 轮询按状态与角色过滤() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopOrchestrator orchestrator = new LoopOrchestrator(new LoopTaskTableService(table));
        orchestrator.advance("t1", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        orchestrator.advance("t2", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        orchestrator.advance("t2", LoopRole.FIX, LoopState.DONE, 完整交付证据(), 一致版本());
        assertEquals(List.of("t1"), orchestrator.pollPending(LoopState.TODO, null));
        assertEquals(List.of("t2"), orchestrator.pollPending(LoopState.DONE, null));
        assertEquals(List.of("t1"), orchestrator.pollPending(null, LoopRole.FIND));
        assertEquals(2, orchestrator.pollPending(null, null).size());
    }

    @Test
    @DisplayName("推进后状态落在任务表，轨迹可读")
    void 推进后状态落在任务表() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopOrchestrator orchestrator = new LoopOrchestrator(new LoopTaskTableService(table));
        orchestrator.advance("t1", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        List<LoopStateRecord> 轨迹 = orchestrator.trajectory("t1");
        assertEquals(1, 轨迹.size());
        assertEquals(LoopState.TODO, 轨迹.get(0).state());
        assertNotNull(轨迹.get(0).evidence());
    }

    @Test
    @DisplayName("无消息总线时通知被跳过但状态照常推进")
    void 无消息总线时通知被跳过但状态照常推进() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopOrchestrator orchestrator = new LoopOrchestrator(new LoopTaskTableService(table));
        orchestrator.advance("t1", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        assertEquals(1, table.trajectory("t1").size());
        assertEquals(0, orchestrator.pollNotifications("loop.todo", 10).size());
    }

    @Test
    @DisplayName("参数非法时抛错")
    void 参数非法时抛错() {
        LoopOrchestrator orchestrator = new LoopOrchestrator(
                new LoopTaskTableService(new InMemoryTaskTable()));
        assertThrows(IllegalArgumentException.class, () -> orchestrator.handoffLineFor(null));
        assertThrows(IllegalArgumentException.class,
                () -> new LoopOrchestrator(null));
        assertThrows(IllegalArgumentException.class,
                () -> new LoopOrchestrator(new LoopTaskTableService(new InMemoryTaskTable()),
                        null, null));
    }

    /**
     * 构造完整的失败取证。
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

    /**
     * 构造完整的交付证据。
     *
     * @return 满足 done 准入的证据包
     */
    private static EvidenceBundle 完整交付证据() {
        return EvidenceBundle.of("FIX")
                .with("fixBranch", "fix/loop-001")
                .with("fixCommit", "abc123")
                .with("deployedBuild", "build-42")
                .with("targetBuild", "build-42")
                .with("selfTestResult", "自测通过");
    }

    /**
     * 构造版本一致的绑定。
     *
     * @return 版本绑定
     */
    private static VersionBinding 一致版本() {
        return new VersionBinding("c1", "build-42", "build-42", "staging");
    }

    /**
     * 构造尚未部署的版本绑定。
     *
     * @return 版本绑定
     */
    private static VersionBinding 新版本() {
        return new VersionBinding("c1", "build-42", null, null);
    }
}

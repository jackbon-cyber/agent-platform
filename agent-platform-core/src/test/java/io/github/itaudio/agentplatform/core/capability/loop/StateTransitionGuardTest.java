package io.github.itaudio.agentplatform.core.capability.loop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.itaudio.agentplatform.spi.loop.EvidenceBundle;
import io.github.itaudio.agentplatform.spi.loop.EvidenceRequirements;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 状态流转裁决的测试。
 *
 * <p>重点覆盖三类失效模式：
 * ① 越权推进被拒绝且错误可定位；
 * ② 缺证据被拒绝且<b>不产生任何状态记录</b>；
 * ③ 版本不一致被拒绝复验。
 */
class StateTransitionGuardTest {

    /**
     * 内存任务表 —— 只用于本测试。
     */
    private static final class InMemoryTaskTable implements LoopTaskTablePort {

        private final Map<String, List<LoopStateRecord>> records = new java.util.concurrent.ConcurrentHashMap<>();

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
        public void bindVersion(String taskId, io.github.itaudio.agentplatform.spi.loop.VersionBinding binding) {
        }

        @Override
        public io.github.itaudio.agentplatform.spi.loop.VersionBinding versionBinding(String taskId) {
            return null;
        }

        @Override
        public PortCapability capability() {
            return new PortCapability(Map.of(PortCapability.DEGRADED, "false"));
        }
    }

    @Test
    @DisplayName("开发角色推进到验收通过被拒绝，且错误信息可定位")
    void 开发角色推进到验收通过被拒绝且错误可定位() {
        LoopTaskTableService service = new LoopTaskTableService(new InMemoryTaskTable());
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service.advance("t1", LoopRole.FIX, LoopState.RESOLVE,
                        完整交付证据(), 一致版本()));
        assertTrue(e.getMessage().contains("fix"), "错误应指明发起角色");
        assertTrue(e.getMessage().contains("resolve"), "错误应指明目标状态");
        assertTrue(e.getMessage().contains("done"), "错误应指明该角色允许的状态集合");
    }

    @Test
    @DisplayName("缺证据时拒绝且不产生任何状态记录")
    void 缺证据时拒绝且不产生状态记录() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        EvidenceBundle 不完整 = EvidenceBundle.of("FIND")
                .with("failureStep", "步骤三");
        assertThrows(IllegalArgumentException.class,
                () -> service.advance("t1", LoopRole.FIND, LoopState.TODO,
                        不完整, 新版本()));
        assertTrue(table.trajectory("t1").isEmpty(),
                "被拒绝的流转不得产生任何状态记录");
    }

    @Test
    @DisplayName("证据字段存在但值为空串时视为缺失")
    void 证据字段存在但值为空串时视为缺失() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        EvidenceBundle 空串证据 = EvidenceBundle.of("FIND");
        for (String field : EvidenceRequirements.requiredFor(LoopState.TODO)) {
            空串证据 = 空串证据.with(field, "  ");
        }
        EvidenceBundle 待用证据 = 空串证据;
        assertThrows(IllegalArgumentException.class,
                () -> service.advance("t1", LoopRole.FIND, LoopState.TODO,
                        待用证据, 新版本()));
        assertTrue(table.trajectory("t1").isEmpty());
    }

    @Test
    @DisplayName("证据含不属于该状态的字段时被拒绝")
    void 证据含不属于该状态的字段时被拒绝() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        EvidenceBundle 多余 = 完整失败取证().with("unrelatedField", "x");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.advance("t1", LoopRole.FIND, LoopState.TODO,
                        多余, 新版本()));
        assertTrue(e.getMessage().contains("unrelatedField"));
        assertTrue(table.trajectory("t1").isEmpty());
    }

    @Test
    @DisplayName("版本不一致时拒绝复验")
    void 版本不一致时拒绝复验() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        推进到待复验(service);
        io.github.itaudio.agentplatform.spi.loop.VersionBinding 不一致 =
                new io.github.itaudio.agentplatform.spi.loop.VersionBinding(
                        "c1", "build-42", "build-41", "staging");
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service.advance("t1", LoopRole.VERIFY, LoopState.RESOLVE,
                        完整复验证据(), 不一致));
        assertTrue(e.getMessage().contains("build-42"));
        assertTrue(e.getMessage().contains("build-41"));
        assertEquals(2, table.trajectory("t1").size(),
                "版本不一致时不得追加记录");
    }

    @Test
    @DisplayName("缺少部署构建时拒绝复验")
    void 缺少部署构建时拒绝复验() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        推进到待复验(service);
        io.github.itaudio.agentplatform.spi.loop.VersionBinding 半截 =
                new io.github.itaudio.agentplatform.spi.loop.VersionBinding(
                        "c1", "build-42", null, "staging");
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service.advance("t1", LoopRole.VERIFY, LoopState.RESOLVE,
                        完整复验证据(), 半截));
        assertTrue(e.getMessage().contains("部署构建"));
        assertEquals(2, table.trajectory("t1").size());
    }

    @Test
    @DisplayName("版本一致时复验放行")
    void 版本一致时复验放行() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        推进到待复验(service);
        service.advance("t1", LoopRole.VERIFY, LoopState.RESOLVE,
                完整复验证据(), 一致版本());
        assertEquals(3, table.trajectory("t1").size());
        assertEquals(LoopState.RESOLVE, table.currentState("t1").state());
    }

    @Test
    @DisplayName("监督角色无法推进任何业务状态")
    void 监督角色无法推进任何业务状态() {
        LoopTaskTableService service = new LoopTaskTableService(new InMemoryTaskTable());
        for (LoopState target : LoopState.values()) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> service.advance("t1", LoopRole.SUPERVISOR, target,
                            完整失败取证(), 新版本()),
                    "监督角色不应能推进到 " + target);
            assertTrue(e.getMessage().contains("不具备任何状态推进权"));
        }
    }

    @Test
    @DisplayName("同一任务项并发推进只有一条成功")
    void 同一任务项并发推进只有一条成功() throws Exception {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        int 并发数 = 8;
        CountDownLatch 起点 = new CountDownLatch(1);
        CountDownLatch 结束 = new CountDownLatch(并发数);
        AtomicInteger 成功数 = new AtomicInteger();
        AtomicInteger 失败数 = new AtomicInteger();
        ExecutorService 池 = Executors.newFixedThreadPool(并发数);
        try {
            for (int i = 0; i < 并发数; i++) {
                池.submit(() -> {
                    try {
                        起点.await();
                        service.advance("t1", LoopRole.FIND, LoopState.TODO,
                                完整失败取证(), 新版本());
                        成功数.incrementAndGet();
                    } catch (Exception exception) {
                        失败数.incrementAndGet();
                    } finally {
                        结束.countDown();
                    }
                });
            }
            起点.countDown();
            assertTrue(结束.await(10, TimeUnit.SECONDS), "并发推进应在超时前结束");
        } finally {
            池.shutdownNow();
        }
        assertEquals(1, 成功数.get(),
                "并发推进同一任务项时只应有一条成功，实际成功 " + 成功数.get() + " 条");
        assertEquals(并发数 - 1, 失败数.get());
        assertEquals(1, table.trajectory("t1").size(),
                "并发推进后只能有一条状态记录，不能出现分叉");
    }

    @Test
    @DisplayName("不同任务项的推进互不阻塞")
    void 不同任务项的推进互不阻塞() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        service.advance("t1", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        service.advance("t2", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        assertEquals(1, table.trajectory("t1").size());
        assertEquals(1, table.trajectory("t2").size());
    }

    @Test
    @DisplayName("状态轨迹按追加顺序保留，首次失败记录不被覆盖")
    void 状态轨迹保留首次失败记录() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        service.advance("t1", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        service.advance("t1", LoopRole.FIX, LoopState.DONE, 完整交付证据(), 一致版本());
        List<LoopStateRecord> 轨迹 = table.trajectory("t1");
        assertEquals(2, 轨迹.size());
        assertEquals(LoopState.TODO, 轨迹.get(0).state());
        assertEquals(LoopState.DONE, 轨迹.get(1).state());
        assertNotNull(轨迹.get(0).evidence());
        assertEquals("步骤三：提交订单", 轨迹.get(0).evidence().fields().get("failureStep"));
    }

    @Test
    @DisplayName("轨迹查询返回空列表而非 null")
    void 轨迹查询返回空列表() {
        LoopTaskTableService service = new LoopTaskTableService(new InMemoryTaskTable());
        assertEquals(Collections.emptyList(), service.trajectory("不存在"));
        assertEquals(null, service.currentState("不存在"));
    }

    @Test
    @DisplayName("重复推进到同一状态被拒绝 —— 序列非法，不是重复记录")
    void 重复推进到同一状态被拒绝() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        service.advance("t1", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service.advance("t1", LoopRole.FIND, LoopState.TODO,
                        完整失败取证(), 新版本()));
        assertTrue(e.getMessage().contains("todo"));
        assertEquals(1, table.trajectory("t1").size(),
                "非法流转不得产生记录");
    }

    @Test
    @DisplayName("跳步流转被拒绝 —— 不能从 todo 直接进 resolve")
    void 跳步流转被拒绝() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        service.advance("t1", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        assertThrows(IllegalStateException.class,
                () -> service.advance("t1", LoopRole.VERIFY, LoopState.RESOLVE,
                        完整复验证据(), 一致版本()));
        assertEquals(1, table.trajectory("t1").size());
    }

    @Test
    @DisplayName("终态不可再推进")
    void 终态不可再推进() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        service.advance("t1", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        service.advance("t1", LoopRole.FIX, LoopState.DONE, 完整交付证据(), 一致版本());
        service.advance("t1", LoopRole.VERIFY, LoopState.RESOLVE, 完整复验证据(), 一致版本());
        assertThrows(IllegalStateException.class,
                () -> service.advance("t1", LoopRole.FIX, LoopState.DONE,
                        完整交付证据(), 一致版本()));
        assertEquals(3, table.trajectory("t1").size());
    }

    @Test
    @DisplayName("新任务项只能首次进入 todo")
    void 新任务项只能首次进入todo() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        assertThrows(IllegalStateException.class,
                () -> service.advance("t1", LoopRole.FIX, LoopState.DONE,
                        完整交付证据(), 一致版本()));
        assertTrue(table.trajectory("t1").isEmpty());
    }

    @Test
    @DisplayName("reopen 后可重新进入 done")
    void reopen后可重新进入done() {
        InMemoryTaskTable table = new InMemoryTaskTable();
        LoopTaskTableService service = new LoopTaskTableService(table);
        service.advance("t1", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        service.advance("t1", LoopRole.FIX, LoopState.DONE, 完整交付证据(), 一致版本());
        service.advance("t1", LoopRole.VERIFY, LoopState.REOPEN, 完整重开证据(), 一致版本());
        service.advance("t1", LoopRole.FIX, LoopState.DONE, 完整交付证据(), 一致版本());
        assertEquals(4, table.trajectory("t1").size());
        assertEquals(LoopState.DONE, table.currentState("t1").state());
    }

    @Test
    @DisplayName("参数非法时抛错")
    void 参数非法时抛错() {
        LoopTaskTableService service = new LoopTaskTableService(new InMemoryTaskTable());
        assertThrows(IllegalArgumentException.class,
                () -> service.advance(" ", LoopRole.FIND, LoopState.TODO,
                        完整失败取证(), 新版本()));
        assertThrows(IllegalArgumentException.class,
                () -> service.advance("t1", null, LoopState.TODO,
                        完整失败取证(), 新版本()));
        assertThrows(IllegalArgumentException.class,
                () -> service.advance("t1", LoopRole.FIND, null,
                        完整失败取证(), 新版本()));
    }

    /**
     * 把任务项推进到「等待复验」的状态。
     *
     * <p>复验路径的前置是 {@code todo → done}，因此版本相关的断言
     * 必须先建立这个前提，否则会被序列守卫先拒绝 ——
     * 那样测的就不是版本校验了。
     *
     * @param service 任务表服务
     */
    private static void 推进到待复验(LoopTaskTableService service) {
        service.advance("t1", LoopRole.FIND, LoopState.TODO, 完整失败取证(), 新版本());
        service.advance("t1", LoopRole.FIX, LoopState.DONE, 完整交付证据(), 一致版本());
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
     * 构造完整的复验证据。
     *
     * @return 满足 resolve 准入的证据包
     */
    private static EvidenceBundle 完整复验证据() {
        return EvidenceBundle.of("VERIFY")
                .with("verifyBuild", "build-42")
                .with("executionRecord", "run-001")
                .with("artifactRef", "verify-001.png")
                .with("originFailureRef", "run-000");
    }

    /**
     * 构造完整的重开证据。
     *
     * @return 满足 reopen 准入的证据包
     */
    private static EvidenceBundle 完整重开证据() {
        return EvidenceBundle.of("VERIFY")
                .with("newFailureStep", "步骤三：提交订单")
                .with("reproducePath", "复现路径：重现步骤一至三")
                .with("comparisonRef", "对比：首次失败为库存不足，本次为超时")
                .with("verifyBuild", "build-42");
    }

    /**
     * 构造版本一致的绑定。
     *
     * @return 版本绑定
     */
    private static io.github.itaudio.agentplatform.spi.loop.VersionBinding 一致版本() {
        return new io.github.itaudio.agentplatform.spi.loop.VersionBinding(
                "c1", "build-42", "build-42", "staging");
    }

    /**
     * 构造尚未部署的版本绑定。
     *
     * @return 版本绑定
     */
    private static io.github.itaudio.agentplatform.spi.loop.VersionBinding 新版本() {
        return new io.github.itaudio.agentplatform.spi.loop.VersionBinding(
                "c1", "build-42", null, null);
    }
}

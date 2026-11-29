package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.loop.EvidenceBundle;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import io.github.itaudio.agentplatform.spi.loop.VersionBinding;
import java.time.Instant;
import java.util.List;

/**
 * 闭环任务表端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类守护的是「追加式语义」这一不可退让的性质</b>：
 * 首次失败记录永不被覆盖。
 * 若这条性质被破坏，闭环的证据链就断了 ——
 * 而断点在事后极难察觉：状态看起来是「对」的，只是少了一条记录。
 *
 * <p><b>为什么降级实现也必须过这套断言</b>：
 * 降级的是持久性，不是数据模型。
 * 若降级实现允许覆盖，那这条性质只在生产环境成立 ——
 * 而开发与测试环境恰恰最需要它被守护。
 */
public final class LoopTaskTableContract {

    /** 契约断言使用的任务项标识。 */
    public static final String TASK_ID = "contract-task";

    /**
     * 私有构造函数 —— 本类是纯断言容器。
     */
    private LoopTaskTableContract() {
    }

    /**
     * 断言追加后轨迹长度正确且顺序正确。
     *
     * @param port 任务表端口；不可为 {@code null}
     */
    public static void shouldAppendAndReturnTrajectory(LoopTaskTablePort port) {
        port.appendStateRecord(TASK_ID, 记录("c1", LoopState.TODO, LoopRole.FIND, 1));
        port.appendStateRecord(TASK_ID, 记录("c2", LoopState.DONE, LoopRole.FIX, 2));
        port.appendStateRecord(TASK_ID, 记录("c3", LoopState.RESOLVE, LoopRole.VERIFY, 3));

        List<LoopStateRecord> 轨迹 = port.trajectory(TASK_ID);
        assertThat(轨迹).hasSize(3);
        assertThat(轨迹.get(0).state()).isEqualTo(LoopState.TODO);
        assertThat(轨迹.get(1).state()).isEqualTo(LoopState.DONE);
        assertThat(轨迹.get(2).state()).isEqualTo(LoopState.RESOLVE);
    }

    /**
     * 断言首次失败记录永不被覆盖。
     *
     * @param port 任务表端口；不可为 {@code null}
     */
    public static void shouldNeverOverwriteFirstFailure(LoopTaskTablePort port) {
        port.appendStateRecord(TASK_ID, 记录("c1", LoopState.TODO, LoopRole.FIND, 1));
        port.appendStateRecord(TASK_ID, 记录("c2", LoopState.DONE, LoopRole.FIX, 2));
        port.appendStateRecord(TASK_ID, 记录("c3", LoopState.RESOLVE, LoopRole.VERIFY, 3));

        List<LoopStateRecord> 轨迹 = port.trajectory(TASK_ID);
        assertThat(轨迹).hasSize(3);
        LoopStateRecord 首次 = 轨迹.get(0);
        assertThat(首次.state()).isEqualTo(LoopState.TODO);
        assertThat(首次.evidence().collectedBy()).isEqualTo(LoopRole.FIND.id());
        assertThat(首次.evidence().fields())
                .containsEntry("failureStep", "步骤三：提交订单");
    }

    /**
     * 断言当前状态取最新一条记录。
     *
     * @param port 任务表端口；不可为 {@code null}
     */
    public static void shouldReturnLatestAsCurrentState(LoopTaskTablePort port) {
        port.appendStateRecord(TASK_ID, 记录("c1", LoopState.TODO, LoopRole.FIND, 1));
        port.appendStateRecord(TASK_ID, 记录("c2", LoopState.DONE, LoopRole.FIX, 2));

        LoopStateRecord 当前 = port.currentState(TASK_ID);
        assertThat(当前).isNotNull();
        assertThat(当前.state()).isEqualTo(LoopState.DONE);
    }

    /**
     * 断言无记录时返回空而非报错。
     *
     * @param port 任务表端口；不可为 {@code null}
     */
    public static void shouldReturnEmptyForUnknownTask(LoopTaskTablePort port) {
        assertThat(port.trajectory("contract-unknown")).isEmpty();
        assertThat(port.currentState("contract-unknown")).isNull();
    }

    /**
     * 断言按当前状态查询待办 —— 已流转走的任务项不再出现。
     *
     * @param port 任务表端口；不可为 {@code null}
     */
    public static void shouldFindByCurrentState(LoopTaskTablePort port) {
        port.appendStateRecord(TASK_ID, 记录("c1", LoopState.TODO, LoopRole.FIND, 1));
        port.appendStateRecord(TASK_ID, 记录("c2", LoopState.DONE, LoopRole.FIX, 2));

        assertThat(port.findTasks(LoopState.DONE, null)).containsExactly(TASK_ID);
        assertThat(port.findTasks(LoopState.TODO, null)).doesNotContain(TASK_ID);
    }

    /**
     * 断言版本绑定可写入并读回。
     *
     * @param port 任务表端口；不可为 {@code null}
     */
    public static void shouldPersistVersionBinding(LoopTaskTablePort port) {
        port.bindVersion(TASK_ID, new VersionBinding(
                "abc123", "build-42", "build-42", "staging"));

        VersionBinding 读回 = port.versionBinding(TASK_ID);
        assertThat(读回).isNotNull();
        assertThat(读回.codeCommit()).isEqualTo("abc123");
        assertThat(读回.targetBuild()).isEqualTo("build-42");
        assertThat(读回.deployedBuild()).isEqualTo("build-42");
        assertThat(读回.verifyEnvironment()).isEqualTo("staging");
    }

    /**
     * 断言空白标识被拒绝。
     *
     * @param port 任务表端口；不可为 {@code null}
     */
    public static void shouldRejectBlankTaskId(LoopTaskTablePort port) {
        assertThatThrownBy(() -> port.trajectory(" "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> port.appendStateRecord(" ", 记录("c1", LoopState.TODO,
                LoopRole.FIND, 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 断言空证据被拒绝 —— 证据是准入条件，不接受空壳。
     *
     * @param port 任务表端口；不可为 {@code null}
     */
    public static void shouldRejectNullEvidence(LoopTaskTablePort port) {
        assertThatThrownBy(() -> port.appendStateRecord(TASK_ID, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 构造一条状态记录。
     *
     * @param recordId  记录标识
     * @param state     状态
     * @param role      角色
     * @param timeShift 时间偏移（秒）
     * @return 状态记录
     */
    public static LoopStateRecord 记录(String recordId, LoopState state, LoopRole role,
                                       long timeShift) {
        EvidenceBundle evidence = EvidenceBundle.of(role.id(), Instant.now())
                .with("failureStep", "步骤三：提交订单")
                .with("expectedResult", "页面显示下单成功")
                .with("actualResult", "页面显示库存不足")
                .with("environment", "chrome-windows")
                .with("buildVersion", "build-41")
                .with("artifactRef", "screenshot-001.png")
                .with("failureCategory", "CODE_DEFECT");
        return new LoopStateRecord(recordId, TASK_ID, state, role, evidence,
                new VersionBinding("c1", "build-42", "build-42", "staging"),
                Instant.now().plusSeconds(timeShift));
    }
}

package io.github.itaudio.agentplatform.loop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.capability.loop.LoopGitPlatformRegistry;
import io.github.itaudio.agentplatform.core.capability.loop.LoopTaskTableRegistry;
import io.github.itaudio.agentplatform.spi.loop.EvidenceBundle;
import io.github.itaudio.agentplatform.spi.loop.EvidenceRequirements;
import io.github.itaudio.agentplatform.spi.loop.GitPlatformPort;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import io.github.itaudio.agentplatform.spi.loop.VersionBinding;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 闭环装配期的校验与接线守护。
 *
 * <p><b>为什么这些守护要有牙</b>：
 * 闭环没接上时，它<b>不会报错</b> —— 它会看起来在跑，
 * 却什么都没交接。那是闭环最危险的失效模式。
 * 因此「没接上就必须明确报错」这条必须由测试钉死。
 */
class LoopAssemblyTest {

    @Test
    @DisplayName("闭环装配 两条端口都未接入时装配期报错 —— 不静默空转")
    void unconnectedPortsFailAssembly() {
        LoopAssemblyValidator validator = new LoopAssemblyValidator(
                new LoopTaskTableRegistry(), new LoopGitPlatformRegistry());

        LoopAssemblyValidator.ValidationResult result = validator.validate();

        assertThat(result.valid())
                .as("闭环两条端口都没接入时，闭环不会报错而只会静默空转 —— 装配期必须拦住")
                .isFalse();
        assertThat(result.errors())
                .as("错误清单必须点名两条缺失的端口")
                .anySatisfy(error -> assertThat(error).contains(LoopTaskTablePort.PORT_ID))
                .anySatisfy(error -> assertThat(error).contains(GitPlatformPort.PORT_ID));
    }

    @Test
    @DisplayName("闭环装配 端口未接入时 validateOrFail 抛出异常且消息可定位")
    void unconnectedPortsThrowOnValidateOrFail() {
        LoopAssemblyValidator validator = new LoopAssemblyValidator(
                new LoopTaskTableRegistry(), new LoopGitPlatformRegistry());

        assertThatThrownBy(validator::validateOrFail)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(LoopTaskTablePort.PORT_ID)
                .hasMessageContaining(GitPlatformPort.PORT_ID);
    }

    @Test
    @DisplayName("闭环装配 两条端口都接入时校验通过")
    void connectedPortsPassValidation() {
        LoopTaskTableRegistry taskTableRegistry = new LoopTaskTableRegistry();
        taskTableRegistry.registerDeploymentDefault(
                "loop.task.table.jdbc", new StubLoopTaskTable(), false, null);
        LoopGitPlatformRegistry gitRegistry = new LoopGitPlatformRegistry();
        gitRegistry.registerDeploymentDefault(
                "loop.git.platform.gitea", new StubGitPlatform(), false, null);

        LoopAssemblyValidator.ValidationResult result =
                new LoopAssemblyValidator(taskTableRegistry, gitRegistry).validate();

        assertThat(result.valid()).isTrue();
        assertThat(result.errors()).isEmpty();
    }

    @Test
    @DisplayName("闭环装配 降级实现不算失败但必须显式可见")
    void degradedImplementationsAreVisibleButNotFatal() {
        LoopTaskTableRegistry taskTableRegistry = new LoopTaskTableRegistry();
        taskTableRegistry.registerDeploymentDefault(
                "loop.task.table.in-memory", new StubLoopTaskTable(), true, "内存态实现");
        LoopGitPlatformRegistry gitRegistry = new LoopGitPlatformRegistry();
        gitRegistry.registerDeploymentDefault(
                "loop.git.platform.degraded", new StubGitPlatform(), true, "本地记录实现");

        LoopAssemblyValidator.ValidationResult result =
                new LoopAssemblyValidator(taskTableRegistry, gitRegistry).validate();

        assertThat(result.valid())
                .as("降级是合法的部署形态（本地验证、演示环境），不能阻断启动")
                .isTrue();
        assertThat(result.degradations())
                .as("降级必须显式可见 —— 否则「状态存在内存里」这件事没人知道")
                .hasSize(2)
                .anySatisfy(degradation -> assertThat(degradation).contains("loop.task.table.in-memory"))
                .anySatisfy(degradation -> assertThat(degradation).contains("loop.git.platform.degraded"));
    }

    @Test
    @DisplayName("闭环装配 任务表注册表在未接入部署默认时解析失败而不静默回退")
    void unresolvedTaskTableFailsInsteadOfSilentFallback() {
        LoopTaskTableRegistry registry = new LoopTaskTableRegistry();
        registry.register("loop.task.table.jdbc", new StubLoopTaskTable());

        assertThatThrownBy(() -> registry.resolve("loop.task.table.in-memory"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("loop.task.table.in-memory")
                .hasMessageContaining("不做静默回退");
    }

    @Test
    @DisplayName("闭环门面 端口接入后能推进状态并读到轨迹")
    void facadeAdvancesAndReadsTrajectory() {
        LoopTaskTableRegistry taskTableRegistry = new LoopTaskTableRegistry();
        StubLoopTaskTable table = new StubLoopTaskTable();
        taskTableRegistry.registerDeploymentDefault("loop.task.table.jdbc", table, false, null);
        LoopGitPlatformRegistry gitRegistry = new LoopGitPlatformRegistry();
        gitRegistry.registerDeploymentDefault(
                "loop.git.platform.gitea", new StubGitPlatform(), false, null);
        LoopClosureFacade facade = new LoopClosureFacade(taskTableRegistry, gitRegistry);

        facade.advance("task-1", LoopRole.FIND, LoopState.TODO,
                failureEvidence(), new VersionBinding(null, null, null, null));

        assertThat(facade.currentState("task-1")).isNotNull();
        assertThat(facade.currentState("task-1").state()).isEqualTo(LoopState.TODO);
        assertThat(facade.trajectory("task-1")).hasSize(1);
    }

    @Test
    @DisplayName("闭环门面 任务表未接入时推进明确报错")
    void facadeFailsFastWhenTaskTableMissing() {
        LoopClosureFacade facade = new LoopClosureFacade(
                new LoopTaskTableRegistry(), new LoopGitPlatformRegistry());

        assertThatThrownBy(() -> facade.advance(
                "task-1", LoopRole.FIND, LoopState.TODO,
                failureEvidence(), new VersionBinding(null, null, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("闭环任务表端口未接入");
    }

    @Test
    @DisplayName("闭环门面 证据不齐时推进被拒且不产生状态记录")
    void facadeRejectsIncompleteEvidence() {
        LoopTaskTableRegistry taskTableRegistry = new LoopTaskTableRegistry();
        StubLoopTaskTable table = new StubLoopTaskTable();
        taskTableRegistry.registerDeploymentDefault("loop.task.table.jdbc", table, false, null);
        LoopGitPlatformRegistry gitRegistry = new LoopGitPlatformRegistry();
        gitRegistry.registerDeploymentDefault(
                "loop.git.platform.gitea", new StubGitPlatform(), false, null);
        LoopClosureFacade facade = new LoopClosureFacade(taskTableRegistry, gitRegistry);

        assertThatThrownBy(() -> facade.advance(
                "task-1", LoopRole.FIND, LoopState.TODO,
                EvidenceBundle.of("find-loop"), new VersionBinding(null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(table.trajectory("task-1"))
                .as("被拒绝的流转不产生任何状态记录")
                .isEmpty();
    }

    /**
     * 构造一份完整的失败取证 —— 满足 {@code TODO} 状态的准入清单。
     *
     * @return 失败取证证据包
     */
    private static EvidenceBundle failureEvidence() {
        EvidenceBundle bundle = EvidenceBundle.of("find-loop");
        for (String field : EvidenceRequirements.FAILURE_EVIDENCE) {
            bundle = bundle.with(field, "value-" + field);
        }
        return bundle;
    }

    // ---- 测试替身 ----------------------------------------------------------------

    /**
     * 任务表测试替身 —— 只实现追加与读取，不做持久化。
     */
    private static final class StubLoopTaskTable implements LoopTaskTablePort {

        /** 状态轨迹 —— 任务项标识 → 记录列表。 */
        private final Map<String, List<LoopStateRecord>> trajectories = new LinkedHashMap<>();

        /** 版本绑定 —— 任务项标识 → 绑定。 */
        private final Map<String, VersionBinding> bindings = new LinkedHashMap<>();

        @Override
        public void appendStateRecord(String taskId, LoopStateRecord record) {
            trajectories.computeIfAbsent(taskId, key -> new ArrayList<>()).add(record);
        }

        @Override
        public List<LoopStateRecord> trajectory(String taskId) {
            return List.copyOf(trajectories.getOrDefault(taskId, List.of()));
        }

        @Override
        public LoopStateRecord currentState(String taskId) {
            List<LoopStateRecord> records = trajectories.get(taskId);
            if (records == null || records.isEmpty()) {
                return null;
            }
            return records.get(records.size() - 1);
        }

        @Override
        public List<String> findTasks(LoopState state, LoopRole role) {
            List<String> matched = new ArrayList<>();
            trajectories.forEach((taskId, records) -> {
                LoopStateRecord current = currentState(taskId);
                if (current == null) {
                    return;
                }
                if ((state == null || state == current.state())
                        && (role == null || role == current.role())) {
                    matched.add(taskId);
                }
            });
            return matched;
        }

        @Override
        public void bindVersion(String taskId, VersionBinding binding) {
            bindings.put(taskId, binding);
        }

        @Override
        public VersionBinding versionBinding(String taskId) {
            return bindings.get(taskId);
        }

        @Override
        public PortCapability capability() {
            return PortCapability.of(PortCapability.DEGRADED, "false");
        }
    }

    /**
     * Git 平台测试替身 —— 提单与提交都返回固定标识。
     */
    private static final class StubGitPlatform implements GitPlatformPort {

        @Override
        public String openIssue(IssueRequest request) {
            return "issue-1";
        }

        @Override
        public String submitFix(FixSubmission submission) {
            return "mr-1";
        }

        @Override
        public String triggerBuild(String fixRef) {
            return "build-1";
        }

        @Override
        public PortCapability capability() {
            return PortCapability.of(PortCapability.DEGRADED, "false");
        }
    }
}

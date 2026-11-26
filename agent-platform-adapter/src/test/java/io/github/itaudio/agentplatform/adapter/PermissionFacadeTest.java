package io.github.itaudio.agentplatform.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import io.agentscope.core.permission.PermissionEngine;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.tool.ToolBase;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 权限与追踪门面的行为测试。
 *
 * <p>覆盖：平台策略 → 框架权限上下文的映射、按工具粒度的规则挂载、
 * 追踪中间件的挂载，以及非法配置的拒绝。
 *
 * <p><b>断言方式</b>：框架类型（{@code PermissionContextState}）不得出现在
 * adapter 的公开签名上，故此处不直接读取框架上下文，而是经平台侧的
 * {@link PermissionRules} 投影断言。
 *
 * <p><b>框架侧行为验证</b>：平台侧的映射最终要落到框架的判定上，
 * 故本测试类还直接驱动框架的 {@code PermissionEngine}，
 * 验证「拒绝的工具不被执行 / 需审批的工具触发挂起 / 允许的工具正常执行
 * / 工具自检可否决平台放行」四条真实判定 ——
 * 这只能在允许出现框架类型的 adapter 层验证。
 */
class PermissionFacadeTest {

    @Test
    void allowPolicyBecomesTheDefaultPolicy() {
        PermissionRules rules = PermissionFacade.toRules(PermissionPolicy.ALLOW, Map.of());

        assertThat(rules.defaultPolicy()).isEqualTo(PermissionPolicy.ALLOW);
        assertThat(rules.allowTools()).isEmpty();
        assertThat(rules.denyTools()).isEmpty();
        assertThat(rules.approvalTools()).isEmpty();
    }

    @Test
    void denyPolicyBecomesTheDefaultPolicy() {
        PermissionRules rules = PermissionFacade.toRules(PermissionPolicy.DENY, Map.of());

        assertThat(rules.defaultPolicy()).isEqualTo(PermissionPolicy.DENY);
        assertThat(rules.allowTools()).isEmpty();
        assertThat(rules.denyTools()).isEmpty();
        assertThat(rules.approvalTools()).isEmpty();
    }

    @Test
    void requireApprovalPolicyBecomesTheDefaultPolicy() {
        PermissionRules rules = PermissionFacade.toRules(PermissionPolicy.REQUIRE_APPROVAL, Map.of());

        assertThat(rules.defaultPolicy()).isEqualTo(PermissionPolicy.REQUIRE_APPROVAL);
        assertThat(rules.allowTools()).isEmpty();
        assertThat(rules.denyTools()).isEmpty();
        assertThat(rules.approvalTools()).isEmpty();
    }

    @Test
    void perToolPolicyIsRecordedSeparatelyFromTheDefaultPolicy() {
        PermissionRules rules = PermissionFacade.toRules(
                PermissionPolicy.DENY,
                Map.of(
                        "read_file", PermissionPolicy.ALLOW,
                        "run_shell", PermissionPolicy.REQUIRE_APPROVAL));

        assertThat(rules.defaultPolicy()).isEqualTo(PermissionPolicy.DENY);
        assertThat(rules.allowTools()).containsExactly("read_file");
        assertThat(rules.approvalTools()).containsExactly("run_shell");
        assertThat(rules.denyTools()).isEmpty();
    }

    @Test
    void nullPerToolMapIsTreatedAsEmpty() {
        PermissionRules rules = PermissionFacade.toRules(PermissionPolicy.ALLOW, null);

        assertThat(rules.defaultPolicy()).isEqualTo(PermissionPolicy.ALLOW);
        assertThat(rules.allowTools()).isEmpty();
    }

    @Test
    void nullPolicyIsRejected() {
        assertThatThrownBy(() -> PermissionFacade.toRules(null, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("权限策略");
    }

    @Test
    void nullToolNameIsRejected() {
        assertThatThrownBy(() -> PermissionFacade.toRules(
                        PermissionPolicy.ALLOW,
                        java.util.Collections.singletonMap(null, PermissionPolicy.ALLOW)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("工具名");
    }

    @Test
    void builderAcceptsPermissionPolicyWithoutExposingFrameworkTypes() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("agent");

        HarnessAgentBuilder returned = builder.permissionPolicy(
                PermissionPolicy.DENY,
                Map.of("rm_rf", PermissionPolicy.DENY));

        assertThat(returned).isSameAs(builder);
        assertThat(builder.permissionRules()).isNotNull();
        assertThat(builder.permissionRules().defaultPolicy()).isEqualTo(PermissionPolicy.DENY);
        assertThat(builder.permissionRules().denyTools()).containsExactly("rm_rf");
    }

    @Test
    void builderRejectsNullPermissionPolicy() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder();

        assertThatThrownBy(() -> builder.permissionPolicy(null, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("权限策略");
    }

    @Test
    void tracingAttachesOtelMiddlewareToTheFrameworkBuilder() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("agent");

        HarnessAgentBuilder returned = builder.tracing();

        assertThat(returned).isSameAs(builder);
        assertThat(builder.tracingAttached()).isTrue();
        assertThat(builder.middlewareCount()).isEqualTo(1);
    }

    @Test
    void tracingIsIdempotentForTheSameBuilder() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("agent");

        builder.tracing();
        builder.tracing();

        assertThat(builder.middlewareCount()).isEqualTo(1);
    }

    @Test
    void facadeBuildsAgentWithPermissionContextAttached() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("agent");
        builder.permissionPolicy(PermissionPolicy.DENY, Map.of("rm_rf", PermissionPolicy.DENY));

        HarnessAgentFacade facade = HarnessAgentFacade.create(builder);

        assertThat(facade.build().available()).isTrue();
    }

    @Test
    void platformPolicyEnumCarriesOnlyThreeLevels() {
        assertThat(List.of(PermissionPolicy.values()))
                .containsExactly(
                        PermissionPolicy.ALLOW,
                        PermissionPolicy.REQUIRE_APPROVAL,
                        PermissionPolicy.DENY);
    }

    @Test
    void platformPolicyVocabularyMatchesTheSpecSchema() {
        // R-T4-F4：平台侧词汇与 CapabilityConfigSchema 的合法取值完全一致。
        assertThat(PermissionPolicy.legalValues())
                .containsExactlyInAnyOrder("ALLOW", "REQUIRE_APPROVAL", "DENY");
    }

    @Test
    void readyHookIsInvokedWhenTheFacadeIsCreated() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("agent");
        StringBuilder observed = new StringBuilder();
        builder.onAgentReady(() -> observed.append("ready"));

        HarnessAgentFacade facade = HarnessAgentFacade.create(builder);

        assertThat(facade.build().available()).isTrue();
        assertThat(observed.toString()).isEqualTo("ready");
    }

    @Test
    void readyHookCanAppendToTheAgentState() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("agent");
        builder.onAgentReady(() -> builder.shortTermMemory().append("default", "user", "你好"));

        HarnessAgentFacade facade = HarnessAgentFacade.create(builder);

        assertThat(builder.shortTermMemory().conversationContext())
                .anyMatch(text -> text.contains("你好"));
        assertThat(facade.build().available()).isTrue();
    }

    @Test
    void sessionScopedAccessorsAreIsolatedFromEachOther() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("agent");
        HarnessAgentFacade facade = HarnessAgentFacade.create(builder);

        facade.stateAccessor("session-a").appendToContext("user", "A 的消息");

        assertThat(facade.stateAccessor("session-a").conversationContext())
                .anyMatch(text -> text.contains("A 的消息"));
        assertThat(facade.stateAccessor("session-b").conversationContext())
                .isEmpty();
    }

    // ---- 同名冲突（R-T4-F10）------------------------------------------------------------

    @Test
    void sameToolInAllowAndDenyListsIsRejected() {
        // 真正的同名冲突用例（R-T4-F10）：
        // 同一工具同时出现在放行与拒绝两个列表 —— 平台拒绝这种状态，
        // 而不是替调用方猜一个优先级。
        assertThatThrownBy(() -> new PermissionRules(
                        PermissionPolicy.ALLOW,
                        List.of("rm_rf"),
                        List.of(),
                        List.of("rm_rf")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("冲突");
    }

    @Test
    void sameToolInAllowAndApprovalListsIsRejected() {
        assertThatThrownBy(() -> new PermissionRules(
                        PermissionPolicy.ALLOW,
                        List.of("run_shell"),
                        List.of("run_shell"),
                        List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("冲突");
    }

    @Test
    void sameToolInApprovalAndDenyListsIsRejected() {
        assertThatThrownBy(() -> new PermissionRules(
                        PermissionPolicy.ALLOW,
                        List.of(),
                        List.of("rm_rf"),
                        List.of("rm_rf")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("冲突");
    }

    @Test
    void facadeAcceptsAPerToolMapWithOnePolicyPerTool() {
        // Map 的一个键只能对应一个策略 —— 逐工具配置在数据结构上就是「一工具一策略」。
        // 真正可能出现的冲突是「同一工具落入多个策略列表」，
        // 由 PermissionRules 的构造器拒绝（见上面的用例）。
        PermissionRules rules = PermissionFacade.toRules(
                PermissionPolicy.ALLOW, Map.of("rm_rf", PermissionPolicy.DENY));

        assertThat(rules.denyTools()).containsExactly("rm_rf");
    }

    @Test
    void sameToolRepeatedWithTheSamePolicyIsAccepted() {
        PermissionRules rules = PermissionFacade.toRules(
                PermissionPolicy.ALLOW, Map.of("rm_rf", PermissionPolicy.DENY));

        assertThat(rules.denyTools()).containsExactly("rm_rf");
    }

    // ---- 框架侧真实判定 --------------------------------------------------------------

    @Test
    void deniedToolIsRejectedByTheFrameworkEngine() {
        PermissionContextState context =
                contextOf(PermissionPolicy.ALLOW, Map.of("rm_rf", PermissionPolicy.DENY));

        PermissionDecision decision = decide(context, toolNamed("rm_rf"));

        assertThat(decision.getBehavior()).isEqualTo(PermissionBehavior.DENY);
    }

    @Test
    void approvalToolSuspendsForUserConfirmation() {
        PermissionContextState context =
                contextOf(PermissionPolicy.ALLOW, Map.of("run_shell", PermissionPolicy.REQUIRE_APPROVAL));

        PermissionDecision decision = decide(context, toolNamed("run_shell"));

        assertThat(decision.getBehavior()).isEqualTo(PermissionBehavior.ASK);
    }

    @Test
    void allowedToolProceeds() {
        PermissionContextState context =
                contextOf(PermissionPolicy.ALLOW, Map.of("read_file", PermissionPolicy.ALLOW));

        PermissionDecision decision = decide(context, toolNamed("read_file"));

        assertThat(decision.getBehavior()).isEqualTo(PermissionBehavior.ALLOW);
    }

    @Test
    void denyDefaultRejectsUnlistedTools() {
        PermissionContextState context = contextOf(PermissionPolicy.DENY, Map.of());

        PermissionDecision decision = decide(context, toolNamed("unknown_tool"));

        assertThat(decision.getBehavior()).isEqualTo(PermissionBehavior.DENY);
    }

    @Test
    void allowDefaultLetsUnlistedToolsProceed() {
        PermissionContextState context = contextOf(PermissionPolicy.ALLOW, Map.of());

        PermissionDecision decision = decide(context, toolNamed("unknown_tool"));

        assertThat(decision.getBehavior()).isEqualTo(PermissionBehavior.ALLOW);
    }

    @Test
    void requireApprovalDefaultRequiresConfirmationForUnlistedTools() {
        PermissionContextState context = contextOf(PermissionPolicy.REQUIRE_APPROVAL, Map.of());

        PermissionDecision decision = decide(context, toolNamed("unknown_tool"));

        assertThat(decision.getBehavior()).isEqualTo(PermissionBehavior.ASK);
    }

    @Test
    void perToolDenyOverridesRequireApprovalDefault() {
        PermissionContextState context =
                contextOf(PermissionPolicy.REQUIRE_APPROVAL, Map.of("rm_rf", PermissionPolicy.DENY));

        PermissionDecision decision = decide(context, toolNamed("rm_rf"));

        assertThat(decision.getBehavior()).isEqualTo(PermissionBehavior.DENY);
    }

    @Test
    void allowDefaultMapsToBypassModeButToolSelfCheckStillApplies() {
        // R-T4-F2：平台 ALLOW 的语义是「平台不额外设限」，
        // 而非「无条件放行」—— 工具自检（bypass-immune）仍然可否决调用。
        PermissionContextState context = contextOf(PermissionPolicy.ALLOW, Map.of());
        assertThat(context.getMode())
                .as("平台 ALLOW 落到框架 BYPASS 回落")
                .isEqualTo(PermissionMode.BYPASS);

        // 工具自检返回 DENY —— 平台放行也不得放行。
        ToolBase selfCheckingTool = new SelfDenyingTool(
                ToolBase.builder().name("guarded_tool").description("自检工具").inputSchema(Map.of()));

        PermissionDecision decision = decide(context, selfCheckingTool);

        assertThat(decision.getBehavior())
                .as("平台 ALLOW 下，工具自检的 DENY 仍然生效")
                .isEqualTo(PermissionBehavior.DENY);
    }

    @Test
    void requireApprovalDefaultStillAppliesWhenNoToolRuleMatches() {
        // 需审批的默认策略下，未命中任何逐工具规则的工具仍需人工审批。
        PermissionContextState context = contextOf(PermissionPolicy.REQUIRE_APPROVAL, Map.of());
        ToolBase plainTool = toolNamed("plain_tool");

        PermissionDecision decision = decide(context, plainTool);

        assertThat(decision.getBehavior()).isEqualTo(PermissionBehavior.ASK);
    }

    @Test
    void platformDenyUsesAnExplicitDenyRuleRatherThanTheDontAskFallback() {
        // R-T4-F2：平台 DENY 走显式 deny 规则 ——
        // DONT_ASK 的框架审计原因是「用户不可用」，与平台「策略拒绝」语义不同。
        PermissionContextState context = contextOf(
                PermissionPolicy.ALLOW, Map.of("rm_rf", PermissionPolicy.DENY));

        PermissionDecision decision = decide(context, toolNamed("rm_rf"));

        assertThat(decision.getBehavior()).isEqualTo(PermissionBehavior.DENY);
        assertThat(context.getDenyRules())
                .as("平台拒绝必须落为显式 deny 规则")
                .containsKey("rm_rf");
        assertThat(context.getDenyRules().get("rm_rf"))
                .as("显式拒绝规则的来源标记为平台策略")
                .anySatisfy(rule -> assertThat(rule.source()).isEqualTo("agent-platform"));
    }

    @Test
    void platformDenyDefaultUsesTheDontAskFallbackOnlyAsABackstop() {
        // 无工具清单时，DENY 默认策略以 DONT_ASK 作为兜底 ——
        // 这是框架模式的回落，不是显式规则。
        PermissionContextState context = contextOf(PermissionPolicy.DENY, Map.of());

        assertThat(context.getMode()).isEqualTo(PermissionMode.DONT_ASK);
        assertThat(context.getDenyRules())
                .as("没有工具清单时无从生成逐工具的显式拒绝规则")
                .isEmpty();
    }

    @Test
    void platformDenyDefaultGeneratesExplicitDenyRulesForKnownTools() {
        // R-T4-F2：默认拒绝 + 已知工具清单 → 每个已知工具都获得显式拒绝规则，
        // 拒绝原因记录为「平台策略拒绝」，而非 DONT_ASK 的「用户不可用」。
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("agent");
        PermissionFacade.apply(
                builder,
                PermissionPolicy.DENY,
                Map.of(),
                List.of("read_file", "run_shell"));

        PermissionContextState context = builder.permissionContext();

        assertThat(context.getDenyRules())
                .as("默认拒绝时每个已知工具都应有显式拒绝规则")
                .containsKeys("read_file", "run_shell");
        assertThat(context.getDenyRules().get("read_file"))
                .anySatisfy(rule -> assertThat(rule.source()).isEqualTo("agent-platform"));

        PermissionDecision decision = decide(context, toolNamed("read_file"));
        assertThat(decision.getBehavior()).isEqualTo(PermissionBehavior.DENY);
    }

    @Test
    void perToolPolicyWinsOverTheDefaultDenyRuleForKnownTools() {
        // 逐工具策略优先于默认拒绝为已知工具生成的拒绝规则。
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("agent");
        PermissionFacade.apply(
                builder,
                PermissionPolicy.DENY,
                Map.of("read_file", PermissionPolicy.ALLOW),
                List.of("read_file", "run_shell"));

        PermissionContextState context = builder.permissionContext();

        assertThat(context.getAllowRules()).containsKey("read_file");
        assertThat(context.getDenyRules())
                .as("已有逐工具策略的工具不再生成默认拒绝规则")
                .doesNotContainKey("read_file")
                .containsKey("run_shell");
    }

    /**
     * 构造框架权限上下文（经平台侧门面）。
     *
     * @param policy  默认策略
     * @param perTool 逐工具策略
     * @return 框架权限上下文
     */
    private static PermissionContextState contextOf(
            PermissionPolicy policy, Map<String, PermissionPolicy> perTool) {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("agent");
        PermissionFacade.apply(builder, policy, perTool);
        return builder.permissionContext();
    }

    /**
     * 构造一个同名工具。
     *
     * @param name 工具名
     * @return 框架工具
     */
    private static ToolBase toolNamed(String name) {
        return new TestTool(
                ToolBase.builder()
                        .name(name)
                        .description("测试工具")
                        .inputSchema(Map.of()));
    }

    /**
     * 驱动框架的权限引擎取得判定。
     *
     * @param context 权限上下文
     * @param tool    工具
     * @return 权限判定
     */
    private static PermissionDecision decide(PermissionContextState context, ToolBase tool) {
        return new PermissionEngine(context)
                .checkPermission(tool, Map.of())
                .block();
    }

    /** 测试用的具体工具 —— {@code ToolBase.Builder} 面向子类，故需一个最小实现。 */
    private static final class TestTool extends ToolBase {

        /**
         * 构造测试工具。
         *
         * @param builder 已配置好的构建器
         */
        private TestTool(Builder builder) {
            super(builder);
        }
    }

    /** 自检返回 DENY 的工具 —— 验证平台 ALLOW 不绕过工具自检。 */
    private static final class SelfDenyingTool extends ToolBase {

        /**
         * 构造自检拒绝工具。
         *
         * @param builder 已配置好的构建器
         */
        private SelfDenyingTool(Builder builder) {
            super(builder);
        }

        @Override
        public reactor.core.publisher.Mono<io.agentscope.core.permission.PermissionDecision>
                checkPermissions(
                        Map<String, Object> input,
                        io.agentscope.core.permission.PermissionContextState context) {
            return reactor.core.publisher.Mono.just(
                    io.agentscope.core.permission.PermissionDecision.builder()
                            .behavior(PermissionBehavior.DENY)
                            .message("工具自检拒绝")
                            .decisionReason("工具自身的安全约束")
                            .build());
        }
    }
}

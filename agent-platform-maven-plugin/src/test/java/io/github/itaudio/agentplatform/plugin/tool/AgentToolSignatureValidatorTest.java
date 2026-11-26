package io.github.itaudio.agentplatform.plugin.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 工具方法签名与参数定义的校验测试。
 *
 * <p>覆盖 {@code agent:validate} 的第三类非法输入：工具方法签名与参数定义不满足调用契约。
 */
class AgentToolSignatureValidatorTest {

    /** 合法工具类 —— 每个方法都满足契约。 */
    static class ValidTools {
        @AgentTool(description = "按标识查询订单")
        public String queryOrder(
                @Parameter(name = "orderId", type = ParameterTypes.STRING) String orderId,
                @Parameter(name = "verbose", type = ParameterTypes.BOOLEAN, required = false)
                boolean verbose) {
            return orderId + verbose;
        }
    }

    /** 缺少参数定义 —— 参数未标注 {@code @Parameter}。 */
    static class MissingParameterDefinition {
        @AgentTool
        public String broken(String orderId) {
            return orderId;
        }
    }

    /** 参数类型非法 —— 落在允许集合之外。 */
    static class IllegalParameterType {
        @AgentTool
        public String broken(
                @Parameter(name = "payload", type = "java.io.InputStream") java.io.InputStream payload) {
            return String.valueOf(payload);
        }
    }

    /** 参数名与 Java 形参类型不符。 */
    static class MismatchedParameterType {
        @AgentTool
        public String broken(
                @Parameter(name = "count", type = ParameterTypes.STRING) int count) {
            return String.valueOf(count);
        }
    }

    /** 参数名重复。 */
    static class DuplicateParameterName {
        @AgentTool
        public String broken(
                @Parameter(name = "id", type = ParameterTypes.STRING) String first,
                @Parameter(name = "id", type = ParameterTypes.STRING) String second) {
            return first + second;
        }
    }

    /** 非 public 方法。 */
    static class NonPublicTool {
        @AgentTool
        String broken(@Parameter(name = "id", type = ParameterTypes.STRING) String id) {
            return id;
        }
    }

    /** static 方法。 */
    static class StaticTool {
        @AgentTool
        public static String broken(@Parameter(name = "id", type = ParameterTypes.STRING) String id) {
            return id;
        }
    }

    /** 工具标识重复。 */
    static class DuplicateToolId {
        @AgentTool("same")
        public String first(@Parameter(name = "a", type = ParameterTypes.STRING) String a) {
            return a;
        }

        @AgentTool("same")
        public String second(@Parameter(name = "b", type = ParameterTypes.STRING) String b) {
            return b;
        }
    }

    /** 没有任何工具方法。 */
    static class NoToolMethod {
        public String helper() {
            return "not a tool";
        }
    }

    @Test
    @DisplayName("满足契约的工具类零违规")
    void aValidToolClassHasNoViolations() {
        List<ToolViolation> violations = AgentToolSignatureValidator.validate(ValidTools.class);

        assertThat(violations).isEmpty();
    }

    @Test
    @DisplayName("缺少参数定义时违规并指明方法与参数序号")
    void missingParameterDefinitionIsRejected() {
        List<ToolViolation> violations =
                AgentToolSignatureValidator.validate(MissingParameterDefinition.class);

        assertThat(violations).isNotEmpty();
        assertThat(violations.get(0).className())
                .isEqualTo(MissingParameterDefinition.class.getName());
        assertThat(violations.get(0).methodName()).isEqualTo("broken");
        assertThat(violations.get(0).message())
                .as("错误必须指出缺少参数定义")
                .contains("缺少参数定义")
                .contains("第 1 个参数");
    }

    @Test
    @DisplayName("参数类型非法时违规并列出允许取值")
    void illegalParameterTypeIsRejected() {
        List<ToolViolation> violations =
                AgentToolSignatureValidator.validate(IllegalParameterType.class);

        assertThat(violations).isNotEmpty();
        assertThat(violations.get(0).message())
                .as("错误必须指出非法类型并列出允许集合")
                .contains("参数类型非法")
                .contains("java.io.InputStream")
                .contains("string");
    }

    @Test
    @DisplayName("参数声明类型与 Java 形参类型不符时违规")
    void mismatchedParameterTypeIsRejected() {
        List<ToolViolation> violations =
                AgentToolSignatureValidator.validate(MismatchedParameterType.class);

        assertThat(violations).isNotEmpty();
        assertThat(violations.get(0).message())
                .as("错误必须指出声明类型与实际类型不符")
                .contains("string")
                .contains("int");
    }

    @Test
    @DisplayName("参数名重复时违规")
    void duplicateParameterNameIsRejected() {
        List<ToolViolation> violations =
                AgentToolSignatureValidator.validate(DuplicateParameterName.class);

        assertThat(violations).isNotEmpty();
        assertThat(violations.get(0).message()).contains("参数名重复").contains("id");
    }

    @Test
    @DisplayName("非 public 的工具方法被拒绝")
    void nonPublicToolMethodIsRejected() {
        List<ToolViolation> violations =
                AgentToolSignatureValidator.validate(NonPublicTool.class);

        assertThat(violations).isNotEmpty();
        assertThat(violations.get(0).message()).contains("public");
    }

    @Test
    @DisplayName("static 的工具方法被拒绝")
    void staticToolMethodIsRejected() {
        List<ToolViolation> violations =
                AgentToolSignatureValidator.validate(StaticTool.class);

        assertThat(violations).isNotEmpty();
        assertThat(violations.get(0).message()).contains("static");
    }

    @Test
    @DisplayName("工具标识重复时违规")
    void duplicateToolIdIsRejected() {
        List<ToolViolation> violations =
                AgentToolSignatureValidator.validate(DuplicateToolId.class);

        assertThat(violations).isNotEmpty();
        assertThat(violations).anySatisfy(violation ->
                assertThat(violation.message()).contains("工具标识重复").contains("same"));
    }

    @Test
    @DisplayName("没有任何工具方法的类被拒绝")
    void classWithoutToolMethodsIsRejected() {
        List<ToolViolation> violations =
                AgentToolSignatureValidator.validate(NoToolMethod.class);

        assertThat(violations).isNotEmpty();
        assertThat(violations.get(0).message()).contains("@AgentTool");
    }

    @Test
    @DisplayName("违规项描述携带「工具类#方法」前缀，可直接定位")
    void violationDescriptionIsLocatable() {
        List<ToolViolation> violations =
                AgentToolSignatureValidator.validate(MissingParameterDefinition.class);

        String description = violations.get(0).describe();
        assertThat(description)
                .contains(MissingParameterDefinition.class.getName())
                .contains("#broken");
    }

    @Test
    @DisplayName("参数类型允许集合是唯一来源（文档与校验器不会漂移）")
    void parameterTypeAllowListIsTheSingleSource() {
        assertThat(ParameterTypes.ALLOWED)
                .containsExactlyInAnyOrder("string", "integer", "number", "boolean", "object", "array");
        assertThat(ParameterTypes.isAllowed("string")).isTrue();
        assertThat(ParameterTypes.isAllowed("String")).isFalse();
        assertThat(ParameterTypes.isAllowed(null)).isFalse();
    }
}

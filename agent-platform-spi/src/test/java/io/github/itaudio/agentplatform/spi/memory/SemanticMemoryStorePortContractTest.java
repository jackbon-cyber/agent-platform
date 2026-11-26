package io.github.itaudio.agentplatform.spi.memory;

import static io.github.itaudio.agentplatform.spi.memory.MemoryContractSignatures.assertNoScopeParameters;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 语义记忆端口的契约级守护。
 *
 * <p><b>为什么在 SPI 层守护，而不在 adapter 层</b>：
 * 契约的形状（有没有作用域参数、有没有能力声明）
 * 是<b>定义</b>在 SPI 的 —— 它的守护就必须在 SPI，
 * 否则等契约被改坏，adapter 层的实现还来不及反应。
 */
class SemanticMemoryStorePortContractTest {

    /**
     * 语义记忆端口<b>不得</b>接受作用域过滤参数（R-T5-1）。
     *
     * <p><b>为什么这条不能靠约定</b>：
     * 总有人会为了「方便多主体查询」给语义记忆加一个 {@code ownerKey} 参数 ——
     * 而那正是 spec 明令禁止的口子（过滤责任不得依赖调用方自觉）。
     * 把它变成自动化守护，就不必依赖每个人的记性。
     */
    @Test
    @DisplayName("语义记忆端口的签名上不存在作用域过滤参数")
    void semanticMemoryPortMustNotExposeScopeFilterParameters() {
        assertNoScopeParameters(SemanticMemoryStorePort.class);
    }

    /**
     * 作用域参数不得经<b>继承</b>绕道进入语义记忆端口。
     *
     * <p><b>为什么这条断言不重复上一条</b>：
     * {@code assertNoScopeParameters} 遍历的是 {@code getDeclaredMethods()} ——
     * 它只看本接口<b>直接声明</b>的方法，看不到继承来的。
     * 若哪天有人给 {@code LongTermStore} 加一个带 {@code ownerKey} 的方法，
     * 上一条断言<b>不会报警</b>（因为那不是语义记忆端口自己声明的），
     * 而语义记忆端口却实实在在继承了那个口子。
     * 这条断言把继承链一并纳入检查。
     */
    @Test
    @DisplayName("语义记忆端口继承而来的方法同样不得接收作用域参数")
    void inheritedMethodsMustNotExposeScopeFilterParameters() {
        for (Method method : SemanticMemoryStorePort.class.getMethods()) {
            if (method.getDeclaringClass() == Object.class) {
                continue;
            }
            for (java.lang.reflect.Parameter parameter : method.getParameters()) {
                assertThat(parameter.getType())
                        .as("%s.%s 的参数不得是作用域类型",
                                method.getDeclaringClass().getSimpleName(), method.getName())
                        .isNotEqualTo(MemoryScope.class);
                assertThat(MemoryContractSignatures.scopeParameterNames())
                        .as("%s.%s 的参数名 %s 表明它在接收作用域过滤参数 —— "
                                        + "过滤责任必须由存储层承担，不得交给调用方",
                                method.getDeclaringClass().getSimpleName(),
                                method.getName(),
                                parameter.getName())
                        .doesNotContain(parameter.getName().toLowerCase(java.util.Locale.ROOT));
            }
        }
    }

    /**
     * 语义记忆端口必须声明能力维度 —— 这是它与通用长期记忆的唯一区别。
     *
     * <p><b>为什么这条是硬要求</b>：
     * 语义记忆以嵌入向量为索引，维度不匹配会让写进去的向量<b>检索不到</b>，
     * 且这个错误<b>不会在写入时暴露</b> ——
     * 只会在检索时表现为「查出来全是噪声」。
     * 装配期必须能读到维度声明，才谈得上「装配期失败」。
     */
    @Test
    @DisplayName("语义记忆端口声明了能力维度方法")
    void semanticMemoryPortDeclaresCapability() throws NoSuchMethodException {
        Method capability = SemanticMemoryStorePort.class.getMethod("capability");

        assertThat(Modifier.isPublic(capability.getModifiers()))
                .as("能力维度方法必须可被装配期调用")
                .isTrue();
        assertThat(capability.getReturnType())
                .as("能力维度必须以端口类型表达 —— 不得出现技术栈类型")
                .isEqualTo(io.github.itaudio.agentplatform.spi.port.PortCapability.class);
    }

    /**
     * 语义记忆端口必须<b>继承</b>通用长期记忆的存取契约。
     *
     * <p><b>为什么这条要显式断言</b>：
     * 语义记忆与通用长期记忆的存取语义完全一致。
     * 若某天有人把 {@code SemanticMemoryStorePort} 改成不继承 {@code LongTermStore}
     * 的独立接口，平台上就会出现<b>两套记忆存取心智</b> ——
     * 那正是 design D5 要避免的「两套契约」。
     * 继承关系是「一套心智」的<b>结构保证</b>，值得一条断言守着。
     */
    @Test
    @DisplayName("语义记忆端口继承通用长期记忆的存取契约 —— 不另起一套并行契约")
    void semanticMemoryPortInheritsTheGenericLongTermContract() {
        assertThat(LongTermStore.class)
                .as("语义记忆必须复用通用长期记忆的存取契约 —— 否则平台会出现两套记忆存取心智")
                .isAssignableFrom(SemanticMemoryStorePort.class);
    }

    /**
     * 语义记忆端口必须沿用既有的端口标识命名口径。
     *
     * <p><b>为什么这条有意义</b>：
     * 端口标识是装配期选择实现时用的<b>稳定名字</b> ——
     * 它出现在配置里、出现在降级快照里、出现在指标标签里。
     * 标识一旦漂移，配置与运行期就对不上号了。
     */
    @Test
    @DisplayName("语义记忆端口有稳定的端口标识")
    void semanticMemoryPortHasAStablePortId() {
        assertThat(SemanticMemoryStorePort.PORT_ID)
                .as("端口标识不可为空白")
                .isNotBlank();
        assertThat(SemanticMemoryStorePort.PORT_ID)
                .as("端口标识须为小写点分命名")
                .matches("[a-z][a-z0-9]*(\\.[a-z][a-z0-9]*)+");
    }

    /**
     * 能力维度的键名不得与既有端口的键名冲突。
     *
     * <p><b>为什么这条有意义</b>：
     * 能力维度是<b>跨端口共享</b>的键值对 ——
     * 若两个端口用同一个键名表达不同含义，
     * 装配期比对时就可能拿 A 端口的声明去满足 B 端口的要求。
     */
    @Test
    @DisplayName("语义记忆端口的能力键名不与既有端口的通用键名冲突")
    void capabilityKeysDoNotCollideWithGenericPortKeys() {
        assertThat(SemanticMemoryStorePort.DEGRADED)
                .as("降级键名须与端口契约的既有口径一致")
                .isEqualTo(io.github.itaudio.agentplatform.spi.port.PortCapability.DEGRADED);
    }

    /**
     * 权重非法时被拒绝。
     *
     * @param weight 权重
     */
    @Test
    @DisplayName("语义记忆写入的权重取值区间受约束")
    void weightIsConstrainedToUnitInterval() {
        assertThatThrownBy(() -> new MemoryRecord(
                "id", "tenant", "owner", "内容", 1.5d, java.time.Instant.EPOCH))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MemoryRecord(
                "id", "tenant", "owner", "内容", -0.1d, java.time.Instant.EPOCH))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

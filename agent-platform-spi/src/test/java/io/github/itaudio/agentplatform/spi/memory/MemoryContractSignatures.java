package io.github.itaudio.agentplatform.spi.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Set;

/**
 * 记忆契约的签名守护工具。
 *
 * <p><b>为什么要有它</b>：R-T5-1 要求「契约签名不接收作用域参数」。
 * 这条要求若只靠代码评审执行，迟早会有人为了「方便多主体查询」
 * 给 {@code search} 加一个 {@code ownerKey} 参数 ——
 * 而那正是 spec 明令禁止的口子（过滤责任不得依赖调用方自觉）。
 * 把它变成自动化守护，就不必依赖每个人的记性。
 *
 * <p><b>判据</b>：
 * <ul>
 *   <li>参数类型不得是 {@link MemoryScope}；</li>
 *   <li>参数名不得是 {@code tenantId} / {@code ownerKey} / {@code scope}
 *       （编译期保留了参数名 —— pom 中 {@code maven.compiler.parameters=true}）。</li>
 * </ul>
 *
 * <p><b>为什么不禁一切 {@link String} 参数</b>：{@code find(String id)}、
 * {@code append(String content)} 里的字符串是标识与内容，不是作用域。
 * 按类型一刀切会误伤，把「禁止作用域参数」变成「禁止字符串参数」，
 * 守护就失去了意义。
 */
final class MemoryContractSignatures {

    /** 视作「作用域过滤参数」的参数名。 */
    private static final Set<String> SCOPE_PARAMETER_NAMES =
            Set.of("tenantId", "ownerkey", "scope", "memoryscope", "owners");

    private MemoryContractSignatures() {
    }

    /**
     * 视作「作用域过滤参数」的参数名集合。
     *
     * <p><b>为什么暴露出来</b>：
     * {@link #assertNoScopeParameters(Class)} 只检查<b>直接声明</b>的方法，
     * 看不到继承来的 ——
     * 而继承同样是「这个接口的签名」的一部分。
     * 继承链的检查需要复用同一份判据，
     * 否则两处各写一份名单，名单漂移就等于守护失效。
     *
     * @return 参数名集合（全小写）
     */
    static Set<String> scopeParameterNames() {
        return SCOPE_PARAMETER_NAMES;
    }

    /**
     * 断言契约的任一方法都不接受作用域过滤参数。
     *
     * @param contract 待检查的契约类型
     */
    static void assertNoScopeParameters(Class<?> contract) {
        for (Method method : contract.getDeclaredMethods()) {
            for (Parameter parameter : method.getParameters()) {
                assertThat(parameter.getType())
                        .as("%s.%s 的参数不得是作用域类型", contract.getSimpleName(), method.getName())
                        .isNotEqualTo(MemoryScope.class);
                assertThat(SCOPE_PARAMETER_NAMES)
                        .as("%s.%s 的参数名 %s 表明它在接收作用域过滤参数 —— "
                                        + "过滤责任必须由存储层承担，不得交给调用方",
                                contract.getSimpleName(),
                                method.getName(),
                                parameter.getName())
                        .doesNotContain(parameter.getName().toLowerCase(java.util.Locale.ROOT));
            }
        }
    }
}

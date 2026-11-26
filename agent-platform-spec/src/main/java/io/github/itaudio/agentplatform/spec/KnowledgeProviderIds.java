package io.github.itaudio.agentplatform.spec;

import java.util.Set;

/**
 * 内置知识检索后端的<b>标识契约</b> —— 标识的<b>唯一来源</b>。
 *
 * <p><b>为什么标识要放在 spec 层</b>：后端标识同时出现在三处：
 * <ol>
 *   <li>能力配置 {@code rag.generic.provider} 的枚举取值（spec 层）；</li>
 *   <li>平台侧的后端注册表（core 层）；</li>
 *   <li>后端实现的 {@code id()}（adapter 层）。</li>
 * </ol>
 * 若三处各写一份字面量，就可能出现「配置写的是 {@code HTTP_RETRIEVAL}，
 * 后端注册的是 {@code http-retrieval}」这类<b>必然匹配不上</b>的漂移 ——
 * 装配期 100% 失败，而错误信息还会指向「后端不可用」，把人引向错误方向。
 *
 * <p><b>为什么不是 spi 层</b>：模块依赖方向是 {@code spec ← spi ← core}，
 * spi 依赖 spec —— 因此放在 spec 才能被 spi / core / adapter 共同引用。
 *
 * <p>本类把标识收敛为一份常量表，schema / core / adapter 都引用它 ——
 * 三处不可能再对不上。守护见
 * {@code ReadmeConsistencyTest#ragProviderEnumValuesMustMatchTheBackendIdContract}。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class KnowledgeProviderIds {

    /** 外部检索服务（HTTP 形态）—— 平台内置后端之一。 */
    public static final String HTTP_RETRIEVAL = "http-retrieval";

    /** 本地词形检索 —— 平台内置后端之一。 */
    public static final String LOCAL_LEXICAL = "local-lexical";

    /** 内存态参考实现 —— 契约语义的承载者。 */
    public static final String IN_MEMORY = "in-memory";

    /** 未指定 —— 沿用装配期注入的默认后端。 */
    public static final String DEFAULT = "default";

    /**
     * 全部内置后端标识。
     *
     * <p>与 {@link CapabilityConfigSchema} 中 {@code rag.generic.provider}
     * 的枚举取值<b>同源</b> —— 守护测试断言两者逐字相等。
     */
    public static final Set<String> ALL = Set.of(HTTP_RETRIEVAL, LOCAL_LEXICAL, IN_MEMORY, DEFAULT);

    private KnowledgeProviderIds() {
    }
}

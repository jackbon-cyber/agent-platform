package io.github.itaudio.agentplatform.plugin.tool;

/**
 * 业务工具方法的声明注解。
 *
 * <p><b>它定义「工具方法签名与参数定义」这条调用契约</b>：
 * 一个业务工具方法要成为可调用的工具，必须满足：
 * <ol>
 *   <li>标注了本注解；</li>
 *   <li>方法为 {@code public}；</li>
 *   <li>所有参数都标注了 {@link Parameter}；</li>
 *   <li>每个参数声明了合法的参数类型；</li>
 *   <li>方法不得声明为 {@code static}（工具实例由平台创建）。</li>
 * </ol>
 *
 * <p><b>为什么用注解而不是约定</b>：
 * 「工具方法签名满足调用契约」是 SHALL 条款，
 * 必须能被<b>自动化</b>判定。约定式（按命名约定）无法给出「哪个工具类、哪个方法」的错误；
 * 注解式则可以在打包期逐方法检查并精确报错。
 *
 * <p><b>本注解位于插件模块</b> —— 它是「打包期校验的契约」，
 * 由业务工程通过 {@code agent-platform-maven-plugin} 依赖获得。
 * 它<b>不</b>进入运行时装配路径：运行时通过
 * {@code agent-platform-core} 的能力装配注册工具，
 * 注解只服务于打包期的前置校验。
 */
@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
@java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
public @interface AgentTool {

    /**
     * 工具标识。
     *
     * <p>缺省时取方法名。显式声明时必须与智能体定义文件里
     * {@code tools[].id} 中的某个标识一致 —— 否则工具在运行期永远不会被调用。
     *
     * @return 工具标识；缺省为空字符串，表示取方法名
     */
    String value() default "";

    /**
     * 工具描述。
     *
     * <p>缺省时取方法的 javadoc 首句（若编译器保留了它）。
     * 描述为空不构成校验失败 —— 它影响模型侧的可读性，不影响调用契约。
     *
     * @return 工具描述
     */
    String description() default "";
}

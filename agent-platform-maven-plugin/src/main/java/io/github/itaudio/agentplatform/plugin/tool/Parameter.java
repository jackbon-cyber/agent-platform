package io.github.itaudio.agentplatform.plugin.tool;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 工具方法参数的声明注解。
 *
 * <p>工具方法的<b>每一个</b>参数都必须标注本注解并给出参数名与参数类型 ——
 * 缺标注或缺类型即构成「参数定义非法」，打包期终止。
 *
 * <p><b>为什么参数名要显式声明</b>：
 * 工具调用是模型按<b>参数名</b>发起的（JSON 参数对象的键）。
 * 若参数名只存在于字节码（未开启 {@code -parameters}），
 * 平台在运行期无法知道「这个位置参数叫什么」——
 * 于是模型永远传不对参数。故参数名必须由业务方显式声明，
 * 且与定义文件里的参数定义一致。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface Parameter {

    /**
     * 参数名 —— 模型调用时 JSON 参数对象的键。
     *
     * @return 参数名；不得为空
     */
    String name();

    /**
     * 参数类型。
     *
     * <p>取值见 {@link ParameterTypes} 中的常量。类型名必须落在允许集合内 ——
     * 超出集合的取值在打包期即被拒绝。
     *
     * @return 参数类型名
     */
    String type();

    /**
     * 参数说明。
     *
     * @return 参数说明
     */
    String description() default "";

    /**
     * 是否必填。
     *
     * @return 必填时为 {@code true}
     */
    boolean required() default true;
}

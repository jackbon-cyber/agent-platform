package io.github.itaudio.agentplatform.plugin.tool;

import java.util.List;
import java.util.Set;

/**
 * 工具参数的合法类型集合。
 *
 * <p><b>为什么限定参数类型</b>：
 * 工具参数最终要被序列化成 JSON 传给模型，再由模型生成的 JSON 反序列化成方法实参。
 * 类型若超出可表达集合（如 {@code java.io.InputStream}、任意 POJO），
 * 就会出现「模型无法生成合法取值」或「反序列化结果不可预测」的问题。
 * 因此参数类型必须落在本集合内 —— 越界在<b>打包期</b>即被拒绝，而不是等到运行期。
 *
 * <p>本集合是<b>唯一来源</b>：注解的 {@code type()} 取值、校验器的判定、
 * 文档的类型表，三者共用它，不可能出现「文档说支持、校验器拒绝」的漂移。
 */
public final class ParameterTypes {

    /** 字符串。 */
    public static final String STRING = "string";

    /** 整数。 */
    public static final String INTEGER = "integer";

    /** 数值。 */
    public static final String NUMBER = "number";

    /** 布尔。 */
    public static final String BOOLEAN = "boolean";

    /** 对象。 */
    public static final String OBJECT = "object";

    /** 数组。 */
    public static final String ARRAY = "array";

    /** 全部合法参数类型。 */
    public static final Set<String> ALLOWED = Set.of(
            STRING, INTEGER, NUMBER, BOOLEAN, OBJECT, ARRAY);

    /** 参数类型的展示顺序 —— 用于错误消息中列出允许集合。 */
    public static final List<String> ORDERED = List.of(
            STRING, INTEGER, NUMBER, BOOLEAN, OBJECT, ARRAY);

    private ParameterTypes() {
    }

    /**
     * 判断参数类型是否合法。
     *
     * @param type 参数类型名
     * @return 是否合法
     */
    public static boolean isAllowed(String type) {
        return type != null && ALLOWED.contains(type);
    }
}

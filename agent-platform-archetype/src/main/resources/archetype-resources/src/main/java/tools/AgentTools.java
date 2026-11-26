package ${packageName}.tools;

import io.github.itaudio.agentplatform.plugin.tool.AgentTool;
import io.github.itaudio.agentplatform.plugin.tool.Parameter;
import io.github.itaudio.agentplatform.plugin.tool.ParameterTypes;

/**
 * 业务工具类骨架 —— 把这里的方法改成你自己的业务工具。
 *
 * <p><b>工具方法的调用契约</b>（由 {@code mvn agent:validate} 在打包前逐方法校验）：
 * <ol>
 *   <li>方法必须标注 {@link AgentTool}；</li>
 *   <li>方法必须是 {@code public} 的<b>实例</b>方法（不能是 {@code static}）；</li>
 *   <li><b>每个参数都必须标注 {@link Parameter}</b>，并给出参数名与参数类型；</li>
 *   <li>参数类型必须落在 {@link ParameterTypes} 的允许集合内
 *       （string / integer / number / boolean / object / array）；</li>
 *   <li>{@link Parameter#name()} 在方法内唯一 —— 模型按参数名传参，重名会产生歧义；</li>
 *   <li>{@code @AgentTool} 的标识（缺省取方法名）必须与 {@code agent.yaml} 里
 *       {@code tools[].id} 的某个值一致 —— 否则这个工具在运行期永远不会被调用。</li>
 * </ol>
 *
 * <p><b>为什么参数名要显式写出来</b>：
 * 工具调用是模型按<b>参数名</b>发起的（JSON 参数对象的键）。
 * 若参数名只存在于字节码，平台在运行期无从知道「这个位置参数叫什么」。
 */
public class AgentTools {

    /**
     * 按订单标识查询订单。
     *
     * <p>这是一个示例工具 —— 请把它替换成你的真实业务工具。
     *
     * @param orderId 订单标识
     * @param verbose 是否返回详情字段
     * @return 查询结果
     */
    @AgentTool(description = "按订单标识查询订单")
    public String queryOrder(
            @Parameter(name = "orderId", type = ParameterTypes.STRING,
                    description = "订单标识") String orderId,
            @Parameter(name = "verbose", type = ParameterTypes.BOOLEAN,
                    description = "是否返回详情字段", required = false) boolean verbose) {
        if (orderId == null || orderId.isBlank()) {
            throw new IllegalArgumentException("订单标识不能为空");
        }
        return verbose
                ? "{\"orderId\":\"" + orderId + "\",\"status\":\"PAID\"}"
                : "{\"orderId\":\"" + orderId + "\"}";
    }
}

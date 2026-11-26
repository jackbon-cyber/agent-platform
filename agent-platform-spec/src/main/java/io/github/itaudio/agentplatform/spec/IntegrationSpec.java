package io.github.itaudio.agentplatform.spec;

import io.github.itaudio.agentplatform.spec.port.PortSelection;
import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.List;
import java.util.Map;

/**
 * 外部集成服务器声明。
 *
 * <p>描述智能体需要连接的外部集成（如 MCP 服务器）。允许声明多个集成。
 *
 * <p><b>端口选择段</b>：{@link #ports()} 是<b>可选</b>段落 ——
 * 它声明「这个集成用哪个端口实现」。未声明时为空列表，
 * 表示「按端口注册表的默认优先级链解析」。
 *
 * <p><b>为什么挂在集成声明上而不是智能体定义顶层</b>：
 * 端口选择是<b>集成级</b>的事实 —— 消息总线用哪个实现、
 * 检索层用哪个向量库，都是这个集成自己的选择。
 * 挂在顶层则会让「哪个集成用哪个实现」失去对应关系。
 */
public record IntegrationSpec(
        String id,
        String type,
        String endpoint,
        Boolean enabled,
        Map<String, Object> config,
        List<PortSelection> ports) {

    /**
     * 规范化构造：{@code enabled} 缺省视为启用，{@code config} 缺省视为空配置，
     * {@code ports} 缺省视为空列表。
     */
    @JsonCreator
    public IntegrationSpec {
        enabled = enabled == null ? Boolean.TRUE : enabled;
        config = config == null ? Map.of() : Map.copyOf(config);
        ports = ports == null ? List.of() : List.copyOf(ports);
    }

    /**
     * 兼容旧的五分量构造方式（未声明端口选择段）。
     *
     * <p><b>为什么要有这个重载</b>：本 record 是已发布的定义格式的一部分，
     * 既有调用方按五分量构造集成声明；新增分量若不提供重载，
     * 它们就得全部改一遍 —— 而那对「多支持一段端口选择」毫无必要。
     *
     * @param id       集成标识
     * @param type     集成类型，如 {@code mcp}
     * @param endpoint 端点地址
     * @param enabled  是否启用
     * @param config   差异化配置
     */
    public IntegrationSpec(
            String id,
            String type,
            String endpoint,
            Boolean enabled,
            Map<String, Object> config) {
        this(id, type, endpoint, enabled, config, List.of());
    }

    /**
     * 构造一个启用的集成声明。
     *
     * @param id 集成标识
     * @param type 集成类型，如 {@code mcp}
     * @param endpoint 端点地址
     * @param config 差异化配置
     * @return 集成声明
     */
    public static IntegrationSpec of(String id, String type, String endpoint, Map<String, Object> config) {
        return new IntegrationSpec(id, type, endpoint, Boolean.TRUE, config);
    }

    /**
     * 规范化：{@code enabled} 为 null 时视为启用，{@code config} 为 null 时视为空配置。
     *
     * @return 字段齐备的集成声明
     */
    public IntegrationSpec normalized() {
        return new IntegrationSpec(id, type, endpoint, enabled, config, ports);
    }
}

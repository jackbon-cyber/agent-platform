package io.github.itaudio.agentplatform.starter.port;

import io.github.itaudio.agentplatform.core.port.DefaultPortRegistry;
import io.github.itaudio.agentplatform.core.port.PortContractGate;
import io.github.itaudio.agentplatform.core.port.PortImplementationCatalog;
import io.github.itaudio.agentplatform.core.port.PortImplementationFactory;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import io.github.itaudio.agentplatform.spi.port.PortImplementationSupplier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * 端口装配自动配置 —— 把「部署配置」变成「可被解析选中的端口实现」。
 *
 * <p><b>它是「配置」与「实现」之间的唯一转换点</b>：
 * 配置说明「哪个端口用哪个实现、那个实现怎么连」，
 * 本类据此把实现清单里的候选实现装成<b>可延迟供给</b>的实例，
 * 登记进端口注册表，供装配期的端口解析器按四级优先级挑选。
 *
 * <p><b>为什么实例是「延迟供给」而不是「启动即构造」</b>：
 * 装配期会解析端口，但解析本身不需要实例。
 * 若启动就把 36 个实现全构造出来，平台启动就会去连数据库、连 broker ——
 * 那等于把「装配」变成「启动依赖检查」，
 * 而平台恰恰要求「依赖不可用时切到降级实现」而不是启动失败。
 * 实例在<b>真正被选中时</b>才构造，
 * 构造失败会被解析器记为降级事实并切到下一个候选。
 *
 * <p><b>为什么登记全部实现而不是只登记配置指定的那个</b>：
 * 降级链需要「下一个候选」存在 ——
 * 只登记配置指定的那个，实现一不可用就无处可退。
 * 全量登记 + 优先级排序，正是为了让解析器能在候选之间逐级下降。
 *
 * <p><b>必填参数校验的时机</b>：
 * 参数缺失<b>不在启动期报错</b> ——
 * 未被选中的实现缺参数完全无害（它只是这次不参与竞争）。
 * 真正被选中时缺参数才报错，而那时解析器会记为降级事实并继续往下找。
 */
@AutoConfiguration
public class PortAssemblyAutoConfiguration {

    /**
     * 端口装配配置 —— 从配置源显式解析而来。
     *
     * <p><b>为什么手工绑定而不用 {@code @ConfigurationProperties}</b>：
     * Spring Boot 的 JavaBean 绑定器<b>不处理 {@code Map<String, 复杂类型>} 组件</b> ——
     * 属性处理时泛型信息已丢失，绑定器会静默跳过这个属性。
     * 症状是「配置写了却完全没生效」，且没有任何提示指向「形状不对」。
     * 手工绑定把结构解析显式化，绑不出来时能立刻看出是哪一段没认出来。
     *
     * <p><b>为什么实现参数要从扁平属性源读，而不是从嵌套绑定结果读</b>：
     * {@code Binder} 把<b>带点的键</b>当成<b>嵌套路径</b> ——
     * {@code options.loop.task.table.jdbc.jdbc-url} 会被拆成
     * {@code options → loop → task → table → jdbc → jdbc-url} 五层嵌套。
     * 但「实现标识」本身就是<b>带点的字符串</b>（{@code loop.task.table.jdbc}），
     * 它的点<b>不是</b>路径分隔符。
     * 于是绑出来的「实现标识」变成 {@code loop}，
     * 参数也被埋进三层嵌套里 —— 实现拿不到 {@code jdbc-url}，
     * 供给失败后解析器降级到下一个候选。
     *
     * <p><b>症状为什么难定位</b>：
     * 整个过程<b>不报错</b>。绑定成功、解析成功、降级成功 ——
     * 只是「配置选了 JDBC，实际跑的是内存态」。
     * 因此必须让实现参数走<b>不解释点号</b>的通道。
     *
     * @param environment 配置环境
     * @return 端口装配配置
     */
    @Bean
    @ConditionalOnMissingBean
    public PortAssemblyProperties portAssemblyProperties(ConfigurableEnvironment environment) {
        Map<String, Object> raw = Binder.get(environment)
                .bind(PortAssemblyProperties.PREFIX, Bindable.of(Map.class))
                .orElseGet(Map::of);
        PortAssemblyProperties parsed = PortAssemblyProperties.from(raw);
        return parsed.withFlatOptions(environment);
    }

    /**
     * 端口注册表 —— 候选实现的唯一来源。
     *
     * <p><b>登记的是清单里的全部实现</b>：
     * 降级链依赖「下一个候选」存在，
     * 只登记配置指定的那个会让降级无处可退。
     *
     * <p><b>门禁是可选依赖</b>：
     * 契约门禁要读契约测试写下的登记文件，
     * 那份文件只在跑过契约测试后才存在。
     * 生产部署不该因为「没跑过契约测试」而启动失败 ——
     * 未启用门禁时装配照常进行。
     *
     * @param properties 端口装配配置
     * @param gate       契约测试门禁；未提供表示不启用
     * @return 端口注册表
     */
    @Bean
    @ConditionalOnMissingBean
    public DefaultPortRegistry portRegistry(
            PortAssemblyProperties properties,
            ObjectProvider<PortContractGate> gate) {
        DefaultPortRegistry registry = new DefaultPortRegistry(gate.getIfAvailable());
        for (PortImplementationSupplier supplier : suppliersOf(properties)) {
            registry.registerSupplier(supplier);
        }
        return registry;
    }

    /**
     * 构造全部实现的供给描述。
     *
     * <p><b>参数按实现标识分组</b>：
     * 同一端口可能有多个实现（Kafka 与 RocketMQ），
     * 它们的参数互不相干 —— 按实现分组才不会串味。
     *
     * @param properties 端口装配配置
     * @return 供给描述清单
     */
    private static List<PortImplementationSupplier> suppliersOf(PortAssemblyProperties properties) {
        Map<String, PortImplementationFactory> factories =
                PortImplementationCatalog.factories(scopeResolver());
        Map<String, List<String>> requiredParameters =
                PortImplementationCatalog.requiredParameters();

        List<PortImplementationSupplier> suppliers = new ArrayList<>();
        for (PortImplementationDescriptor descriptor : PortImplementationCatalog.descriptors()) {
            PortImplementationFactory factory = factories.get(descriptor.id());
            if (factory == null) {
                continue;
            }
            suppliers.add(new PortImplementationSupplier(
                    descriptor.portId(),
                    descriptor.id(),
                    descriptor.degradation(),
                    descriptor.priority(),
                    () -> factory.create(parametersOf(
                            properties, descriptor, requiredParameters))));
        }
        return suppliers;
    }

    /**
     * 取某实现的部署参数。
     *
     * <p><b>必填参数缺失时在这里抛异常</b>：
     * 该异常会被解析器捕获并记为降级事实，
     * 然后切到下一个候选实现 ——
     * 「配置漏了参数」因此表现为「这个实现不可用」，
     * 而不是「整个装配失败」。
     *
     * @param properties         端口装配配置
     * @param descriptor         实现描述
     * @param requiredParameters 必填参数清单
     * @return 参数映射
     */
    private static Map<String, String> parametersOf(
            PortAssemblyProperties properties,
            PortImplementationDescriptor descriptor,
            Map<String, List<String>> requiredParameters) {
        Map<String, String> configured = properties.parametersOf(
                descriptor.portId(), descriptor.id());

        List<String> missing = properties.missingParametersOf(
                descriptor.portId(), descriptor.id(),
                requiredParameters.getOrDefault(descriptor.id(), List.of()));
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "端口实现 " + descriptor.id() + " 缺少必填参数: " + String.join(", ", missing)
                            + "（该实现在当前环境不可用，解析器将降级到下一个候选实现）");
        }
        return configured;
    }

    /**
     * 构造作用域解析器 —— 记忆类实现需要它把读写绑定到当前租户。
     *
     * <p><b>为什么用固定租户</b>：
     * 单租户部署是平台的默认形态，
     * 而端口装配层拿不到运行期的租户上下文 ——
     * 真正的租户绑定由能力层的注册表完成。
     *
     * @return 作用域解析器
     */
    private static ScopeResolver scopeResolver() {
        return () -> new MemoryScope(
                io.github.itaudio.agentplatform.starter.AgentPlatformProperties.DEFAULT_TENANT_ID,
                "platform");
    }
}

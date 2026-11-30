package io.github.itaudio.agentplatform.loop;

import io.github.itaudio.agentplatform.core.capability.loop.LoopGitPlatformRegistry;
import io.github.itaudio.agentplatform.core.capability.loop.LoopTaskTableRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * 闭环层自动配置 —— 把闭环装配成平台级的可用能力。
 *
 * <p><b>为什么闭环需要一个自动配置</b>：
 * 闭环的两条端口都是<b>部署级</b>设施，
 * 而它们的绑定发生在<b>智能体装配期</b>（端口解析与绑定都在那一刻发生）——
 * 也就是说，闭环的实际接线时刻晚于容器启动。
 * 因此本自动配置<b>不能</b>在启动时就把端口实例抓在手里，
 * 它只能提供<b>装配期可写入的落点</b>与<b>按需取用的门面</b>。
 *
 * <p><b>为什么门面是「按需取用」而非「启动即固化」</b>：
 * 若门面在启动时就把任务表端口抓在手里，
 * 它抓到的必然是「还没装配」的空气 ——
 * 而症状会表现为「门面能创建，但一推进就报端口未接入」，
 * 离病因极远。按需取用让门面始终反映<b>当前真正生效</b>的实现。
 *
 * <p><b>为什么默认关闭</b>：
 * 闭环不是所有业务都需要的能力。
 * 默认关闭意味着「不写配置就不引入闭环的任何行为」，
 * 业务方想要闭环时显式开启 ——
 * 这比「默认开启但悄悄降级」要诚实得多。
 *
 * <p><b>全部 Bean 都带 {@link ConditionalOnMissingBean}</b>：
 * 业务工程自己定义了同名 Bean 时，平台的默认实现<b>让位</b>。
 */
@AutoConfiguration
@ConditionalOnProperty(
        prefix = "agent-platform.loop",
        name = "enabled",
        havingValue = "true")
public class LoopClosureAutoConfiguration {

    /**
     * 闭环装配校验器 —— 供装配入口在<b>装配期</b>核对两条端口是否真的接上了。
     *
     * <p><b>为什么校验器本身是 Bean</b>：
     * 校验发生在装配期，而装配由业务侧的装配入口触发 ——
     * 校验器若藏在门面内部，业务侧就无从在装配期主动调用它。
     * 把它提为 Bean，装配入口就能显式地「先校验再干活」。
     *
     * @param taskTableRegistry   任务表注册表；不可为 {@code null}
     * @param gitPlatformRegistry Git 平台注册表；不可为 {@code null}
     * @return 装配校验器
     */
    @Bean
    @ConditionalOnMissingBean
    public LoopAssemblyValidator loopAssemblyValidator(
            LoopTaskTableRegistry taskTableRegistry,
            LoopGitPlatformRegistry gitPlatformRegistry) {
        return new LoopAssemblyValidator(taskTableRegistry, gitPlatformRegistry);
    }

    /**
     * 闭环门面 —— 平台侧使用闭环能力的单一入口。
     *
     * @param taskTableRegistry   任务表注册表；不可为 {@code null}
     * @param gitPlatformRegistry Git 平台注册表；不可为 {@code null}
     * @return 闭环门面
     */
    @Bean
    @ConditionalOnMissingBean
    public LoopClosureFacade loopClosureFacade(
            LoopTaskTableRegistry taskTableRegistry,
            LoopGitPlatformRegistry gitPlatformRegistry) {
        return new LoopClosureFacade(taskTableRegistry, gitPlatformRegistry);
    }
}

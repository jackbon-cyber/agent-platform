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
 * 闭环的两条端口都是<b>部署级</b>设施 ——
 * 四条 Loop 是四个智能体，但共享<b>同一张</b>任务表。
 * 若按智能体装配，每个智能体各得一份，交接就不存在了。
 * 因此闭环的接线必须发生在<b>部署期</b>，
 * 而不是等某个智能体被装配时才顺带发生。
 *
 * <p><b>为什么门面与校验器是「按需取用」而非「启动即固化」</b>：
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
 * <p><b>为什么两个注册表由本类创建</b>：
 * 它们是闭环的<b>落点</b>，必须与「端口绑定阶段写入的对象」是同一个 ——
 * 否则绑定写进去的与门面读到的会是两个对象，
 * 症状是「配置选了 JDBC，闭环却报端口未接入」，且日志看不出任何异常。
 * 本类创建它们并暴露为 Bean，
 * 部署级绑定与闭环门面都经 Spring 拿到<b>同一实例</b>。
 */
@AutoConfiguration
@ConditionalOnProperty(
        prefix = "agent-platform.loop",
        name = "enabled",
        havingValue = "true")
public class LoopClosureAutoConfiguration {

    /**
     * 闭环任务表注册表 —— 端口绑定阶段的落点。
     *
     * @return 闭环任务表注册表
     */
    @Bean
    @ConditionalOnMissingBean
    public LoopTaskTableRegistry loopTaskTableRegistry() {
        return new LoopTaskTableRegistry();
    }

    /**
     * Git 平台注册表 —— 端口绑定阶段的落点。
     *
     * @return Git 平台注册表
     */
    @Bean
    @ConditionalOnMissingBean
    public LoopGitPlatformRegistry loopGitPlatformRegistry() {
        return new LoopGitPlatformRegistry();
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

    /**
     * 装配校验器 —— 核对两条闭环端口是否真的接上了。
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
}

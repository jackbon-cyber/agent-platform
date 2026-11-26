package io.github.itaudio.agentplatform.starter.example;

import io.github.itaudio.agentplatform.runtime.AgentRuntime;
import io.github.itaudio.agentplatform.runtime.session.SessionManager;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

/**
 * 最小示例工程的应用入口。
 *
 * <p><b>它是「最小示例工程引入 Starter 后可直接启动」的实体</b>：
 * 这个类里<b>没有任何</b>平台相关的 {@code @Bean}、没有装配代码 ——
 * 平台的一切都由 Starter 的自动配置提供。
 *
 * <p>对应测试 {@code MinimalExampleApplicationTest} 真实启动它并断言装配完成。
 */
@SpringBootApplication
public class MinimalExampleApplication {

    /**
     * 启动最小示例工程。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        new SpringApplicationBuilder(MinimalExampleApplication.class).run(args);
    }

    /**
     * 取得运行时装配入口 —— 业务代码唯一的入口。
     *
     * @param agentRuntime 运行时装配入口
     * @return 入口本身
     */
    public AgentRuntime agentRuntime(AgentRuntime agentRuntime) {
        return agentRuntime;
    }

    /**
     * 取得会话管理器 —— 业务代码唯一的会话入口。
     *
     * @param sessionManager 会话管理器
     * @return 管理器本身
     */
    public SessionManager sessionManager(SessionManager sessionManager) {
        return sessionManager;
    }
}

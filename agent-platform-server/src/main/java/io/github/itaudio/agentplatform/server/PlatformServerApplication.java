package io.github.itaudio.agentplatform.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 智能体平台服务端启动类。
 *
 * <p><b>治理面</b>：智能体注册中心、共享授权、会话生命周期、凭据托管与审计中心。
 *
 * <p><b>本期不引入数据库</b>：存储走进程内实现（经 SPI 抽象），
 * 便于后续替换为数据库实现而业务代码不变。
 */
@SpringBootApplication
public class PlatformServerApplication {

    /**
     * 启动平台服务。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(PlatformServerApplication.class, args);
    }
}

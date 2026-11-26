package io.github.itaudio.agentplatform.bi.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 智能问数示范应用入口。
 *
 * <p><b>为什么单独一个应用而不是塞进平台服务</b>：
 * 智能问数是<b>示范应用</b>，不是平台的一部分。
 * 它验证的是「平台能力 + 本体驱动的语义层」能组合出一个有业务价值的东西 ——
 * 而把它并进平台服务会让「演示应用」与「平台底座」在同一个进程里，
 * 评审时就分不清哪些代码是骨架、哪些是示例。
 *
 * <p><b>分层依赖</b>：本应用位于演示层，向下依赖平台的端口契约与实现，
 * 不反向依赖平台业务层 —— 平台不认识这个应用。
 */
@SpringBootApplication
public class BiApplication {

    /**
     * 应用入口。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(BiApplication.class, args);
    }
}

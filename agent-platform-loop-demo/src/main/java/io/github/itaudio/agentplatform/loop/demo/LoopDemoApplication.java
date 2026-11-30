package io.github.itaudio.agentplatform.loop.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 闭环验证用被测应用入口。
 *
 * <p><b>为什么单独一个应用而不是塞进平台服务</b>：
 * 闭环要验证的是「一条真实用例变红 → 自动提单 → 修复 → 复验 → 沉淀」，
 * 而被测对象必须是<b>可以放心改坏</b>的外部系统 ——
 * 把缺陷埋进平台服务，评审时就分不清哪些代码是骨架、哪些是故意的缺陷。
 * 所以它是一个独立的、最小的、可随时丢弃的应用。
 *
 * <p><b>为什么缺陷要真实存在于业务代码里</b>：
 * 若缺陷由开关控制，「修复」就只是把开关关掉 ——
 * 那样验证的是「开关能不能关」，不是「代码能不能被改对」。
 * 真实缺陷才能让复验有内容、让资产沉淀有意义。
 *
 * <p><b>分层依赖</b>：本应用位于应用层，不反向依赖平台业务层 ——
 * 平台不认识这个应用，它只是闭环的被测对象。
 */
@SpringBootApplication
public class LoopDemoApplication {

    /**
     * 应用入口。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(LoopDemoApplication.class, args);
    }
}

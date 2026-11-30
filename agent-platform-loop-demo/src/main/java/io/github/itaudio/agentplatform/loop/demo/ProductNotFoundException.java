package io.github.itaudio.agentplatform.loop.demo;

/**
 * 商品不存在异常 —— 被测应用的业务异常。
 *
 * <p><b>为什么单独一个异常类型</b>：
 * 「商品不存在」是<b>业务事实</b>（404），与「参数非法」（400）、
 * 「代码缺陷」（500）是三件不同的事 ——
 * 闭环的失败分类正是要区分这三类：
 * 把业务事实与代码缺陷混在一个异常里，分类就无从谈起。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public class ProductNotFoundException extends RuntimeException {

    /**
     * 以消息构造。
     *
     * @param message 错误消息；须可定位
     */
    public ProductNotFoundException(String message) {
        super(message);
    }
}

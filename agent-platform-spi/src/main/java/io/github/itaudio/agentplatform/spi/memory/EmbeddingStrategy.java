package io.github.itaudio.agentplatform.spi.memory;

/**
 * 嵌入策略 —— 把文本编码为固定维度的向量。
 *
 * <p><b>为什么是 SPI 契约（R-T5-2）</b>：向量化属于「平台与外部模型服务之间的接缝」，
 * 两种实现都可能：
 * <ul>
 *   <li>词形计数袋 —— 无外部依赖，只用于验证 SQL 与索引路径；</li>
 *   <li>真实嵌入模型（OpenAI / BGE 等）—— 需要外部模型服务。</li>
 * </ul>
 * 若把它定义在具体存储类里，接入真实嵌入模型就得改动存储实现；
 * 定义在 SPI 上，则任何存储实现都可<b>构造注入</b>自己需要的策略，
 * 契约、SQL 与调用方均不变。
 *
 * <p><b>零技术栈</b>：签名只用 JDK 类型（{@code String} → {@code float[]}），
 * 不出现任何模型 SDK / HTTP 客户端 / 向量库类型。
 *
 * <p><b>维度约定</b>：实现必须对任意输入返回<b>长度固定</b>的向量，
 * 且返回非 {@code null}；否则向量的维度不匹配会在写入时失败。
 */
public interface EmbeddingStrategy {

    /**
     * 把文本编码为向量。
     *
     * @param text 待编码的文本；不可为 {@code null}
     * @return 向量分量数组；长度固定且非 {@code null}
     * @throws IllegalArgumentException 文本为 {@code null} 时抛出
     */
    float[] embed(String text);

    /**
     * 返回向量维度。
     *
     * <p>存储实现用它来校验策略与表结构是否匹配 ——
     * 若策略产出 768 维而表列是 {@code vector(1536)}，
     * 应当在写入前就失败，而不是让数据库报一个难以定位的类型错误。
     *
     * @return 向量维度；必须为正整数
     */
    int dimensions();
}

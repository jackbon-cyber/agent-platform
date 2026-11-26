package io.github.itaudio.agentplatform.spi.knowledge;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;

/**
 * 知识检索端口 —— 第 10 层的<b>向量 / 结构化检索</b>可插拔边界。
 *
 * <p><b>与既有 {@link KnowledgeProvider} 的分工</b>（design D5）：
 * <ul>
 *   <li>{@code KnowledgeProvider} 是<b>业务级文档供给</b> ——
 *       上游是 HTTP 知识服务或本地词法实现，回答「这个知识库有哪些文档」；</li>
 *   <li>本端口是<b>向量 / 结构化检索</b>能力 ——
 *       底层是向量库或外部向量服务，回答「与这段话最相关的片段是哪几条」。</li>
 * </ul>
 * 二者不是同一抽象的两种叫法，因此<b>不合并、不重命名</b>。
 *
 * <p><b>技术栈可替换</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体向量库或检索服务客户端类型。
 * 换向量库只需换一个实现类，契约与调用方都不变。
 *
 * <p><b>向量维度是本端口的核心能力维度</b>：
 * 向量检索的实现必须声明其嵌入向量维度
 * （{@link PortCapability#VECTOR_DIMENSION}），
 * 装配期据此与智能体定义的要求比对 ——
 * 维度不匹配时在<b>装配期</b>失败，而不是等到运行期查出来的结果全是噪声。
 *
 * <p><b>降级实现必须存在</b>：
 * 向量服务不可用时平台仍须能继续服务，
 * 因此每个实现集必须提供一个不依赖向量服务的降级实现
 * （通常只支持 {@link RetrievalMode#KEYWORD}）。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface KnowledgeRetrieverPort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "knowledge.retriever";

    /** 能力维度键名 —— 声明本实现是否支持混合检索。 */
    String SUPPORTS_HYBRID = "supportsHybrid";

    /** 能力维度键名 —— 声明本实现是否支持结构化过滤检索。 */
    String SUPPORTS_FILTERED = "supportsFiltered";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p><b>为什么指向平台级常量而不是自己定义一个字面量</b>：
     * 降级快照与降级指标都是<b>跨端口</b>的 ——
     * 各端口自带一份字面量，键名迟早漂移，
     * 于是「这个实现是不是降级的」没有统一判据，
     * 装配期与运行期各认一套，降级事实就在快照里被漏记。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 按查询条件检索知识库。
     *
     * <p>实现必须：
     * <ul>
     *   <li>只返回属于该知识库的命中；</li>
     *   <li>返回条数<b>不超过</b> {@code topK}；</li>
     *   <li>每条命中携带<b>可溯源</b>的来源标识；</li>
     *   <li>命中按相关度<b>降序</b>返回。</li>
     * </ul>
     *
     * <p><b>不支持的模式怎么处理</b>：
     * 实现不得静默返回空列表 ——
     * 那与「检索到了但没有命中」无法区分，调用方无从决定是否降级。
     * 实现应当抛 {@link KnowledgeRetrieverException}，
     * 并在异常消息中指明<b>不支持的模式</b>，
     * 由调用方决定改用其他模式还是切换实现。
     *
     * @param query 检索查询；不可为 {@code null}
     * @return 命中的检索结果列表，按相关度降序；无命中时返回空列表
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws KnowledgeRetrieverException 检索失败或不支持该模式时抛出（错误须可定位）
     */
    List<RetrievalHit> retrieve(RetrievalQuery query);

    /**
     * 返回本实现声明的能力维度。
     *
     * <p><b>必须如实声明</b>：装配期拿到的就是这份声明。
     * 向量检索的实现必须声明 {@link PortCapability#VECTOR_DIMENSION}；
     * 降级实现（不依赖向量服务）不应声明该维度 ——
     * 谎报维度会让装配期的维度校验通过，却与运行期行为相反。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 知识检索端口的失败异常。
     *
     * <p><b>为什么是契约的一部分</b>：
     * 「哪些错误可以降级」只能靠异常类型判断 ——
     * 若异常类型是某个向量库的客户端异常，
     * 契约里就会出现技术栈类型，
     * 且调用方只能靠猜异常类型来判断能否降级。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class KnowledgeRetrieverException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明知识库、操作与原因）
         */
        public KnowledgeRetrieverException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public KnowledgeRetrieverException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

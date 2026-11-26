package io.github.itaudio.agentplatform.spi.knowledge;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;

/**
 * 知识索引端口 —— 第 10 层的<b>写入侧</b>可插拔边界。
 *
 * <p><b>为什么检索与索引要分成两个端口</b>：
 * 两者落在<b>不同的技术栈</b>上 ——
 * 检索常连外部向量服务（读多写少、可用性要求高），
 * 索引常连本地数据库或批量管道（写多、可离线）。
 * 若合成一个端口，部署侧就必须为「只需要读」的场景也引入写入侧的依赖，
 * 且两者的降级策略并不相同（检索不可用要降级，索引不可用可以排队重试）。
 *
 * <p><b>与 {@link KnowledgeRetrieverPort} 的能力必须互相校验</b>：
 * 写入时用的嵌入模型维度，必须与检索端声明的向量维度一致 ——
 * 不一致时，写进去的向量<b>检索不到</b>，
 * 且这个错误<b>不会在写入时暴露</b>，只会在检索时表现为「查出来全是噪声」。
 * 因此两个端口的维度能力由装配期比对，而不是靠使用者自己保证。
 *
 * <p><b>技术栈可替换</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体向量库、数据库或嵌入服务客户端类型。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface KnowledgeIndexerPort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "knowledge.indexer";

    /** 能力维度键名 —— 声明本实现是否支持增量索引。 */
    String SUPPORTS_INCREMENTAL = "supportsIncremental";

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
     * 索引一批文档。
     *
     * <p><b>实现必须</b>：
     * <ul>
     *   <li>对同一来源标识的重复摄取<b>更新</b>而非新增副本；</li>
     *   <li>每条被索引的文档产出<b>可溯源</b>的来源标识；</li>
     *   <li>使用与检索端<b>一致</b>的嵌入维度 ——
     *       实现应声明其嵌入维度供装配期比对。</li>
     * </ul>
     *
     * <p><b>为什么不允许「部分成功」静默发生</b>：
     * 批量摄取失败时，实现要么整批回滚，要么明确报告哪些文档失败 ——
     * 静默跳过会让「索引里有这条文档」变成不确定的事实，
     * 而业务方往往在很久以后才发现「某条知识查不到」。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param documents   待索引的文档；不可为空
     * @return 索引结果摘要（含成功条数与失败明细）；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws KnowledgeIndexerException 索引失败时抛出（错误须可定位）
     */
    IndexingResult index(String knowledgeId, List<KnowledgeDocument> documents);

    /**
     * 删除指定知识库中的来源标识。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param sourceIds   待删除的来源标识；不可为空
     * @return 实际删除的条数
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws KnowledgeIndexerException 删除失败时抛出
     */
    int delete(String knowledgeId, List<String> sourceIds);

    /**
     * 重建指定知识库的全部索引。
     *
     * <p><b>为什么重建是契约能力而非运维脚本</b>：
     * 换嵌入模型、换向量维度、修复损坏索引，
     * 这些操作都需要重建 ——
     * 若重建只在某个实现类的私有方法里，
     * 面向本端口编程的运维入口就无从触发它，
     * 而「重建」恰恰是最需要<b>不依赖具体实现</b>的操作。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @return 重建结果摘要
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws KnowledgeIndexerException 重建失败时抛出
     */
    IndexingResult rebuild(String knowledgeId);

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 知识索引端口的失败异常。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class KnowledgeIndexerException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明知识库、操作与原因）
         */
        public KnowledgeIndexerException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public KnowledgeIndexerException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

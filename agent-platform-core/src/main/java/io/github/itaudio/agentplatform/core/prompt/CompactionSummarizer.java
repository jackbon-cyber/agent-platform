package io.github.itaudio.agentplatform.core.prompt;

import java.util.List;

/**
 * 历史摘要生成接缝。
 *
 * <p>为什么用接缝而不是引擎内拼摘要：摘要质量依赖模型，
 * 引擎伪造本地拼接摘要会冒充模型结论。真正的摘要由部署方注入的实现产生；
 * 未注入时引擎只做省略类无损操作，绝不编造摘要文本。
 */
@FunctionalInterface
public interface CompactionSummarizer {

    /**
     * 把历史消息折叠为一句摘要。
     *
     * @param history 历史消息（不含当前轮次）
     * @return 摘要文本，不可为空白
     */
    String summarize(List<CompactionMessage> history);
}

package io.github.itaudio.agentplatform.spi.skill;

import java.util.List;

/**
 * 技能仓库契约 —— 可替换的技术栈接口。
 *
 * <p><b>技术栈可替换（R-T5-2）</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体来源系统的客户端类型（Git 客户端、
 * JDBC 驱动、HTTP SDK 等）。换来源只需换一个实现类，
 * 契约与调用方都不变。
 *
 * <p><b>加载失败必须可定位</b>：spec 要求「加载某个来源失败时，
 * 平台 SHALL 记录失败并按配置决定是否阻断装配，SHALL NOT 静默忽略」。
 * 因此加载失败以契约自有的异常类型表达 ——
 * 若用某个技术栈的异常类型，调用方就得靠猜异常类型来判断
 * 「哪些错误可以降级、哪些是致命」。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface SkillRepository {

    /**
     * 返回本来源的标识。
     *
     * <p><b>用途是部署配置与可诊断性</b>，不是能力标识 ——
     * 智能体定义与技能清单中均不出现本标识；
     * 来源由部署配置决定。
     *
     * @return 来源标识；不可为空白
     */
    String id();

    /**
     * 加载本来源的全部技能。
     *
     * <p>实现必须保证返回的每个技能都具备<b>名称与描述</b> ——
     * 那是 spec 对技能资源形态的硬要求。
     *
     * @return 技能描述列表；本来源无技能时返回空列表
     * @throws SkillRepositoryException 加载失败时抛出（错误须可定位：含来源标识与原因）
     */
    List<SkillDescriptor> load();

    /**
     * 技能仓库的失败异常。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class SkillRepositoryException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明来源与原因）
         */
        public SkillRepositoryException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public SkillRepositoryException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

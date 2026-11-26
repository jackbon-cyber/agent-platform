package io.github.itaudio.agentplatform.spi.orchestration;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 技能执行端口 —— 第 6 层的可插拔边界。
 *
 * <p><b>与既有 {@link io.github.itaudio.agentplatform.spi.skill.SkillRepository} 的分工</b>：
 * <ul>
 *   <li>{@code SkillRepository} —— <b>加载</b>：从某个来源读出技能清单，
 *       回答「有哪些技能」；</li>
 *   <li>本端口 —— <b>执行</b>：解析技能、绑定参数、执行、收回结果，
 *       回答「这次怎么执行这个技能」。</li>
 * </ul>
 * 两者<b>共享同一套技能标识</b>（{@link SkillDescriptor#compositeId()}）——
 * 「加载出来的技能」与「被执行的技能」若用两套标识，
 * 「按标识执行刚加载的那个技能」就无从谈起。
 *
 * <p><b>为什么不把执行塞进 {@code SkillRepository}</b>：
 * 加载是<b>装配期</b>的只读动作，执行是<b>运行期</b>的有副作用动作。
 * 两者混在一个契约里，
 * 于是每个来源实现都得同时实现「读清单」与「跑技能」两件事 ——
 * 而绝大多数来源（文件、Git、JDBC）只是<b>技能的存放处</b>，并不负责执行。
 *
 * <p><b>参数绑定失败必须可定位</b>：
 * {@link #bindArguments} 返回缺失的参数名清单，
 * 调用方据此向用户追问，而不是只得到一句「参数不对」。
 *
 * <p><b>零技术栈</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何技能运行时的类型（脚本引擎类型、进程类型、
 * Git 客户端类型、JDBC 类型）。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface SkillExecutionPort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "orchestration.skill";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 能力维度键名 —— 声明本实现是否支持沙箱隔离执行。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 不支持沙箱的实现必须如实声明 {@code "false"} ——
     * 谎称支持会让调用方以为技能在隔离环境里跑。
     */
    String SUPPORTS_SANDBOX = "supportsSandbox";

    /**
     * 返回本实现的标识。
     *
     * <p><b>用途是部署配置与可诊断性</b>，不是能力标识。
     *
     * @return 实现标识；不可为空白
     */
    String id();

    /**
     * 解析一个技能，返回可执行的技能描述。
     *
     * <p><b>为什么「解析」要单列一步</b>：
     * 技能的正文可能来自文件、Git、数据库或远程服务，
     * 「按标识取出技能」与「把它变成可执行的东西」是两步 ——
     * 第二步可能需要下载、解析模板、校验依赖。
     * 合成一步就分不清「技能不存在」与「技能存在但解析失败」。
     *
     * @param skillCompositeId 技能复合标识（{@link SkillDescriptor#compositeId()}）；不可为空白
     * @return 技能描述；不可为 {@code null}
     * @throws IllegalArgumentException 技能标识为空白时抛出
     * @throws SkillExecutionException 技能不存在或解析失败时抛出（错误须可定位）
     */
    SkillDescriptor resolve(String skillCompositeId);

    /**
     * 把调用参数绑定到技能所需参数上。
     *
     * <p><b>为什么绑定与执行要分离</b>：
     * 参数不全时技能应当<b>不执行</b>，
     * 而「缺了什么」需要被明确报告出来供调用方追问。
     * 合成一步就只剩「成功或失败」，追问无从下手。
     *
     * @param skillCompositeId 技能复合标识；不可为空白
     * @param arguments        调用参数；无参数时传空映射
     * @return 绑定结果；不可为 {@code null}
     * @throws IllegalArgumentException 技能标识为空白时抛出
     * @throws SkillExecutionException 绑定失败时抛出（错误须可定位）
     */
    SkillArgumentBinding bindArguments(String skillCompositeId, Map<String, Object> arguments);

    /**
     * 执行一个技能。
     *
     * <p><b>超时必须真的超时</b>：超过 {@code timeout} 后实现 SHALL 返回
     * 失败结果并终止执行，不得让调用方无限期等待。
     *
     * @param request 技能执行请求；不可为 {@code null}
     * @return 执行结果；不可为 {@code null}
     * @throws IllegalArgumentException 请求为 {@code null} 时抛出
     * @throws SkillExecutionException 执行失败时抛出（错误须可定位）
     */
    SkillExecutionResult execute(SkillExecutionRequest request);

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 技能执行端口的失败异常。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class SkillExecutionException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明技能与原因）
         */
        public SkillExecutionException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public SkillExecutionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

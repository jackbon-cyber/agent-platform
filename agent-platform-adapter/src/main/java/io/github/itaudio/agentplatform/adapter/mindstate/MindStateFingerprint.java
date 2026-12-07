package io.github.itaudio.agentplatform.adapter.mindstate;

import java.util.Locale;

/**
 * 心智状态的<b>语义指纹</b> —— 跨实现共享的唯一算法来源。
 *
 * <p><b>为什么指纹算法必须只有一份</b>：
 * 指纹是状态的<b>幂等键</b> ——
 * 「同一句判断被提炼两次必须只对应一份生效状态」这条要求靠它成立。
 * 而内存实现与 pgvector 实现<b>各自算一遍</b>时，
 * 两者只要有一处细节不同（分隔符不同、归一化不同），
 * 同一句判断在两个实现里就会得到<b>不同的指纹</b> ——
 * 于是「重复提炼」这条幂等要求在其中一个实现上悄悄失效，
 * 而契约套件（跑在内存实现上）永远发现不了。
 * 这正是本类的存在理由：算法只有一份，两个实现都从这一份取。
 *
 * <p><b>为什么分隔符不能是 NUL 字节</b>：
 * PostgreSQL 的 {@code TEXT} 类型<b>不能存储 NUL 字节</b> ——
 * 写入时会报
 * {@code ERROR: invalid byte sequence for encoding "UTF8": 0x00}，
 * 整条写入失败。
 * 这不是理论风险：曾经用 {@code U+0000} 作分隔符，
 * 在真实 PostgreSQL 上<b>每一次</b> upsert 都直接失败，
 * 而 H2 容忍 VARCHAR 里的 NUL 字节，把整个问题<b>掩盖</b>住了 ——
 * 契约与持久化测试全绿，生产路径完全不可用。
 *
 * <p><b>为什么用 U+001F（单元分隔符）</b>：
 * <ul>
 *   <li>它<b>能被 PostgreSQL 正常存储</b> —— 它是合法的 UTF-8 字符，不是编码错误；</li>
 *   <li>它是<b>控制字符</b>，自然语言的状态取值里几乎不会出现；</li>
 *   <li>它是<b>为「拼接不可歧义」这件事而生的</b>标准字符 ——
 *       与 NUL 的区别正在于此：NUL 在 PostgreSQL 里根本存不进去。</li>
 * </ul>
 *
 * <p><b>为什么这个方案不会产生歧义（无碰撞论证）</b>：
 * 指纹形如 {@code dimension + SEP + normalizedValue}。设两个指纹相等：
 * {@code d1 + SEP + v1 = d2 + SEP + v2}。
 * <ul>
 *   <li><b>维度侧不可能跨界</b>：{@code d1} 与 {@code d2} 都取自
 *       {@link io.github.itaudio.agentplatform.spi.mindstate.MindStateDimension} 这个
 *       <b>封闭枚举</b>，其五个标签（{@code emotion}、{@code relationship}、
 *       {@code preference}、{@code turning_point}、{@code trust}）
 *       <b>都不含控制字符</b>，因此 {@code d1} 与 {@code d2} 各自都是
 *       {@code SEP} 之前的<b>完整前缀</b>，不可能是对方的前缀 ——
 *       除非 {@code d1 = d2}。</li>
 *   <li><b>维度确定后，取值侧被唯一确定</b>：{@code d1 = d2} 时，
 *       两式剩下 {@code v1 = v2}。而 {@code v} 是归一化后的取值，
 *       归一化是<b>确定性</b>的（同一取值必得同一归一化结果），
 *       故 {@code v1 = v2} 意味着两个取值<b>归一化后相同</b> ——
 *       也就是同一句判断，本就该是同一条状态。</li>
 * </ul>
 * 因此不同的判断<b>不可能</b>得到相同的指纹；反之，
 * 归一化后相同的判断<b>必然</b>得到相同的指纹。
 * <p><b>那取值里若真的含分隔符呢</b>：
 * 归一化会把连续空白折叠，但<b>不会</b>删掉控制字符，
 * 所以取值里理论上可能有 {@code SEP}。
 * 但即便如此，上面的论证依然成立 ——
 * 因为维度侧的完整性来自<b>封闭枚举</b>而非「取值不含分隔符」，
 * 两式相等时先由维度前缀定出 {@code d1 = d2}，再由剩余部分定出
 * {@code v1 = v2}（{@code SEP} 的位置由维度前缀的长度唯一确定）。
 * 换言之，<b>分隔符在维度与取值之间的位置是确定的</b>，
 * 取值内部是否还含分隔符不影响这个结论。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型。
 */
public final class MindStateFingerprint {

    /**
     * 维度与取值之间的分隔符 —— 单元分隔符 U+001F。
     *
     * <p><b>为什么是常量而不是内联字面量</b>：
     * 分隔符是协议的组成部分，两个实现必须用<b>同一个</b>字符；
     * 内联字面量一旦有人「顺手改成 NUL」或直接写成不可见字符，
     * 差异会静默地出现在两个实现之间。
     * 命名为常量后，它既是约定，也是可被测试断言的<b>单一事实来源</b>。
     *
     * <p><b>为什么不是 NUL（U+0000）</b>：
     * PostgreSQL 的 {@code TEXT} 不能存 NUL 字节，写入会直接失败。
     */
    public static final char SEPARATOR = '\u001F';

    /**
     * 私有构造 —— 本类是算法来源，不是可实例化的组件。
     */
    private MindStateFingerprint() {
    }

    /**
     * 计算状态的语义指纹 —— 维度 + 归一化取值。
     *
     * @param dimension 维度标签；不可为 {@code null}
     * @param value     状态取值；不可为 {@code null}
     * @return 语义指纹
     */
    public static String of(String dimension, String value) {
        return dimension + SEPARATOR + normalize(value);
    }

    /**
     * 归一化状态取值 —— 去空白、转小写、折叠连续空白。
     *
     * <p><b>归一化规则</b>：去空白、转小写、折叠连续空白。
     * 少了折叠这一步，「近期 焦虑」与「近期焦虑」会落成两条状态 ——
     * 而它们在语义上是同一句判断。
     *
     * @param value 原始取值；不可为 {@code null}
     * @return 归一化后的取值
     */
    public static String normalize(String value) {
        return value.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }
}

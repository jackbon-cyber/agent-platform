package io.github.itaudio.agentplatform.server.crypto;

import io.github.itaudio.agentplatform.core.capability.tracing.CredentialRedactor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 凭据泄露守卫 —— 凭据明文进入可观测数据的<b>最后一道闸门</b>。
 *
 * <p><b>为什么需要它</b>：治理面要求「凭据不出现在链路属性、日志与审计记录中」。
 * 只靠调用方自觉是不够的 —— 一次疏忽（把令牌拼进错误消息、把入参整个打日志）
 * 就足以泄露。因此平台提供一处<b>集中的、可自动守护的</b>脱敏闸门，
 * 让所有可观测数据出口都先过它。
 *
 * <p><b>两层脱敏</b>：
 * <ol>
 *   <li><b>键名匹配</b> —— 文本里形如 {@code token=xxx}、{@code apiKey: xxx}
 *       的片段，值部分被替换为 {@code ***}；</li>
 *   <li><b>高熵串匹配</b> —— 文本里形如 {@code sk-xxxx}、{@code Bearer xxxx}
 *       的令牌样片段落被替换为 {@code ***}。</li>
 * </ol>
 * 第 ② 层是关键：调用方未必用「敏感键名」标注它，
 * 但令牌本身的样子往往很独特。
 *
 * <p><b>扫描式守护</b>：本类同时提供
 * {@link #containsPlaintext(String, String)} —— 供自动化测试逐处扫描
 * 可观测数据中是否残留某个具体凭据明文。
 */
public final class CredentialLeakGuard {

    /** 脱敏后的占位值。 */
    public static final String MASK = CredentialRedactor.MASK;

    /**
     * 键名赋值形态：{@code token=xxx} / {@code token: xxx} / {@code "token"=xxx}。
     * 捕获组 1 是键名，捕获组 2 是值。
     */
    private static final Pattern KEY_ASSIGNMENT = Pattern.compile(
            "(?i)\\b([a-z0-9_.-]*(?:token|secret|password|passwd|apikey|api_key|credential|authorization)[a-z0-9_.-]*)"
                    + "\\s*[:=]\\s*\"?([^\"',;\\s\\}\\]]+)\"?");

    /**
     * 令牌样片段落：{@code sk-}、{@code Bearer }、{@code ghp_}、{@code xoxb-} 前缀。
     */
    private static final Pattern TOKEN_LIKE = Pattern.compile(
            "\\b(?:sk-[A-Za-z0-9_-]{8,}|gh[pousr]_[A-Za-z0-9]{16,}|xox[baprs]-[A-Za-z0-9-]{10,}"
                    + "|Bearer\\s+[A-Za-z0-9._~+/=-]{12,})\\b");

    /**
     * 高熵十六进制串（长度 24 位以上）—— 典型的密钥形态。
     */
    private static final Pattern HEX_SECRET = Pattern.compile(
            "\\b(?=[0-9a-fA-F]*[a-fA-F])[0-9a-fA-F]{24,}\\b");

    /**
     * 禁止实例化。
     */
    private CredentialLeakGuard() {
    }

    /**
     * 对任意文本脱敏。
     *
     * @param text 待脱敏文本；可为 {@code null}
     * @return 脱敏后的文本
     */
    public static String sanitizeText(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String result = KEY_ASSIGNMENT.matcher(text).replaceAll(
                matcher -> matcher.group(1) + "=" + MASK);
        result = TOKEN_LIKE.matcher(result).replaceAll(MASK);
        result = HEX_SECRET.matcher(result).replaceAll(MASK);
        return result;
    }

    /**
     * 判断文本中是否残留给定的凭据明文。
     *
     * <p><b>供自动化守护使用</b>：扫描链路属性、日志与审计记录，
     * 断言其中不含凭据明文。
     *
     * @param text      待检查文本；可为 {@code null}
     * @param plaintext 凭据明文
     * @return 残留时为 {@code true}
     */
    public static boolean containsPlaintext(String text, String plaintext) {
        if (text == null || plaintext == null || plaintext.isEmpty()) {
            return false;
        }
        return text.contains(plaintext);
    }

    /**
     * 对结构化属性脱敏（键名 → 值）。
     *
     * @param attributes 属性映射；可为 {@code null}
     * @return 脱敏后的映射
     */
    public static java.util.Map<String, Object> sanitizeAttributes(
            java.util.Map<String, Object> attributes) {
        if (attributes == null || attributes.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        for (java.util.Map.Entry<String, Object> entry : attributes.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (CredentialRedactor.isSensitive(key)) {
                result.put(key, MASK);
            } else if (value instanceof String text) {
                result.put(key, sanitizeText(text));
            } else if (value != null) {
                result.put(key, value);
            } else {
                result.put(key, value);
            }
        }
        return java.util.Collections.unmodifiableMap(result);
    }

    /**
     * 返回键名赋值形态的匹配器（供测试断言脱敏口径）。
     *
     * @return 匹配器
     */
    static Matcher keyAssignmentMatcher(String text) {
        return KEY_ASSIGNMENT.matcher(text);
    }
}

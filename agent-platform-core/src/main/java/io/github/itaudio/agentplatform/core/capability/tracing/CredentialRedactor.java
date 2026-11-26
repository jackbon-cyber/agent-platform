package io.github.itaudio.agentplatform.core.capability.tracing;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 凭据脱敏器 —— 链路数据落盘前的最后一道闸门。
 *
 * <p><b>为什么必须有</b>：链路属性会承载工具入参、模型输入摘要等
 * 运行期数据，其中可能混入访问令牌、口令等凭据。
 * 治理面要求「凭据不出现在链路属性、日志与审计记录中」，
 * 因此链路数据在<b>写入存储之前</b>必须脱敏，
 * 而不是寄希望于调用方自觉不把凭据放进来。
 *
 * <p><b>脱敏口径</b>：按<b>键名</b>判定（大小写不敏感、忽略下划线与连字符），
 * 命中敏感键名的值替换为 {@code ***}；
 * 顶层是标量（字符串/数字）时<b>不脱敏</b> ——
 * 没有键名可依据，盲目替换会毁掉可读性；
 * 字符串里的内容按<b>参数摘要</b>处理（只留结构、不留秘密），
 * 由调用方在构造摘要时负责。
 */
public final class CredentialRedactor {

    /** 脱敏后的占位值。 */
    public static final String MASK = "***";

    /** 敏感键名的关键词 —— 键名归一化后<b>包含</b>任一关键词即视为敏感。 */
    private static final List<String> SENSITIVE_KEYWORDS = List.of(
            "accesstoken",
            "accesskey",
            "apikey",
            "apisecret",
            "authorization",
            "clientsecret",
            "credential",
            "idtoken",
            "passwd",
            "password",
            "privatekey",
            "refreshtoken",
            "secret",
            "sessionkey",
            "token");

    private CredentialRedactor() {
    }

    /**
     * 对任意值递归脱敏。
     *
     * @param value 待脱敏的值；可为 {@code null}
     * @return 脱敏后的值
     */
    public static Object redact(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> redacted = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = entry.getKey() == null ? "null" : String.valueOf(entry.getKey());
                Object entryValue = entry.getValue();
                if (isSensitive(key)) {
                    redacted.put(key, MASK);
                } else {
                    redacted.put(key, redact(entryValue));
                }
            }
            return redacted;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> redacted = new ArrayList<>(collection.size());
            for (Object element : collection) {
                redacted.add(redact(element));
            }
            return redacted;
        }
        if (value != null && value.getClass().isArray() && !value.getClass().getComponentType().isPrimitive()) {
            int length = Array.getLength(value);
            List<Object> redacted = new java.util.ArrayList<>(length);
            for (int index = 0; index < length; index++) {
                redacted.add(redact(Array.get(value, index)));
            }
            return redacted;
        }
        return value;
    }

    /**
     * 判断键名是否为敏感键。
     *
     * <p><b>按关键词包含判定</b>，而非精确匹配 ——
     * 真实世界的键名千变万化（{@code innerToken}、{@code x-api-key}、
     * {@code dbPassword}…），精确匹配必然漏脱敏。
     * 关键词列表短而精，宁可多遮一点，也不能漏掉凭据。
     *
     * @param key 键名
     * @return 是否敏感
     */
    public static boolean isSensitive(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String normalized = normalize(key);
        for (String keyword : SENSITIVE_KEYWORDS) {
            if (normalized.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 归一化键名：转小写并去掉下划线、连字符与空格。
     *
     * @param key 键名
     * @return 归一化后的键名
     */
    private static String normalize(String key) {
        StringBuilder builder = new StringBuilder(key.length());
        for (char character : key.toLowerCase(Locale.ROOT).toCharArray()) {
            if (character != '_' && character != '-' && character != ' ') {
                builder.append(character);
            }
        }
        return builder.toString();
    }
}

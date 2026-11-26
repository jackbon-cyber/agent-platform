package io.github.itaudio.agentplatform.spec;

import java.util.regex.Pattern;

/**
 * 语义化版本判定。
 *
 * <p><b>为什么单独成类</b>：版本号的合法性在两处被判定 ——
 * {@link SpecValidator}（定义校验）与 {@link SpecRegistry}（版本登记）。
 * 两处若各写一份正则，规则迟早漂移。
 * 本类是那条规则的<b>唯一来源</b>。
 */
public final class SpecVersion {

    /**
     * 语义化版本格式：{@code MAJOR.MINOR.PATCH}，可带预发布后缀。
     */
    private static final Pattern SEMANTIC_VERSION =
            Pattern.compile("^\\d+\\.\\d+\\.\\d+(-[A-Za-z0-9.]+)?$");

    private SpecVersion() {
    }

    /**
     * 判断版本号是否符合语义化版本格式。
     *
     * @param version 版本号
     * @return 是否符合
     */
    public static boolean isSemanticVersion(String version) {
        return version != null && !version.isBlank() && SEMANTIC_VERSION.matcher(version).matches();
    }
}

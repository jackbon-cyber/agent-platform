package io.github.itaudio.agentplatform.spi.loop;

/**
 * 版本三元组绑定 —— 代码提交、目标构建、部署构建、复验环境。
 *
 * <p><b>为什么必须绑定</b>：
 * 闭环里最高频的翻车方式是「开发改的是分支 A、部署的是分支 B、测试重跑了一遍 B」。
 * 三者一旦不对应，复验跑得再绿也说明不了问题被修好了。
 *
 * <p><b>四者的关系</b>：
 * <ul>
 *   <li>{@code codeCommit} —— 修复所在的提交标识</li>
 *   <li>{@code targetBuild} —— 修复交付时<b>声明</b>要部署的构建标识</li>
 *   <li>{@code deployedBuild} —— 测试环境上<b>实际运行</b>的构建标识</li>
 *   <li>{@code verifyEnvironment} —— 执行复验的环境标识</li>
 * </ul>
 *
 * {@code targetBuild} 与 {@code deployedBuild} 不一致时，平台<b>拒绝复验</b> ——
 * 不是警告，是拒绝。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class VersionBinding {

    /**
     * 代码提交标识。
     */
    private final String codeCommit;

    /**
     * 目标构建标识 —— 修复交付时声明要部署的构建。
     */
    private final String targetBuild;

    /**
     * 部署构建标识 —— 测试环境上实际运行的构建。
     */
    private final String deployedBuild;

    /**
     * 复验环境标识。
     */
    private final String verifyEnvironment;

    /**
     * 构造版本绑定。
     *
     * @param codeCommit        代码提交标识；可为 {@code null}（尚未提交）
     * @param targetBuild       目标构建标识；可为 {@code null}
     * @param deployedBuild     部署构建标识；可为 {@code null}（尚未部署）
     * @param verifyEnvironment 复验环境标识；可为 {@code null}（尚未复验）
     */
    public VersionBinding(String codeCommit, String targetBuild,
                          String deployedBuild, String verifyEnvironment) {
        this.codeCommit = normalize(codeCommit);
        this.targetBuild = normalize(targetBuild);
        this.deployedBuild = normalize(deployedBuild);
        this.verifyEnvironment = normalize(verifyEnvironment);
    }

    /**
     * 将空白标识归一化为 {@code null}。
     *
     * <p><b>为什么</b>：空串与 {@code null} 在语义上都是「没有」，
     * 但字符串比较会把它们判为「不相等」——
     * 那会让「两个都没填」的版本绑定被误判为「版本不一致」。
     *
     * @param value 原始标识
     * @return 归一化后的标识
     */
    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 返回代码提交标识。
     *
     * @return 代码提交标识；未设置时返回 {@code null}
     */
    public String codeCommit() {
        return codeCommit;
    }

    /**
     * 返回目标构建标识。
     *
     * @return 目标构建标识；未设置时返回 {@code null}
     */
    public String targetBuild() {
        return targetBuild;
    }

    /**
     * 返回部署构建标识。
     *
     * @return 部署构建标识；未设置时返回 {@code null}
     */
    public String deployedBuild() {
        return deployedBuild;
    }

    /**
     * 返回复验环境标识。
     *
     * @return 复验环境标识；未设置时返回 {@code null}
     */
    public String verifyEnvironment() {
        return verifyEnvironment;
    }

    /**
     * 判断目标构建与部署构建是否一致。
     *
     * <p><b>两者都未设置视为一致</b> —— 那不是「不一致」，
     * 而是「尚未部署到可复验的状态」，由准入清单去管。
     *
     * @return 一致时返回 {@code true}
     */
    public boolean buildsMatch() {
        if (targetBuild == null && deployedBuild == null) {
            return true;
        }
        if (targetBuild == null || deployedBuild == null) {
            return false;
        }
        return targetBuild.equals(deployedBuild);
    }

    /**
     * 返回已设置的非空版本字段数量。
     *
     * @return 已设置的字段数量
     */
    public int boundCount() {
        int count = 0;
        if (codeCommit != null) {
            count++;
        }
        if (targetBuild != null) {
            count++;
        }
        if (deployedBuild != null) {
            count++;
        }
        if (verifyEnvironment != null) {
            count++;
        }
        return count;
    }
}

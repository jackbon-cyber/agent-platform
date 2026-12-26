package io.github.itaudio.agentplatform.spi.prompt;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 提示词版本 —— 一个可写进追踪与审计的稳定标识。
 *
 * <p><b>为什么平台需要它、却不需要一个提示词库</b>：
 * 追踪要回答「这次执行用的是哪版提示词」。若把提示词原文存进追踪，
 * 就等于把隐私复制进了审计日志；若什么都不存，两次分数差异就无法归因。
 * 版本标识正好落在中间：可比较、不可还原。
 *
 * <p><b>提示词内容的管理不属于本平台</b>：版本内容（哪个版本对应哪段文本、
 * 谁能发布、如何回滚）是配置中心的职责（第 12 层）。
 * 平台再造一套版本库，就会出现两份互相漂移的配置事实。
 * 因此这里只有「标识 + 摘要」，内容由配置中心按标识提供。
 *
 * @param promptVersionId 版本标识（人可读，如 {@code support-agent.system.v3}）
 * @param digest          内容的稳定摘要（不可还原）
 */
public record PromptVersion(String promptVersionId, String digest) {

    /** 摘要取前多少位十六进制字符 —— 够区分，又不至于长得没法读。 */
    private static final int DIGEST_LENGTH = 16;

    /**
     * 构造并校验版本。
     *
     * @throws IllegalArgumentException 标识或摘要为空时抛出
     */
    public PromptVersion {
        if (promptVersionId == null || promptVersionId.isBlank()) {
            throw new IllegalArgumentException("提示词版本标识不能为空");
        }
        if (digest == null || digest.isBlank()) {
            throw new IllegalArgumentException("提示词版本摘要不能为空");
        }
    }

    /**
     * 由提示词内容计算版本。
     *
     * @param promptVersionId 版本标识；不可为空白
     * @param content         提示词内容；不可为 {@code null}
     * @return 版本（含内容摘要）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public static PromptVersion of(String promptVersionId, String content) {
        if (content == null) {
            throw new IllegalArgumentException("提示词内容不能为空");
        }
        return new PromptVersion(promptVersionId, digestOf(content));
    }

    /**
     * 计算内容的稳定摘要。
     *
     * <p>同一内容恒定得到同一摘要，不同内容极难碰撞 ——
     * 这正是「可比对、不可还原」所需的性质。
     *
     * @param content 内容
     * @return 十六进制摘要
     */
    public static String digestOf(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, DIGEST_LENGTH);
        } catch (NoSuchAlgorithmException impossible) {
            // SHA-256 是 JDK 必须提供的算法：走到这里说明运行环境被破坏。
            throw new IllegalStateException("运行环境缺少 SHA-256", impossible);
        }
    }
}

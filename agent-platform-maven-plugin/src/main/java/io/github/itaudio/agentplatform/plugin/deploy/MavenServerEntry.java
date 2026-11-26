package io.github.itaudio.agentplatform.plugin.deploy;

/**
 * 本地构建配置（{@code ~/.m2/settings.xml}）中的 server 条目。
 *
 * @param id       server 标识
 * @param username 用户名；可为空
 * @param password 密码；可为空
 */
public record MavenServerEntry(String id, String username, String password) {
}

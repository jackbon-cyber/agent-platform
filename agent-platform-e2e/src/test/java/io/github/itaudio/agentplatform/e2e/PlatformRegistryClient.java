package io.github.itaudio.agentplatform.e2e;

import io.github.itaudio.agentplatform.plugin.deploy.HttpAgentRegistryClient;
import io.github.itaudio.agentplatform.plugin.deploy.RepositoryCredentials;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;

/**
 * 平台注册中心读取端 —— §10.1 与 §10.2 共用。
 *
 * <p><b>为什么走真实 HTTP 而不是直接调平台的服务类</b>：
 * 断言必须落在<b>平台对外的出口</b>上 ——
 * 直接调 {@code AgentRegistryService} 只能证明「服务对象内存里有这条数据」，
 * 证明不了「平台真的把这个智能体登记出去了、别的进程真的读得到」。
 * 经 HTTP 读，读到的是平台<b>真的对外发布</b>的那份事实。
 *
 * <p><b>复用插件侧的 HTTP 客户端</b>：
 * {@link HttpAgentRegistryClient} 是 {@code agent:deploy} 用的那个客户端 ——
 * 测试与生产走<b>同一条</b>通道与<b>同一套</b>JSON 契约。
 * 若另写一个 HTTP 客户端，就可能出现「插件能读、测试读不了」的对立口径。
 */
final class PlatformRegistryClient {

    /** 端到端验证使用的平台令牌 —— 平台本期不做接口层鉴权，但客户端要求凭据非空。 */
    private static final String TOKEN = "e2e-local-token";

    private PlatformRegistryClient() {
    }

    /**
     * 查询某智能体的当前生效版本。
     *
     * @param baseUrl   平台基地址
     * @param agentName 智能体名称
     * @return 当前生效版本；未登记时为 {@code null}
     */
    static AgentVersion currentVersion(String baseUrl, String agentName) {
        return new HttpAgentRegistryClient(baseUrl, credentials()).currentVersion(agentName)
                .orElse(null);
    }

    /**
     * 查询某智能体的全部版本。
     *
     * @param baseUrl   平台基地址
     * @param agentName 智能体名称
     * @return 版本列表
     */
    static java.util.List<AgentVersion> versions(String baseUrl, String agentName) {
        return new HttpAgentRegistryClient(baseUrl, credentials()).versions(agentName);
    }

    /**
     * 构造平台鉴权凭据。
     *
     * @return 凭据
     */
    private static RepositoryCredentials credentials() {
        return new RepositoryCredentials(
                RepositoryCredentials.SOURCE_ENVIRONMENT, null, TOKEN);
    }
}

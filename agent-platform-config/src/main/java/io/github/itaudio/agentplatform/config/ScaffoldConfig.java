package io.github.itaudio.agentplatform.config;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * 脚手架配置契约 —— 组织信息、坐标、制品仓库地址、平台地址、观测配置与默认能力集合。
 *
 * <p><b>本类是「三方共用同一结构」的唯一载体</b>：
 * <ul>
 *   <li><b>配置向导页面</b>产出本结构的 JSON（{@code agent-platform-config.json}）；</li>
 *   <li><b>Archetype</b>读取本结构，取出坐标与默认能力集合填入生成模板；</li>
 *   <li><b>Maven Plugin</b>读取本结构，取出坐标、制品仓库地址与平台地址用于打包与发布。</li>
 * </ul>
 * 三方读取<b>同一份文件</b> ⇒ 产出<b>相同结果</b>。
 * 这一条不是「约定」，而是由 {@code ScaffoldConfigContractTest} 用同一份配置 JSON
 * 分别驱动三条路径并断言结果一致来证明。
 *
 * <p><b>缺失字段必须报错，不得取默认值</b>（plan Review Focus #5）：
 * 除 {@code observability.sampleRatio}（默认 {@code 1.0}）与
 * {@code platform.defaultTenant}（默认 {@code "default"}）两个字段外，
 * 其余字段缺失一律抛 {@link ScaffoldConfigException}。
 * 理由：坐标写错、仓库地址写错会一路带到发布阶段才炸 —— 错误离现场越远越贵。
 *
 * <p><b>凭据绝不进本结构</b>：本结构只承载
 * 「环境变量名」与「{@code settings.xml} 的 serverId」这类<b>凭据引用</b>，
 * 绝不承载凭据本身。
 * 守护见 {@code ScaffoldConfigSecretGuardTest}。
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record ScaffoldConfig(
        @JsonProperty("organization") Organization organization,
        @JsonProperty("coordinates") Coordinates coordinates,
        @JsonProperty("nexus") Nexus nexus,
        @JsonProperty("platform") Platform platform,
        @JsonProperty("observability") Observability observability,
        @JsonProperty("capabilities") List<String> capabilities) {

    /**
     * 规范化构造：能力集合缺省时取空列表。
     *
     * <p><b>为什么是 record</b>：记录自带<b>值语义</b>（{@code equals} / {@code hashCode}）——
     * 「同一份配置读三次得到三个相等但不同实例的对象」这条性质因此可被断言，
     * 而普通类得自己手写 {@code equals}，忘了写就会让测试失去意义。
     */
    @JsonCreator
    public ScaffoldConfig {
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
    }

    /**
     * 组织信息。
     *
     * @param name 全称
     * @param shortName 简称（小写字母与数字，2-6 位）
     * @param domain 域名（如 {@code com.company}）
     * @param product 产品标识（小写字母开头的标识符）
     */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Organization(
            @JsonProperty("name") String name,
            @JsonProperty("shortName") String shortName,
            @JsonProperty("domain") String domain,
            @JsonProperty("product") String product) {

        /**
         * 构造组织信息 —— 显式标注参数名以便 Jackson 反序列化。
         *
         * @param name 全称
         * @param shortName 简称
         * @param domain 域名
         * @param product 产品标识
         */
        @JsonCreator
        public Organization(
                @JsonProperty("name") String name,
                @JsonProperty("shortName") String shortName,
                @JsonProperty("domain") String domain,
                @JsonProperty("product") String product) {
            this.name = name;
            this.shortName = shortName;
            this.domain = domain;
            this.product = product;
        }
    }

    /**
     * 制品坐标。
     *
     * @param groupId 组织标识
     * @param artifactIdPrefix 制品标识前缀
     * @param version 初始版本
     * @param packageRoot 包名根
     */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Coordinates(
            @JsonProperty("groupId") String groupId,
            @JsonProperty("artifactIdPrefix") String artifactIdPrefix,
            @JsonProperty("version") String version,
            @JsonProperty("packageRoot") String packageRoot) {

        /**
         * 构造制品坐标 —— 显式标注参数名以便 Jackson 反序列化。
         *
         * @param groupId 组织标识
         * @param artifactIdPrefix 制品标识前缀
         * @param version 初始版本
         * @param packageRoot 包名根
         */
        @JsonCreator
        public Coordinates(
                @JsonProperty("groupId") String groupId,
                @JsonProperty("artifactIdPrefix") String artifactIdPrefix,
                @JsonProperty("version") String version,
                @JsonProperty("packageRoot") String packageRoot) {
            this.groupId = groupId;
            this.artifactIdPrefix = artifactIdPrefix;
            this.version = version;
            this.packageRoot = packageRoot;
        }
    }

    /**
     * 制品仓库配置。
     *
     * <p><b>只含仓库地址与 serverId</b> —— 凭据本身在 {@code ~/.m2/settings.xml} 中，
     * 由 {@code serverId} 指向，绝不写进本结构。
     *
     * @param enabled 是否启用发布到制品仓库
     * @param url release 仓库地址
     * @param snapshotUrl snapshot 仓库地址
     * @param serverId {@code settings.xml} 中的 server 标识
     */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Nexus(
            @JsonProperty("enabled") Boolean enabled,
            @JsonProperty("url") String url,
            @JsonProperty("snapshotUrl") String snapshotUrl,
            @JsonProperty("serverId") String serverId) {

        /**
         * 构造制品仓库配置 —— 显式标注参数名以便 Jackson 反序列化。
         *
         * @param enabled 是否启用
         * @param url release 仓库地址
         * @param snapshotUrl snapshot 仓库地址
         * @param serverId server 标识
         */
        @JsonCreator
        public Nexus(
                @JsonProperty("enabled") Boolean enabled,
                @JsonProperty("url") String url,
                @JsonProperty("snapshotUrl") String snapshotUrl,
                @JsonProperty("serverId") String serverId) {
            this.enabled = enabled;
            this.url = url;
            this.snapshotUrl = snapshotUrl;
            this.serverId = serverId;
        }

        /**
         * 返回是否启用发布。
         *
         * @return 未声明时按「未启用」处理
         */
        public boolean nexusEnabled() {
            return Boolean.TRUE.equals(enabled);
        }
    }

    /**
     * 平台配置。
     *
     * <p><b>{@code tokenEnv} 是环境变量名，不是 token 值</b>。
     *
     * @param baseUrl 平台地址
     * @param defaultModel 默认模型标识
     * @param defaultTenant 默认租户；未声明时取 {@code "default"}
     * @param tokenEnv 平台鉴权 token 的<b>环境变量名</b>
     */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Platform(
            @JsonProperty("baseUrl") String baseUrl,
            @JsonProperty("defaultModel") String defaultModel,
            @JsonProperty("defaultTenant") String defaultTenant,
            @JsonProperty("tokenEnv") String tokenEnv) {

        /** 默认租户取值 —— 唯一被豁免「缺失即取默认值」的两个字段之一。 */
        public static final String DEFAULT_TENANT = "default";

        /**
         * 构造平台配置 —— 显式标注参数名以便 Jackson 反序列化。
         *
         * @param baseUrl 平台地址
         * @param defaultModel 默认模型标识
         * @param defaultTenant 默认租户
         * @param tokenEnv 平台鉴权 token 的<b>环境变量名</b>
         */
        @JsonCreator
        public Platform(
                @JsonProperty("baseUrl") String baseUrl,
                @JsonProperty("defaultModel") String defaultModel,
                @JsonProperty("defaultTenant") String defaultTenant,
                @JsonProperty("tokenEnv") String tokenEnv) {
            this.baseUrl = baseUrl;
            this.defaultModel = defaultModel;
            this.defaultTenant = defaultTenant;
            this.tokenEnv = tokenEnv;
        }

        /**
         * 返回默认租户。
         *
         * @return 声明值；未声明时返回 {@value #DEFAULT_TENANT}
         */
        public String effectiveTenant() {
            return defaultTenant == null || defaultTenant.isBlank()
                    ? DEFAULT_TENANT
                    : defaultTenant;
        }
    }

    /**
     * 观测配置。
     *
     * @param otlpEndpoint OTLP 采集端点
     * @param serviceName 服务名
     * @param sampleRatio 链路采样率；未声明时取 {@code 1.0}
     */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Observability(
            @JsonProperty("otlpEndpoint") String otlpEndpoint,
            @JsonProperty("serviceName") String serviceName,
            @JsonProperty("sampleRatio") Double sampleRatio) {

        /** 默认采样率 —— 唯一被豁免「缺失即取默认值」的两个字段之一。 */
        public static final double DEFAULT_SAMPLE_RATIO = 1.0d;

        /**
         * 构造观测配置 —— 显式标注参数名以便 Jackson 反序列化。
         *
         * @param otlpEndpoint OTLP 端点
         * @param serviceName 服务名
         * @param sampleRatio 采样率
         */
        @JsonCreator
        public Observability(
                @JsonProperty("otlpEndpoint") String otlpEndpoint,
                @JsonProperty("serviceName") String serviceName,
                @JsonProperty("sampleRatio") Double sampleRatio) {
            this.otlpEndpoint = otlpEndpoint;
            this.serviceName = serviceName;
            this.sampleRatio = sampleRatio;
        }

        /**
         * 返回采样率。
         *
         * @return 声明值；未声明时返回 {@value #DEFAULT_SAMPLE_RATIO}
         */
        public double effectiveSampleRatio() {
            return sampleRatio == null ? DEFAULT_SAMPLE_RATIO : sampleRatio;
        }
    }
}

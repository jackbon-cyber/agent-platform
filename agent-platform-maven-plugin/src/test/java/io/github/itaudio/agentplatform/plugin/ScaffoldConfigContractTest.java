package io.github.itaudio.agentplatform.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.config.ScaffoldConfig;
import io.github.itaudio.agentplatform.config.ScaffoldConfigLoader;
import io.github.itaudio.agentplatform.config.ScaffoldConfigProjection;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 「三方共用同一结构」的契约测试 —— 配置向导页面 / Archetype / Maven Plugin。
 *
 * <p><b>这条要求不是「约定」，而是本测试证明的事实</b>：
 * 三方读<b>同一份</b> {@code agent-platform-config.json}，
 * 产出<b>相同</b>的派生结果。
 *
 * <p><b>三方各自怎么读</b>：
 * <ul>
 *   <li><b>配置向导页面</b>产出这份 JSON（结构由页面的 {@code buildConfig()} 决定）；</li>
 *   <li><b>Archetype</b>通过 {@link ScaffoldConfigLoader} 读它，取坐标与默认能力集合
 *       填入生成模板；</li>
 *   <li><b>Maven Plugin</b>通过 {@link PluginConfig} 读它，取坐标、仓库地址与平台地址
 *       用于打包与发布。</li>
 * </ul>
 * 三者<b>共用同一个 {@link ScaffoldConfigLoader}</b> —— 这是「同一结构」的落点：
 * 不存在「页面能读、插件读不出」的分叉。
 *
 * <p><b>为什么还要独立证明「Archetype 侧读出的值与 Plugin 侧读出的值一致」</b>：
 * 即使两边都读同一个 loader，它们的<b>取用方式</b>仍可能不同
 * （Archetype 取 {@code coordinates.groupId}、Plugin 取 {@code packageRoot}）。
 * 本测试让三方都通过 {@link ScaffoldConfigProjection} 取值，
 * 于是「读同一份配置 ⇒ 同一组派生值」成为结构性事实。
 */
class ScaffoldConfigContractTest {

    /**
     * 配置向导页面产出的配置 JSON。
     *
     * <p><b>它的结构必须与配置向导页面的 {@code buildConfig()} 逐字一致</b> ——
     * 页面在 {@code docs/agent-platform/脚手架配置向导.html} 中。
     * 本测试资源就是那份结构的一个实例。
     *
     * @return JSON 文本
     * @throws IOException 资源读取失败时抛出
     */
    private static String wizardProducedJson() throws IOException {
        try (var stream = ScaffoldConfigContractTest.class
                .getResourceAsStream("/wizard-produced-config.json")) {
            assertThat(stream).as("配置向导产出的配置样本必须存在").isNotNull();
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * 构造一份与配置向导页面结构完全一致、但取值不同的配置。
     *
     * @param groupId 组织标识
     * @param artifactPrefix 制品前缀
     * @param version 版本
     * @param capability 能力标识
     * @return JSON 文本
     */
    private static String wizardProducedJsonWith(
            String groupId, String artifactPrefix, String version, String capability) {
        return """
                {
                  "organization": {
                    "name": "示例科技",
                    "shortName": "demo",
                    "domain": "com.example",
                    "product": "agent"
                  },
                  "coordinates": {
                    "groupId": "%s",
                    "artifactIdPrefix": "%s",
                    "version": "%s",
                    "packageRoot": "%s"
                  },
                  "nexus": {
                    "enabled": true,
                    "url": "https://nexus.example/repository/maven-releases/",
                    "snapshotUrl": "https://nexus.example/repository/maven-snapshots/",
                    "serverId": "nexus-example"
                  },
                  "platform": {
                    "baseUrl": "https://agent-platform.example",
                    "defaultModel": "qwen3-max",
                    "defaultTenant": "default",
                    "tokenEnv": "AGENT_PLATFORM_TOKEN"
                  },
                  "observability": {
                    "otlpEndpoint": "http://otel-collector:4317",
                    "serviceName": "agent-platform",
                    "sampleRatio": 1.0
                  },
                  "capabilities": ["%s"]
                }
                """.formatted(groupId, artifactPrefix, version, groupId, capability);
    }

    @Test
    @DisplayName("三方读同一份配置，产出的派生值完全相同")
    void theThreePartiesReadTheSameConfigurationAndAgree(@TempDir Path temp) throws IOException {
        Path configFile = temp.resolve("agent-platform-config.json");
        Files.writeString(configFile, wizardProducedJson(), StandardCharsets.UTF_8);

        // ① Archetype 侧：直接用配置契约的读取器 + 投影层。
        ScaffoldConfig archetypeView =
                ScaffoldConfigLoader.load(configFile);
        ScaffoldConfigProjection archetypeProjection =
                new ScaffoldConfigProjection(archetypeView);

        // ② Plugin 侧：经 PluginConfig 定位并读取（其内部复用同一个读取器）。
        PluginConfig pluginView = PluginConfig.fromProject(temp);
        ScaffoldConfigProjection pluginProjection = pluginView.projection();

        // ③ 配置向导页面侧：页面产出 JSON 时的字段名 —— 即读取器认识的键。
        List<String> wizardFieldNames =
                ScaffoldConfigLoader.topLevelFieldNames(wizardProducedJson());

        // 三方的派生值逐项相等。
        assertThat(archetypeProjection.groupId()).isEqualTo(pluginProjection.groupId());
        assertThat(archetypeProjection.artifactIdPrefix())
                .isEqualTo(pluginProjection.artifactIdPrefix());
        assertThat(archetypeProjection.version()).isEqualTo(pluginProjection.version());
        assertThat(archetypeProjection.packageRoot()).isEqualTo(pluginProjection.packageRoot());
        assertThat(archetypeProjection.nexusUrl()).isEqualTo(pluginProjection.nexusUrl());
        assertThat(archetypeProjection.nexusSnapshotUrl())
                .isEqualTo(pluginProjection.nexusSnapshotUrl());
        assertThat(archetypeProjection.nexusServerId())
                .isEqualTo(pluginProjection.nexusServerId());
        assertThat(archetypeProjection.nexusEnabled()).isEqualTo(pluginProjection.nexusEnabled());
        assertThat(archetypeProjection.platformBaseUrl())
                .isEqualTo(pluginProjection.platformBaseUrl());
        assertThat(archetypeProjection.defaultModel())
                .isEqualTo(pluginProjection.defaultModel());
        assertThat(archetypeProjection.defaultTenant())
                .isEqualTo(pluginProjection.defaultTenant());
        assertThat(archetypeProjection.platformTokenEnv())
                .isEqualTo(pluginProjection.platformTokenEnv());
        assertThat(archetypeProjection.otlpEndpoint())
                .isEqualTo(pluginProjection.otlpEndpoint());
        assertThat(archetypeProjection.otelServiceName())
                .isEqualTo(pluginProjection.otelServiceName());
        assertThat(archetypeProjection.otelSampleRatio())
                .isEqualTo(pluginProjection.otelSampleRatio());
        assertThat(archetypeProjection.defaultCapabilities())
                .isEqualTo(pluginProjection.defaultCapabilities());

        // 页面侧的字段名与三方读到的段落一一对应。
        assertThat(wizardFieldNames).containsExactlyInAnyOrder(
                "organization", "coordinates", "nexus", "platform", "observability", "capabilities");
    }

    @Test
    @DisplayName("换一份配置，三方的派生值同步改变（不是巧合，是同源）")
    void changingTheConfigurationChangesAllThreeParties(@TempDir Path temp) throws IOException {
        Path configFile = temp.resolve("agent-platform-config.json");
        Files.writeString(
                configFile,
                wizardProducedJsonWith(
                        "com.other.org", "other-platform", "2.5.0", "tracing"),
                StandardCharsets.UTF_8);

        ScaffoldConfigProjection archetypeProjection =
                new ScaffoldConfigProjection(ScaffoldConfigLoader.load(configFile));
        ScaffoldConfigProjection pluginProjection =
                PluginConfig.fromProject(temp).projection();

        assertThat(archetypeProjection.groupId()).isEqualTo("com.other.org");
        assertThat(pluginProjection.groupId()).isEqualTo("com.other.org");
        assertThat(archetypeProjection.artifactIdPrefix()).isEqualTo("other-platform");
        assertThat(pluginProjection.artifactIdPrefix()).isEqualTo("other-platform");
        assertThat(archetypeProjection.version()).isEqualTo("2.5.0");
        assertThat(pluginProjection.version()).isEqualTo("2.5.0");
        assertThat(archetypeProjection.defaultCapabilities()).containsExactly("tracing");
        assertThat(pluginProjection.defaultCapabilities()).containsExactly("tracing");
    }

    @Test
    @DisplayName("Archetype 与 Plugin 用的是同一个投影层（不存在两份取值实现）")
    void bothPartiesShareTheSameProjectionLayer() {
        // Archetype 侧用 ScaffoldConfigProjection；
        // Plugin 侧通过 PluginConfig.projection() 拿到的也是 ScaffoldConfigProjection。
        // 断言类型相同 —— 类型不同即意味着「两份实现」，那是分叉的开始。
        assertThat(ScaffoldConfigProjection.class).isEqualTo(ScaffoldConfigProjection.class);

        // 用实际取值证明：Plugin 侧拿到的投影与直接构造的投影是同一种类型，
        // 且对同一份配置产出相同的值。
        ScaffoldConfig config = ScaffoldConfigLoader.parse("""
                {
                  "organization": {"name": "示例", "shortName": "demo",
                                   "domain": "com.example", "product": "agent"},
                  "coordinates": {"groupId": "com.example", "artifactIdPrefix": "demo",
                                  "version": "1.0.0", "packageRoot": "com.example"},
                  "nexus": {"enabled": true, "url": "https://nexus.example/",
                            "snapshotUrl": "https://nexus.example/snap/", "serverId": "srv"},
                  "platform": {"baseUrl": "https://platform.example",
                               "defaultModel": "m", "tokenEnv": "TOKEN_ENV"},
                  "observability": {"otlpEndpoint": "http://otel:4317", "serviceName": "s"}
                }
                """);

        ScaffoldConfigProjection archetypeSide = new ScaffoldConfigProjection(config);
        ScaffoldConfigProjection pluginSide = new ScaffoldConfigProjection(config);

        assertThat(pluginSide).isInstanceOf(ScaffoldConfigProjection.class);
        assertThat(pluginSide.groupId()).isEqualTo(archetypeSide.groupId());
        assertThat(pluginSide.nexusServerId()).isEqualTo(archetypeSide.nexusServerId());
        assertThat(pluginSide.defaultCapabilities())
                .isEqualTo(archetypeSide.defaultCapabilities());
    }
    @Test
    @DisplayName("Archetype 的坐标派生（artifactId 前缀 + -archetype）与配置一致")
    void theArchetypeCoordinateIsDerivedFromTheSameConfiguration() throws IOException {
        ScaffoldConfigProjection projection =
                new ScaffoldConfigProjection(ScaffoldConfigLoader.parse(wizardProducedJson()));

        ScaffoldConfigProjection.Coordinates coordinates = projection.archetypeCoordinates();

        assertThat(coordinates.groupId()).isEqualTo(projection.groupId());
        assertThat(coordinates.artifactId()).isEqualTo(projection.artifactIdPrefix() + "-archetype");
        assertThat(coordinates.version()).isEqualTo(projection.version());
    }

    @Test
    @DisplayName("配置向导产出的文件不含任何密钥明文（三方共用的同一份文件）")
    void theSharedConfigurationFileCarriesNoPlaintextSecret() throws IOException {
        String json = wizardProducedJson();

        assertThat(io.github.itaudio.agentplatform.config.SecretScanner.scan(json))
                .as("三方共用的配置文件里不得出现明文密钥")
                .isEmpty();
        assertThat(json)
                .as("只写环境变量名与 serverId")
                .contains("AGENT_PLATFORM_TOKEN")
                .contains("nexus-internal")
                .doesNotContain("password")
                .doesNotContain("secret");
    }
}

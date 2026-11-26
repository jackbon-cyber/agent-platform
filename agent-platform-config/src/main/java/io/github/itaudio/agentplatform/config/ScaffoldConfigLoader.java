package io.github.itaudio.agentplatform.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 脚手架配置读取器 —— 把 {@code agent-platform-config.json} 读成 {@link ScaffoldConfig}。
 *
 * <p><b>三条读取路径产出同一结果</b>：
 * <ol>
 *   <li>{@link #load(Path)} —— 从文件读取（Archetype 与 Plugin 的主路径）；</li>
 *   <li>{@link #parse(String)} —— 从文本读取（测试与配置向导产物的直接消费）；</li>
 *   <li>{@link #parse(byte[])} —— 从字节读取。</li>
 * </ol>
 * 三者走<b>同一套</b>解析与校验代码，因此不可能出现
 * 「文件路径读得出、文本路径读不出」这类分叉。
 *
 * <p><b>未知字段一律拒绝</b>：Jackson 开启 {@code FAIL_ON_UNKNOWN_PROPERTIES}，
 * 配置里写错字段名（如把 {@code nexus} 写成 {@code nexsus}）时立即失败并指出字段名 ——
 * 静默忽略会让用户以为配置生效了。
 */
public final class ScaffoldConfigLoader {

    /** Jackson 映射器 —— 关闭未知字段容错，开启严格失败。 */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);

    private ScaffoldConfigLoader() {
    }

    /**
     * 从文件读取配置。
     *
     * @param path 配置文件路径
     * @return 配置契约
     * @throws ScaffoldConfigException 文件不存在、格式非法或必填项缺位时抛出
     */
    public static ScaffoldConfig load(Path path) {
        if (path == null) {
            throw new ScaffoldConfigException("配置文件路径不能为空");
        }
        if (!Files.isRegularFile(path)) {
            throw new ScaffoldConfigException("配置文件不存在: " + path.toAbsolutePath());
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(path);
        } catch (IOException exception) {
            throw new ScaffoldConfigException(
                    "读取配置文件失败: " + path.toAbsolutePath(), exception);
        }
        return parse(bytes);
    }

    /**
     * 从 UTF-8 文本读取配置。
     *
     * @param json 配置 JSON 文本
     * @return 配置契约
     * @throws ScaffoldConfigException 格式非法或必填项缺位时抛出
     */
    public static ScaffoldConfig parse(String json) {
        if (json == null || json.isBlank()) {
            throw new ScaffoldConfigException("配置内容不能为空");
        }
        return parse(json.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 从字节读取配置。
     *
     * @param bytes 配置 JSON 字节
     * @return 配置契约
     * @throws ScaffoldConfigException 格式非法或必填项缺位时抛出
     */
    public static ScaffoldConfig parse(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new ScaffoldConfigException("配置内容不能为空");
        }
        ScaffoldConfig config;
        try {
            config = MAPPER.readValue(bytes, ScaffoldConfig.class);
        } catch (UnrecognizedPropertyException exception) {
            throw new ScaffoldConfigException(
                    "配置含未知字段: " + exception.getPropertyName()
                            + "（可用字段: organization / coordinates / nexus / platform / observability / capabilities）",
                    exception);
        } catch (IOException exception) {
            throw new ScaffoldConfigException("配置格式非法: " + exception.getMessage(), exception);
        }
        validate(config);
        return config;
    }

    /**
     * 校验必填项。
     *
     * <p><b>缺失即失败</b>（plan Review Focus #5）。唯一豁免的两个字段
     * （{@code observability.sampleRatio} 与 {@code platform.defaultTenant}）
     * 在各自的 record 里以 {@code effectiveXxx()} 表达缺省语义。
     *
     * @param config 配置契约
     */
    private static void validate(ScaffoldConfig config) {
        List<String> problems = new ArrayList<>();

        ScaffoldConfig.Organization organization = config.organization();
        if (organization == null) {
            problems.add("organization 组织信息缺失");
        } else {
            require(problems, "organization.name", organization.name());
            require(problems, "organization.shortName", organization.shortName());
            require(problems, "organization.domain", organization.domain());
            require(problems, "organization.product", organization.product());
        }

        ScaffoldConfig.Coordinates coordinates = config.coordinates();
        if (coordinates == null) {
            problems.add("coordinates 制品坐标缺失");
        } else {
            require(problems, "coordinates.groupId", coordinates.groupId());
            require(problems, "coordinates.artifactIdPrefix", coordinates.artifactIdPrefix());
            require(problems, "coordinates.version", coordinates.version());
            require(problems, "coordinates.packageRoot", coordinates.packageRoot());
        }

        ScaffoldConfig.Nexus nexus = config.nexus();
        if (nexus == null) {
            problems.add("nexus 制品仓库配置缺失");
        } else {
            require(problems, "nexus.url", nexus.url());
            require(problems, "nexus.snapshotUrl", nexus.snapshotUrl());
            require(problems, "nexus.serverId", nexus.serverId());
        }

        ScaffoldConfig.Platform platform = config.platform();
        if (platform == null) {
            problems.add("platform 平台配置缺失");
        } else {
            require(problems, "platform.baseUrl", platform.baseUrl());
            require(problems, "platform.defaultModel", platform.defaultModel());
            // platform.defaultTenant 有明确的缺省语义 —— 不列为必填。
            require(problems, "platform.tokenEnv", platform.tokenEnv());
        }

        ScaffoldConfig.Observability observability = config.observability();
        if (observability == null) {
            problems.add("observability 观测配置缺失");
        } else {
            require(problems, "observability.otlpEndpoint", observability.otlpEndpoint());
            require(problems, "observability.serviceName", observability.serviceName());
            // observability.sampleRatio 有明确的缺省语义 —— 不列为必填。
        }

        if (!problems.isEmpty()) {
            throw new ScaffoldConfigException(
                    "配置缺失必填项（" + problems.size() + " 项）: " + String.join("; ", problems));
        }
    }

    /**
     * 记录一个必填项缺失。
     *
     * @param problems 问题收集器
     * @param field 字段路径
     * @param value 字段取值
     */
    private static void require(List<String> problems, String field, String value) {
        if (value == null || value.isBlank()) {
            problems.add(field + " 不能为空");
        }
    }

    /**
     * 列出配置 JSON 的顶层字段名 —— 供文档与测试做结构对照。
     *
     * @param json 配置 JSON 文本
     * @return 顶层字段名列表
     */
    public static List<String> topLevelFieldNames(String json) {
        try {
            JsonNode root = MAPPER.readTree(json);
            List<String> names = new ArrayList<>();
            root.fieldNames().forEachRemaining(names::add);
            return List.copyOf(names);
        } catch (IOException exception) {
            throw new ScaffoldConfigException("配置格式非法: " + exception.getMessage(), exception);
        }
    }
}

package io.github.itaudio.agentplatform.plugin;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能体制品的描述清单。
 *
 * <p>记录制品包的全部关键信息：坐标、能力集合、框架版本、依赖、集成声明与内容校验值。
 *
 * <p><b>为什么必须有它</b>：
 * 制品包要被其它工程以 {@code <dependency>} 引用，
 * 引用方需要知道「这个包里有什么能力」「它依赖什么」「集成声明了哪些外部服务器」。
 * 没有清单，这些信息只能靠读源码猜。
 *
 * <p><b>内容校验值（{@code checksum}）</b>：
 * 包内各文件内容的 SHA-256 汇总 —— 内容变了校验值就变，
 * 于是「包被改过」这件事可被检出。
 *
 * <p><b>不含凭据</b>：本清单不承载任何凭据字段。
 * 守护见 {@code AgentManifestTest#serializedManifestCarriesNoCredentialField}。
 *
 * @param apiVersion 清单格式版本
 * @param coordinates 制品坐标
 * @param agentName 智能体标识
 * @param agentVersion 智能体版本
 * @param capabilities 启用的能力集合
 * @param agentscopeVersion 运行时框架版本
 * @param dependencies 依赖的其它制品
 * @param integrations 集成声明
 * @param checksum 内容校验值
 */
public record AgentManifest(
        @JsonProperty("apiVersion") String apiVersion,
        @JsonProperty("coordinates") Coordinates coordinates,
        @JsonProperty("agentName") String agentName,
        @JsonProperty("agentVersion") String agentVersion,
        @JsonProperty("capabilities") List<String> capabilities,
        @JsonProperty("agentscopeVersion") String agentscopeVersion,
        @JsonProperty("dependencies") List<DependencyRef> dependencies,
        @JsonProperty("integrations") List<String> integrations,
        @JsonProperty("checksum") String checksum) {

    /**
     * 规范化构造：列表缺省时取空列表。
     *
     * @param apiVersion 清单格式版本
     * @param coordinates 制品坐标
     * @param agentName 智能体标识
     * @param agentVersion 智能体版本
     * @param capabilities 能力集合
     * @param agentscopeVersion 框架版本
     * @param dependencies 依赖清单
     * @param integrations 集成声明
     * @param checksum 内容校验值
     */
    @JsonCreator
    public AgentManifest {
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
        dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
        integrations = integrations == null ? List.of() : List.copyOf(integrations);
    }

    /**
     * 制品坐标。
     *
     * @param groupId 组织标识
     * @param artifactId 制品标识
     * @param version 版本
     * @param packaging 打包类型
     */
    public record Coordinates(
            @JsonProperty("groupId") String groupId,
            @JsonProperty("artifactId") String artifactId,
            @JsonProperty("version") String version,
            @JsonProperty("packaging") String packaging) {

        /**
         * 构造坐标 —— 显式标注参数名以便 Jackson 反序列化。
         *
         * @param groupId 组织标识
         * @param artifactId 制品标识
         * @param version 版本
         * @param packaging 打包类型
         */
        @JsonCreator
        public Coordinates(
                @JsonProperty("groupId") String groupId,
                @JsonProperty("artifactId") String artifactId,
                @JsonProperty("version") String version,
                @JsonProperty("packaging") String packaging) {
            this.groupId = groupId;
            this.artifactId = artifactId;
            this.version = version;
            this.packaging = packaging;
        }
    }

    /**
     * 依赖引用。
     *
     * @param groupId 组织标识
     * @param artifactId 制品标识
     * @param version 版本
     * @param scope 依赖范围
     */
    public record DependencyRef(
            @JsonProperty("groupId") String groupId,
            @JsonProperty("artifactId") String artifactId,
            @JsonProperty("version") String version,
            @JsonProperty("scope") String scope) {

        /**
         * 构造依赖引用 —— 显式标注参数名以便 Jackson 反序列化。
         *
         * @param groupId 组织标识
         * @param artifactId 制品标识
         * @param version 版本
         * @param scope 依赖范围
         */
        @JsonCreator
        public DependencyRef(
                @JsonProperty("groupId") String groupId,
                @JsonProperty("artifactId") String artifactId,
                @JsonProperty("version") String version,
                @JsonProperty("scope") String scope) {
            this.groupId = groupId;
            this.artifactId = artifactId;
            this.version = version;
            this.scope = scope;
        }
    }

    /**
     * 返回「制品坐标」的可读形式。
     *
     * @return {@code groupId:artifactId:version}
     */
    public String coordinateString() {
        return coordinates.groupId() + ":" + coordinates.artifactId() + ":" + coordinates.version();
    }

    /**
     * 返回能力集合的不可变视图，按清单中的顺序。
     *
     * <p><b>顺序稳定</b>是刻意保证的：能力集合来自定义文件里的声明顺序，
     * 同一份定义两次打包必须得到**逐字相同**的清单 ——
     * 否则校验值会随打包时机漂移，制品就不可复现了。
     *
     * @return 能力集合
     */
    public List<String> capabilityList() {
        return List.copyOf(capabilities);
    }

    /**
     * 以有序映射形式返回依赖清单 —— 便于按坐标查找。
     *
     * @return 坐标 → 依赖引用
     */
    public Map<String, DependencyRef> dependenciesByCoordinate() {
        Map<String, DependencyRef> mapping = new LinkedHashMap<>();
        for (DependencyRef dependency : dependencies) {
            mapping.put(dependency.groupId() + ":" + dependency.artifactId(), dependency);
        }
        return Map.copyOf(mapping);
    }

    /**
     * 返回集成声明标识列表。
     *
     * @return 集成标识列表
     */
    public List<String> integrationList() {
        return List.copyOf(new ArrayList<>(integrations));
    }
}

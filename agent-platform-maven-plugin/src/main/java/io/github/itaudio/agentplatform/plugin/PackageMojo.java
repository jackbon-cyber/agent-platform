package io.github.itaudio.agentplatform.plugin;

import io.github.itaudio.agentplatform.config.ScaffoldConfigProjection;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.IntegrationSpec;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.maven.model.Dependency;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Component;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.apache.maven.project.MavenProjectHelper;

/**
 * {@code agent:package} —— 产出可发布的智能体制品包。
 *
 * <p><b>产出内容</b>（tasks.md 8.6）：
 * <ul>
 *   <li>{@code agent.yaml} —— 智能体定义文件；</li>
 *   <li>{@code lib/} —— 业务工具类的编译产物；</li>
 *   <li>{@code skills/} —— 技能资源；</li>
 *   <li>{@code manifest.json} —— 描述清单。</li>
 * </ul>
 *
 * <p><b>描述清单记录</b>：坐标、能力集合、框架版本、依赖、集成声明与内容校验值。
 *
 * <p><b>打包前必先校验</b>：调用 {@code agent:validate} 的同一套内核
 * （{@link AgentDefinitionValidator}）——
 * 定义非法时<b>不产出任何制品</b>，构建失败。
 *
 * <p><b>失败路径无残留</b>：组装在临时目录完成，成功后才整体落到目标目录；
 * 失败时临时目录被删除，目标目录<b>不会</b>留下半成品。
 */
@Mojo(
        name = "package",
        defaultPhase = LifecyclePhase.PACKAGE,
        requiresProject = true,
        threadSafe = true,
        requiresDependencyResolution = ResolutionScope.COMPILE)
public final class PackageMojo extends AbstractMojo {

    /** 智能体定义文件（相对工程根目录）。 */
    @Parameter(property = "agent.specFile", defaultValue = "src/main/resources/agent.yaml")
    private String specFile;

    /** 业务工具类所在的包名。 */
    @Parameter(property = "agent.toolPackages")
    private List<String> toolPackages = new ArrayList<>();

    /** 技能资源目录（相对工程根目录）。 */
    @Parameter(property = "agent.skillsDir", defaultValue = "src/main/resources/skills")
    private String skillsDir;

    /** 制品包输出目录（相对工程根目录）。 */
    @Parameter(property = "agent.packageDir", defaultValue = "target/agent-package")
    private String packageDir;

    /** 工程根目录。 */
    @Parameter(defaultValue = "${project.basedir}", readonly = true)
    private File basedir;

    /** 当前工程。 */
    @Parameter(defaultValue = "${project}", readonly = true)
    private MavenProject project;

    /** 运行时框架版本 —— 写进描述清单。 */
    @Parameter(property = "agent.agentscopeVersion", defaultValue = "2.0.4")
    private String agentscopeVersion;

    /**
     * 是否把制品包挂成工程构件（attach）。
     *
     * <p><b>为什么需要它</b>：制品包要被其它工程以 {@code <dependency>} 引用，
     * 就必须成为一个**可解析的构件**。
     * Maven 的 {@code install} 阶段只安装工程声明的构件 ——
     * 挂上的构件（{@code projectHelper.attachArtifact}）会被一并安装，
     * 于是引用方可以直接 {@code <dependency>} 解析到它。
     *
     * <p><b>为什么用 zip 类型</b>：智能体制品包是一个<b>目录</b>（定义文件 + 类产物 +
     * 技能资源 + 描述清单），不是一个 jar。zip 是 Maven 里表达「非 jar 的目录型构件」
     * 的常规类型，引用方用 {@code <type>zip</type>} 解析。
     */
    @Parameter(property = "agent.attachArtifact", defaultValue = "true")
    private boolean attachArtifact;

    /** Maven 构件助手 —— 用于把制品包挂成工程构件。 */
    @Component
    private MavenProjectHelper projectHelper;

    /**
     * 执行打包。
     *
     * @throws MojoFailureException 校验不通过时抛出（不产出任何制品）
     * @throws MojoExecutionException 读写失败时抛出
     */
    @Override
    public void execute() throws MojoFailureException, MojoExecutionException {
        Path specPath = basedir.toPath().resolve(specFile).normalize();
        if (!Files.isRegularFile(specPath)) {
            throw new MojoFailureException(
                    "智能体定义文件不存在: " + specPath
                            + "（可用 -Dagent.specFile 指定其它路径）");
        }

        String yaml;
        try {
            yaml = Files.readString(specPath, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new MojoExecutionException("读取智能体定义文件失败: " + specPath, exception);
        }

        // ① 打包前必先校验 —— 定义非法时不产出任何制品。
        AgentDefinitionValidator.ValidationResult result =
                AgentDefinitionValidator.validate(yaml, List.of());
        if (!result.valid()) {
            List<String> descriptions = result.describe();
            StringBuilder message = new StringBuilder();
            message.append("智能体定义校验失败，已终止打包（未产出任何制品），共 ")
                    .append(descriptions.size()).append(" 项问题：");
            for (String description : descriptions) {
                message.append(System.lineSeparator()).append("  - ").append(description);
            }
            throw new MojoFailureException(message.toString());
        }

        AgentSpec spec = result.spec();
        Path targetDirectory = basedir.toPath().resolve(packageDir).normalize();
        Path classesDirectory = basedir.toPath().resolve("target").resolve("classes");
        Path skillsDirectory = basedir.toPath().resolve(skillsDir).normalize();

        // ② 组装包内容（临时目录 → 成功后整体落地）。
        try {
            AgentPackageAssembler.assemble(
                    targetDirectory,
                    specPath,
                    classesDirectory,
                    Files.isDirectory(skillsDirectory) ? skillsDirectory : null,
                    buildManifest(spec));
        } catch (IOException exception) {
            throw new MojoExecutionException("组装制品包失败: " + targetDirectory, exception);
        }

        // ③ 计算内容校验值并回写进清单。
        //
        // <b>校验值覆盖「除清单自身以外的全部包内容」</b> —— 这是让校验值
        // <b>可复算</b>的唯一做法：清单里写着校验值，若校验值把清单自身也算进去，
        // 那么「写入校验值」这一步本身就改变了被校验的内容，
        // 事后复算得到的值必然与清单里记的不一样。
        // 排除清单自身后，任何人拿同一个包复算都能得到清单里记的那个值。
        try {
            AgentManifest manifest = buildManifest(spec);
            String checksum = AgentPackageAssembler.computeChecksum(
                    targetDirectory, AgentPackageAssembler.MANIFEST_ENTRY);
            AgentManifest withChecksum = withChecksum(manifest, checksum);
            Files.writeString(
                    targetDirectory.resolve(AgentPackageAssembler.MANIFEST_ENTRY),
                    AgentManifestJson.write(withChecksum),
                    StandardCharsets.UTF_8);
            getLog().info("制品包已产出: " + targetDirectory
                    + "（内容校验值 " + checksum + "）");
        } catch (IOException exception) {
            throw new MojoExecutionException("计算制品包内容校验值失败", exception);
        }

        // ④ 把制品包挂成工程构件 —— 挂上之后，`mvn install` 会把它装进本地仓库，
        //    其它工程就能以 <dependency>（type=zip）引用并解析取得工具类与定义。
        if (attachArtifact) {
            attachPackage(targetDirectory);
        }
    }

    /**
     * 把制品包挂成工程的 zip 构件。
     *
     * <p><b>为什么挂的是压缩包而不是目录</b>：
     * Maven 的 {@code install} 只能安装<b>文件</b>，不能安装目录。
     * 而「以 {@code <dependency>} 引用」要求制品是一个可解析的构件文件。
     * 因此挂上去的是把包目录压成的 zip —— 引用方解包后得到的就是
     * 「定义文件 + 工具类产物 + 技能资源 + 描述清单」这四样。
     *
     * @param targetDirectory 制品包目录
     * @throws MojoExecutionException 压缩或挂载失败时抛出
     */
    private void attachPackage(Path targetDirectory) throws MojoExecutionException {
        Path archive = targetDirectory.resolveSibling(
                targetDirectory.getFileName() + ".zip");
        try {
            AgentPackageAssembler.zipDirectory(targetDirectory, archive);
            projectHelper.attachArtifact(project, "zip", archive.toFile());
            getLog().info("制品包已挂为工程构件（type=zip）: "
                    + project.getGroupId() + ":" + project.getArtifactId()
                    + ":" + project.getVersion()
                    + "（压缩包 " + archive.getFileName() + "）");
        } catch (IOException exception) {
            throw new MojoExecutionException("压缩制品包失败: " + archive, exception);
        } catch (RuntimeException exception) {
            throw new MojoExecutionException("挂载制品包构件失败", exception);
        }
    }

    /**
     * 构造描述清单。
     *
     * @param spec 智能体定义
     * @return 描述清单
     */
    private AgentManifest buildManifest(AgentSpec spec) {
        List<String> capabilities = new ArrayList<>();
        spec.capabilities().forEach(capability -> capabilities.add(capability.id()));

        List<String> integrations = new ArrayList<>();
        for (IntegrationSpec integration : spec.integrations()) {
            integrations.add(integration.id());
        }

        return new AgentManifest(
                "v1",
                new AgentManifest.Coordinates(
                        project.getGroupId(),
                        project.getArtifactId(),
                        project.getVersion(),
                        project.getPackaging()),
                spec.metadata() == null ? null : spec.metadata().name(),
                spec.metadata() == null ? null : spec.metadata().version(),
                capabilities,
                agentscopeVersion,
                collectDependencies(),
                integrations,
                "");
    }

    /**
     * 收集工程依赖的其它制品。
     *
     * <p><b>只收「智能体制品类型」的依赖</b>：即 {@code type=zip} 的依赖
     * （{@code agent:package} 的产物类型）。普通的 jar 依赖不属于「其它智能体制品」，
     * 混进来会让清单失真。
     *
     * @return 依赖清单
     */
    private List<AgentManifest.DependencyRef> collectDependencies() {
        List<AgentManifest.DependencyRef> dependencies = new ArrayList<>();
        for (Dependency dependency : project.getDependencies()) {
            if (!"zip".equals(dependency.getType())) {
                continue;
            }
            dependencies.add(new AgentManifest.DependencyRef(
                    dependency.getGroupId(),
                    dependency.getArtifactId(),
                    dependency.getVersion(),
                    dependency.getScope()));
        }
        return dependencies;
    }

    /**
     * 返回带校验值的清单副本。
     *
     * @param manifest 原清单
     * @param checksum 内容校验值
     * @return 带校验值的清单
     */
    private static AgentManifest withChecksum(AgentManifest manifest, String checksum) {
        return new AgentManifest(
                manifest.apiVersion(),
                manifest.coordinates(),
                manifest.agentName(),
                manifest.agentVersion(),
                manifest.capabilities(),
                manifest.agentscopeVersion(),
                manifest.dependencies(),
                manifest.integrations(),
                checksum);
    }

    /**
     * 解析脚手架配置（若工程内存在）。
     *
     * @return 派生投影；配置不存在时返回 {@code null}
     */
    ScaffoldConfigProjection loadProjectionIfPresent() {
        try {
            return PluginConfig.fromProject(basedir.toPath()).projection();
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /**
     * 工程根目录。
     *
     * @return 根目录
     */
    File basedir() {
        return basedir;
    }

    /**
     * 当前工程。
     *
     * @return 工程
     */
    MavenProject project() {
        return project;
    }

    /**
     * 制品包输出目录。
     *
     * @return 相对路径
     */
    String packageDir() {
        return packageDir;
    }

    /**
     * 技能资源目录。
     *
     * @return 相对路径
     */
    String skillsDir() {
        return skillsDir;
    }

    /**
     * 运行时框架版本。
     *
     * @return 版本号
     */
    String agentscopeVersion() {
        return agentscopeVersion;
    }
}

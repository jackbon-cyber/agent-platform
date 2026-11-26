package io.github.itaudio.agentplatform.plugin.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 本地目录形态制品仓库的测试。
 *
 * <p><b>测的是仓库行为本身</b>：推送落地、撤销、不可达判定、失败无残留。
 */
class LocalDirectoryArtifactRepositoryTest {

    /** 制品坐标。 */
    private static final String COORDINATES = "io.github.itaudio:demo-agent:1.0.0";

    /**
     * 造一份制品包。
     *
     * @param directory 目录
     * @throws IOException 写文件失败时抛出
     */
    private static void writePackage(Path directory) throws IOException {
        Files.createDirectories(directory.resolve("lib"));
        Files.writeString(directory.resolve("agent.yaml"), "apiVersion: v1\n", StandardCharsets.UTF_8);
        Files.writeString(directory.resolve("manifest.json"), "{\"a\":1}", StandardCharsets.UTF_8);
        Files.writeString(directory.resolve("lib").resolve("Tools.class"), "CAFEBABE",
                StandardCharsets.UTF_8);
    }

    /**
     * 返回坐标对应的落地目录。
     *
     * <p><b>为什么从坐标推导而不是写死路径段</b>：
     * 坐标里的 groupId 是<b>唯一来源</b> ——
     * 写死路径段时，一次 groupId 变更（包名从 {@code com.company.bj} 改为
     * {@code io.github.itaudio}）就会让断言与生产行为脱节，
     * 而症状是「文件确实推上去了，但断言说不在」——
     * 排查方向会被引向「推送逻辑坏了」，而真正的原因是断言没跟着改。
     * 从坐标推导让两者永远一致。
     *
     * @param root 仓库根目录
     * @return 落地目录
     */
    private static Path targetOf(Path root) {
        String[] parts = COORDINATES.split(":");
        Path target = root;
        for (String groupPart : parts[0].split("\\.")) {
            target = target.resolve(groupPart);
        }
        return target.resolve(parts[1]).resolve(parts[2]);
    }

    @Test
    @DisplayName("8.8 推送把整份制品包落到仓库的坐标路径下")
    void thePushLandsTheWholePackage(@TempDir Path temp) throws IOException {
        Path packageDirectory = temp.resolve("agent-package");
        writePackage(packageDirectory);
        Path repositoryRoot = temp.resolve("repository");
        Files.createDirectories(repositoryRoot);

        LocalDirectoryArtifactRepository repository = new LocalDirectoryArtifactRepository(repositoryRoot);
        repository.push(packageDirectory, COORDINATES);

        assertThat(targetOf(repositoryRoot).resolve("agent.yaml")).exists();
        assertThat(targetOf(repositoryRoot).resolve("manifest.json")).exists();
        assertThat(targetOf(repositoryRoot).resolve("lib").resolve("Tools.class")).exists();
        assertThat(repository.contains(COORDINATES)).isTrue();
    }

    @Test
    @DisplayName("8.8 仓库根目录不存在时判定为不可达并给出可诊断错误")
    void anAbsentRepositoryRootIsReportedAsUnreachable(@TempDir Path temp) {
        Path unreachable = temp.resolve("not-a-repository");
        LocalDirectoryArtifactRepository repository = new LocalDirectoryArtifactRepository(unreachable);

        assertThatThrownBy(() -> repository.push(unreachable.resolve("pkg"), COORDINATES))
                .isInstanceOf(ArtifactRepository.ArtifactRepositoryException.class)
                .hasMessageContaining("制品仓库不可达");
    }

    @Test
    @DisplayName("8.8 推送失败时仓库里不留下任何残留")
    void aFailedPushLeavesNoResidualArtifacts(@TempDir Path temp) throws IOException {
        Path packageDirectory = temp.resolve("agent-package");
        writePackage(packageDirectory);
        Path repositoryRoot = temp.resolve("repository");
        Files.createDirectories(repositoryRoot);

        // 仓库根目录存在，但坐标路径的父级是个**文件** —— 推送必然失败。
        // 阻塞点取坐标 groupId 的**首段** ——
        // 写死成旧 groupId（{@code com}）时，改了坐标就会阻塞在无关的路径上，
        // 推送反而成功，测试变成「断言一个不会发生的失败」。
        Path blocked = repositoryRoot.resolve(COORDINATES.split(":")[0].split("\\.")[0]);
        Files.writeString(blocked, "not-a-directory", StandardCharsets.UTF_8);

        LocalDirectoryArtifactRepository repository = new LocalDirectoryArtifactRepository(repositoryRoot);

        assertThatThrownBy(() -> repository.push(packageDirectory, COORDINATES))
                .isInstanceOf(ArtifactRepository.ArtifactRepositoryException.class);

        assertThat(repository.contains(COORDINATES)).isFalse();
        try (var stream = Files.walk(repositoryRoot)) {
            assertThat(stream.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith("agent-deploy-tmp-")))
                    .as("失败路径不得留下临时目录")
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("8.8 撤销推送把落地内容删掉，且重复撤销不报错")
    void theRemoveIsIdempotent(@TempDir Path temp) throws IOException {
        Path packageDirectory = temp.resolve("agent-package");
        writePackage(packageDirectory);
        Path repositoryRoot = temp.resolve("repository");
        Files.createDirectories(repositoryRoot);

        LocalDirectoryArtifactRepository repository = new LocalDirectoryArtifactRepository(repositoryRoot);
        repository.push(packageDirectory, COORDINATES);
        assertThat(repository.contains(COORDINATES)).isTrue();

        repository.remove(COORDINATES);
        assertThat(repository.contains(COORDINATES)).isFalse();

        repository.remove(COORDINATES);
        assertThat(repository.contains(COORDINATES))
                .as("重复撤销必须幂等 —— 回滚路径本身可能已经失败过一次")
                .isFalse();
    }

    @Test
    @DisplayName("8.8 重复推送同一坐标会替换旧内容，不残留过期文件")
    void repushingTheSameCoordinateReplacesTheOldContent(@TempDir Path temp) throws IOException {
        Path packageDirectory = temp.resolve("agent-package");
        writePackage(packageDirectory);
        Path repositoryRoot = temp.resolve("repository");
        Files.createDirectories(repositoryRoot);

        LocalDirectoryArtifactRepository repository = new LocalDirectoryArtifactRepository(repositoryRoot);
        repository.push(packageDirectory, COORDINATES);

        Files.delete(packageDirectory.resolve("manifest.json"));
        Files.writeString(packageDirectory.resolve("extra.txt"), "new", StandardCharsets.UTF_8);
        repository.push(packageDirectory, COORDINATES);

        assertThat(targetOf(repositoryRoot).resolve("manifest.json"))
                .as("旧内容不得残留")
                .doesNotExist();
        assertThat(targetOf(repositoryRoot).resolve("extra.txt")).exists();
    }

    @Test
    @DisplayName("8.8 工厂按地址形态选择实现：本地目录 / file:// / http")
    void theFactoryChoosesTheImplementationByUrlShape(@TempDir Path temp) {
        HttpArtifactRepository http = new HttpArtifactRepository(
                "http://nexus.internal",
                new RepositoryCredentials(RepositoryCredentials.SOURCE_ENVIRONMENT, "u", "p"));
        ArtifactRepositoryFactory factory = new ArtifactRepositoryFactory(() -> http);

        assertThat(factory.create(temp.resolve("repo").toString()))
                .isInstanceOf(LocalDirectoryArtifactRepository.class);
        assertThat(factory.create("file://" + temp.resolve("repo")))
                .isInstanceOf(LocalDirectoryArtifactRepository.class);
        assertThat(factory.create("https://nexus.internal/repository"))
                .isSameAs(http);
    }

    @Test
    @DisplayName("8.8 工厂只在 HTTP 形态才产出 HTTP 仓库 —— 本地目录形态不触碰凭据")
    void theHttpRepositoryIsProducedOnlyForTheHttpShape(@TempDir Path temp) {
        // <b>为什么这条断言重要</b>：
        // HTTP 形态的仓库在构造时就需要凭据。若工厂在选形态<b>之前</b>
        // 就把 HTTP 仓库造出来，那么「推到本地目录」也会被迫要求凭据 ——
        // 而本地目录仓库根本没有鉴权机制，那份凭据是用不上的。
        // 这条断言用「来源被调用了几次」把这条性质钉死。
        int[] produced = {0};
        ArtifactRepositoryFactory factory = new ArtifactRepositoryFactory(() -> {
            produced[0]++;
            return new HttpArtifactRepository(
                    "http://nexus.internal",
                    new RepositoryCredentials(RepositoryCredentials.SOURCE_ENVIRONMENT, "u", "p"));
        });

        assertThat(factory.create(temp.resolve("repo").toString()))
                .isInstanceOf(LocalDirectoryArtifactRepository.class);
        assertThat(produced[0])
                .as("本地目录形态不得触发 HTTP 仓库的构造")
                .isZero();

        assertThat(factory.create("file://" + temp.resolve("repo")))
                .isInstanceOf(LocalDirectoryArtifactRepository.class);
        assertThat(produced[0])
                .as("file:// 形态同样不得触发 HTTP 仓库的构造")
                .isZero();
    }

    @Test
    @DisplayName("8.8 仓库形态自己回答「是否需要凭据」")
    void eachRepositoryShapeAnswersWhetherItNeedsCredentials(@TempDir Path temp) {
        LocalDirectoryArtifactRepository local =
                new LocalDirectoryArtifactRepository(temp.resolve("repo"));
        HttpArtifactRepository http = new HttpArtifactRepository(
                "http://nexus.internal",
                new RepositoryCredentials(RepositoryCredentials.SOURCE_ENVIRONMENT, "u", "p"));

        assertThat(local.requiresCredentials())
                .as("本地目录仓库没有鉴权机制，不需要凭据")
                .isFalse();
        assertThat(http.requiresCredentials())
                .as("HTTP Nexus 需要凭据")
                .isTrue();
    }

    @Test
    @DisplayName("8.8 仓库地址缺失或形态不支持时明确报错")
    void anUnsupportedRepositoryUrlIsRejected(@TempDir Path temp) {
        ArtifactRepositoryFactory factory = new ArtifactRepositoryFactory(() -> new HttpArtifactRepository(
                "http://nexus.internal",
                new RepositoryCredentials(RepositoryCredentials.SOURCE_ENVIRONMENT, "u", "p")));

        assertThatThrownBy(() -> factory.create("  "))
                .isInstanceOf(ArtifactRepository.ArtifactRepositoryException.class)
                .hasMessageContaining("未配置制品仓库地址");
        assertThatThrownBy(() -> factory.create("ftp://nexus.internal"))
                .isInstanceOf(ArtifactRepository.ArtifactRepositoryException.class)
                .hasMessageContaining("不支持的制品仓库形态");
    }
}

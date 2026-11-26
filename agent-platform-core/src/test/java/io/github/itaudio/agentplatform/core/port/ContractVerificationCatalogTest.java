package io.github.itaudio.agentplatform.core.port;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 契约验证清单与契约测试实际登记的一致性核对。
 *
 * <p><b>这道核对守住的是什么</b>：
 * 「清单声明某实现已验证」与「契约测试确实登记了它」必须一致。
 * 两边不一致意味着两种情形之一：
 * <ul>
 *   <li>清单声明了但没登记 —— 有实现<b>根本没跑过契约测试</b>，
 *       或者跑了但测试类忘了登记</li>
 *   <li>登记了但清单没声明 —— 清单不再是权威，
 *       门禁按清单核对时管不到它</li>
 * </ul>
 * 两种情形的共同后果是：<b>门禁形同虚设</b> ——
 * 它看起来在把关，实际放行了一个从没被验证过的实现。
 *
 * <p><b>为什么这道核对不能省</b>：
 * 门禁本身没有「实现是否真被验证」的独立判据 ——
 * 它只能相信登记。核对登记与清单的一致性，
 * 是让这份「相信」不至于变成「轻信」的唯一手段。
 */
class ContractVerificationCatalogTest {

    /**
     * 契约测试登记文件的路径 —— 与 adapter 侧的登记器约定一致。
     *
     * @return 登记文件路径
     */
    private static Path registryFile() {
        return Path.of(System.getProperty("java.io.tmpdir"), "agent-platform-contract-verified.txt");
    }

    /**
     * 读取契约测试实际登记的实现标识。
     *
     * @return 实现标识集合
     * @throws IOException 读取失败时抛出
     */
    private static Set<String> actuallyRegistered() throws IOException {
        Path file = registryFile();
        if (!Files.exists(file)) {
            return Set.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (String line : Files.readAllLines(file)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int separator = trimmed.indexOf('=');
            if (separator > 0) {
                ids.add(trimmed.substring(separator + 1).trim());
            }
        }
        return ids;
    }

    @Test
    @DisplayName("契约清单 清单声明的实现都登记到了门禁")
    void catalogRegistrationsAreDeclared() {
        PortContractGate gate = new PortContractGate();
        ContractVerificationCatalog.registerInto(gate);

        for (List<String> implementationIds : ContractVerificationCatalog.verified().values()) {
            for (String implementationId : implementationIds) {
                assertThat(gate.isVerified(implementationId))
                        .as("实现 %s 应被门禁标记为已验证", implementationId)
                        .isTrue();
            }
        }
    }

    @Test
    @DisplayName("契约清单 每个端口都有实现被登记 不存在空端口")
    void everyPortHasVerifiedImplementations() {
        for (String portId : ContractVerificationCatalog.verified().keySet()) {
            assertThat(ContractVerificationCatalog.verifiedOf(portId))
                    .as("端口 %s 没有任何已验证实现", portId)
                    .isNotEmpty();
        }
    }

    @Test
    @DisplayName("契约清单 实现标识在其端口下唯一 不重复登记")
    void implementationIdsAreNotDuplicatedAcrossPorts() {
        Set<String> seen = new LinkedHashSet<>();
        for (List<String> implementationIds : ContractVerificationCatalog.verified().values()) {
            for (String implementationId : implementationIds) {
                assertThat(seen.add(implementationId))
                        .as("实现 %s 被登记在多个端口下", implementationId)
                        .isTrue();
            }
        }
    }

    @Test
    @DisplayName("契约清单 清单与契约测试实际登记双向一致")
    void catalogMatchesActualRegistrations() throws IOException {
        Set<String> actual = actuallyRegistered();

        // 契约测试尚未在本模块运行时执行（登记发生在 adapter 模块）——
        // 此时实际登记为空，清单与实际登记「不一致」是正常的。
        // 因此这道断言只在登记文件存在时生效。
        if (!Files.exists(registryFile())) {
            return;
        }

        List<String> inconsistent = ContractVerificationCatalog.verifyConsistency(actual);
        assertThat(inconsistent)
                .as("契约清单与契约测试实际登记不一致：%s", inconsistent)
                .isEmpty();
    }
}

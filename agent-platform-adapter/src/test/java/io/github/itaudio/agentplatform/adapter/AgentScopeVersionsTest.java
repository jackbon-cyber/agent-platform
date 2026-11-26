package io.github.itaudio.agentplatform.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.Test;

/**
 * AgentScope 版本探测的测试。
 *
 * <p>版本号必须在「从 class 目录运行」与「从 jar 运行」两种形态下都能取到，
 * 取不到时回落为占位值而非抛异常。
 */
class AgentScopeVersionsTest {

    /** 契约锁定的 AgentScope 版本。 */
    private static final String EXPECTED_VERSION = "2.0.4";

    @Test
    void harnessVersionIsResolved() {
        assertThat(AgentScopeVersions.harnessVersion())
                .as("harness 版本必须可读")
                .isEqualTo(EXPECTED_VERSION);
    }

    @Test
    void coreVersionIsResolved() {
        assertThat(AgentScopeVersions.coreVersion())
                .as("core 版本必须可读")
                .isEqualTo(EXPECTED_VERSION);
    }

    @Test
    void versionLookupDoesNotThrowWhenRunningFromClassesDirectory() {
        assertThatCode(AgentScopeVersions::harnessVersion).doesNotThrowAnyException();
        assertThatCode(AgentScopeVersions::coreVersion).doesNotThrowAnyException();
    }

    @Test
    void unknownVersionFallsBackToPlaceholder() {
        assertThat(AgentScopeVersions.versionOf("io.github.itaudio.does.not.Exist")).isEqualTo("unknown");
    }

    @Test
    void blankPackageNameFallsBackToPlaceholder() {
        assertThat(AgentScopeVersions.versionOf(null)).isEqualTo("unknown");
        assertThat(AgentScopeVersions.versionOf("  ")).isEqualTo("unknown");
    }
}

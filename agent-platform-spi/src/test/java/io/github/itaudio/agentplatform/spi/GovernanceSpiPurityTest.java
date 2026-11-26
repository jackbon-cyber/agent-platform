package io.github.itaudio.agentplatform.spi;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 治理面契约的 SPI  purity 守护 —— R-T5-2。
 *
 * <p><b>治理面契约的签名必须零技术栈类型</b>：
 * 租户解析、存储 SPI、注册中心客户端、凭据加密器是"技术栈可替换"的契约 ——
 * 放在 SPI，server（Spring 实现）与未来的其它实现才能共享同一份约定。
 * 签名里一旦出现 {@code org.springframework.*}、{@code java.sql.*}、
 * {@code io.agentscope.*}，换实现就必然要改调用方。
 */
class GovernanceSpiPurityTest {

    /** 治理面契约清单。 */
    private static final List<Class<?>> GOVERNANCE_CONTRACTS = List.of(
            io.github.itaudio.agentplatform.spi.governance.TenantResolver.class,
            io.github.itaudio.agentplatform.spi.governance.AgentDefinition.class,
            io.github.itaudio.agentplatform.spi.governance.AgentVersion.class,
            io.github.itaudio.agentplatform.spi.governance.AgentShare.class,
            io.github.itaudio.agentplatform.spi.governance.AgentSession.class,
            io.github.itaudio.agentplatform.spi.governance.SessionEvent.class,
            io.github.itaudio.agentplatform.spi.governance.SessionState.class,
            io.github.itaudio.agentplatform.spi.governance.SessionEventType.class,
            io.github.itaudio.agentplatform.spi.governance.Credential.class,
            io.github.itaudio.agentplatform.spi.governance.CredentialMetadata.class,
            io.github.itaudio.agentplatform.spi.governance.CredentialCipher.class,
            io.github.itaudio.agentplatform.spi.governance.AuditEvent.class,
            io.github.itaudio.agentplatform.spi.governance.AuditAction.class,
            io.github.itaudio.agentplatform.spi.governance.AuditResult.class,
            io.github.itaudio.agentplatform.spi.governance.AgentRegistryClient.class,
            io.github.itaudio.agentplatform.spi.governance.CurrentVersionPointer.class,
            io.github.itaudio.agentplatform.spi.governance.GovernanceAuditRecorder.class,
            io.github.itaudio.agentplatform.spi.governance.store.AgentDefinitionStore.class,
            io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore.class,
            io.github.itaudio.agentplatform.spi.governance.store.AgentShareStore.class,
            io.github.itaudio.agentplatform.spi.governance.store.AgentSessionStore.class,
            io.github.itaudio.agentplatform.spi.governance.store.SessionEventStore.class,
            io.github.itaudio.agentplatform.spi.governance.store.CredentialStore.class,
            io.github.itaudio.agentplatform.spi.governance.store.AuditEventStore.class);

    /**
     * 治理面契约必须存在于 SPI 层（R-T5-2）。
     */
    @Test
    void governanceContractsLiveInTheSpiLayer() {
        for (Class<?> contract : GOVERNANCE_CONTRACTS) {
            assertThat(contract.getName())
                    .as("治理面契约必须位于 SPI 层")
                    .startsWith("io.github.itaudio.agentplatform.spi.governance.");
        }
    }

    /**
     * 治理面契约的签名里不得出现任何技术栈类型（R-T5-2）。
     */
    @Test
    void governanceContractsMustNotExposeTechnologyStackTypes() {
        List<String> violations = new ArrayList<>();

        for (Class<?> contract : GOVERNANCE_CONTRACTS) {
            for (java.lang.reflect.Method method : contract.getDeclaredMethods()) {
                checkType(method.getGenericReturnType(), contract,
                        "方法 " + method.getName() + " 的返回类型", violations);
                for (int index = 0; index < method.getGenericParameterTypes().length; index++) {
                    checkType(method.getGenericParameterTypes()[index], contract,
                            "方法 " + method.getName() + " 的第 " + (index + 1) + " 个参数", violations);
                }
            }
            for (java.lang.reflect.Constructor<?> constructor : contract.getDeclaredConstructors()) {
                for (int index = 0; index < constructor.getGenericParameterTypes().length; index++) {
                    checkType(constructor.getGenericParameterTypes()[index], contract,
                            "构造器第 " + (index + 1) + " 个参数", violations);
                }
            }
            java.lang.reflect.RecordComponent[] components = contract.getRecordComponents();
            if (components != null) {
                for (java.lang.reflect.RecordComponent component : components) {
                    checkType(component.getGenericType(), contract,
                            "字段 " + component.getName(), violations);
                }
            }
        }

        assertThat(violations)
                .as("治理面契约不得暴露任何技术栈类型")
                .isEmpty();
    }

    /**
     * 治理面契约不得提供返回 {@code Object} 的擦除访问器。
     */
    @Test
    void governanceContractsMustNotExposeErasureAccessors() {
        List<String> violations = new ArrayList<>();

        for (Class<?> contract : GOVERNANCE_CONTRACTS) {
            for (java.lang.reflect.Method method : contract.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getReturnType() == Object.class) {
                    violations.add(contract.getSimpleName() + "." + method.getName() + "()");
                }
            }
        }

        assertThat(violations)
                .as("治理面契约不得提供返回 Object 的擦除访问器")
                .isEmpty();
    }

    /**
     * 存储 SPI 的方法签名里不得出现租户参数。
     *
     * <p><b>这是「租户过滤强制注入」的结构性保证</b>：
     * 业务代码<b>没有</b>传入租户的机会，
     * 因此"忘了传租户导致跨租户泄露"这一类缺陷在类型层面就不存在。
     */
    @Test
    void storeContractsMustNotExposeTenantParameters() {
        List<Class<?>> stores = List.of(
                io.github.itaudio.agentplatform.spi.governance.store.AgentDefinitionStore.class,
                io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore.class,
                io.github.itaudio.agentplatform.spi.governance.store.AgentShareStore.class,
                io.github.itaudio.agentplatform.spi.governance.store.AgentSessionStore.class,
                io.github.itaudio.agentplatform.spi.governance.store.SessionEventStore.class,
                io.github.itaudio.agentplatform.spi.governance.store.CredentialStore.class,
                io.github.itaudio.agentplatform.spi.governance.store.AuditEventStore.class,
                io.github.itaudio.agentplatform.spi.governance.CurrentVersionPointer.class);

        List<String> violations = new ArrayList<>();
        for (Class<?> store : stores) {
            for (java.lang.reflect.Method method : store.getDeclaredMethods()) {
                for (java.lang.reflect.Parameter parameter : method.getParameters()) {
                    if ("tenantId".equals(parameter.getName())) {
                        violations.add(store.getSimpleName() + "#" + method.getName()
                                + "(" + parameter.getName() + ")");
                    }
                }
            }
        }

        assertThat(violations)
                .as("存储 SPI 不得暴露 tenantId 参数 —— 租户过滤必须由存储层强制注入")
                .isEmpty();
    }

    /**
     * 审计存储 SPI 不得提供修改或删除操作。
     *
     * <p>「审计记录不应被业务方直接修改或删除」这条要求的结构性保证。
     */
    @Test
    void auditStoreMustNotExposeMutationOperations() {
        List<String> violations = new ArrayList<>();
        for (java.lang.reflect.Method method :
                io.github.itaudio.agentplatform.spi.governance.store.AuditEventStore.class
                        .getDeclaredMethods()) {
            String name = method.getName().toLowerCase(java.util.Locale.ROOT);
            if (name.contains("update") || name.contains("delete")
                    || name.contains("remove") || name.contains("clear")) {
                violations.add(method.getName());
            }
        }

        assertThat(violations)
                .as("审计存储 SPI 不得提供修改或删除方法")
                .isEmpty();
    }

    /**
     * SPI 的字节码里不得出现框架类型。
     */
    @Test
    void spiClassesMustNotReferenceTheAgentScopeFramework() throws IOException {
        Path classesRoot = Path.of("target", "classes");
        assertThat(classesRoot).as("SPI 编译产物目录必须存在").isDirectory();

        List<Path> classFiles;
        try (Stream<Path> paths = Files.walk(classesRoot)) {
            classFiles = paths.filter(path -> path.toString().endsWith(".class")).toList();
        }

        List<String> offending = new ArrayList<>();
        for (Path classFile : classFiles) {
            String content = new String(Files.readAllBytes(classFile), StandardCharsets.ISO_8859_1);
            if (content.contains("io/agentscope")) {
                offending.add(classesRoot.relativize(classFile).toString());
            }
        }

        assertThat(offending)
                .as("SPI 编译产物不得引用 io/agentscope")
                .isEmpty();
    }

    /**
     * 判断类型（含泛型实参、数组元素类型）是否属于被禁的技术栈。
     *
     * @param type       待检查的类型
     * @param owner      拥有该签名的类型
     * @param position   签名位置描述
     * @param violations 违规收集器
     */
    private static void checkType(
            java.lang.reflect.Type type, Class<?> owner, String position, List<String> violations) {
        if (type instanceof Class<?> raw) {
            String name = raw.getName();
            boolean forbidden = name.startsWith("java.sql.")
                    || name.startsWith("javax.sql.")
                    || name.startsWith("org.postgresql.")
                    || name.startsWith("org.springframework.")
                    || name.startsWith("io.agentscope.")
                    || name.startsWith("com.fasterxml.jackson.")
                    || name.startsWith("org.springframework.jdbc.");
            if (forbidden) {
                violations.add(owner.getSimpleName() + " 的" + position + " 引用了 " + name);
            }
            if (raw.isArray()) {
                checkType(raw.getComponentType(), owner, position, violations);
            }
            return;
        }
        if (type instanceof java.lang.reflect.ParameterizedType parameterized) {
            checkType(parameterized.getRawType(), owner, position, violations);
            for (java.lang.reflect.Type argument : parameterized.getActualTypeArguments()) {
                checkType(argument, owner, position, violations);
            }
        }
    }
}

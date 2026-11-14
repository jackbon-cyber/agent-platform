# agent-platform-server 部署说明

本文档描述**智能体平台服务端**（治理面）的本地部署步骤。
文档内容与实现一一对应：本文提到的每个配置项、环境变量与端点，都能在源码中找到对应实现。

> **范围声明**
>
> 本期（tasks.md §9）**不引入数据库**：治理面数据存放在**进程内存储**中
> （实现见 `runtime` 模块的 `runtime.store` 包，经治理面存储 SPI 抽象）。
> 进程重启后数据丢失；本期定位是「治理面契约与语义落地」，不是生产持久化方案。
> 后续替换为数据库实现时，**存储 SPI 签名不变**，服务层与业务代码无需改动。

---

## 一、依赖中间件清单

### 1.1 必需

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 21+ | 构建与运行 |
| Maven | 3.9+ | 构建 |
| Spring Boot | 3.3.5 | 由父 POM 的 `spring-boot-dependencies` BOM 统一管理 |

### 1.2 本期不依赖（但为后续能力预留）

| 组件 | 何时需要 | 说明 |
|---|---|---|
| PostgreSQL + pgvector | 替换进程内存储时 | 长期记忆默认实现走真实 JDBC（`adapter` 模块已含驱动） |
| mem0 | 启用外部情景记忆时 | `adapter` 模块已含 HTTP 客户端实现 |
| Kubernetes | 启用集群沙箱时 | `adapter` 模块已含 K8s 后端实现 |
| OpenTelemetry Collector | 采集链路时 | 链路走 OTel；本地不启动 Collector 也不影响启动 |

**启动顺序**：本期服务端**无外部中间件依赖**，单独启动即可：

```
1. 构建：mvn -f agent-platform/pom.xml clean install -DskipTests
2. 启动：java -jar agent-platform/agent-platform-server/target/agent-platform-server-0.1.0-SNAPSHOT-exec.jar
```

> **为什么可执行包带 `-exec` 后缀**：本模块同时是**库**（被 `agent-platform-maven-plugin`
> 等模块以 `<dependency>` 引用）与**可执行服务**。
> Spring Boot 的 `repackage` 默认会替换主构件，胖包里的业务类位于 `BOOT-INF/classes/` 之下，
> 依赖方在编译期就读不到它们。因此可执行包挂 `exec` classifier，
> 主构件保持为普通 jar（类在根目录，可被正常依赖），
> 可执行胖包以 `-exec.jar` 并存 —— 两种交付形态各归其位。

接入外部中间件后的顺序（后续变更）：
```
1. PostgreSQL（+ pgvector 扩展）
2. mem0（若启用）
3. 平台服务端
```

---

## 二、环境变量

| 环境变量 | 默认值 | 对应配置键 | 作用 |
|---|---|---|---|
| `AGENT_PLATFORM_PORT` | `8080` | `server.port` | 监听端口 |
| `AGENT_PLATFORM_TENANT_ID` | `default` | `agent-platform.tenant-id` | **当前租户标识** |
| `AGENT_PLATFORM_SESSION_TURN_WAIT_MILLIS` | `5000` | `agent-platform.session-turn-wait-millis` | 同一会话并发请求的最长等待毫秒数 |
| `AGENT_PLATFORM_SESSION_EVENT_REPLAY_LIMIT` | `1024` | `agent-platform.session-event-replay-limit` | 会话事件流的回放条数 |
| `AGENT_PLATFORM_CREDENTIAL_KEY` | 空 | `agent-platform.credential-key` | 凭据加密密钥（Base64 的 16/24/32 字节） |
| `AGENT_PLATFORM_CREDENTIAL_KEY_ID` | `default-key` | `agent-platform.credential-key-id` | 凭据加密密钥标识 |

### 2.1 各配置键的实际作用

配置键**要么真生效，要么不登记**（R-T5-5）。上表每个键都在装配时被读取：

| 配置键 | 在何处被读取 | 实际影响 |
|---|---|---|
| `agent-platform.tenant-id` | `PlatformServerProperties#tenantIdOrDefault` → `DefaultTenantResolver` | 决定全部业务记录的租户标识；存储层按它过滤 |
| `agent-platform.session-turn-wait-millis` | `PlatformServerProperties#turnWaitMillisOrDefault` → `SessionManager` | `> 0` 时并发请求**等待**；`= 0` 时并发请求**立即拒绝**（返回 `SESSION_BUSY`） |
| `agent-platform.session-event-replay-limit` | `PlatformServerProperties#eventReplayLimitOrDefault` → `SessionEventStream` | 新订阅者能收到最近多少条历史事件 |
| `agent-platform.credential-key` | `PlatformServerConfiguration#credentialCipher` | 凭据加密密钥；**留空则生成随机密钥**（仅限本地开发，重启后旧密文不可解） |
| `agent-platform.credential-key-id` | `PlatformServerConfiguration#credentialCipher` | 密钥标识；随密文存储，密钥轮换后旧密文仍带旧标识 |

### 2.2 生成凭据加密密钥

```bash
# 生成 32 字节（AES-256）随机密钥
openssl rand -base64 32
```

```bash
export AGENT_PLATFORM_CREDENTIAL_KEY="<上一步的输出>"
export AGENT_PLATFORM_CREDENTIAL_KEY_ID="key-2026-11"
```

---

## 三、本地部署步骤

```bash
# 1. 构建全部模块
cd <仓库根目录>
mvn -f agent-platform/pom.xml clean install -DskipTests -T 1

# 2. 启动服务端
java -jar agent-platform/agent-platform-server/target/agent-platform-server-0.1.0-SNAPSHOT-exec.jar

# 3. 验证
curl http://localhost:8080/actuator/health
# 期望：{"status":"UP", ...}
```

### 3.1 冒烟验证（发布 → 查询 → 审计）

```bash
# 发布一个智能体版本
curl -X POST http://localhost:8080/api/v1/agents \
  -H 'Content-Type: application/json' \
  -d '{"agentName":"demo","version":"1.0.0","specYaml":"metadata:\n  name: demo\n  version: 1.0.0\n","owner":"ops","actor":"ops"}'

# 查询全部版本
curl http://localhost:8080/api/v1/agents/demo/versions

# 查询当前生效版本
curl http://localhost:8080/api/v1/agents/demo/current

# 检索审计
curl "http://localhost:8080/api/v1/audit?actor=ops"
```

---

## 四、REST API 一览

| 方法 | 路径 | 说明 |
|---|---|---|
| `POST` | `/api/v1/agents` | 发布一个新版本 |
| `GET` | `/api/v1/agents/{name}/versions` | 列出全部版本（含已归档） |
| `GET` | `/api/v1/agents/{name}/current` | 查询当前生效版本 |
| `POST` | `/api/v1/agents/{name}/rollback` | 回滚到历史版本 |
| `POST` | `/api/v1/agents/{name}/archive` | 归档一个版本 |
| `POST` | `/api/v1/agents/{name}/shares` | 共享给指定主体 |
| `GET` | `/api/v1/agents/visible?subject=…` | 列出某主体可见的智能体 |
| `POST` | `/api/v1/sessions` | 创建会话 |
| `POST` | `/api/v1/sessions/{id}/resume` | 续用会话 |
| `GET` | `/api/v1/sessions/{id}` | 查询会话 |
| `POST` | `/api/v1/sessions/{id}/terminate` | 终止会话 |
| `GET` | `/api/v1/sessions/{id}/events` | 查询会话事件 |
| `POST` | `/api/v1/credentials` | 登记凭据（明文立即加密存储） |
| `GET` | `/api/v1/credentials` | 列出凭据元信息 |
| `GET` | `/api/v1/credentials/{name}` | 查询凭据元信息 |
| `POST` | `/api/v1/credentials/{name}/rotate` | 轮换凭据 |
| `GET` | `/api/v1/audit` | 检索审计事件 |

**错误码**（统一响应体 `ApiError`）：

| 错误码 | HTTP 状态 | 含义 |
|---|---|---|
| `INVALID_ARGUMENT` | 400 | 参数缺失或非法 |
| `NOT_FOUND` | 404 | 资源不存在（含跨租户不可见） |
| `SESSION_TERMINATED` | 409 | 会话已终止，拒绝新输入 |
| `SESSION_BUSY` | 409 | 会话被占用，并发请求被拒绝 |
| `CONFLICT` | 409 | 状态冲突（如回滚目标版本不存在） |
| `INTERNAL_ERROR` | 500 | 内部错误 |

**路径中的租户维度**：本期为单租户，路径不带租户段（由 `DefaultTenantResolver` 提供固定租户）。
切多租户时在路径上加 `/{tenantId}`，业务代码不变。

---

## 五、Actuator 端点

已暴露的端点（`management.endpoints.web.exposure.include`）：

| 端点 | 用途 |
|---|---|
| `/actuator/health` | 健康检查（`show-details: always`） |
| `/actuator/info` | 应用信息 |
| `/actuator/metrics` | 指标 |
| `/actuator/env` | 环境属性 |
| `/actuator/loggers` | 日志级别 |

未暴露（需显式开启）：`shutdown`、`refresh`、`heapdump`、`threaddump` 等敏感端点。

---

## 六、多租户切换

本期以**单租户方式**运行，但数据模型与查询层已为多租户预留：

- 所有业务实体携带 `tenantId`，且 `tenantId` 参与唯一性约束与索引；
- **存储 SPI 的方法签名里没有租户参数** —— 租户过滤由存储层按当前上下文强制注入，
  业务代码**没有**传入租户的机会；
- **「当前生效版本」指针按 `(tenantId, agentName)` 复合键分键** ——
  两个租户持有同名智能体时，一方的发布或归档**不会**清掉另一方的生效版本指针；
- 切换多租户时只需替换 `TenantResolver` 的实现（从网关令牌解析租户），
  **业务代码一行不改**。

```java
@Bean
public TenantResolver tenantResolver() {
    // 多租户实现：按网关透传的令牌解析租户
    return token -> Optional.ofNullable(parseTenant(token)).orElse("default");
}
```

### 6.1 「当前生效版本」指针是共享契约

「哪个版本当前生效」是**智能体级别的状态**，由 `CurrentVersionPointer` 契约承载：

| 组件 | 角色 |
|---|---|
| `spi/governance/CurrentVersionPointer` | 指针契约（方法签名零租户参数） |
| `runtime/store/InMemoryCurrentVersionPointer` | 进程内实现，键为 `(tenantId, agentName)` |
| `server/service/AgentRegistryService` | **写**指针（发布 / 回滚 / 归档） |
| `runtime/AgentRuntime` | **读**指针（按名称装配时的版本口径） |

因为读写的是**同一份指针**，注册中心与运行时装配入口对「当前生效版本」的答案永远一致 ——
回滚到 `1.0.0` 之后，两边都答 `1.0.0`，而不是一个答 `1.0.0`、另一个按版本登记顺序答 `1.1.0`。

---

## 六之二、审计中心的六类动作

9.9 要求审计覆盖六类动作。前四类由治理面服务直接产出，后两类由**运行期行为**产出：

| 动作 | 产出位置 | 触发方式 |
|---|---|---|
| `DEFINITION_CHANGED` / `AGENT_PUBLISHED` / `AGENT_ROLLED_BACK` / `AGENT_ARCHIVED` / `AGENT_SHARED` | `AgentRegistryService` | 注册中心操作 |
| `CREDENTIAL_CHANGED` | `CredentialService` | 凭据登记 / 轮换 |
| `TOOL_INVOKED` | `McpToolGateway` → `AuditService` | **真实的 MCP 工具调用** |
| `PERMISSION_DENIED` | `McpToolGateway` → `AuditService` | **真实的、被权限策略拒绝的调用** |
| `RUN_SUCCEEDED` / `RUN_FAILED` | `AgentRuntime` → `AuditService` | **真实的一次运行** |

### 6.2.1 MCP 审计与治理面审计的桥接

core 层的 `McpToolGateway` 经 `McpAuditSink` 契约记录每一次 MCP 调用。
`AuditService` **同时实现** `McpAuditSink` 与 `GovernanceAuditRecorder`，
装配时即由它承接 —— 因此 MCP 调用与权限拒绝**直接进 `/api/v1/audit`**，
而不是落进某个进程内存储后与治理面审计中心失联。

状态到动作的映射：

| MCP 调用状态 | 审计动作 | 审计结果 |
|---|---|---|
| `PERMISSION_DENIED` | `PERMISSION_DENIED` | `DENIED` |
| `SUCCESS` | `TOOL_INVOKED` | `SUCCESS` |
| 其余（`TOOL_FAILED` / `RATE_LIMITED` / `ERROR`） | `TOOL_INVOKED` | `FAILURE` |

权限拒绝单独成动作，是因为它的**处置**与「执行了但失败」不同 ——
被拒绝的工具**未被执行**，这两者必须可区分。

---

## 七、凭据安全约束

- 凭据以 **AES-256-GCM** 密文存储（`AesGcmCredentialCipher`，JDK 自带 JCE，无第三方加密库）；
- **查询接口只返回元信息**（`CredentialMetadata`）—— 该类型在结构上就没有承载密文或明文的字段；
- 凭据明文**不出现在**链路属性、日志与审计记录中 —— 由 `CredentialLeakGuard` 在入库前遮蔽；
- 轮换后使用新值，旧凭据不再被使用（版本号递增，密文被替换）。

**生产部署必须显式配置 `AGENT_PLATFORM_CREDENTIAL_KEY`** —— 留空会生成随机密钥，
进程重启后已登记的凭据将无法解密。

---

## 八、模块与边界

| 模块 | 职责 | 关键约束 |
|---|---|---|
| `agent-platform-spi` | 治理面契约（租户解析、存储 SPI、注册中心客户端、凭据加密器） | 零框架依赖；签名零技术栈类型 |
| `agent-platform-runtime` | 运行时装配入口、会话管理、会话事件流、进程内存储实现 | 框架类型不出现在公开签名上 |
| `agent-platform-server` | Spring Boot 应用：服务、REST API、Actuator、凭据加密 | 存储以接口类型暴露，便于替换 |
| `agent-platform-starter` | 自动配置与配置约定（`agent-platform.*`） | 全部 Bean 带 `@ConditionalOnMissingBean` |

**边界不变量**（由各模块的边界守护测试保证）：

- `agent-platform-core` 编译产物字节码**零** `io/agentscope`；
- `agent-platform-adapter` 公开 API 零框架类型、零返回 `Object` 的公开方法；
- `agent-platform-spi` / `agent-platform-spec` 零 agentscope 依赖；
- SPI 公开契约零擦除访问器、零技术栈类型；
- 能力标识全表 = 14 项；
- `SandboxPolicy` 不含 `backend` 字段。

---

## 九、与 Maven Plugin 的对接形态

`agent:deploy` goal（tasks.md 8.8/8.9）通过 **`AgentRegistryClient` SPI** 调用注册中心，
而不是直接依赖 REST：

```java
AgentRegistryClient client = ...;   // 进程内实现或未来的 HTTP 实现
client.publish(new AgentRegistryClient.PublishRequest(
        "my-agent", "1.0.0", specYaml, "team-a", "maven-plugin"));
client.rollback("my-agent", "1.0.0", "maven-plugin");
client.archive("my-agent", "1.0.0", "maven-plugin");
```

SPI 签名零技术栈类型，因此插件可复用同一份契约 ——
本地构建用进程内实现，生产部署换成 HTTP 实现，**插件代码不改**。

> **为什么回滚与归档要传操作主体**：审计记录必须有**真实主体**才可追溯。
> 若实现方把主体硬编码成固定的字符串（如 `"maven-plugin"`），
> 审计里就只剩一个永远相同的值 —— 谁做的操作无从追起。
> 因此 `rollback` / `archive` 与 `publish` / `share` 一样显式接收 actor。

---

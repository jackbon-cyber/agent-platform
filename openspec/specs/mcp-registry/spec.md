# mcp-registry Specification

## Purpose
定义 MCP 服务器/工具定义的控制面登记与发现：以「服务器名+版本」为键的目录事实（端点、工具清单、参数 Schema、命名空间），使 Agent 工具发现有一个唯一、可校验、可降级的来源。它与实例注册表（`config.registry`，运行时寻址）分工：本需求管「有哪些 AI 能力以哪个版本对外」，实例注册表管「哪个进程在跑」。

## Requirements

### Requirement: MCP 服务器以名+版本幂等注册

同一 `(serverName, version)` 的重复注册 SHALL 更新已有条目而非报错或产生重复条目，且 SHALL 保留首次注册时刻。注销不存在的服务器 SHALL 幂等成功。

#### Scenario: 重复注册幂等更新
- **WHEN** 调用方以相同 `(serverName, version)` 第二次注册
- **THEN** 目录中仍只有一条该服务器记录，且其首次注册时刻与首次注册时相同

#### Scenario: 注销不存在的服务器幂等
- **WHEN** 调用方注销一个从未注册的 `(serverName, version)`
- **THEN** 调用成功返回且目录不变

### Requirement: 工具参数 Schema 在契约层校验

每个工具的 `parameters` MUST 为 `type=object` 且含 `properties` 映射的 JSON Schema；不合法的注册请求 MUST 在构造期被拒绝并给出可定位到工具名的错误。

#### Scenario: 非对象型参数定义被拒绝
- **WHEN** 注册请求中某工具的 parameters 为 `{type: string}`
- **THEN** 构造注册请求即抛出非法参数异常，错误信息包含该工具名

#### Scenario: 缺少 properties 被拒绝
- **WHEN** 某工具 parameters 为 `{type: object}`（无 properties）
- **THEN** 构造注册请求被拒绝

### Requirement: 工具发现带命名空间前缀

目录发现返回的工具调用名 SHALL 为命名空间前缀 + 工具原名，且提供原始名与调用名两个视图；前缀为空时调用名即原名。

#### Scenario: 带前缀发现
- **WHEN** 服务器注册时命名空间为 `contract.ns.` 且工具名为 `query_order`
- **THEN** 发现结果中该工具的调用名为 `contract.ns.query_order`、原名为 `query_order`

### Requirement: 降级事实显式声明

每个实现 SHALL 通过能力维度声明是否降级：进程内本地实现声明 `degraded=true`，HTTP 生产实现声明 `degraded=false`。未声明实现 MUST NOT 被装配。

#### Scenario: 本地实现声明降级
- **WHEN** 查询本地实现的 capability
- **THEN** `degraded` 属性为 `true`

### Requirement: 空目录查询返回空而非报错

无任何注册时，清单列举与工具发现 SHALL 返回空列表；按名+版本查找不存在的条目 SHALL 返回空。一切空白参数 SHALL 被拒绝。

#### Scenario: 空目录列举
- **WHEN** 新建干净实现后立即列举
- **THEN** 返回空列表且不抛异常

#### Scenario: 空白参数被拒绝
- **WHEN** 以空白服务器名查找
- **THEN** 抛出非法参数异常

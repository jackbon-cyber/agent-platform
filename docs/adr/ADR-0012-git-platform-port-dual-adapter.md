# ADR-0012　Git 平台抽象为端口，Gitea 与 GitLab 双实现

- **状态**：已采纳
- **日期**：2026-11-29
- **关联**：design.md D5；`GitPlatformPort`；`GiteaAdapter`；`GitLabAdapter`；openspec 变更 `add-loop-multi-agent-closure`

## 背景

闭环的 FIX 线需要把修复交给外部 Git 平台：提单（Issue）、提交修复（分支 + 提交 + MR）、触发构建。这三个动作在 GitLab 与 Gitea 上都有对应 API，但**形态与调用方式不同**（GitLab 用 Merge Request，GitLab CI；Gitea 用 Pull Request，Actions）。

同时，本地验证有一个硬约束：**本机总内存 7.9GB，可用仅 1.2GB**，而 GitLab CE 的镜像体积与初始化内存需求都远超这个余量，其镜像 CDN 在本环境也出现 DNS 解析失败。

如果把 GitLab 客户端写死进业务代码，本地验证就跑不起来；如果因此放弃本地端到端验证，闭环方案就只剩「代码写完了，但没跑通过」—— 那不构成可落地的证据。

## 选项

| 选项 | 说明 | 评价 |
|---|---|---|
| A. 直接依赖 gitlab4j，只写 GitLab 实现 | 最简单 | 本地验证跑不起来（内存 + 镜像不可达），端到端闭环无法验证 |
| B. 只定义端口不实现，靠手工操作 Git 平台 | 避开实现成本 | 闭环的「修复交付」环节无法自动，验证断在 MR 之前 |
| **C. 定义 `GitPlatformPort`，提供 Gitea 与 GitLab 两个实现** | 端口抽象 + 双实现 | **选定** |
| D. 抽象成通用 Git 协议（裸 git 命令 + 自建 Issue 表） | 最轻 | 失去 CI 触发与 Issue 管理能力，「提单」这一环退化 |

## 决策

采纳 **C**。

- 新增端口 `GitPlatformPort`，三个动作：`openIssue` / `submitFix` / `triggerBuild`
- 提供 `GiteaAdapter`（本地验证）与 `GitLabAdapter`（生产）两个实现
- **端口不提供 `merge` 动作**

## 理由

**这与平台既有的端口哲学完全同构。** ADR-0001 确立的规则是「端口在 `spi`，实现在 `adapter`，路由在 `core`」；ADR-0004 确立的是「实现选择由配置驱动」。Git 平台正是这样一个「厂商可替换」的技术选型 —— GitLab 与 Gitea 都合理，只是本次本地环境只能跑后者。

**端口不含 merge 的理由，与 ADR-0011 同源。** 文章要求「开发 Agent 不能修改验收口径，也不能直接把问题关闭」。合并是人工闸门的最后一道 —— 端口层面不提供 merge 方法，就从能力上杜绝了 AI 侧调用它的可能；**不给能力，比给能力再加限制更可靠**。FIX 角色的工具权限里同时把 `git.merge` 标为 `DENY`，形成双重保障。

**契约只依赖共同语义。** Gitea 用 Actions、GiteLab 用 Pipeline，触发机制不同。但「提交修复后触发构建」是两者共有的语义，因此 `triggerBuild` 的契约只承诺这一点，具体触发方式由实现内部处理 —— **不让契约泄漏厂商差异**。

## 代价

- 两个实现意味着双份工作量，以及**两份实现都要有契约测试**
- 本地验证的是 Gitea 而非 GitLab，两者的 CI 行为存在差异

为控制第二个代价，契约测试采用**共享套件**：`GitPlatformPortContract` 定义一套测试，Gitea 与 GitLab 各跑一遍。这样「本地验证通过」才真正意味着「生产可用」，而不是两套各自通过的测试。

## 验证方式

- `GitPlatformPortContract`：一套测试，两个实现各跑一遍；Gitea 在本地 CI 跑，GitLab 在有凭据 环境跑
- 契约测试断言端口的动作集合恰为三个，**不含 merge**
- 装配期校验：`loop.git.platform` 未选定实现时报可定位错误，**不静默降级为空实现** —— 与 ADR-0002 的「无扫描器时拒绝而不是放行」同一取向

## 补充：第三个实现 —— 降级实现

除 Gitea 与 GitLab 外，平台还提供 `DegradedGitPlatformAdapter`：

- `openIssue` 返回 `local-issue-N`，`submitFix` 返回 `local-fix-N`，**不真正执行**；
- 动作被记录到本地日志，便于事后追溯「本来会发生什么」。

**为什么降级实现不静默放行**：降级实现的语义是「用更弱但仍然正确的手段达成同样的目的」。
「提单成功但其实什么都没发生」是**最危险的一类静默降级** ——
它会让闭环看起来跑通了，而实际上没有任何东西被提交。

因此降级事实必须**显式可见**：

- `PortCapability.DEGRADED` 如实声明为 `"true"`；
- `LoopGitPlatformRegistry` 保留降级标记与原因；
- `GET /api/v1/loop/wiring` 如实报告 `gitPlatformDegraded`。

**装配期校验不因降级而失败** —— 降级是**合法的部署形态**
（本地验证、演示环境都用它），校验器只要求它「被显式标注」，不要求它「不是降级的」。

## 补充：为什么触发构建的实现细节不泄漏到契约

Gitea 用 Actions（`workflow_dispatch` 事件），GitLab 用 Pipeline（`POST /projects/:id/pipeline`）。
两者的端点、请求体与响应结构完全不同。

契约只承诺**共同语义**：「提交修复后触发一次构建，返回构建标识」。
具体触发方式由实现内部处理：

- Gitea 实现把工作流名写死为部署侧约定的 `loop-verify`；
- GitLab 实现使用目标分支作为 ref。

**不让契约泄漏厂商差异** —— 换 Git 平台时，调用方（闭环的 FIX 线）代码不变。
若契约暴露了「工作流名」这种厂商概念，换平台就意味着改契约与全部调用方。

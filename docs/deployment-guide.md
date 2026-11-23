# 部署指南　两种 profile 怎么选、怎么起

> **本文件已被 [部署手册](deployment-runbook.md) 取代。**
>
> 部署手册是这份文档的超集 —— 同样的内容，外加：
> 裸机 / K8s 部署路线、生产部署必须知道的六件事、上线检查清单。
> 两份文档并存会让「以哪份为准」变成一个需要回答的问题，
> 所以旧文档在此保留为**入口**，正文不再维护。
>
> 新增或修改部署相关说明，请改 [部署手册](deployment-runbook.md)。

---

## 本页保留的内容

<details>
<summary>摘要视图 —— 一句话版</summary>

| 你的处境 | 选哪个 profile |
|---|---|
| 第一次部署，运维团队只有几个人 | `default`（四个部署单元先由一个进程承载） |
| 已有 Kubernetes 平台，需要各服务独立扩缩容 | `default`（四进程，按流量特征分别扩容） |
| 有严格合规要求（每个能力域独立审计、独立部署） | `layer-by-layer`（17 层各一个部署单元） |
| 想先看看分层长什么样 | `default` |

**两个 profile 的层集合完全相同** —— 都是 17 层，每层恰好归属一个部署单元。
所以这不是「功能多少」的选择，是「运维复杂度」的选择。
依据见 [ADR-0007](adr/ADR-0007-layering-vs-deployment-unit.md)。

</details>

## 相关文档

- **[部署手册](deployment-runbook.md)** —— 从零把平台跑起来（**主文档**）
- [接入手册](onboarding-guide.md) —— 怎么在工程里用上 17 层能力
- [17 层逐层讲解](layers/README.md) —— 每层解决什么问题
- [二次开发指南](secondary-development.md) —— 写厂商适配器
- [已知限制](known-limitations.md) —— 还没做到的部分

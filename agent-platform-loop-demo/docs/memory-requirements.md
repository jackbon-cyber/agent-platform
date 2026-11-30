# 闭环验证的内存约束说明

## 一、本机实测数据

| 项 | 实测值 |
|---|---|
| 总内存 | 7.9 GB |
| 可用内存（空闲时） | 1.9 GB |
| Docker Desktop 版本 | 29.5.2（Linux 容器引擎） |
| JDK | 21（`F:\tools\jdk21\jdk-21.0.13+9`） |
| Chrome / chromedriver | 158.0.8127.36（版本必须主版本一致） |

## 二、为什么本机用 Gitea 而不是 GitLab

GitLab CE 的镜像体积约 1.5 GB，初始化阶段还要额外吃掉数百 MB 内存，
而本机可用内存只有 1.9 GB —— 容器起不来。
Gitea 的镜像体积与内存占用都低一个数量级，能在本机跑起完整链路。

**这不是能力差异**：GitLab 与 Gitea 的实现由同一套契约测试
（`GitPlatformContractTest`）覆盖，闭环语义完全一致。
生产环境把 `agent-platform.ports.loop-git-platform.implementation`
从 `loop.git.platform.gitea` 改成 `loop.git.platform.gitlab` 即可，
闭环代码一行不改。

## 三、四个服务的内存占用（估算）

| 服务 | 常驻内存 | 说明 |
|---|---|---|
| `postgres:16-alpine` | ~120 MB | 空载约 30 MB，加上 3 张表与连接 |
| `gitea/gitea:1.22` | ~200 MB | SQLite 后端；用 PostgreSQL 会更高 |
| `loop-demo`（被测应用） | ~180 MB | Spring Boot Web + JVM 堆 |
| `platform`（平台本体） | ~500 MB | 装配了全部 17 层能力，堆较大 |
| **合计** | **~1.0 GB** | 不含 Docker Desktop 自身的 WSL2 虚拟磁盘开销 |

Docker Desktop 自身（WSL2 后端）约占 **1.2 GB**。
因此「Docker Desktop + 四个容器」的峰值需求约 **2.2 GB**。

## 四、最小内存要求

| 场景 | 建议可用内存 |
|---|---|
| 跑闭环验证（Docker Desktop + 四容器） | **≥ 4 GB** |
| 只跑平台本体（不用容器，内存态任务表） | ≥ 2 GB |
| 只跑 demo 模块单元测试（不启浏览器） | ≥ 1 GB |
| 跑 demo 模块的 Selenium 端到端用例 | ≥ 2 GB |

## 五、本机释放内存的步骤

1. **关闭 Docker Desktop 后再跑非容器任务** —— 它独占约 1.2 GB。
2. 关闭浏览器（Chrome 单进程标签页常驻 200–500 MB）。
3. 关闭 IDE 的索引与后台构建（本仓库 Maven 全量构建峰值约 800 MB）。
4. 结束残留的 Java 进程：
   ```powershell
   Get-Process java -ErrorAction SilentlyContinue | Stop-Process -Force
   ```
5. 清理 Windows 内存：
   ```powershell
   # 释放待机内存（需要管理员）
   Clear-RecycleBin -Force -ErrorAction SilentlyContinue
   ```

## 六、本地不用容器的降级跑法

若内存确实不足，可以只用「平台 + demo」两个 JVM 进程，
任务表与 Git 平台都走**降级实现**：

```powershell
# 1. 启动被测应用
$env:JAVA_HOME = "F:\tools\jdk21\jdk-21.0.13+9"
java -jar agent-platform-loop-demo\build\agent-platform-loop-demo-0.1.0-SNAPSHOT-exec.jar

# 2. 启动平台（任务表走内存态，Git 平台走本地记录）
$env:AGENT_PLATFORM_LOOP_ENABLED = "true"
$env:AGENT_PLATFORM_LOOP_TASK_TABLE_IMPLEMENTATION = "loop.task.table.in-memory"
$env:AGENT_PLATFORM_LOOP_GIT_PLATFORM_IMPLEMENTATION = "loop.git.platform.degraded"
java -jar agent-platform-server\build\agent-platform-server-0.1.0-SNAPSHOT-exec.jar
```

**降级跑法能验证什么**：状态流转、证据准入、推进权分权、追加式语义、版本三元组 ——
即闭环的**平台语义**。

**降级跑法验证不了什么**：Git 平台的真实提单与提 MR、任务表的持久化与重启恢复。
那两项必须用容器编排验证。

> 降级事实是**显式可见**的：`GET /api/v1/loop/wiring` 会如实报告
> `taskTableDegraded` 与 `gitPlatformDegraded`。
> 脚本第 3 步会把它打印出来 —— 不会出现「以为在跑生产形态，其实跑的是降级」。

## 七、chromedriver 的版本约束

chromedriver 与 Chrome 的**主版本必须一致**，否则会直接报：

```
session not created: This version of ChromeDriver only supports Chrome version N
```

那不是「浏览器没装」，而是**版本不匹配**。

本机 chromedriver 装在 `D:\tools\chromedriver\chromedriver.exe`，
已列入 `LocalChromeDriver` 的候选路径 —— 驱动能就地命中，
Selenium Manager 不会被触发（它会去联网下载浏览器，
在受限网络里会一直等到超时，实测约 5 分钟）。

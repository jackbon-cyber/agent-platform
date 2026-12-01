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

## 三、四个服务的内存占用（实测）

| 服务 | 常驻内存 | 说明 |
|---|---|---|
| `postgres:16-alpine` | ~120 MB | 空载约 30 MB，加上 3 张表与连接 |
| `gitea/gitea:1.22` | ~200 MB | SQLite 后端；用 PostgreSQL 会更高 |
| `gitea-provision` | 瞬时 | 一次性准备任务，跑完即退出（`restart: "no"`） |
| `loop-demo`（被测应用） | ~180 MB | Spring Boot Web + JVM 堆 |
| `platform`（平台本体） | ~500 MB | 装配了全部 17 层能力，堆较大 |
| **合计** | **~1.0 GB** | 不含 Docker Desktop 自身的 WSL2 虚拟磁盘开销 |

Docker Desktop 自身（WSL2 后端）约占 **1.2 GB**。
因此「Docker Desktop + 四个容器」的峰值需求约 **2.2 GB**。

### 3.1 内存受限时的实测症状（重要）

本机实测：可用内存 1.9 GB 时，两个 JVM **同时**启动会出现**启动极慢**：

| 服务 | 实测启动耗时 |
|---|---|
| `loop-demo` | **145 秒** |
| `platform` | **127 秒** |

这个耗时**远超**常规预期（通常 10–20 秒）。
根因是内存不足导致 JVM 频繁 GC 与 CPU 抢占 ——
容器进程的 CPU 占用会飙到 88%–214%，看起来像「卡住了」，其实是在GC 循环里。

**因此有两个后果**：

① 编排的 `docker compose up --wait` 会因为等不到健康检查而失败 ——
   健康检查的窗口是按「服务自身进程启动」设的，不反映「能不能对外提供接口」。
   验证脚本改为自己探测就绪，窗口放宽到 10 分钟。

② **本机可用内存低于 2 GB 时，Docker Desktop 会被 OOM 杀掉** ——
   实测在跑闭环时 Docker Desktop 直接崩溃（WSL2 后端停止），
   现象是「docker 命令报 npipe 连不上」，看起来像 Docker 坏了，
   实际是内存不足。

**规避**：跑容器编排前先按第五节释放内存，把可用内存拉到 **3 GB 以上**。

## 四、最小内存要求

| 场景 | 建议可用内存 |
|---|---|
| 跑闭环验证（Docker Desktop + 四容器） | **≥ 4 GB**（实测 2 GB 会 OOM 掉 Docker） |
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

### 6.1 「手工起进程 + 生产实现」也是一种可用跑法

除了纯降级，还有一条中间路线：不用容器，但把平台指向
**真实 Postgres 与真实 Gitea**（它们可以是别处运行的容器）：

```powershell
$env:AGENT_PLATFORM_LOOP_ENABLED = "true"
$env:AGENT_PLATFORM_LOOP_TASK_TABLE_IMPLEMENTATION = "loop.task.table.jdbc"
$env:AGENT_PLATFORM_LOOP_JDBC_URL = "jdbc:postgresql://localhost:5432/agentplatform"
$env:AGENT_PLATFORM_LOOP_GIT_PLATFORM_IMPLEMENTATION = "loop.git.platform.gitea"
$env:AGENT_PLATFORM_LOOP_GITEA_BASE_URI = "http://localhost:3000"
$env:AGENT_PLATFORM_LOOP_GITEA_API_KEY = "<令牌明文>"
$env:AGENT_PLATFORM_LOOP_GITEA_OWNER = "loopadmin"
$env:AGENT_PLATFORM_LOOP_GITEA_REPOSITORY = "loop-demo"
```

这条路的优点是**只跑一个 JVM**（省内存），
且验证的是**生产形态的实现**（非降级）。

**令牌明文从哪来**：Gitea 的令牌明文只在创建时返回一次。
编排路径由 `gitea-provision.sh` 自动创建并落盘；
手工跑法可以复用编排里的准备任务：

```powershell
docker compose -f agent-platform-loop-demo/docker/loop-verify.compose.yml \
    run --rm gitea-provision
```

它会把令牌打印到输出里（末行 `LOOP_GITEA_TOKEN=...`）。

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

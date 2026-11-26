# 发布前重命名：内部包名 → 公开包名

本仓库最初以内网包名 `io.github.itaudio.agentplatform` 开发。公开发布前，
需要把包名换成中性标识，避免在公开仓库里暴露内部组织结构。

## 为什么用脚本，而不是手工改

644 个 Java 文件、11 个模块的目录结构、以及 pom.xml 坐标都要改。
手工改必然漏，而漏掉一个的后果是**编译期才发现**——
或者更糟，编译通过但运行时按类名反射找不到。

脚本的价值不在于「快」，在于**它不会漏**，并且支持 `--dry-run` 先看清单。

## 用法

```powershell
# 1. 先看会改什么（不写任何文件）
powershell -File tools/rename-package.ps1 -New io.github.<org>.agentplatform -DryRun

# 2. 确认清单没问题，去掉 -DryRun 执行
powershell -File tools/rename-package.ps1 -New io.github.<org>.agentplatform

# 3. 验证
mvn clean install
```

## 脚本做的四件事

| 步骤 | 做什么 | 为什么 |
|---|---|---|
| 1 | 移动 `src/main/java/<旧包路径>` 目录 | 目录必须与 `package` 声明一致，否则编译不过 |
| 2 | 改写全部 `.java` 里的 `package` / `import` | 源码引用 |
| 3 | 改写 `pom.xml` 的 `groupId` 与内部依赖坐标 | Maven 坐标变了，模块间依赖要跟着变 |
| 4 | 改写 `.md` / `.yml` / `.xml` 等配置里的包名引用 | 配置里的包路径（如 `Class.forName`、扫描基包） |

## 两个容易踩的坑（脚本已处理）

**坑 1：旧包名要切到 `platform` 这一层。**
用 `com.company.bj.agent` 会让新包名变成 `...agentplatform.platform.spi` ——
多出一层没意义的 `platform`。正确的切法是 `io.github.itaudio.agentplatform` → `io.github.<org>.agentplatform`。

**坑 2：目录移动要在每个模块做，不只是 `spi`。**
`spi` / `adapter` / `core` / `runtime` / `server` / `starter` / `bi` /
`spec` / `config` / `maven-plugin` / `distribution` 共 11 个模块
都有自己的 `src/main/java/<包路径>`。

## 排除的目录

`target/`、`build/`、`.git/`、`.superpowers/`、`.cursor/`。

其中 `build/` 值得注意：**adapter 模块的构建目录被挪到了 `target/` 之外**
（见 `adapter/pom.xml` 的 `<directory>`），所以只排除 `target/` 会漏掉它 ——
`build/surefire-reports/` 里全是带包名的测试报告 XML。

## 验证清单

重命名后必须确认：

```bash
mvn clean install          # 编译 + 全量测试
```

以及：

- [ ] `git grep "com\.company\.bj"` 无命中（源码与文档）
- [ ] `openspec` 仓也检查一遍 —— 归档的变更文档里引用了包名
- [ ] `agent-platform-archetype` 的 `application.yml` 模板里的包路径已更新
      （**模板里的包路径错了，脚手架生成的工程启动即失败**）
- [ ] `COMPATIBILITY.md` 里的兼容性说明已更新
- [ ] 反射/扫描相关的配置（`Class.forName`、Spring 扫描基包）已更新

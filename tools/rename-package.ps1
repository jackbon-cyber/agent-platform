# 包名重命名脚本（公开仓库用）
#
# 用途：把内部包名 com.company.bj.agent.platform 换成中性包名，
#       使仓库可以公开发布而不暴露内部组织标识。
#
# 关键点：
#   - 旧包名是 com.company.bj.agent.platform（不是 com.company.bj.agent）——
#     因为后者会让新包名变成 ...agentplatform.platform.spi，多一层 platform；
#   - 目录移动要在**每个**含源码的模块里做，不只是 spi；
#   - 先 --DryRun 打印改动清单，确认后再执行。
#
# 用法：
#   powershell -File rename-package.ps1 -New io.github.<org>.agentplatform -DryRun
#   powershell -File rename-package.ps1 -New io.github.<org>.agentplatform

param(
    [Parameter(Mandatory = $true)][string]$New,
    [string]$Old = "com.company.bj.agent.platform",
    [string]$Repo = "d:\myproject\agent-platform",
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"

$oldPath = $Old.Replace('.', '\')
$newPath = $New.Replace('.', '\')

Write-Output "旧包名: $Old"
Write-Output "新包名: $New"
Write-Output "仓库:   $Repo"
if ($DryRun) { Write-Output "模式:   DRY-RUN（不做任何改动）" }
Write-Output ""

# ---- 1. 移动目录（每个含源码的模块都要做，main 与 test 都要） ----
Write-Output "=== 步骤 1：移动源码目录 ==="
$modules = Get-ChildItem $Repo -Directory |
    Where-Object { Test-Path (Join-Path $_.FullName "src\main\java\$oldPath") }
foreach ($module in $modules) {
    # main 与 test 的包目录结构相同 —— 只移 main 会留下 test 在旧目录，
    # 而 package 声明已经改了，编译必然失败。
    foreach ($sourceSet in @("main", "test")) {
        $source = Join-Path $module.FullName "src\$sourceSet\java\$oldPath"
        if (-not (Test-Path $source)) { continue }
        $target = Join-Path $module.FullName "src\$sourceSet\java\$newPath"
        Write-Output "  $($module.Name) [$sourceSet]"
        Write-Output "    $source"
        Write-Output "      -> $target"
        if (-not $DryRun) {
            New-Item -ItemType Directory -Force -Path (Split-Path $target -Parent) | Out-Null
            Move-Item $source $target -Force
        }
    }
}
Write-Output "  受影响模块: $($modules.Count)"

# ---- 1b. 清理搬空后的旧目录 ----
if (-not $DryRun) {
    $leftovers = Get-ChildItem $Repo -Recurse -Directory |
        Where-Object { $_.FullName -match "\\src\\(main|test)\\java\\com(\\[^\\]*)*$" -and -not (Get-ChildItem $_.FullName -Force) }
    foreach ($leftover in $leftovers) {
        Remove-Item $leftover.FullName -Force -Recurse -ErrorAction SilentlyContinue
    }
}

# ---- 2. 改写 package / import ----
Write-Output ""
Write-Output "=== 步骤 2：改写 package 与 import 语句 ==="
$files = Get-ChildItem $Repo -Recurse -Include "*.java" -File |
    Where-Object { $_.FullName -notmatch "\\target\\|\\\.git\\" }
$changed = 0
foreach ($file in $files) {
    $content = [System.IO.File]::ReadAllText($file.FullName, [System.Text.Encoding]::UTF8)
    if (-not $content.Contains($Old)) { continue }
    $updated = $content.Replace($Old, $New)
    $changed++
    if (-not $DryRun) {
        [System.IO.File]::WriteAllText($file.FullName, $updated, (New-Object System.Text.UTF8Encoding($false)))
    }
}
Write-Output "  含旧包名的文件: $changed"

# ---- 3. 改写 pom.xml 的 groupId 与内部依赖坐标 ----
Write-Output ""
Write-Output "=== 步骤 3：改写 pom.xml 坐标 ==="
$poms = Get-ChildItem $Repo -Recurse -Filter "pom.xml" -File |
    Where-Object { $_.FullName -notmatch "\\target\\" }
foreach ($pom in $poms) {
    $content = [System.IO.File]::ReadAllText($pom.FullName, [System.Text.Encoding]::UTF8)
    if (-not $content.Contains($Old)) { continue }
    $rel = $pom.FullName.Replace("$Repo\", "")
    Write-Output "  $rel"
    if (-not $DryRun) {
        $updated = $content.Replace($Old, $New)
        [System.IO.File]::WriteAllText($pom.FullName, $updated, (New-Object System.Text.UTF8Encoding($false)))
    }
}

# ---- 4. 改写文档与配置里的引用 ----
Write-Output ""
Write-Output "=== 步骤 4：改写文档/配置里的包名引用 ==="
$docs = Get-ChildItem $Repo -Recurse -Include "*.md", "*.yml", "*.yaml", "*.xml", "*.json", "*.txt" -File |
    Where-Object { $_.FullName -notmatch "\\target\\|\\\.git\\|\\build\\|\\\.superpowers\\|\\\.cursor\\" }
$docChanged = 0
foreach ($doc in $docs) {
    $content = [System.IO.File]::ReadAllText($doc.FullName, [System.Text.Encoding]::UTF8)
    if (-not $content.Contains($Old)) { continue }
    $rel = $doc.FullName.Replace("$Repo\", "")
    Write-Output "  $rel"
    $docChanged++
    if (-not $DryRun) {
        $updated = $content.Replace($Old, $New)
        [System.IO.File]::WriteAllText($doc.FullName, $updated, (New-Object System.Text.UTF8Encoding($false)))
    }
}
Write-Output "  文档/配置命中: $docChanged"

Write-Output ""
if ($DryRun) {
    Write-Output "=== DRY-RUN 结束，未做任何改动 ==="
    Write-Output "去掉 -DryRun 即执行。"
} else {
    Write-Output "=== 重命名完成 ==="
    Write-Output "下一步："
    Write-Output "  1. mvn clean install  —— 确认编译与测试全绿"
    Write-Output "  2. 检查 openspec 仓是否也引用了旧包名（3 个归档文件）"
}

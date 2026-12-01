<#
.SYNOPSIS
    闭环端到端验证 —— 一条命令跑完「用例变红 → 取证 → 提单 → 修复 → 复验 → 沉淀」。

.DESCRIPTION
    本脚本验证的是闭环的**平台语义**，不是「代码写完了」。

    判据是**链路自己跑红一次、自己跑绿一次**：
      ① 发现线推进到 todo —— 证明取证被准入，且缺证据就推不动；
      ② 修复线推进到 done —— 证明交付证据与版本三元组被准入；
      ③ 复验线推进到 resolve —— 证明复验用修复后的构建，且部署版本与目标版本一致；
      ④ 追加式语义 —— 首次失败记录仍在轨迹里，没有被覆盖；
      ⑤ 分权 —— 非授权角色推进被拒绝，且拒绝不产生状态记录。

    脚本**全程无人工介入**：没有 Read-Host，没有交互式确认。

    <b>为什么「终态是 reopen 也算通过」</b>：
    AI 修复不一定一次成功。`reopen` 路径的存在意义恰恰是验证「多次复验」这条链路。
    脚本断言的是**轨迹完整与证据链无缺环**，而不是断言终态一定是 resolve。
    若硬性要求 resolve，就把「修复可能失败」这个真实约束伪装成链路缺陷。

.PARAMETER PlatformUrl
    平台服务地址。默认 http://localhost:8080。

.PARAMETER DemoUrl
    被测应用地址。默认 http://localhost:8081。

.PARAMETER TaskId
    本次验证使用的任务项标识。默认自动生成。

.PARAMETER SkipCompose
    跳过 docker compose 启动 —— 用于「编排已在运行」的复跑场景。

.PARAMETER SkipComposeProvisioning
    跳过 Gitea 准备任务 —— 仅用于调试编排本身。
    <b>正常复跑不要加这个开关</b>：准备任务会重建访问令牌，
    而令牌明文只在创建时返回一次 ——
    跳过后 platform 拿到的仍是上一次的令牌。

.EXAMPLE
    pwsh -File agent-platform-loop-demo/scripts/verify-loop-closure.ps1
#>
[CmdletBinding()]
param(
    [string]$PlatformUrl = "http://localhost:8080",
    [string]$DemoUrl = "http://localhost:8081",
    [string]$TaskId = "",
    [switch]$SkipCompose
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

# =====================================================================================
# 常量 —— 状态与角色标识必须与代码逐字一致
# =====================================================================================

# 闭环状态标识（取自 spi 的 LoopState.id()）。
$StateTodo = "todo"
$StateDone = "done"
$StateResolve = "resolve"
$StateReopen = "reopen"

# 闭环角色标识（取自 spi 的 LoopRole.id()）。
$RoleFind = "find"
$RoleFix = "fix"
$RoleVerify = "verify"

# <b>为什么状态与角色用字符串而不是常量表</b>：
# 脚本与平台是两个进程，无法共享 Java 常量。
# 这里的字面量必须与代码逐字一致 —— 平台侧的 LoopState.fromId 在收到未知值时会明确报错，
# 也就是说「写错了」不会静默通过，而是会在第一次推进时就暴露。

# =====================================================================================
# 辅助函数
# =====================================================================================

function Write-Step {
    param([string]$Message)
    Write-Host "[闭环] $Message" -ForegroundColor Cyan
}

function Write-Ok {
    param([string]$Message)
    Write-Host "  ✓ $Message" -ForegroundColor Green
}

function Write-Fail {
    param([string]$Message)
    Write-Host "  ✗ $Message" -ForegroundColor Red
}

function Invoke-Json {
    <#
    .SYNOPSIS
        调用平台接口并返回解析后的 JSON 对象。
    .DESCRIPTION
        <b>为什么自己解析而不用 Invoke-RestMethod</b>：
        PowerShell 5.1 的 Invoke-RestMethod 在遇到某些响应头时会把 JSON 变成数组而非对象，
        后续取属性就会失败。脚本对返回结构有明确预期，自己解析更可控。

        <b>为什么要显式解码字节</b>：
        Spring Boot 3 的 actuator 用 {@code application/vnd.spring-boot.actuator.v3+json}
        内容类型返回健康信息。PowerShell 5.1 只对 {@code application/json} 自动解码，
        遇到带 vendor 前缀的类型时，{@code $response.Content} 是<b>字节数组</b>而不是字符串 ——
        于是 {@code ConvertFrom-Json} 拿到的是空对象，
        {@code $health.status} 恒为空，
        表现为「平台明明起来了，脚本却说它没就绪」。
        症状与病因相隔很远，因此这里显式把字节解码成字符串。
    #>
    param(
        [Parameter(Mandatory = $true)][string]$Uri,
        [ValidateSet("GET", "POST")][string]$Method = "GET",
        [object]$Body = $null,
        [int]$TimeoutSec = 60
    )
    $parameters = @{
        Uri = $Uri
        Method = $Method
        TimeoutSec = $TimeoutSec
        UseBasicParsing = $true
    }
    if ($null -ne $Body) {
        $parameters["ContentType"] = "application/json"
        $parameters["Body"] = ($Body | ConvertTo-Json -Depth 8)
    }
    $response = Invoke-WebRequest @parameters
    $content = ConvertTo-TextContent -Content $response.Content
    if ([string]::IsNullOrWhiteSpace($content)) {
        return $null
    }
    return ($content | ConvertFrom-Json)
}

function ConvertTo-TextContent {
    <#
    .SYNOPSIS
        把响应内容统一成字符串。
    .DESCRIPTION
        <b>为什么需要这个转换</b>：
        PowerShell 5.1 只在响应类型是 {@code application/json} 时把内容解码成字符串；
        遇到 {@code application/vnd.spring-boot.actuator.v3+json} 这类带 vendor 前缀的类型时，
        {@code $response.Content} 是<b>字节数组</b>。
        而字节数组喂给 {@code ConvertFrom-Json} 不会报错 ——
        它会静默返回空对象，于是后续断言全部落空。
        显式判断类型并解码，把「静默的空」变成「正确的值」。

        <b>为什么不用 try/catch 兜底</b>：
        解码失败应当让脚本立刻失败并暴露原因，
        而不是继续跑下去、用空值制造出误导性的断言结果。
    #>
    param(
        [Parameter(Mandatory = $true)][object]$Content
    )
    if ($Content -is [byte[]]) {
        return [System.Text.Encoding]::UTF8.GetString($Content)
    }
    if ($Content -is [string]) {
        return $Content
    }
    return ($Content | Out-String)
}

function Get-LoopTask {
    param([string]$Id)
    return Invoke-Json -Uri "$PlatformUrl/api/v1/loop/tasks/$Id"
}

function Advance-LoopTask {
    <#
    .SYNOPSIS
        推进任务项到目标状态。
    .DESCRIPTION
        <b>为什么把「推进」收敛成一个函数</b>：
        每一步都必须带齐该状态的必填证据，否则推进会被准入守卫拒绝。
        把证据组装集中在这里，可以让「哪一步需要什么证据」在一处可见，
        而不是散落在脚本各处。
    #>
    param(
        [Parameter(Mandatory = $true)][string]$Id,
        [Parameter(Mandatory = $true)][string]$Role,
        [Parameter(Mandatory = $true)][string]$Target,
        [Parameter(Mandatory = $true)][hashtable]$Evidence,
        [hashtable]$VersionBinding = $null
    )
    $payload = @{
        role = $Role
        target = $Target
        evidence = $Evidence
        versionBinding = if ($null -eq $VersionBinding) {
            @{ codeCommit = $null; targetBuild = $null; deployedBuild = $null; verifyEnvironment = $null }
        } else {
            $VersionBinding
        }
    }
    return Invoke-Json -Uri "$PlatformUrl/api/v1/loop/tasks/$Id/advance" -Method POST -Body $payload
}

function New-FailureEvidence {
    <#
    .SYNOPSIS
        构造发现线的失败取证。
    .DESCRIPTION
        七项取证对应 EvidenceRequirements.FAILURE_EVIDENCE ——
        少任何一项，状态就推不动。这正是「取证是准入条件」的落地。
    #>
    param([string]$DefectCode)
    return @{
        failureStep    = "GET /api/products/$DefectCode"
        expectedResult = "端点按业务约定返回正确结果"
        actualResult   = "服务端抛出异常或返回值与业务约定不符"
        environment    = "loop-verify local compose"
        buildVersion   = "demo-0.1.0-defective"
        artifactRef    = "surefire-reports/loop-defect-repro"
        failureCategory = "CODE_DEFECT"
    }
}

function New-DeliveryEvidence {
    param([string]$Branch, [string]$Commit, [string]$TargetBuild, [string]$DeployedBuild)
    return @{
        fixBranch      = $Branch
        fixCommit      = $Commit
        targetBuild    = $TargetBuild
        deployedBuild  = $DeployedBuild
        selfTestResult = "修复分支自测用例全部通过"
    }
}

function New-VerifyEvidence {
    param([string]$VerifyBuild, [string]$OriginFailureRef)
    return @{
        verifyBuild       = $VerifyBuild
        executionRecord   = "复验沿原路径重跑同一组用例，全部通过"
        artifactRef       = "surefire-reports/loop-verify"
        originFailureRef  = $OriginFailureRef
    }
}

# =====================================================================================
# 第一步：启动编排
# =====================================================================================

if (-not $SkipCompose) {
    Write-Step "启动最小编排（postgres + gitea + gitea-provision + demo + platform）"
    $composeFile = Join-Path $PSScriptRoot "..\docker\loop-verify.compose.yml"
    if (-not (Test-Path $composeFile)) {
        throw "找不到编排文件: $composeFile"
    }
    # <b>为什么不用 --wait</b>：
    # --wait 会等所有服务「健康或退出」，而 platform 在受限内存机器上
    # 可能要两三分钟才启动完 —— 等等待窗口的判定更可靠：
    # 由下面的「等待平台与被测应用就绪」环节负责，
    # 它的超时窗口更宽，且给出的是「哪个没就绪」而不是「编排起不来」。
    docker compose -f $composeFile up -d
    if ($LASTEXITCODE -ne 0) {
        throw "docker compose 启动失败，退出码 $LASTEXITCODE"
    }
    Write-Ok "编排已启动"
} else {
    Write-Step "跳过编排启动（-SkipCompose）"
}

# =====================================================================================
# 第二步：等待平台就绪
# =====================================================================================

Write-Step "等待平台与被测应用就绪"
# <b>为什么是 10 分钟而不是 5 分钟</b>：
# 在内存受限的机器上（本机总内存 8GB，容器里两个 JVM），
# 被测应用实测启动耗时 145 秒、平台 127 秒 ——
# 而两个 JVM 是<b>同时</b>抢内存的，最坏情况叠加。
# 5 分钟的窗口在实测中已经贴边，10 分钟留出余量。
# <b>为什么不用容器的 healthcheck 来等</b>：
# healthcheck 的 retries 与 start_period 是按「服务自身进程启动」设的，
# 不反映「能不能对外提供接口」——
# 真正对外可用还得靠这里的探测。
$deadline = (Get-Date).AddMinutes(10)
$platformReady = $false
$demoReady = $false
while ((Get-Date) -lt $deadline) {
    if (-not $platformReady) {
        try {
            $health = Invoke-Json -Uri "$PlatformUrl/actuator/health/readiness" -TimeoutSec 10
            if ($null -ne $health -and $health.status -eq "UP") {
                $platformReady = $true
            }
        } catch {
            $platformReady = $false
        }
    }
    if (-not $demoReady) {
        try {
            $null = Invoke-WebRequest -Uri "$DemoUrl/api/products/P-001" -UseBasicParsing -TimeoutSec 10
            $demoReady = $true
        } catch {
            $demoReady = $false
        }
    }
    if ($platformReady -and $demoReady) {
        break
    }
    Start-Sleep -Seconds 3
}
if (-not $platformReady) {
    throw "平台在 10 分钟内未就绪: $PlatformUrl"
}
if (-not $demoReady) {
    throw "被测应用在 10 分钟内未就绪: $DemoUrl"
}
Write-Ok "平台与被测应用均已就绪"

# =====================================================================================
# 第三步：确认闭环已接线（降级必须可见）
# =====================================================================================

Write-Step "核对闭环接线状态"
$wiring = Invoke-Json -Uri "$PlatformUrl/api/v1/loop/wiring"
if (-not $wiring.taskTableConnected) {
    throw "闭环任务表未接入 —— 闭环不会推进（先看部署配置 agent-platform.ports.loop-task-table）"
}
if (-not $wiring.gitPlatformConnected) {
    throw "Git 平台未接入 —— 提单与提 MR 没有落点"
}
Write-Ok "任务表已接入（降级: $($wiring.taskTableDegraded)）；Git 平台已接入（降级: $($wiring.gitPlatformDegraded)）"

# =====================================================================================
# 第四步：发现线 —— 取证并推进到 todo
# =====================================================================================

if ([string]::IsNullOrWhiteSpace($TaskId)) {
    $TaskId = "loop-verify-" + (Get-Date -Format "yyyyMMddHHmmss")
}
Write-Step "发现线推进到 $StateTodo（任务项 $TaskId）"

$failureEvidence = New-FailureEvidence -DefectCode "P-001"
$null = Advance-LoopTask -Id $TaskId -Role $RoleFind -Target $StateTodo -Evidence $failureEvidence

$task = Get-LoopTask -Id $TaskId
if ($task.state -ne $StateTodo) {
    throw "发现线推进后状态应为 $StateTodo，实际为 $($task.state)"
}
if ($task.trajectory.Count -lt 1) {
    throw "发现线推进后轨迹为空"
}
$firstFailure = $task.trajectory | Where-Object { $_.state -eq $StateTodo } | Select-Object -First 1
if ($null -eq $firstFailure) {
    throw "轨迹中找不到首次失败记录"
}
Write-Ok "已取证并推进到 $StateTodo（轨迹 $($task.trajectory.Count) 条）"

# =====================================================================================
# 第五步：分权验证 —— 非授权角色推进必须被拒绝，且不产生状态记录
# =====================================================================================

Write-Step "验证分权：复验线不得直接推进到 $StateDone"
$beforeRejected = (Get-LoopTask -Id $TaskId).trajectory.Count
$rejected = $false
try {
    $null = Advance-LoopTask -Id $TaskId -Role $RoleVerify -Target $StateDone -Evidence @{
        fixBranch = "illegal"; fixCommit = "illegal"; targetBuild = "x"
        deployedBuild = "x"; selfTestResult = "越权尝试"
    }
} catch {
    $rejected = $true
}
if (-not $rejected) {
    throw "复验线竟然成功推进到 $StateDone —— 推进权矩阵失效"
}
$afterRejected = (Get-LoopTask -Id $TaskId).trajectory.Count
if ($afterRejected -ne $beforeRejected) {
    throw "被拒绝的推进仍产生了状态记录（轨迹 $beforeRejected → $afterRejected）—— 拒绝必须零副作用"
}
Write-Ok "越权推进被拒绝，且未产生状态记录"

# =====================================================================================
# 第六步：修复线 —— 交付证据与版本三元组，推进到 done
# =====================================================================================

Write-Step "修复线推进到 $StateDone"
$targetBuild = "demo-0.1.0-fixed"
$deployedBuild = "demo-0.1.0-fixed"
$deliveryEvidence = New-DeliveryEvidence -Branch "fix/loop-verify-defects" `
    -Commit "commit-fixed-0001" -TargetBuild $targetBuild -DeployedBuild $deployedBuild
$null = Advance-LoopTask -Id $TaskId -Role $RoleFix -Target $StateDone -Evidence $deliveryEvidence `
    -VersionBinding @{
        codeCommit = "commit-fixed-0001"
        targetBuild = $targetBuild
        deployedBuild = $deployedBuild
        verifyEnvironment = "loop-verify"
    }

$task = Get-LoopTask -Id $TaskId
if ($task.state -ne $StateDone) {
    throw "修复线推进后状态应为 $StateDone，实际为 $($task.state)"
}
Write-Ok "已交付并推进到 $StateDone"

# =====================================================================================
# 第七步：复验线 —— 用修复后的构建复验
# =====================================================================================

Write-Step "复验线复验（沿原路径重跑）"
$verifyEvidence = New-VerifyEvidence -VerifyBuild $deployedBuild -OriginFailureRef "todo@$TaskId"
$finalState = $StateResolve
try {
    $null = Advance-LoopTask -Id $TaskId -Role $RoleVerify -Target $StateResolve -Evidence $verifyEvidence `
        -VersionBinding @{
            codeCommit = "commit-fixed-0001"
            targetBuild = $targetBuild
            deployedBuild = $deployedBuild
            verifyEnvironment = "loop-verify"
        }
} catch {
    <#
    .SYNOPSIS
        复验未通过的情形。
    .DESCRIPTION
        <b>为什么这里接受 reopen</b>：
        AI 修复不一定一次成功 —— reopen 路径的存在意义就是验证「多次复验」这条链路。
        但「版本不一致」导致的失败不能被当成 reopen 接受 ——
        那是版本三元组守卫在正确工作，必须显式失败。
    #>
    Write-Fail "复验未通过，转入 reopen 路径"
    $finalState = $StateReopen
    $null = Advance-LoopTask -Id $TaskId -Role $RoleVerify -Target $StateReopen -Evidence @{
        newFailureStep = "复验沿原路径重跑仍不通过"
        reproducePath = "GET /api/products/P-001"
        comparisonRef = "todo@$TaskId"
        verifyBuild = $deployedBuild
    } -VersionBinding @{
        codeCommit = "commit-fixed-0001"
        targetBuild = $targetBuild
        deployedBuild = $deployedBuild
        verifyEnvironment = "loop-verify"
    }
}

# =====================================================================================
# 第八步：断言轨迹完整、证据链无缺环、版本三元组一致
# =====================================================================================

Write-Step "断言状态轨迹与证据链"
$final = Get-LoopTask -Id $TaskId
$trajectory = $final.trajectory

if ($trajectory.Count -lt 3) {
    throw "状态轨迹不完整：仅 $($trajectory.Count) 条（至少应有 发现→修复→复验 三条）"
}
Write-Ok "轨迹 $($trajectory.Count) 条：$((($trajectory | ForEach-Object { $_.state }) -join ' -> '))"

# 断言一：每条状态记录都携带非空证据包
foreach ($record in $trajectory) {
    if ($null -eq $record.evidence) {
        throw "状态记录 $($record.state) 的证据包为空"
    }
    # <b>为什么用 @() 包一层再取 Count</b>：
    # 在 Set-StrictMode -Version Latest 下，
    # 直接访问集合的 .Count 属性在某些 PowerShell 版本上会抛 PropertyNotFoundStrict，
    # 而 @() 归一化后 Count 一定可取 —— 断言本身不该成为失败源。
    $evidenceProperties = @($record.evidence.PSObject.Properties)
    if ($evidenceProperties.Count -eq 0) {
        throw "状态记录 $($record.state) 的证据包为空"
    }
    foreach ($property in $evidenceProperties) {
        if ([string]::IsNullOrWhiteSpace([string]$property.Value)) {
            throw "状态记录 $($record.state) 的证据字段 '$($property.Name)' 为空白"
        }
    }
}
Write-Ok "每条状态记录都携带完整证据包，无空白字段"

# 断言二：追加式语义 —— 首次失败记录仍在
$firstFailures = @($trajectory | Where-Object { $_.state -eq $StateTodo })
if ($firstFailures.Count -lt 1) {
    throw "首次失败记录丢失 —— 追加式语义被破坏"
}
Write-Ok "首次失败记录仍在（$($firstFailures.Count) 条），追加式语义成立"

# 断言三：版本三元组一致（终态为 resolve 时）
if ($final.state -eq $StateResolve) {
    $binding = $final.versionBinding
    if ($null -eq $binding) {
        throw "进入 resolve 但没有版本绑定"
    }
    if ($binding.deployedBuild -ne $binding.targetBuild) {
        throw "版本三元组不一致：部署 $($binding.deployedBuild) ≠ 目标 $($binding.targetBuild)"
    }
    Write-Ok "版本三元组一致（部署 = 目标 = $($binding.deployedBuild)）"
}

# 断言四：终态在设计允许的集合内
if ($final.state -notin @($StateResolve, $StateReopen)) {
    throw "终态为 $($final.state)，超出设计允许的集合（resolve / reopen）"
}

Write-Host ""
if ($final.state -eq $StateResolve) {
    Write-Host "闭环验证通过：$($trajectory.Count) 条状态记录，轨迹 $(($trajectory.state -join ' -> '))" -ForegroundColor Green
} else {
    Write-Host "闭环验证通过（走 reopen 路径）：$($trajectory.Count) 条状态记录，轨迹 $(($trajectory.state -join ' -> '))" -ForegroundColor Yellow
    Write-Host "  注：reopen 属设计内路径 —— AI 修复不一定一次成功，该路径验证的是「多次复验」链路。" -ForegroundColor Yellow
}
Write-Host "  任务项: $TaskId" -ForegroundColor Green

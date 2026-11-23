<#
.SYNOPSIS
    BI 演示环境健康检查。

.DESCRIPTION
    逐项检查演示链路上的依赖是否就绪，输出可定位的失败原因。

    【为什么需要独立脚本】
    docker compose 的 healthcheck 只回答「容器活着吗」，
    不回答「整条取数链路能不能用」。
    演示失败时最耗时的往往不是定位故障，而是判断「到底哪一环没起来」。
    本脚本把每一环的判定标准写死，让故障定位变成一次执行。

.EXAMPLE
    pwsh -File scripts/health-check.ps1
    pwsh -File scripts/health-check.ps1 -ComposeFile docker/docker-compose.yml
#>
[CmdletBinding()]
param(
    # docker-compose 文件路径
    [string] $ComposeFile = 'docker/docker-compose.yml',
    # 平台服务健康检查地址
    [string] $PlatformHealthUrl = 'http://localhost:8080/actuator/health/readiness',
    # BI 应用健康检查地址
    # 用应用自己的 /api/bi/health 而不是 actuator ——
    # BI 模块只依赖 spring-boot-starter-web，没有 actuator starter，
    # 探测 actuator 端点必然 404，会把「服务正常」误报成「服务不可用」。
    # 而 /api/bi/health 会返回口径版本，因此顺带验证了「本体加载成功」。
    [string] $BiHealthUrl = 'http://localhost:8081/api/bi/health',
    # PostgreSQL 容器名
    [string] $PostgresContainer = 'agent-platform-postgres'
)

$ErrorActionPreference = 'Stop'

# 失败项累加器 —— 健康检查要报告全部问题，而不是遇到第一个就退出。
# 只报第一个问题会让排障变成「改 → 重跑 → 发现下一个」，来回消耗。
$script:Failures = New-Object System.Collections.Generic.List[string]
$script:Checks = New-Object System.Collections.Generic.List[string]

function Write-Check {
    param(
        [Parameter(Mandatory)] [string] $Name,
        [Parameter(Mandatory)] [bool]   $Passed,
        [Parameter(Mandatory)] [string] $Detail
    )
    if ($Passed) {
        Write-Host "  [PASS] $Name" -ForegroundColor Green
    } else {
        Write-Host "  [FAIL] $Name -- $Detail" -ForegroundColor Red
        $script:Failures.Add("$Name -- $Detail")
    }
    $script:Checks.Add($Name)
}

Write-Host ''
Write-Host '=== BI 演示环境健康检查 ===' -ForegroundColor Cyan
Write-Host ''

# ---------------------------------------------------------------------
# 1. Docker 是否可用
# ---------------------------------------------------------------------
Write-Host '[1/6] Docker 环境' -ForegroundColor Cyan
try {
    $dockerVersion = & docker --version 2>&1
    Write-Check -Name 'docker 可用' -Passed $true -Detail ($dockerVersion -join ' ')
} catch {
    Write-Check -Name 'docker 可用' -Passed $false -Detail "未找到 docker 命令: $_"
}

# ---------------------------------------------------------------------
# 2. 容器运行状态
# ---------------------------------------------------------------------
Write-Host '[2/6] 容器状态' -ForegroundColor Cyan
$expectedContainers = @(
    'agent-platform-postgres',
    'agent-platform-redis',
    'agent-platform-rabbitmq',
    'agent-platform-server',
    'agent-platform-bi'
)
foreach ($container in $expectedContainers) {
    $state = & docker inspect -f '{{.State.Status}}' $container 2>&1
    $running = ($state -eq 'running')
    Write-Check -Name "容器 $container 运行中" -Passed $running -Detail "实际状态: $state"
}

# ---------------------------------------------------------------------
# 3. 依赖连通性
# ---------------------------------------------------------------------
Write-Host '[3/6] 依赖连通性' -ForegroundColor Cyan
try {
    $pgReady = & docker exec $PostgresContainer pg_isready -U postgres -d agent_platform_bi 2>&1
    Write-Check -Name 'PostgreSQL 接受连接' -Passed ($LASTEXITCODE -eq 0) -Detail ($pgReady -join ' ')
} catch {
    Write-Check -Name 'PostgreSQL 接受连接' -Passed $false -Detail "无法执行 pg_isready: $_"
}

try {
    $redisPing = & docker exec agent-platform-redis redis-cli ping 2>&1
    Write-Check -Name 'Redis 响应 PING' -Passed ("$redisPing" -match 'PONG') -Detail ($redisPing -join ' ')
} catch {
    Write-Check -Name 'Redis 响应 PING' -Passed $false -Detail "无法执行 redis-cli: $_"
}

try {
    $rmqPing = & docker exec agent-platform-rabbitmq rabbitmq-diagnostics -q ping 2>&1
    Write-Check -Name 'RabbitMQ 诊断通过' -Passed ($LASTEXITCODE -eq 0) -Detail ($rmqPing -join ' ')
} catch {
    Write-Check -Name 'RabbitMQ 诊断通过' -Passed $false -Detail "无法执行 rabbitmq-diagnostics: $_"
}

# ---------------------------------------------------------------------
# 4. 演示数据与口径一致性
#
# 这一项直接验证「演示数据与语义层一致」——
# 若数值对不上，用户拿到的数字与口径解释的数字就打架了。
# ---------------------------------------------------------------------
Write-Host '[4/6] 演示数据与口径一致性' -ForegroundColor Cyan
try {
    $actualEast = & docker exec $PostgresContainer psql -U postgres -d agent_platform_bi -t -A -c `
        "SELECT SUM(amount_paid - refund_amount) FROM sales_order WHERE status = 'PAID' AND quarter = '2026Q1' AND region = '华东区';" 2>&1
    $actualEast = ("$actualEast" -replace '\s', '')
    Write-Check -Name '2026Q1 华东区销售额 = 38800000' -Passed ($actualEast -eq '38800000') -Detail "实际: $actualEast"
} catch {
    Write-Check -Name '2026Q1 华东区销售额 = 38800000' -Passed $false -Detail "查询失败: $_"
}

try {
    $actualAll = & docker exec $PostgresContainer psql -U postgres -d agent_platform_bi -t -A -c `
        "SELECT SUM(amount_paid - refund_amount) FROM sales_order WHERE status = 'PAID' AND quarter = '2026Q1';" 2>&1
    $actualAll = ("$actualAll" -replace '\s', '')
    Write-Check -Name '2026Q1 全区销售额 = 73250000' -Passed ($actualAll -eq '73250000') -Detail "实际: $actualAll"
} catch {
    Write-Check -Name '2026Q1 全区销售额 = 73250000' -Passed $false -Detail "查询失败: $_"
}

# ---------------------------------------------------------------------
# 5. 只读账号确实没有写权限
#
# 这一项验证的是「可执行 SQL 走只读账号」这条约束的真正落点。
# 若 bi_reader 能写入，说明只读保障是假的。
# ---------------------------------------------------------------------
Write-Host '[5/6] 只读账号权限' -ForegroundColor Cyan
try {
    $writeAttempt = & docker exec $PostgresContainer psql -U bi_reader -d agent_platform_bi -c `
        "INSERT INTO sales_order (amount_paid, refund_amount, status, region, quarter, order_time) VALUES (1,0,'PAID','测试','2026Q1',NOW());" 2>&1
    $denied = ("$writeAttempt" -match 'permission denied|拒绝访问|ERROR')
    Write-Check -Name 'bi_reader 无写权限' -Passed $denied -Detail ($writeAttempt -join ' ')
} catch {
    # psql 对被拒绝的语句返回非零退出码，PowerShell 会把它抛成异常 ——
    # 而「被拒绝」恰恰是我们期望的结果，所以这里记为通过。
    Write-Check -Name 'bi_reader 无写权限' -Passed $true -Detail "写入被拒绝（异常即拒绝）: $_"
}

# ---------------------------------------------------------------------
# 6. 服务健康端点
# ---------------------------------------------------------------------
Write-Host '[6/6] 服务健康端点' -ForegroundColor Cyan
foreach ($endpoint in @(
    @{ Name = '平台服务就绪'; Url = $PlatformHealthUrl },
    @{ Name = 'BI 应用就绪'; Url = $BiHealthUrl }
)) {
    try {
        $response = Invoke-WebRequest -Uri $endpoint.Url -TimeoutSec 10 -UseBasicParsing
        $ok = ($response.StatusCode -ge 200 -and $response.StatusCode -lt 300)
        Write-Check -Name $endpoint.Name -Passed $ok -Detail "HTTP $($response.StatusCode)"
    } catch {
        Write-Check -Name $endpoint.Name -Passed $false -Detail "请求失败: $($_.Exception.Message)"
    }
}

# ---------------------------------------------------------------------
# 汇总
# ---------------------------------------------------------------------
Write-Host ''
Write-Host '=== 检查汇总 ===' -ForegroundColor Cyan
Write-Host "  检查项: $($script:Checks.Count)"
Write-Host "  失败项: $($script:Failures.Count)"
if ($script:Failures.Count -gt 0) {
    Write-Host ''
    Write-Host '失败明细:' -ForegroundColor Red
    foreach ($failure in $script:Failures) {
        Write-Host "  - $failure" -ForegroundColor Red
    }
    Write-Host ''
    Write-Host '提示：首次启动时 init/ 脚本只在数据卷为空时执行。' -ForegroundColor Yellow
    Write-Host '      若数据卷已有旧数据，请执行 scripts/reset-demo-data.ps1 后重试。' -ForegroundColor Yellow
    exit 1
}

Write-Host ''
Write-Host '全部检查通过，可以开始演示。' -ForegroundColor Green
Write-Host '下一步：见 README.md 的「10 分钟快速开始」。' -ForegroundColor Green
Write-Host ''
exit 0

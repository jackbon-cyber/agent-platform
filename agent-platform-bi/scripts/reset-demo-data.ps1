<#
.SYNOPSIS
    重置 BI 演示数据。

.DESCRIPTION
    重新灌入演示数据并重建只读账号。

    【为什么需要这个脚本】
    Docker 的 init/ 脚本只在数据卷<b>为空</b>时执行。
    演示中如果数据被改脏了（写了测试订单、改了口径相关列），
    重新 docker compose up 不会修复 ——
    而「重启一下就好了」是最容易误判为「已修复」的错觉。

    【危险提示】
    本脚本会 TRUNCATE sales_order 表。
    它只应作用于演示环境 —— 脚本会先校验数据库名，
    避免误伤生产库。

.EXAMPLE
    pwsh -File scripts/reset-demo-data.ps1
    pwsh -File scripts/reset-demo-data.ps1 -Database agent_platform_bi
#>
[CmdletBinding()]
param(
    # PostgreSQL 容器名
    [string] $PostgresContainer = 'agent-platform-postgres',
    # 数据库名 —— 会被校验，只允许演示库
    [string] $Database = 'agent_platform_bi',
    # PostgreSQL 超级用户
    [string] $AdminUser = 'postgres'
)

$ErrorActionPreference = 'Stop'

# ---------------------------------------------------------------------
# 安全校验 —— 防止误伤非演示库
#
# 本脚本会清空数据。库名不在白名单里就直接拒绝执行 ——
# 一个「更方便」的重置脚本如果能作用于任何库，
# 迟早有一天会作用于不该动的库。
# ---------------------------------------------------------------------
$allowedDatabases = @('agent_platform_bi', 'agent_platform', 'postgres')
if ($Database -notin $allowedDatabases) {
    Write-Host "拒绝执行：数据库 '$Database' 不在允许清单 $($allowedDatabases -join ', ') 内。" -ForegroundColor Red
    Write-Host '若确实需要重置其他数据库，请显式修改本脚本的 $allowedDatabases。' -ForegroundColor Yellow
    exit 1
}

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$initDir = Join-Path (Split-Path -Parent $scriptDir) 'docker/init'

$schemaFile = Join-Path $initDir '01-schema.sql'
$dataFile   = Join-Path $initDir '02-demo-data.sql'

foreach ($file in @($schemaFile, $dataFile)) {
    if (-not (Test-Path $file)) {
        Write-Host "找不到脚本: $file" -ForegroundColor Red
        exit 1
    }
}

Write-Host ''
Write-Host '=== 重置 BI 演示数据 ===' -ForegroundColor Cyan
Write-Host "容器: $PostgresContainer"
Write-Host "数据库: $Database"
Write-Host ''

# 检查容器是否在运行
$containerState = & docker inspect -f '{{.State.Status}}' $PostgresContainer 2>&1
if ($containerState -ne 'running') {
    Write-Host "容器 '$PostgresContainer' 未运行（当前状态: $containerState）。" -ForegroundColor Red
    Write-Host '请先执行: docker compose -f docker/docker-compose.yml up -d' -ForegroundColor Yellow
    exit 1
}

# ---------------------------------------------------------------------
# 执行建表脚本
#
# 用 docker exec 的 -f 参数把本地文件送进容器，
# 而不是把内容当参数传 —— 这样 SQL 里的引号与换行不会被 shell 解释。
# ---------------------------------------------------------------------
Write-Host '[1/3] 重建表结构与只读账号 ...' -ForegroundColor Cyan
Get-Content $schemaFile -Raw -Encoding UTF8 | & docker exec -i $PostgresContainer psql -U $AdminUser -d $Database -v ON_ERROR_STOP=1
if ($LASTEXITCODE -ne 0) {
    Write-Host '建表脚本执行失败。' -ForegroundColor Red
    exit 1
}

# ---------------------------------------------------------------------
# 执行数据脚本
# ---------------------------------------------------------------------
Write-Host '[2/3] 灌入演示数据并校验口径 ...' -ForegroundColor Cyan
Get-Content $dataFile -Raw -Encoding UTF8 | & docker exec -i $PostgresContainer psql -U $AdminUser -d $Database -v ON_ERROR_STOP=1
if ($LASTEXITCODE -ne 0) {
    Write-Host '数据脚本执行失败 —— 演示数据与口径不一致，请检查数据或口径定义。' -ForegroundColor Red
    exit 1
}

# ---------------------------------------------------------------------
# 校验只读账号
# ---------------------------------------------------------------------
Write-Host '[3/3] 校验只读账号权限 ...' -ForegroundColor Cyan
$writeAttempt = & docker exec $PostgresContainer psql -U bi_reader -d $Database -c `
    "INSERT INTO sales_order (amount_paid, refund_amount, status, region, quarter, order_time) VALUES (1,0,'PAID','测试','2026Q1',NOW());" 2>&1
if ("$writeAttempt" -match 'INSERT 0 1') {
    Write-Host '严重问题：bi_reader 竟然有写权限。只读保障是假的，请检查 01-schema.sql 的授权语句。' -ForegroundColor Red
    exit 1
}

Write-Host ''
Write-Host '演示数据已重置，口径校验通过，bi_reader 确认无写权限。' -ForegroundColor Green
Write-Host '下一步：pwsh -File scripts/health-check.ps1' -ForegroundColor Cyan
Write-Host ''
exit 0

# W3-B 故障注入演练脚本：消费者 / Broker / Redis 三个场景。
# 前置：compose 四容器 healthy，8080 应用运行，库存 >= 10。
# 用法：powershell -ExecutionPolicy Bypass -File scripts\fault-injection.ps1 -Scenario consumer|broker|redis|all
param(
    [ValidateSet('consumer', 'broker', 'redis', 'all')]
    [string]$Scenario = 'all'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
Set-Location $root

$envLine = Get-Content 'deploy\.env' | Where-Object { $_ -match '^DB_PASSWORD=' } | Select-Object -First 1
if (-not $envLine) { throw 'deploy\.env 缺少 DB_PASSWORD' }
$env:DB_PASSWORD = ($envLine -split '=', 2)[1]

$base = 'http://localhost:8080'
$compose = 'deploy\docker-compose.yml'
$jar = (Resolve-Path 'target\flashledger-0.0.1-SNAPSHOT.jar').Path

function Invoke-Sql([string]$sql) {
    docker compose -f $compose exec -T -e MYSQL_PWD=$env:DB_PASSWORD mysql mysql -uroot flashledger -N -e $sql
}

function Get-Stock {
    $line = (Invoke-Sql 'SELECT stock,sold FROM tb_seckill_voucher WHERE voucher_id=1;').Trim()
    $parts = $line -split "`t"
    return [pscustomobject]@{ Stock = [int]$parts[0]; Sold = [int]$parts[1] }
}

function Get-RedisValue([string]$key) {
    return (docker compose -f $compose exec -T redis redis-cli GET $key).Trim()
}

function Login([string]$phone) {
    $body = '{"phone":"' + $phone + '","code":"123456"}'
    return Invoke-RestMethod -Method Post -Uri "$base/api/v1/auth/login" -ContentType 'application/json' -Body $body
}

function Send-Seckill([int]$phoneSuffix) {
    $phone = "13900000$phoneSuffix"
    $login = Login $phone
    $token = $login.data.token
    $user = $login.data.user.id
    $resp = Invoke-RestMethod -Method Post -Uri "$base/api/v1/seckill/1" -Headers @{ Authorization = $token }
    return [pscustomobject]@{
        Phone = $phone
        UserId = $user
        OrderId = $resp.data.orderId
        Status = $resp.data.status
    }
}

function Wait-App([string]$url, [int]$seconds) {
    $deadline = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $deadline) {
        try {
            $health = Invoke-RestMethod $url -TimeoutSec 2
            if ($health.status -eq 'UP') { return $true }
        } catch { }
        Start-Sleep -Milliseconds 500
    }
    return $false
}

function Wait-ComposeHealthy([string]$service, [int]$seconds) {
    $deadline = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $deadline) {
        $line = docker compose -f $compose ps --format '{{.Service}} {{.Status}}' | Select-String "^$service "
        if ($line -match 'healthy') { return $true }
        Start-Sleep -Seconds 1
    }
    return $false
}

function Get-OrderCount([int[]]$userIds) {
    $ids = $userIds -join ','
    return [int](Invoke-Sql "SELECT COUNT(*) FROM tb_voucher_order WHERE user_id IN ($ids);").Trim()
}

function Get-DuplicateCount([int[]]$userIds) {
    $ids = $userIds -join ','
    return [int](Invoke-Sql "SELECT COUNT(*)-COUNT(DISTINCT user_id) FROM tb_voucher_order WHERE user_id IN ($ids);").Trim()
}

function Start-App2 {
    if ((Get-NetTCPConnection -LocalPort 8081 -State Listen -ErrorAction SilentlyContinue)) {
        throw '8081 已被占用，先停掉第二实例'
    }
    $out = Join-Path $root 'logs\fault-app2.out'
    $err = Join-Path $root 'logs\fault-app2.err'
    $p = Start-Process -FilePath 'E:\develop\jdk21\bin\java.exe' `
        -ArgumentList @('-jar', $jar, '--server.port=8081') `
        -WorkingDirectory $root -RedirectStandardOutput $out -RedirectStandardError $err -PassThru
    if (-not (Wait-App 'http://localhost:8081/actuator/health' 45)) {
        Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue
        throw "第二实例 8081 启动失败，见 $out"
    }
    return $p
}

function Run-Consumer {
    Write-Host '=== consumer: kill -9 第二实例 ==='
    $before = Get-Stock
    $app2 = Start-App2
    try {
        $first = @()
        foreach ($n in 201..204) { $first += Send-Seckill $n }
        Start-Sleep -Seconds 3
        $firstCount = Get-OrderCount @($first.UserId)
        Write-Host "CONSUMER_FIRST=$firstCount/4"

        Stop-Process -Id $app2.Id -Force
        Start-Sleep -Seconds 2
        Write-Host "APP2_ALIVE=$([bool](Get-Process -Id $app2.Id -ErrorAction SilentlyContinue))"

        $second = @()
        foreach ($n in 205..206) { $second += Send-Seckill $n }
        Start-Sleep -Seconds 20

        $allUsers = @($first.UserId) + @($second.UserId)
        $total = Get-OrderCount $allUsers
        $dup = Get-DuplicateCount $allUsers
        $after = Get-Stock
        Write-Host "CONSUMER_TOTAL=$total/6 DUPLICATES=$dup STOCK=$($before.Stock)->$($after.Stock) SOLD=$($before.Sold)->$($after.Sold)"
        if ($total -ne 6 -or $dup -ne 0) { throw '消费者宕机场景未通过' }
    } finally {
        if (Get-Process -Id $app2.Id -ErrorAction SilentlyContinue) {
            Stop-Process -Id $app2.Id -Force
        }
    }
}

function Run-Broker {
    Write-Host '=== broker: 停止后拉起 ==='
    $before = Get-Stock
    docker compose -f $compose stop broker | Out-Null
    try {
        $order = Send-Seckill 301
        Write-Host "BROKER_SEND_STATUS=$($order.Status) ORDER=$($order.OrderId)"
        if ($order.Status -ne 'PENDING') { throw 'Broker 停止时未返回 PENDING' }
        $count0 = Get-OrderCount @($order.UserId)
        if ($count0 -ne 0) { throw 'Broker 停止时订单已落库，场景前提不成立' }
    } finally {
        docker compose -f $compose start broker | Out-Null
    }
    if (-not (Wait-ComposeHealthy 'broker' 60)) { throw 'Broker 未恢复 healthy' }
    Start-Sleep -Seconds 45
    $after = Get-Stock
    $count1 = Get-OrderCount @($order.UserId)
    Write-Host "BROKER_RECOVERED_DB=$count1 STOCK=$($before.Stock)->$($after.Stock) SOLD=$($before.Sold)->$($after.Sold)"
    if ($count1 -ne 1) { throw 'Broker 恢复后补发未落库' }
}

function Run-Redis {
    Write-Host '=== redis: shutdown nosave 后拉起 ==='
    $before = Get-Stock
    $beforeRedis = Get-RedisValue 'seckill:stock:1'
    docker compose -f $compose exec -T redis redis-cli shutdown nosave 2>$null | Out-Null
    Start-Sleep -Seconds 2
    docker compose -f $compose start redis | Out-Null
    if (-not (Wait-ComposeHealthy 'redis' 30)) { throw 'Redis 未恢复 healthy' }
    Start-Sleep -Seconds 5
    $afterRedis = Get-RedisValue 'seckill:stock:1'
    Write-Host "REDIS_STOCK=$beforeRedis->$afterRedis"

    $order = Send-Seckill 401
    Start-Sleep -Seconds 5
    $count = Get-OrderCount @($order.UserId)
    $after = Get-Stock
    Write-Host "REDIS_ORDER_DB=$count STOCK=$($before.Stock)->$($after.Stock) SOLD=$($before.Sold)->$($after.Sold)"
    if ($count -ne 1) { throw 'Redis 重启后新订单未落库' }

    $admin = Login '13900000000'
    $adminToken = $admin.data.token
    $rec = Invoke-RestMethod -Method Post -Uri "$base/api/v1/admin/reconcile?voucherId=1" -Headers @{ Authorization = $adminToken }
    $snap = (Invoke-Sql 'SELECT init_stock,db_sold,redis_stock,diff FROM tb_reconcile_snapshot ORDER BY id DESC LIMIT 1;').Trim()
    Write-Host "RECONCILE=$($rec.data | ConvertTo-Json -Compress) SNAPSHOT=$snap"
}

switch ($Scenario) {
    'consumer' { Run-Consumer }
    'broker' { Run-Broker }
    'redis' { Run-Redis }
    'all' {
        Run-Consumer
        Run-Broker
        Run-Redis
    }
}
Write-Host "FAULT_SCENARIO=$Scenario OK"
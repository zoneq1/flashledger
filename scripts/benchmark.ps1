# FlashLedger W3-C 压测脚本（JMeter 5.6.3）
# 用法：pwsh -File scripts\benchmark.ps1
# 前置：Docker 四件套已起、App 已构建为 target\flashledger-0.0.1-SNAPSHOT.jar
param([int]$Threads = 300, [int]$Ramp = 2, [int]$Duration = 10)

$ErrorActionPreference = 'Stop'
$Root = Split-Path $PSScriptRoot -Parent
Set-Location $Root

$Compose = 'deploy/docker-compose.yml'
$Jar = Join-Path $Root 'target\flashledger-0.0.1-SNAPSHOT.jar'
$Jmeter = 'E:\develop\jmeter\apache-jmeter-5.6.3\bin\jmeter.bat'
$Jmx = Join-Path $Root 'benchmark\seckill.jmx'
$OutDir = Join-Path $Root 'target\benchmark'
$UsersCsv = Join-Path $OutDir 'users.csv'
$BaseUrl = 'http://localhost:8080'
$VoucherId = 990
$UserCount = 5000

$env:DB_PASSWORD = ((Get-Content 'deploy\.env' | Where-Object { $_ -match '^DB_PASSWORD=' } | Select-Object -First 1) -split '=', 2)[1]
if ([string]::IsNullOrWhiteSpace($env:DB_PASSWORD)) { throw 'deploy/.env 缺少 DB_PASSWORD' }
if (-not (Test-Path $Jar)) { throw "找不到 $Jar，请先 mvn -q -DskipTests package" }
if (-not (Test-Path $Jmeter)) { throw "找不到 JMeter: $Jmeter" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

function Invoke-Compose {
    param([string[]]$Arguments)
    & docker compose -f $Compose @Arguments
    if ($LASTEXITCODE -ne 0) { throw "docker compose 失败: $($Arguments -join ' ')" }
}

function Get-AdminToken {
    $body = @{ phone = '13900000000'; code = '123456' } | ConvertTo-Json -Compress
    $r = Invoke-RestMethod -Uri "$BaseUrl/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body $body
    if ($r.code -ne 0) { throw "管理员登录失败: $($r.msg)" }
    return $r.data.token
}

function Set-RateLimit {
    param([bool]$Enabled)
    $token = Get-AdminToken
    $body = @{ enabled = $Enabled } | ConvertTo-Json -Compress
    $r = Invoke-RestMethod -Uri "$BaseUrl/api/v1/admin/ratelimit/switch" -Method Post `
        -Headers @{ Authorization = $token } -ContentType 'application/json' -Body $body
    if ($r.code -ne 0) { throw "限流开关失败: $($r.msg)" }
    Start-Sleep -Milliseconds 300
}

function Wait-Health {
    for ($i = 0; $i -lt 90; $i++) {
        try {
            $h = Invoke-RestMethod -Uri "$BaseUrl/actuator/health" -TimeoutSec 3
            if ($h.status -eq 'UP') { return }
        } catch { }
        Start-Sleep -Seconds 1
    }
    throw 'App 健康检查 90s 未通过'
}

function Stop-App {
    $conn = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($conn) {
        Stop-Process -Id $conn.OwningProcess -Force -ErrorAction SilentlyContinue
        Start-Sleep -Seconds 2
    }
}

function Start-App {
    param([string[]]$ExtraArgs = @())
    Stop-App
    $stdout = Join-Path $OutDir 'app.out.log'
    $stderr = Join-Path $OutDir 'app.err.log'
    $args = @('-jar', $Jar) + $ExtraArgs
    Start-Process -FilePath 'java' -ArgumentList $args -RedirectStandardOutput $stdout -RedirectStandardError $stderr | Out-Null
    Wait-Health
}

function Invoke-Sql {
    param([string]$Sql)
    Invoke-Compose @('exec', '-T', '-e', "MYSQL_PWD=$env:DB_PASSWORD", 'mysql', 'mysql', '-uroot', 'flashledger', '-e', $Sql) | Out-Null
}

function Ensure-Voucher {
    $sql = @"
INSERT INTO tb_voucher
  (id, shop_id, title, sub_title, rules, pay_value, actual_value, type, status, stock, sold, begin_time, end_time, create_time, update_time)
VALUES
  ($VoucherId, 1, 'W3-C 压测专用券', '仅用于压测，结束后清理', '压测券', 1000, 2000, 1, 1, 2000, 0,
   DATE_SUB(NOW(3), INTERVAL 1 HOUR), DATE_ADD(NOW(3), INTERVAL 2 HOUR), NOW(3), NOW(3))
ON DUPLICATE KEY UPDATE
  stock=VALUES(stock), sold=0, status=1,
  begin_time=VALUES(begin_time), end_time=VALUES(end_time), update_time=NOW(3);

INSERT INTO tb_seckill_voucher (voucher_id, stock, init_stock, sold, begin_time, end_time, create_time, update_time)
VALUES ($VoucherId, 2000, 2000, 0,
   DATE_SUB(NOW(3), INTERVAL 1 HOUR), DATE_ADD(NOW(3), INTERVAL 2 HOUR), NOW(3), NOW(3))
ON DUPLICATE KEY UPDATE
  stock=2000, init_stock=2000, sold=0,
  begin_time=VALUES(begin_time), end_time=VALUES(end_time), update_time=NOW(3);
"@
    Invoke-Sql $sql
}

function Reset-Data {
    Invoke-Sql "DELETE FROM tb_voucher_order WHERE voucher_id=$VoucherId; UPDATE tb_voucher SET stock=2000, sold=0, begin_time=DATE_SUB(NOW(3), INTERVAL 1 HOUR), end_time=DATE_ADD(NOW(3), INTERVAL 2 HOUR) WHERE id=$VoucherId; UPDATE tb_seckill_voucher SET stock=2000, init_stock=2000, sold=0, begin_time=DATE_SUB(NOW(3), INTERVAL 1 HOUR), end_time=DATE_ADD(NOW(3), INTERVAL 2 HOUR) WHERE voucher_id=$VoucherId;"
    Invoke-Compose @('exec', '-T', 'redis', 'redis-cli', 'DEL', 'seckill:stock:990', 'seckill:order:990', 'seckill:pend', 'seckill:retry') | Out-Null
    Invoke-Compose @('exec', '-T', 'redis', 'redis-cli', 'SET', 'seckill:stock:990', '2000') | Out-Null
    Start-Sleep -Milliseconds 1500
}

function Ensure-Users {
    $phones = 1..$UserCount | ForEach-Object { '13999{0:D6}' -f $_ }
    $results = New-Object System.Collections.Generic.List[object]
    $i = 0
    foreach ($phone in $phones) {
        $i++
        $body = @{ phone = $phone; code = '123456' } | ConvertTo-Json -Compress
        try {
            $r = Invoke-RestMethod -Uri "$BaseUrl/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body $body -TimeoutSec 15
            if ($r.code -ne 0) { throw "code=$($r.code)" }
            $results.Add([pscustomobject]@{ phone = $phone; token = $r.data.token })
        } catch {
            throw "登录 $phone 失败: $_"
        }
        if ($i % 1000 -eq 0) { Write-Host "LOGIN=$i/$UserCount" }
    }

    $lines = $results | Sort-Object phone | ForEach-Object { "$($_.phone),$($_.token)" }
    [System.IO.File]::WriteAllLines($UsersCsv, $lines, (New-Object System.Text.UTF8Encoding($false)))
    Write-Host "USERS=$($lines.Count)"
}

function Get-Metrics {
    $text = (Invoke-WebRequest -Uri "$BaseUrl/actuator/prometheus" -TimeoutSec 10).Content
    $sum = @{}
    $orderOk = 0.0
    foreach ($line in ($text -split "`n")) {
        if ($line -match '^([a-zA-Z_:][a-zA-Z0-9_:]*)(\{[^}]*\})?\s+([0-9.eE+-]+)$') {
            $name = $Matches[1]
            $labels = $Matches[2]
            $value = [double]$Matches[3]
            if (-not $sum.ContainsKey($name)) { $sum[$name] = 0.0 }
            $sum[$name] += $value
            if ($name -eq 'fl_order_requests_total' -and $labels -match 'result="ok"') {
                $orderOk += $value
            }
        }
    }
    [pscustomobject]@{
        Rows          = if ($sum.ContainsKey('fl_consume_batch_size_sum')) { $sum['fl_consume_batch_size_sum'] } else { 0 }
        OrderOk       = $orderOk
        Rejected      = if ($sum.ContainsKey('fl_ratelimit_rejected_total')) { $sum['fl_ratelimit_rejected_total'] } else { 0 }
        BusyThreads   = if ($sum.ContainsKey('tomcat_threads_busy_threads')) { $sum['tomcat_threads_busy_threads'] } else { 0 }
        MaxThreads    = if ($sum.ContainsKey('tomcat_threads_config_max_threads')) { $sum['tomcat_threads_config_max_threads'] } else { 0 }
        HikariActive  = if ($sum.ContainsKey('hikaricp_connections_active')) { $sum['hikaricp_connections_active'] } else { 0 }
        HikariPending = if ($sum.ContainsKey('hikaricp_connections_pending')) { $sum['hikaricp_connections_pending'] } else { 0 }
        Cpu           = if ($sum.ContainsKey('system_cpu_usage')) { $sum['system_cpu_usage'] } else { 0 }
    }
}

function Get-Percentile {
    param([double[]]$Values, [double]$P)
    if ($Values.Count -eq 0) { return 0 }
    $sorted = $Values | Sort-Object
    $idx = [int][math]::Floor($sorted.Count * $P)
    if ($idx -ge $sorted.Count) { $idx = $sorted.Count - 1 }
    return [math]::Round($sorted[$idx], 1)
}

function Run-Case {
    param([string]$Name)
    Reset-Data
    if ($Name -eq 'C0') { Set-RateLimit $false } else { Set-RateLimit $true }

    $before = Get-Metrics
    $jtl = Join-Path $OutDir "$Name.jtl"
    $html = Join-Path $OutDir $Name
    Remove-Item $jtl -ErrorAction SilentlyContinue
    Remove-Item $html -Recurse -Force -ErrorAction SilentlyContinue

    $start = Get-Date
    & $Jmeter -n -t $Jmx "-Jthreads=$Threads" "-Jramp=$Ramp" "-Jduration=$Duration" `
        -Jjmeter.save.saveservice.output_format=csv -l $jtl -j (Join-Path $OutDir "$Name.jmeter.log") -e -o $html 2>&1 |
        Select-String 'summary|end of run|ERROR|OutOfMemory' | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { throw "JMeter $Name 失败" }
    $after = Get-Metrics

    $rows = Import-Csv $jtl
    $startMs = [double](($rows | ForEach-Object { [double]$_.timeStamp } | Measure-Object -Minimum).Minimum)
    $endMs = [double](($rows | ForEach-Object { [double]$_.timeStamp + [double]$_.elapsed } | Measure-Object -Maximum).Maximum)
    $elapsed = [math]::Max(0.001, ($endMs - $startMs) / 1000.0)
    $httpRows = @($rows | Where-Object { $_.responseCode -match '^\d{3}$' })
    $connectErr = $rows.Count - $httpRows.Count
    $times = @($httpRows | ForEach-Object { [double]$_.elapsed })
    $ok = @($httpRows | Where-Object { $_.responseCode -eq '200' }).Count
    $limited = @($httpRows | Where-Object { $_.responseCode -eq '429' }).Count
    $bizFail = @($httpRows | Where-Object { $_.responseCode -eq '409' }).Count
    $otherHttp = $httpRows.Count - $ok - $limited - $bizFail
    $maxMs = if ($times.Count -gt 0) { [math]::Round(($times | Measure-Object -Maximum).Maximum, 1) } else { 0 }

    [pscustomobject]@{
        Case          = $Name
        Samples       = $rows.Count
        TPS           = [math]::Round($rows.Count / $elapsed, 1)
        OK            = $ok
        Limited429    = $limited
        Biz409        = $bizFail
        OtherHttp     = $otherHttp
        ConnectErr    = $connectErr
        P50ms         = Get-Percentile $times 0.50
        P95ms         = Get-Percentile $times 0.95
        P99ms         = Get-Percentile $times 0.99
        MaxMs         = $maxMs
        DbRows        = [math]::Round($after.Rows - $before.Rows, 0)
        OrderOk       = [math]::Round($after.OrderOk - $before.OrderOk, 0)
        RlRejected    = [math]::Round($after.Rejected - $before.Rejected, 0)
        BusyThreads   = [math]::Round($after.BusyThreads, 0)
        MaxThreads    = [math]::Round($after.MaxThreads, 0)
        HikariPending = [math]::Round($after.HikariPending, 0)
        Cpu           = [math]::Round($after.Cpu, 2)
    }
}

try {
    Invoke-Compose @('up', '-d', '--wait') | Out-Null
    Ensure-Voucher
    Start-App
    Set-RateLimit $false
    Ensure-Users

    $results = @()
    $results += Run-Case 'C0'
    $results += Run-Case 'C1'

    Stop-App
    Start-App @('--flashledger.ratelimit.qps-per-user=2', '--flashledger.ratelimit.qps-per-ip=10')
    $results += Run-Case 'C2'

    $results | Format-Table -AutoSize | Out-String | Write-Host
    $results | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $OutDir 'results.json') -Encoding UTF8
}
finally {
    try {
        Stop-App
        Start-App
        Set-RateLimit $true
        Invoke-Sql "DELETE FROM tb_voucher_order WHERE voucher_id=$VoucherId; DELETE FROM tb_seckill_voucher WHERE voucher_id=$VoucherId; DELETE FROM tb_voucher WHERE id=$VoucherId; DELETE FROM tb_user WHERE phone LIKE '13999%';"
        Invoke-Compose @('exec', '-T', 'redis', 'redis-cli', 'DEL', 'seckill:stock:990', 'seckill:order:990') | Out-Null
        Write-Host 'CLEANUP_OK 专用券/测试账号已清理，演示数据未动'
    } catch {
        Write-Warning "清理失败：$_"
    }
}
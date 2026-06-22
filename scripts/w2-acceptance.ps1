$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
Add-Type -AssemblyName System.Net.Http

$compose = 'deploy/docker-compose.yml'
$base = 'http://localhost:18080'
$voucherId = 2
$initStock = 200
$tmp = Join-Path $env:TEMP ('flashledger-w2-accept-' + [guid]::NewGuid().ToString('N'))
$log = Join-Path $tmp 'logs\app.log'
$app = $null
$brokerStopped = $false
$failed = $false

function Compose {
    param([Parameter(ValueFromRemainingArguments = $true)] [string[]]$ComposeArgs)
    & docker compose -f $compose @ComposeArgs | Out-Host
    if ($LASTEXITCODE -ne 0) {
        throw "docker compose 失败: $($ComposeArgs -join ' ')"
    }
}

function Redis {
    param([Parameter(ValueFromRemainingArguments = $true)] [string[]]$RedisArgs)
    $out = & docker compose -f $compose exec -T redis redis-cli --raw @RedisArgs
    if ($LASTEXITCODE -ne 0) {
        throw "redis-cli 失败: $($RedisArgs -join ' ')"
    }
    return (($out -join "`n").Trim())
}

function MySql {
    param([string]$Sql)
    $out = & docker compose -f $compose exec -T -e "MYSQL_PWD=$dbPassword" mysql `
        mysql -uroot -N -D flashledger -e $Sql
    if ($LASTEXITCODE -ne 0) {
        throw "mysql 失败: $Sql"
    }
    return (($out -join "`n").Trim())
}

function MqAdmin {
    param([string]$Command)
    $out = & docker compose -f $compose exec -T broker sh -c "mqadmin $Command -n namesrv:9876" 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "mqadmin 失败: $Command`n$($out -join "`n")"
    }
    return (($out -join "`n").Trim())
}

function Wait-Broker {
    $deadline = (Get-Date).AddSeconds(60)
    do {
        $cluster = & docker compose -f $compose exec -T broker sh -c "mqadmin clusterList -n namesrv:9876" 2>$null
        if (($cluster -join "`n") -match 'broker-a') {
            return
        }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)
    throw 'broker-a 未在 60s 内注册'
}

function Start-App {
    if (-not (Test-Path $tmp)) {
        New-Item -ItemType Directory -Path $tmp -Force | Out-Null
    }
    Remove-Item $log -ErrorAction SilentlyContinue
    $jar = Get-ChildItem 'target\flashledger-*.jar' |
        Where-Object { $_.Name -notlike '*.original' } |
        Select-Object -First 1
    if (-not $jar) {
        throw '未找到 target 下的 jar，先执行 mvn -q -DskipTests package'
    }
    $stdout = Join-Path $tmp 'stdout.log'
    $stderr = Join-Path $tmp 'stderr.log'
    $script:app = Start-Process java -ArgumentList @(
        '-jar', $jar.FullName, '--server.port=18080'
    ) -WorkingDirectory $tmp -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    $deadline = (Get-Date).AddSeconds(60)
    do {
        Start-Sleep -Milliseconds 500
        if ($script:app.HasExited) {
            $tail = if (Test-Path $stderr) { Get-Content $stderr -Tail 20 } else { @() }
            throw "应用启动退出，exit=$($script:app.ExitCode)`n$($tail -join "`n")"
        }
        $ok = (Test-Path $log) -and [bool](Select-String -Path $log `
            -Pattern 'Started FlashLedgerApplication' -Quiet -ErrorAction SilentlyContinue)
    } while (-not $ok -and (Get-Date) -lt $deadline)
    if (-not $ok) {
        throw '应用未在 60s 内启动'
    }
    $deadline = (Get-Date).AddSeconds(15)
    do {
        try {
            $health = Invoke-RestMethod -Uri "$base/actuator/health" -TimeoutSec 2
            if ($health.status -eq 'UP') { return }
        } catch {
        }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    throw '应用健康检查未 UP'
}

function Stop-App {
    if ($script:app -and -not $script:app.HasExited) {
        Stop-Process -Id $script:app.Id -Force -ErrorAction SilentlyContinue
        $script:app.WaitForExit(5000) | Out-Null
    }
    $script:app = $null
    Start-Sleep -Seconds 2
}

function Reset-Voucher2 {
    MySql "DELETE FROM tb_voucher_order WHERE voucher_id=$voucherId" | Out-Null
    MySql "UPDATE tb_seckill_voucher SET stock=$initStock, sold=0, begin_time=DATE_SUB(NOW(3), INTERVAL 1 HOUR), end_time=DATE_ADD(NOW(3), INTERVAL 2 HOUR) WHERE voucher_id=$voucherId" | Out-Null
    MySql "UPDATE tb_voucher SET status=1, begin_time=DATE_SUB(NOW(3), INTERVAL 1 HOUR), end_time=DATE_ADD(NOW(3), INTERVAL 2 HOUR) WHERE id=$voucherId" | Out-Null
    Redis DEL "seckill:stock:$voucherId" "seckill:order:$voucherId" "seckill:pend:$voucherId" | Out-Null
    Redis SET "seckill:stock:$voucherId" $initStock | Out-Null
    Redis DEL 'seckill:retry' | Out-Null
}

function Login {
    param([string]$Phone)
    $body = @{ phone = $Phone; code = '123456' } | ConvertTo-Json -Compress
    $resp = Invoke-RestMethod -Uri "$base/api/v1/auth/login" -Method Post `
        -ContentType 'application/json; charset=utf-8' -Body $body -TimeoutSec 10
    if ($resp.code -ne 0) {
        throw "登录失败 phone=$Phone code=$($resp.code) msg=$($resp.msg)"
    }
    return $resp.data
}

function Seckill {
    param([string]$Token)
    return Invoke-RestMethod -Uri "$base/api/v1/seckill/$voucherId" -Method Post `
        -Headers @{ Authorization = $Token } -TimeoutSec 15
}

$dbLine = Get-Content 'deploy/.env' | Where-Object { $_ -match '^DB_PASSWORD=' } | Select-Object -First 1
if (-not $dbLine) {
    throw 'deploy/.env 缺少 DB_PASSWORD'
}
$dbPassword = ($dbLine -split '=', 2)[1]
$env:DB_PASSWORD = $dbPassword

try {
    Compose up -d --wait | Out-Null
    & (Join-Path $PSScriptRoot 'mq-init-topics.ps1') | Out-Host
    Start-App
    Write-Host 'APP_STARTED'

    # ---------- 场景 1：重复投递 ----------
    Reset-Voucher2
    $dupUser = Login '13910000098'
    $dupUserId = [long]$dupUser.user.id
    $dupOrderId = [long]900000000000000100
    $epoch = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    $json = '{"orderId":' + $dupOrderId + ',"userId":' + $dupUserId +
        ',"voucherId":' + $voucherId + ',"amount":1,"createTime":' + $epoch + '}'
    $bodyFile = Join-Path $tmp 'dup-body.json'
    [IO.File]::WriteAllText($bodyFile, $json, [Text.Encoding]::ASCII)
    Compose cp $bodyFile 'broker:/tmp/w2-dup-body.json' | Out-Null
    $sendScript = @'
#!/bin/sh
mqadmin sendMessage -n namesrv:9876 -t fl-order-topic -c ORDER -k w2-dup -p "$(cat /tmp/w2-dup-body.json)"
mqadmin sendMessage -n namesrv:9876 -t fl-order-topic -c ORDER -k w2-dup -p "$(cat /tmp/w2-dup-body.json)"
'@
    $sendSh = Join-Path $tmp 'send-dup.sh'
    [IO.File]::WriteAllText($sendSh, $sendScript.Replace("`r`n", "`n"), [Text.Encoding]::ASCII)
    Compose cp $sendSh 'broker:/tmp/w2-dup-send.sh' | Out-Null
    $sendOut = & docker compose -f $compose exec -T broker sh /tmp/w2-dup-send.sh 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "重复消息发送失败: $($sendOut -join "`n")"
    }

    $dupCount = '0'
    $deadline = (Get-Date).AddSeconds(20)
    do {
        Start-Sleep -Seconds 1
        $dupCount = MySql "SELECT COUNT(*) FROM tb_voucher_order WHERE id=$dupOrderId"
    } while ($dupCount -ne '1' -and (Get-Date) -lt $deadline)
    if ($dupCount -ne '1') {
        throw "重复投递后 DB 行数=$dupCount，期望 1"
    }
    $prom = (Invoke-WebRequest -Uri "$base/actuator/prometheus" -UseBasicParsing).Content
    $dupLine = ($prom -split "`n") | Where-Object {
        $_ -match '^fl_consume_duplicate_total\{.*voucher="2"'
    } | Select-Object -First 1
    $dupMetric = if ($dupLine) { [double](($dupLine -split ' ')[-1]) } else { 0 }
    if ($dupMetric -lt 1) {
        throw "重复消费指标未增加: $dupMetric"
    }
    Write-Host "SCENARIO1_DB_COUNT=$dupCount DUPLICATE_METRIC=$dupMetric PASS"

    # ---------- 场景 2：Broker 停机后补发 ----------
    Reset-Voucher2
    $lostUser = Login '13910000099'
    Compose stop broker | Out-Null
    $brokerStopped = $true
    Start-Sleep -Seconds 1
    $resp = Seckill $lostUser.token
    if ($resp.code -ne 0 -or $resp.data.status -ne 'PENDING') {
        throw "Broker 停机时秒杀响应不符合预期: $($resp | ConvertTo-Json -Compress)"
    }
    $lostOrderId = [long]$resp.data.orderId
    $lostDb = MySql "SELECT COUNT(*) FROM tb_voucher_order WHERE id=$lostOrderId"
    if ($lostDb -ne '0') {
        throw "发送失败时订单已落库，COUNT=$lostDb"
    }
    Compose start broker | Out-Null
    $brokerStopped = $false
    Wait-Broker

    $lostDb = '0'
    $retry = 'x'
    $deadline = (Get-Date).AddSeconds(60)
    do {
        Start-Sleep -Seconds 2
        $lostDb = MySql "SELECT COUNT(*) FROM tb_voucher_order WHERE id=$lostOrderId"
        $retry = Redis HGET 'seckill:retry' $lostOrderId
    } while (($lostDb -ne '1' -or $retry -ne '') -and (Get-Date) -lt $deadline)
    if ($lostDb -ne '1') {
        throw "补发后订单未落库，COUNT=$lostDb retry=$retry"
    }
    if ($retry -ne '') {
        throw "补发后 retry 未清理，retry=$retry"
    }
    Write-Host "SCENARIO2_DB_AFTER=$lostDb RETRY_CLEARED=1 PASS"

    # ---------- 场景 3：kill -9 ----------
    Reset-Voucher2
    $tokens = @()
    foreach ($i in 1..20) {
        $u = Login ("139100000{0:D2}" -f $i)
        $tokens += $u.token
    }

    [System.Net.ServicePointManager]::DefaultConnectionLimit = 100
    $client = New-Object System.Net.Http.HttpClient
    $tasks = New-Object 'System.Collections.Generic.List[System.Threading.Tasks.Task]'
    foreach ($t in $tokens) {
        $req = New-Object System.Net.Http.HttpRequestMessage
        $req.Method = [System.Net.Http.HttpMethod]::Post
        $req.RequestUri = [Uri]("$base/api/v1/seckill/$voucherId")
        $req.Headers.Add('Authorization', $t)
        $tasks.Add($client.SendAsync($req))
    }
    Start-Sleep -Milliseconds 250
    Stop-App
    try {
        [System.Threading.Tasks.Task]::WaitAll($tasks.ToArray(), 5000) | Out-Null
    } catch {
    }
    $client.Dispose()

    Start-App
    $hl = [int](Redis HLEN "seckill:order:$voucherId")
    if ($hl -lt 1) {
        throw 'kill -9 前没有捕获到预扣订单，HLEN=0'
    }

    $dbCount = '0'
    $distinct = '0'
    $stockSum = '0'
    $statusBad = '0'
    $deadline = (Get-Date).AddSeconds(60)
    do {
        Start-Sleep -Seconds 2
        $dbCount = MySql "SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id=$voucherId"
        $distinct = MySql "SELECT COUNT(DISTINCT user_id) FROM tb_voucher_order WHERE voucher_id=$voucherId"
        $stockSum = MySql "SELECT stock+sold FROM tb_seckill_voucher WHERE voucher_id=$voucherId"
        $statusBad = MySql "SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id=$voucherId AND status<>1"
    } while (($dbCount -ne $hl -or $stockSum -ne "$initStock" -or $statusBad -ne '0') -and
             (Get-Date) -lt $deadline)

    if ($dbCount -ne $hl) {
        throw "kill -9 后 HLEN=$hl DB=$dbCount 不相等"
    }
    if ($distinct -ne $dbCount) {
        throw "存在重复 (user_id,voucher_id): DB=$dbCount distinct=$distinct"
    }
    if ($stockSum -ne "$initStock") {
        throw "库存不守恒: stock+sold=$stockSum"
    }
    if ($statusBad -ne '0') {
        throw "存在非 PENDING 订单: $statusBad"
    }
    Write-Host "SCENARIO3_HL=$hl DB_COUNT=$dbCount DISTINCT=$distinct STOCK_SUM=$stockSum PASS"
    Write-Host 'W2_ACCEPTANCE_OK'
} catch {
    Write-Host "W2_ACCEPTANCE_FAILED: $($_.Exception.Message)"
    if (Test-Path $log) { Get-Content $log -Tail 40 }
    $failed = $true
} finally {
    try {
        Stop-App
        if ($brokerStopped) {
            Compose start broker | Out-Null
            Wait-Broker
        }
        Reset-Voucher2
        MySql "DELETE FROM tb_user WHERE phone LIKE '139100000%'" | Out-Null
    } catch {
        Write-Host "CLEANUP_FAILED: $($_.Exception.Message)"
        $failed = $true
    }
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
}

if ($failed) { exit 1 }
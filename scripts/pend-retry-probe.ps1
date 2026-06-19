$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)

$compose = 'deploy/docker-compose.yml'
$orderId = '900000000000000002'
$userId = '9999'
$voucherId = '2'
$pendKey = "seckill:pend:$voucherId"
$retryKey = "seckill:retry:$voucherId"
$metaKey = "seckill:order:meta:$orderId"
$member = "${userId}:${orderId}"

function Compose {
    param([Parameter(ValueFromRemainingArguments = $true)] [string[]]$ComposeArgs)
    & docker compose -f $compose @ComposeArgs
    if ($LASTEXITCODE -ne 0) {
        throw "docker compose failed: $($ComposeArgs -join ' ')"
    }
}

function Redis {
    param([Parameter(ValueFromRemainingArguments = $true)] [string[]]$RedisArgs)
    $out = & docker compose -f $compose exec -T redis redis-cli --raw @RedisArgs
    if ($LASTEXITCODE -ne 0) {
        throw "redis-cli failed: $($RedisArgs -join ' ')"
    }
    return ($out -join "`n").Trim()
}

function MySql {
    param([string]$Sql)
    $out = & docker compose -f $compose exec -T -e "MYSQL_PWD=$dbPassword" mysql `
        mysql -uroot -N -D flashledger -e $Sql
    if ($LASTEXITCODE -ne 0) {
        throw "mysql failed: $Sql"
    }
    return ($out -join "`n").Trim()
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

$dbLine = Get-Content 'deploy/.env' | Where-Object { $_ -match '^DB_PASSWORD=' } | Select-Object -First 1
if (-not $dbLine) {
    throw 'deploy/.env 缺少 DB_PASSWORD'
}
$dbPassword = ($dbLine -split '=', 2)[1]

$stockBefore = $null
$soldBefore = $null
$brokerStopped = $false
$failed = $false

try {
    $health = Invoke-RestMethod -Uri 'http://localhost:8080/actuator/health' -TimeoutSec 5
    if ($health.status -ne 'UP') {
        throw "应用未就绪: $($health.status)"
    }

    $stockBefore = MySql "SELECT stock FROM tb_seckill_voucher WHERE voucher_id=$voucherId"
    $soldBefore = MySql "SELECT sold FROM tb_seckill_voucher WHERE voucher_id=$voucherId"
    if ([int]$stockBefore -le 0) {
        throw "voucherId=$voucherId 的 DB 库存为 $stockBefore，无法验证补发"
    }

    MySql "DELETE FROM tb_voucher_order WHERE id=$orderId" | Out-Null
    Redis DEL $pendKey $retryKey $metaKey | Out-Null

    $score = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() - 7000
    Redis ZADD $pendKey $score $member | Out-Null
    Redis HSET $metaKey userId $userId voucherId $voucherId amount 1.00 createTime $score | Out-Null
    Redis EXPIRE $metaKey 86400 | Out-Null

    Compose stop broker | Out-Null
    $brokerStopped = $true
    Write-Output "BROKER_STOPPED=1"

    $retry = ''
    $deadline = (Get-Date).AddSeconds(25)
    do {
        Start-Sleep -Seconds 2
        $retry = Redis HGET $retryKey $orderId
        if ($retry -match '^(\d+):') {
            break
        }
    } while ((Get-Date) -lt $deadline)
    if (-not ($retry -match '^(\d+):')) {
        throw "补发任务未写入 retry，当前值='$retry'"
    }
    Write-Output "RETRY_AFTER_FAIL=$retry"

    Compose start broker | Out-Null
    $brokerStopped = $false
    Wait-Broker
    Write-Output "BROKER_STARTED=1"

    $dbCount = '0'
    $pendScore = 'x'
    $deadline = (Get-Date).AddSeconds(40)
    do {
        Start-Sleep -Seconds 2
        $dbCount = MySql "SELECT COUNT(*) FROM tb_voucher_order WHERE id=$orderId"
        $pendScore = Redis ZSCORE $pendKey $member
    } while (($dbCount -ne '1' -or $pendScore -ne '') -and (Get-Date) -lt $deadline)

    if ($dbCount -ne '1') {
        throw "订单未落库，COUNT=$dbCount"
    }
    if ($pendScore -ne '') {
        throw "在途台账未删除，ZSCORE=$pendScore"
    }

    Write-Output "ORDER_IN_DB=$dbCount"
    Write-Output "PEND_REMOVED=1"
    Write-Output "PROBE_OK"
} catch {
    Write-Output "PROBE_FAILED=$($_.Exception.Message)"
    $failed = $true
} finally {
    try {
        MySql "DELETE FROM tb_voucher_order WHERE id=$orderId" | Out-Null
        if ($null -ne $stockBefore -and $null -ne $soldBefore) {
            MySql "UPDATE tb_seckill_voucher SET stock=$stockBefore, sold=$soldBefore WHERE voucher_id=$voucherId" | Out-Null
        }
        Redis ZREM $pendKey $member | Out-Null
        Redis HDEL $retryKey $orderId | Out-Null
        Redis DEL $metaKey | Out-Null
        if ($brokerStopped) {
            Compose start broker | Out-Null
        }
    } catch {
        Write-Output "CLEANUP_FAILED=$($_.Exception.Message)"
        $failed = $true
    }
}

if ($failed) {
    exit 1
}
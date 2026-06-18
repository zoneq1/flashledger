$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$compose = 'deploy/docker-compose.yml'
$group = 'fl-dlq-probe'
$topic = 'fl-dlq-probe-topic'
$tag = 'DLQPROBE'
$retryTopic = "%RETRY%$group"
$dlqTopic = "%DLQ%$group"

function Invoke-MqAdmin {
    param([string]$Command, [switch]$AllowFailure)
    $output = & docker compose -f $compose exec -T broker sh -c "mqadmin $Command -n namesrv:9876" 2>&1
    $exit = $LASTEXITCODE
    if ($exit -ne 0 -and -not $AllowFailure) {
        throw "mqadmin failed: $Command`n$($output -join "`n")"
    }
    return ($output -join "`n")
}

$proc = $null
$mysqlStopped = $false
$probeDir = Join-Path $env:TEMP ('flashledger-dlq-' + [guid]::NewGuid().ToString('N'))
$probeLog = Join-Path $probeDir 'logs\app.log'
$stderr = $null

try {
    & (Join-Path $PSScriptRoot 'mq-init-topics.ps1')

    # Recreate isolated probe topics so each run starts from offset 0.
    Invoke-MqAdmin "deleteTopic -c DefaultCluster -t '$topic'" -AllowFailure | Out-Null
    Invoke-MqAdmin "deleteTopic -c DefaultCluster -t '$retryTopic'" -AllowFailure | Out-Null
    Invoke-MqAdmin "deleteTopic -c DefaultCluster -t '$dlqTopic'" -AllowFailure | Out-Null
    Invoke-MqAdmin "updateTopic -c DefaultCluster -t '$topic' -r 4 -w 4" | Out-Host
    Invoke-MqAdmin "updateTopic -c DefaultCluster -t '$retryTopic' -r 1 -w 1" | Out-Host
    Invoke-MqAdmin "updateTopic -c DefaultCluster -t '$dlqTopic' -r 1 -w 1" | Out-Host

    $jar = Get-ChildItem 'target\flashledger-*.jar' |
        Where-Object { $_.Name -notlike '*.original' } |
        Select-Object -First 1
    if (-not $jar) {
        throw 'target jar not found; run mvn -q -DskipTests package first'
    }

    $envLine = Get-Content 'deploy\.env' |
        Where-Object { $_ -match '^DB_PASSWORD=' } |
        Select-Object -First 1
    if (-not $envLine) {
        throw 'DB_PASSWORD not found in deploy/.env'
    }
    $env:DB_PASSWORD = ($envLine -split '=', 2)[1]

    New-Item -ItemType Directory -Path (Join-Path $probeDir 'logs') -Force | Out-Null
    $stdout = Join-Path $probeDir 'stdout.log'
    $stderr = Join-Path $probeDir 'stderr.log'
    $arguments = @(
        '-jar', $jar.FullName,
        '--server.port=0',
        "--flashledger.rocketmq.consumer-group=$group",
        "--flashledger.rocketmq.order-topic=$topic",
        "--flashledger.rocketmq.order-tag=$tag",
        '--flashledger.rocketmq.max-reconsume-times=1',
        '--flashledger.rocketmq.consume-batch-size=1',
        '--spring.datasource.hikari.connection-timeout=3000'
    )
    $proc = Start-Process java -ArgumentList $arguments -WorkingDirectory $probeDir -PassThru `
        -RedirectStandardOutput $stdout -RedirectStandardError $stderr

    $started = $false
    $deadline = (Get-Date).AddSeconds(60)
    while (-not $started -and (Get-Date) -lt $deadline) {
        if (Test-Path $probeLog) {
            $started = [bool](Select-String -Path $probeLog `
                -Pattern 'Started FlashLedgerApplication' -Quiet -ErrorAction SilentlyContinue)
        }
        if (-not $started) {
            Start-Sleep -Milliseconds 500
        }
    }
    if (-not $started) {
        throw 'probe app did not start within 60s'
    }
    Write-Host 'PROBE_APP_STARTED'

    docker compose -f $compose stop mysql | Out-Host
    if ($LASTEXITCODE -ne 0) {
        throw 'failed to stop mysql'
    }
    $mysqlStopped = $true
    Start-Sleep -Seconds 2

    $orderId = 900000000000000000 + (Get-Random -Minimum 1 -Maximum 999999)
    $epoch = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    $json = '{"orderId":' + $orderId + ',"userId":1,"voucherId":1,"amount":1,"createTime":' + $epoch + '}'
    $bodyFile = Join-Path $probeDir 'dlq-body.json'
    [IO.File]::WriteAllText($bodyFile, $json, [Text.Encoding]::ASCII)
    docker compose -f $compose cp $bodyFile 'broker:/tmp/fl-dlq-body.json' | Out-Host
    if ($LASTEXITCODE -ne 0) {
        throw 'failed to copy probe body into broker container'
    }

    $sendScriptContent = @'
#!/bin/sh
mqadmin sendMessage -n namesrv:9876 -t {0} -c {1} -k dlq-probe -p "$(cat /tmp/fl-dlq-body.json)"
'@ -f $topic, $tag
    $sendScript = Join-Path $probeDir 'send.sh'
    [IO.File]::WriteAllText($sendScript, $sendScriptContent.Replace("`r`n", "`n"), [Text.Encoding]::ASCII)
    docker compose -f $compose cp $sendScript 'broker:/tmp/fl-dlq-send.sh' | Out-Host
    if ($LASTEXITCODE -ne 0) {
        throw 'failed to copy send script into broker container'
    }
    $output = & docker compose -f $compose exec -T broker sh /tmp/fl-dlq-send.sh 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "sendMessage failed: $($output -join "`n")"
    }
    $output | Out-Host
    Write-Host "PROBE_SENT orderId=$orderId"

    $dlqOffset = -1
    $deadline = (Get-Date).AddSeconds(90)
    while ((Get-Date) -lt $deadline) {
        $status = Invoke-MqAdmin "topicStatus -t '$dlqTopic'" -AllowFailure
        if ($status -match '(?m)^broker-a\s+\d+\s+\d+\s+(\d+)') {
            $dlqOffset = [int]$matches[1]
            if ($dlqOffset -ge 1) {
                break
            }
        }
        Start-Sleep -Seconds 2
    }
    if ($dlqOffset -lt 1) {
        throw "message did not reach DLQ within 90s, dlqOffset=$dlqOffset"
    }

    Write-Host "DLQ_OFFSET=$dlqOffset"
    Write-Host 'PROBE_OK'
} catch {
    Write-Host "PROBE_FAILED: $($_.Exception.Message)"
    if (Test-Path $probeLog) {
        Get-Content $probeLog -Tail 40
    }
    if (Test-Path $stderr) {
        Get-Content $stderr -Tail 20
    }
    exit 1
} finally {
    if ($proc -and -not $proc.HasExited) {
        Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
    }
    if ($mysqlStopped) {
        docker compose -f $compose start mysql | Out-Host
        Start-Sleep -Seconds 5
    }
}
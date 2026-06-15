# RocketMQ 冒烟脚本：起 compose、等 broker 注册、建 topic、起应用、等消费日志、清理。
$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$composeFile = "deploy/docker-compose.yml"
$jar = "target/flashledger-0.0.1-SNAPSHOT.jar"
$logFile = "logs/app.log"

function Invoke-Compose {
    param([string[]]$ComposeArgs)
    & docker compose -f $composeFile @ComposeArgs
    if ($LASTEXITCODE -ne 0) {
        throw "docker compose 失败: $($ComposeArgs -join ' ')"
    }
}

if (-not (Test-Path $jar)) {
    throw "未找到 $jar，请先执行 mvn -q -DskipTests package"
}

# 从 deploy/.env 读取数据库密码，不打印密码
$envLine = Get-Content "deploy/.env" | Where-Object { $_ -match '^DB_PASSWORD=' } | Select-Object -First 1
if (-not $envLine) {
    throw "deploy/.env 缺少 DB_PASSWORD"
}
$env:DB_PASSWORD = ($envLine -split '=', 2)[1]

Write-Host "==> 启动 compose 四件套"
Invoke-Compose @("up", "-d", "--wait")

Write-Host "==> 等待 broker 注册到 namesrv"
$deadline = (Get-Date).AddSeconds(60)
$brokerReady = $false
while ((Get-Date) -lt $deadline) {
    $cluster = & docker compose -f $composeFile exec -T broker sh -c "mqadmin clusterList -n namesrv:9876" 2>$null
    if ($cluster -match "broker-a") {
        $brokerReady = $true
        break
    }
    Start-Sleep -Seconds 2
}
if (-not $brokerReady) {
    throw "broker 未在 60s 内注册到 namesrv"
}

Write-Host "==> 创建/更新 fl-order-topic"
& docker compose -f $composeFile exec -T broker sh -c "mqadmin updateTopic -n namesrv:9876 -c DefaultCluster -t fl-order-topic -r 4 -w 4"
if ($LASTEXITCODE -ne 0) {
    throw "updateTopic fl-order-topic 失败"
}

Write-Host "==> 创建/更新 fl-settle-topic、fl-refund-topic"
& docker compose -f $composeFile exec -T broker sh -c "mqadmin updateTopic -n namesrv:9876 -c DefaultCluster -t fl-settle-topic -r 4 -w 4"
if ($LASTEXITCODE -ne 0) {
    throw "updateTopic fl-settle-topic 失败"
}
& docker compose -f $composeFile exec -T broker sh -c "mqadmin updateTopic -n namesrv:9876 -c DefaultCluster -t fl-refund-topic -r 2 -w 2"
if ($LASTEXITCODE -ne 0) {
    throw "updateTopic fl-refund-topic 失败"
}

Write-Host "==> 启动 smoke profile 应用"
New-Item -ItemType Directory -Force -Path "logs" | Out-Null
if (Test-Path $logFile) {
    Remove-Item $logFile -Force -ErrorAction Stop
}
$stdout = "logs/mq-smoke.out"
$stderr = "logs/mq-smoke.err"
Remove-Item $stdout, $stderr -Force -ErrorAction SilentlyContinue

$proc = Start-Process -FilePath "java" `
    -ArgumentList "-jar", $jar, "--spring.profiles.active=smoke" `
    -WorkingDirectory $root `
    -RedirectStandardOutput $stdout `
    -RedirectStandardError $stderr `
    -PassThru

$exitCode = 1
try {
    $deadline = (Get-Date).AddSeconds(60)
    $sentId = $null
    $sentLine = $null
    $receivedLine = $null
    while ((Get-Date) -lt $deadline) {
        if (Test-Path $logFile) {
            # 先取本次发送的 msgId，再等同一个 msgId 的消费日志，避免历史消息造成假通过
            $sent = Select-String -Path $logFile -Pattern "\[MQ-SMOKE\] sent msgId=([0-9A-Fa-f]+)" |
                Select-Object -Last 1
            if ($sent) {
                $sentId = $sent.Matches[0].Groups[1].Value
                $sentLine = $sent.Line
                $received = Select-String -Path $logFile -Pattern "\[MQ-SMOKE\] received msgId=$sentId" |
                    Select-Object -First 1
                if ($received) {
                    $receivedLine = $received.Line
                    break
                }
            }
        }
        if ($proc.HasExited) {
            break
        }
        Start-Sleep -Milliseconds 500
    }

    if ($sentId -and $receivedLine) {
        Write-Host $sentLine
        Write-Host $receivedLine
        Write-Host "SMOKE_OK"
        $exitCode = 0
    } else {
        Write-Host "==> 未收到冒烟消息，应用日志末尾："
        if (Test-Path $logFile) {
            Get-Content $logFile -Tail 50
        }
        if (Test-Path $stderr) {
            Write-Host "==> stderr:"
            Get-Content $stderr -Tail 50
        }
    }
} finally {
    if ($proc -and -not $proc.HasExited) {
        Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
        try {
            $proc.WaitForExit(5000) | Out-Null
        } catch {
            # 进程已退出，忽略
        }
    }
}

exit $exitCode
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$compose = 'deploy/docker-compose.yml'

function Invoke-MqAdmin {
    param([string]$Command)
    docker compose -f $compose exec -T broker sh -c "mqadmin $Command -n namesrv:9876"
    if ($LASTEXITCODE -ne 0) {
        throw "mqadmin failed: $Command"
    }
}

function Ensure-Topic {
    param([string]$Name, [int]$ReadQueues, [int]$WriteQueues)
    Invoke-MqAdmin "updateTopic -c DefaultCluster -t '$Name' -r $ReadQueues -w $WriteQueues"
    Write-Host "TOPIC_OK $Name"
}

# Business topic plus retry/DLQ topics required because autoCreateTopicEnable=false.
Ensure-Topic 'fl-order-topic' 4 4
Ensure-Topic '%RETRY%fl-order-consumer' 1 1
Ensure-Topic '%DLQ%fl-order-consumer' 1 1

# Isolated probe topic/group used by mq-dlq-probe.ps1.
Ensure-Topic 'fl-dlq-probe-topic' 4 4
Ensure-Topic '%RETRY%fl-dlq-probe' 1 1
Ensure-Topic '%DLQ%fl-dlq-probe' 1 1

docker compose -f $compose exec -T broker sh -c "mqadmin topicList -n namesrv:9876" |
    Select-String 'fl-order-topic|fl-dlq-probe|%RETRY%|%DLQ%'
# W2-G 对账手工验收：制造一条“预扣超 60s、DB 无单”的台账，调管理端接口，检查补单与快照。
# 前置：compose 四容器 healthy，应用已启动（8080）。
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
Set-Location $root

$envLine = Get-Content 'deploy\.env' | Where-Object { $_ -match '^DB_PASSWORD=' } | Select-Object -First 1
if (-not $envLine) { throw 'deploy\.env 缺少 DB_PASSWORD' }
$env:DB_PASSWORD = ($envLine -split '=', 2)[1]

function Invoke-Sql([string]$sql) {
    docker compose -f deploy\docker-compose.yml exec -T -e MYSQL_PWD=$env:DB_PASSWORD `
        mysql mysql -uroot flashledger -e $sql
}

$loginBody = @{ phone = '13900000000'; code = '123456' } | ConvertTo-Json
$login = Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/v1/auth/login' `
    -ContentType 'application/json' -Body $loginBody
$token = $login.data.token

$now = Get-Date
$begin = $now.AddHours(-1).ToString('yyyy-MM-dd HH:mm:ss')
$end = $now.AddHours(3).ToString('yyyy-MM-dd HH:mm:ss')
$setupSql = @"
DELETE FROM tb_voucher_order WHERE id=888888888888888889;
UPDATE tb_voucher SET status=1,type=1,begin_time='$begin',end_time='$end' WHERE id=1;
UPDATE tb_seckill_voucher SET stock=36,init_stock=200,sold=163,begin_time='$begin',end_time='$end' WHERE voucher_id=1;
"@
Invoke-Sql $setupSql

docker compose -f deploy\docker-compose.yml exec -T redis redis-cli DEL `
    seckill:stock:1 seckill:order:1 seckill:pend:1 seckill:retry:1 reconcile:fail:1 | Out-Null
docker compose -f deploy\docker-compose.yml exec -T redis redis-cli SET seckill:stock:1 36 | Out-Null
$score = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() - 120000
docker compose -f deploy\docker-compose.yml exec -T redis redis-cli ZADD seckill:pend:1 `
    $score '13900000099:888888888888888889' | Out-Null

$summary = Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/v1/admin/reconcile/run?voucherId=1' `
    -Headers @{ Authorization = $token }
Write-Host ('SUMMARY=' + ($summary.data | ConvertTo-Json -Compress))

$diff = Invoke-RestMethod -Method Get -Uri 'http://localhost:8080/api/v1/admin/reconcile/diff?voucherId=1' `
    -Headers @{ Authorization = $token }
Write-Host ('DIFF=' + ($diff.data | ConvertTo-Json -Compress -Depth 6))

$checkSql = @"
SELECT id,user_id,voucher_id,amount,status FROM tb_voucher_order WHERE id=888888888888888889;
SELECT stock,sold FROM tb_seckill_voucher WHERE voucher_id=1;
SELECT init_stock,db_sold,redis_stock,in_flight,diff,diff_type FROM tb_reconcile_snapshot ORDER BY id DESC LIMIT 1;
"@
Invoke-Sql $checkSql

# 清理本次验收数据，活动恢复 demo 口径
$cleanupSql = @"
DELETE FROM tb_voucher_order WHERE id=888888888888888889;
UPDATE tb_voucher SET status=1 WHERE id=1;
UPDATE tb_seckill_voucher SET stock=37,sold=163 WHERE voucher_id=1;
"@
Invoke-Sql $cleanupSql | Out-Null
docker compose -f deploy\docker-compose.yml exec -T redis redis-cli SET seckill:stock:1 37 | Out-Null
Write-Host 'CLEANUP=done'
# W3-B 故障注入演练

## 1. 目的与结论

验证 G2：**预扣成功后，消费者、Broker、Redis 出现故障，订单最终仍能落库，且不重复、不超卖。**

本轮覆盖三个场景：

| 场景 | 结论 | 关键证据 |
|---|---|---|
| 消费者 `kill -9` | 通过 | 6/6 落库，重复 0，库存 18→12，sold 182→188 |
| Broker 停止后拉起 | 通过 | 接口返回 `PENDING`，恢复后 DB 1 单，库存 12→11 |
| Redis `shutdown nosave` 后拉起 | 通过 | AOF 恢复 stock 11→11，新单落库，库存 11→10，对账 diff=0 |

结论：三个场景均满足“预扣成功单 100% 落库、无重复、无超卖”。

## 2. 环境

- 日期：2026-12-11
- 应用：`target/flashledger-0.0.1-SNAPSHOT.jar`，端口 8080；消费者演练另起 8081 实例
- 依赖：MySQL 8 / Redis 7（AOF everysec）/ RocketMQ 5.3.1 / Docker 29.8.1
- 活动：`voucher_id=1`，`init_stock=200`
- 演练脚本：`scripts/fault-injection.ps1`（UTF-8 BOM，Windows PowerShell 5.1 可执行）

## 3. 场景一：消费者宕机

### 操作

1. 启动第二实例：`java -jar ... --server.port=8081`，两个实例同属 `fl-order-consumer`
2. 通过 8080 发 4 单
3. `Stop-Process -Force` 杀掉 8081（Windows 下等价 `kill -9`）
4. 再发 2 单，等 20 秒
5. 查 DB 订单数、重复数、库存

### 实测输出

```text
CONSUMER_FIRST=4/4
APP2_ALIVE=False
CONSUMER_TOTAL=6/6 DUPLICATES=0 STOCK=18->12 SOLD=182->188
```

### 说明

- 杀进程会丢掉该实例 `OrderBatchWriter` 的内存队列；未落库的预扣单由 `PendRetryJob` 按 `seckill:pend` 台账补发。
- 两个实例共享同一消费组，8081 退出后 8080 继续消费；消息不丢、不重复。
- `DUPLICATES=0` 由 `uk_user_voucher` 唯一索引兜底。

## 4. 场景二：Broker 宕机

### 操作

1. `docker compose stop broker`
2. 新用户秒杀，记录接口状态和响应时间
3. `docker compose start broker`，等待 healthy
4. 等 45 秒，查 DB 和库存

### 实测输出

```text
STOP_EXIT=0
SECKILL_STATUS=PENDING ORDER=7717934777826803756 ELAPSED_MS=21
DB_ORDERS=0
STOCK=20 SOLD=180
BROKER_HEALTHY=True HEALTH_WAIT_MS=9618
BROKER_RECOVERED_DB=1
STOCK=19 SOLD=181
Consume Diff Total: 0
```

### 说明

- Broker 停止时 `send` 失败，接口按设计返回 `200 + PENDING`，不假装落库。
- `PendRetryJob` 按 5s/10s/20s 退避补发；本次 Broker 约 9.6s 恢复，第二次重试成功。
- 只扣一次库存：20→19，sold 180→181。

## 5. 场景三：Redis 重启

### 操作

1. 记录 Redis `seckill:stock:1` 和 DB stock/sold
2. `redis-cli shutdown nosave`
3. `docker compose start redis`，等待 healthy
4. 查 AOF 恢复后的 stock，发一单，触发对账

### 实测输出

```text
BEFORE_STOCK=19
BEFORE_ORDER_FIELDS=21
SHUTDOWN_EXIT=0
REDIS_HEALTHY=True
AFTER_STOCK=19
AFTER_ORDER_FIELDS=21

REDIS_STOCK=11->11
REDIS_ORDER_DB=1 STOCK=11->10 SOLD=189->190
RECONCILE={"scanned":1,"consistent":1,"repaired":0,"drifted":0,"frozen":0,"lingering":0,"inFlight":0,"skipped":0,"failed":0}
SNAPSHOT=200	190	10	0
```

### 说明

- `shutdown nosave` 只跳过 RDB，AOF 仍保留；重启后 stock 和 order hash 均恢复。
- 重启后新单只扣一次库存，`diff=0`，没有超卖。
- 对账快照：`init_stock=200`、`db_sold=190`、`redis_stock=10`、`diff=0`。

## 6. 复现命令

```powershell
# 前置：四容器 healthy，8080 应用运行
docker compose -f deploy/docker-compose.yml ps
curl.exe -s http://localhost:8080/actuator/health

powershell -NoProfile -ExecutionPolicy Bypass -File scripts/fault-injection.ps1 -Scenario consumer
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/fault-injection.ps1 -Scenario broker
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/fault-injection.ps1 -Scenario redis
```

脚本会打印 `CONSUMER_*`、`BROKER_*`、`REDIS_*`、`RECONCILE=...` 标记；任一断言失败时以非 0 退出。

## 7. 不在本轮范围

- DB 慢查询、`DROP_SEND` 主动丢消息：当前没有注入开关，未为演练引入新代码/依赖。
- 消息重复、死信重放：已在 W2-C/W2-E 验收，见提交 `eb77183`/`29146b8`。
- 多 Broker、主从切换、跨机房：单机演示环境不覆盖。

## 8. 边界与风险

- `PendRetryJob` 最多 3 次（5s/10s/20s），Broker 停机超过约 35 秒会进入告警、不再自动补发；本轮只验证 10 秒内恢复。需要更长恢复窗口时应另开卡改重试策略。
- Redis 用 AOF everysec，极端情况下最多丢约 1 秒增量；本轮验证的是正常重启恢复，不验证 AOF 损坏。
- 两个应用实例会重复跑定时任务；对账有 Redis 锁、超时扫描靠 CAS 幂等，本轮演练时间短，未出现重复写。
- 脚本依赖 `E:\develop\jdk21\bin\java.exe`、`deploy\.env` 和当前 compose 服务名；换环境需同步修改。
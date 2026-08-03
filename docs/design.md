# 闪券 FlashLedger — 券交易与履约系统 · 设计文档

| 项目 | 内容 |
|---|---|
| 文档版本 | v0.4（评审后修订） |
| 日期 | 2026-12-05 |
| 作者 | 郑清一 |
| 实现仓库 | `FlashLedger-project`（Spring Boot 3.3.x / Java 21 / MySQL 8 / Redis 7 / RocketMQ 5.x） |
| 状态 | 设计定稿待评审 → 进入 W1 实现 |

> 变更记录
> - v0.1 初稿：Redis Stream 作为消息通道。
> - v0.2 消息中间件改为 RocketMQ，秒杀链路改为「Lua 预扣 + 在途 ZSet + 同步投递 + 兜底补发」。
> - **v0.3 定稿：RocketMQ 为初始选型**，不保留 Stream 实现，也不讲"迁移"；§6.0 改为纯选型对比（技术事实，不是踩坑史）。
> - **v0.5 细节修订（对照外部评审）**：批量扣减量改为 DB 实际插入行数（`INSERT IGNORE` 的 affected rows），修掉重复投递按条数扣库存；`STOCK_EXHAUSTED` 补 `HDEL seckill:order`；补发加 `seckill:retry` 退避且不动 score；对账补单同步 `sold`；§5.2 补 PENDING 的 404 语义；§10.2 去掉 RocketMQ Testcontainers；§11 里程碑改成从零四张卡；§9.1 写明资源账与压测客户端位置。
> - **v0.4 评审修订**：修对账口径与退款的冲突、台账 ZREM 时机、`sold` 双口径、回补幂等；补批量落库、结算流程、丢消息演练、限流对照实验；参与者 Set 改 Hash 以支持重复提交幂等返回；§6.0 候选补齐 Kafka / RabbitMQ。
>
> 本文描述 FlashLedger 的目标设计与实现约束。

---

## 1. 项目定位

### 1.1 一句话

**秒杀只是入口，履约才是核心**——一个能自证「不丢单、不超卖、账对得上」的到店券交易系统。

### 1.2 业务范围

到店券的完整生命周期：**发放 → 领取（秒杀） → 支付 → 核销 → 退款 → 结算对账**。

### 1.3 设计目标（可验收）

| 编号 | 目标 | 验收方式 |
|---|---|---|
| G1 | 不超卖 | 任意压测场景下 `已售订单数 ≤ 库存`，DB 与 Redis 双向一致 |
| G2 | 不丢单 | `kill -9` 消费者、Redis 重启、Broker 重启后，预扣成功的单 100% 落库 |
| G3 | 不重单 | 同一条消息重复投递 N 次，订单数恒为 1 |
| G4 | 账可对 | 对账口径 `初始库存 = 已售 + 剩余 + 在途` 差异可检出、可归因、可收敛 |
| G5 | 可解释 | 任一时刻能从面板回答"瓶颈在哪、积压多少、错在谁" |
| G6 | 状态可流转 | 订单 1→2→3 / 2→5→6 / 3→5 全链路可用，非法流转被拒绝 |

### 1.4 非目标（明确不做，写进 README）

- 不做与券交易履约无关的社交内容模块，不提供对应接口与表结构。
- 不引入 Elasticsearch / K8s / 分库分表：单机演示场景下收益为负，代价写进选型章节。
- **MQ 只做单 Master + 异步刷盘**：不做主从同步、不做多副本、不做事务消息，可用性边界写进 §12。
- 不做真实支付渠道：支付网关用 mock + 回调签名校验，重点在状态机与对账。
- 不做多机房/多活。

---

## 2. 需求分析

### 2.1 角色

| 角色 | 能力 |
|---|---|
| 用户 C 端 | 浏览券、参与秒杀、支付、查看订单、申请退款、出示券码；秒杀券售罄时可候补排队 |
| 商户 B 端 | 账号 `role=2` 并绑定唯一店铺（`shop_id`，演示账号 `13700000000`）；核销本店券码、查看本店日结单与流水、创建并上下架本店券、编辑本店下架或过期券（延长结束时间后可重新上架）、查看本店券对账差异、查看本店钱包并申请提现；不能购买任何券（下单、秒杀、支付返回 40300） |
| 运营 Admin | 管理全部商户与店铺、设置店铺佣金率、审核商户提现；查看全平台订单（只读，按店铺/状态/下单日期筛选分页）；创建并上下架券、配置库存与限流、触发对账、查看差异；不能购买任何券（下单、秒杀、支付返回 40300） |
| 系统 | 消费落库、超时取消、退款补偿、对账告警、指标上报 |

### 2.2 用例清单

| 编号 | 用例 | 关键约束 |
|---|---|---|
| UC-01 | 发布秒杀券 | 库存一次性设定，写入 `init_stock` 作为对账基准 |
| UC-02 | 秒杀下单 | 每人永久一单（取消/退款后也不能再抢）、库存不足即失败、返回可查询的 orderId |
| UC-03 | 订单落库（异步） | 至少一次 + 幂等；顺序无关 |
| UC-04 | 支付 | 仅 1→2；重复回调幂等 |
| UC-05 | 超时取消 | 未支付超 30min → 4，回补库存（MQ 延时消息触发） |
| UC-06 | 核销 | 券码一次性；并发核销只成功一次；仅 2→3 |
| UC-07 | 退款申请 | 2/3→5，登记退款单 |
| UC-08 | 退款执行 | 5→6，库存回补，失败可重试 |
| UC-09 | 日结单 | 按商户按日聚合已核销 - 退款 |
| UC-10 | 对账 | 定时 + 手动触发，输出差异明细 |
| UC-11 | 限流 | 用户/ IP 双维度，可开关，可观测 |
| UC-12 | 运维查询 | 订单、券、库存、差异、积压 |
| UC-13 | 过期自动退款 | 已支付未核销且券已过期 → 定时任务发起系统退款（`2→5→6`）；已有退款单的订单跳过 |

### 2.3 非功能需求

| 维度 | 要求 |
|---|---|
| 一致性 | 秒杀链路**最终一致**（秒级收敛），订单状态变更**强一致**（DB 单行 CAS） |
| 可靠性 | 消息至少一次；消费幂等；消费者崩溃后 30s 内由 rebalance 接管；单点故障不产生静默丢单 |
| 性能 | 秒杀接口 P99 目标 ≤ 100ms（服务端），峰值 5k QPS 持续 10s；消费吞吐 ≥ 下单 QPS。**告警阈值取 2× 目标（200ms），是为抖动留余量，不是目标放宽** |
| 可观测 | 下单/消费/对账三条链路均有指标、日志、告警 |
| 安全 | 短效 Access JWT（15min）+ 一次性轮换 Refresh Token（服务端仅存哈希，重放撤销会话）+ Spring Security 6 无状态过滤器链（JWT 过滤器 + URL 规则 + 方法级 @PreAuthorize）；登录失败锁定与 IP 限流、鉴权审计；业务层越权校验；券码不可枚举；JWT 密钥等敏感配置外置 |
| 可运维 | 一键 `docker-compose up` 起 MySQL/Redis/RocketMQ/App |

---

## 3. 总体架构

### 3.1 逻辑分层

```
┌─────────────────────────────────────────────────────────────┐
│  接入层  Spring MVC + Spring Security（JWT / 频控 / TraceId）  │
├─────────────────────────────────────────────────────────────┤
│  应用层  VoucherAppService / OrderAppService / VerifyService │
│          RefundService / SettlementService / ReconcileJob    │
├─────────────────────────────────────────────────────────────┤
│  领域层  Voucher(券) · StockReservation(预扣) · Order(订单)   │
│          VerifyCode(券码) · Refund(退款) · Settlement(结算)   │
├─────────────────────────────────────────────────────────────┤
│  基础设施 Redis · MySQL · RocketMQ · Micrometer               │
└─────────────────────────────────────────────────────────────┘
```

> 逻辑分层只表达职责边界，**不映射成第二套物理包**；物理包结构统一见 §3.3 与 §10.1。

### 3.2 运行时拓扑

```
                 JMeter
                      │ HTTP
        ┌─────────────▼──────────────┐        ┌──────────────┐
        │  app :8081 (Spring)        │◄──────►│ Redis 7      │ 预扣/在途/缓存/限流
        │  producer + consumer       │        │ AOF everysec │
        └──┬──────────┬──────────┬───┘        └──────────────┘
           │          │          │ send
           │          │          ▼
           │          │   ┌──────────────┐      ┌──────────────────┐
           │          │   │ NameServer   │─────►│ Broker :10911    │
           │          │   │ :9876        │      │ fl-order-topic   │
           │          │   └──────────────┘      │ fl-settle-topic  │
           │          │                         │ fl-refund-topic  │
           │          │                         │ %RETRY% / %DLQ%  │
           │          │                         └──────────────────┘
           ▼
      ┌─────────┐        ┌──────────────────┐
      │ MySQL 8 │        │ RocketMQ Dashboard│
      └─────────┘        │ :8080（堆积/位点） │
                         └──────────────────┘
```

### 3.3 模块划分

顶层按业务模块划分，模块内再按职责分层；**物理包结构只有这一套**，不存在"按层分包"的第二套结构。业务模块统一包含 `controller`、`service`、`mapper`、`listener`、`dto` 五个子包；`common` 只放通用返回、错误码与枚举，`infra` 只放 Web/异常/日志/MQ/Redis 等技术设施。W1 只创建 `common`、`infra`、`seckill` 三个空壳，其余模块随对应卡创建。

| 模块 | 职责 | 关键类 |
|---|---|---|
| `seckill` | 预扣、每人永久一单、投递、在途台账补发 | `SeckillService`、`PendRetryJob`、`seckill.lua` |
| `order` | 落库（含批量）、状态机、超时取消、查询 | `OrderService`、`OrderBatchWriter`、`OrderStateMachine`、`TimeoutConsumer` |
| `refund` | 退款单、本地消息表、补偿执行 | `RefundService`、`OutboxPublisher`、`RefundWorker` |
| `verify` | 券码生成与核销 | `VerifyService`、`VerifyCodeGenerator` |
| `settle` | 日结单聚合与对账 | `SettlementService`、`SettlementJob` |
| `reconcile` | 对账、差异分类、补单 | `ReconcileJob`、`DiffClassifier` |
| `shop` | 店铺与券列表查询 | `ShopService`、`VoucherQueryService` |
| `user` | 用户信息、登录、令牌与鉴权审计 | `UserService`、`AuthService`、`TokenService`、`SecurityConfig`、`JwtAuthenticationFilter` |
| `common` | `Result`、`ResultCode`、`BizException`、枚举与常量 | — |
| `infra` | Web 异常与日志、MQ 生产者与消费者基座、Redis/Lua、Outbox 投递、指标、限流 | `GlobalExceptionHandler`、`TraceIdFilter`、`OrderProducer`、`DlqReplayer`、`OrderMetrics`、`RateLimitAspect` |

> 消费者按业务归属放在对应模块的 `listener` 包（如 `OrderConsumer` 在 `order.listener`），`infra.mq` 只保留生产者、选队列与消费基座，避免技术设施反过来依赖业务模块。

### 3.4 技术选型与代价

| 选择 | 理由 | 代价 / 何时换掉 |
|---|---|---|
| **RocketMQ 5.3**（消息通道） | 重试/死信/延时消息/顺序消费/位点托管，**这四项在履约链路上全部要用到**，自建成本远高于部署成本；也是 Java 后端 JD 的高频关键词 | 多两个进程（NameServer + Broker）、Broker 默认 JVM 4G 需调到 1G、**storePath 对中文与空格敏感**；单机万级 QPS 以下吞吐优势不明显，胜在可靠性原语 |
| 最终一致 + 幂等 + 对账，而非 2PC | 秒杀要吞吐，2PC 阻塞不可接受 | 存在秒级不一致窗口，需对账兜底 |
| MySQL 唯一索引做最后闸门 | 唯一的强一致事实源，任何 Redis 状态都可重建 | 写放大；极端热点下锁竞争，故预扣在 Redis |
| 惰性 + 定时对账，而非强一致校验 | 对账是 O(活动数) 而非 O(请求数) | 发现延迟 60s；可接受 |
| MQ 延时消息而非 ZSet 时间轮 | 免自研扫描器，精度与重投由 Broker 保证，代码从 60 行降到 2 行 | 4.x 只有 18 个固定档位、最长 2h；5.x 任意时间。超长延时（券到期）仍用定时扫描 |
| 单 Master 异步刷盘 | 演示环境资源有限，吞吐优先 | 宕机会丢少量未刷盘消息 → **靠 pend 台账 + 对账自愈**，这是设计的一部分而非缺陷 |

---

## 4. 领域模型与数据库设计

### 4.1 聚合与不变量

| 聚合 | 不变量 |
|---|---|
| Voucher | `stock ≥ 0`；`init_stock = 已售 + 剩余 + 在途`（对账口径，字段落在 `tb_seckill_voucher`） |
| Order | 同一 `(user_id, voucher_id)` 至多一条；状态只能沿 §4.4 迁移 |
| StockReservation | Redis 预扣与在途台账同脚本原子；**台账条数 = 在途消息数** |
| VerifyCode | 全局唯一；一次性使用 |
| Refund | 一个订单至多一条有效退款单；金额 ≤ 订单 `amount` 快照 |
| Settlement | 同一 `(shop_id, stat_date)` 唯一；可重算（幂等覆盖） |

### 4.2 ER 关系

```
tb_shop 1──n tb_voucher 1──1 tb_seckill_voucher
                 │
                 └──n tb_voucher_order 1──1 tb_refund_order
                            │
           tb_local_message ┘ (biz_type + biz_id)
tb_settlement_daily (按 shop_id + stat_date 聚合订单)
tb_reconcile_snapshot (按 voucher_id + stat_time 记录每次对账)
```

### 4.3 表设计

#### 4.3.1 表清单与 DDL 约定

Schema 由 Flyway 管理，**表结构由版本化迁移脚本统一管理**：W1 的 `V1__init.sql` 一次建 7 张表；`tb_reconcile_snapshot` 由 W2-G 的 `V6__add_reconcile_snapshot.sql` 提前建，`tb_settlement_daily` 仍由 W3/W4 的增量 migration 建。

| 表 | 交付 | 关键约束 / 变更点 |
|---|---|---|
| `tb_user`、`tb_shop` | V1 | 基础表，按目标模型建表；`tb_user` 增 `role`（0 用户 / 1 管理员 / 2 商户，管理员手机号 `13900000000`）与 `shop_id`（商户绑定店铺，V10 增，商户手机号 `13700000000` 绑定店铺 1）；V11 增 `status`（1 启用 / 0 停用，仅商户使用）与 `uk_shop_id`（一店仅绑定一个商户）；`tb_shop` V12 增 `commission_rate`（平台佣金率 0~1，默认 0.05） |
| `tb_voucher` | V1 | 加 `begin_time`、`end_time`（活动窗口，`DATETIME(3) NOT NULL`）与 `idx_shop_status(shop_id, status)`、`idx_end_time(end_time)`；V8 加 `stock`、`sold`（普通券 DB 库存）；`status` 1 上架 / 2 下架 / 3 过期，过期秒杀券由定时任务自动置 3 |
| `tb_seckill_voucher` | V1 | 加 `init_stock`、`sold`（DB 侧已售计数） |
| `tb_voucher_order` | V1 | 六态 `status`；`amount`（支付金额快照，元）；`verify_code`；`request_id` + `uk_request_id`；`buyer_key` + `uk_seckill_buyer`（秒杀券每人永久一单，普通券为 NULL）；`idx_user_status_create`、`idx_status_create`、`idx_voucher_status`、`idx_use_time` |
| `tb_refund_order` | V1 | 退款单，`uk_order` 防重复退款 |
| `tb_refund_abandon_audit` | 退款放弃卡 | 退款失败人工放弃审计，只追加；`idx_order_time(order_id, create_time)`、`idx_refund(refund_id)`；记录操作人、原因、时间与恢复状态 |
| `tb_auth_audit_log` | 鉴权加固卡 | 登录/刷新/登出审计，只追加；`idx_user_time(user_id, create_time)`、`idx_action_time(action, create_time)`；记录 `action`、`result`、脱敏手机号、IP、User-Agent、`trace_id`、`detail` |
| `tb_local_message` | V1 | 事务性 outbox，`uk_biz` 防重复入表 |
| `tb_settlement_daily` | W3/W4 卡 | 商户日结单，`uk_shop_date`；V12 增 `commission_rate`（费率快照）、`platform_fee`、`merchant_amount` |
| `tb_reconcile_snapshot` | W2-G 卡 | 对账快照与差异，`idx_voucher_time` |
| `tb_voucher_waitlist` | W6-G 卡 | 秒杀候补队列，`uk_voucher_user(voucher_id, user_id)` 防重复，`idx_status_create(status, create_time)` 供重建与扫描；`status` 0 候补中 / 1 已递补 / 2 已取消 / 3 已过期 |
| `tb_merchant_wallet` | 商户钱包卡 | 一店一钱包（`shop_id` 主键）；`available_balance`、`frozen_balance`、`total_withdrawn` |
| `tb_wallet_ledger` | 商户钱包卡 | 钱包资金流水，`uk_wallet_biz(shop_id, biz_type, biz_id)` 防重复入账，`idx_shop_created(shop_id, create_time)` |
| `tb_withdrawal` | 商户钱包卡 | 提现申请，`status` 0 待审核 / 1 已打款 / 2 已驳回，`idx_shop_status(shop_id, status)`、`idx_status_apply(status, apply_time)` |

DDL 约定（V1 起强制，后续 migration 同样遵守）：

- 字符集 `utf8mb4`、排序规则 `utf8mb4_0900_ai_ci`、引擎 `InnoDB`；
- 主键与关联 ID 一律 `BIGINT UNSIGNED`；
- 时间一律 `DATETIME(3)`（不用 `TIMESTAMP`），默认 `CURRENT_TIMESTAMP(3)`；
- 金额一律 `DECIMAL(10,2)`，**单位元**（原 `bigint` 分 口径作废）；
- 不建物理外键，一致性由唯一索引与应用层保证；
- 索引统一 `idx_*`，唯一索引统一 `uk_*`。

> §4.3.2、§4.3.3 的 `ALTER` 片段只表达字段与索引的最终形态，**不会出现在 migration 里**；V1 落库时按上述约定并入完整 `CREATE TABLE`。`tb_user`、`tb_shop`、`tb_voucher` 的基础列清单已随 `V1__init.sql` 定稿。
>
> W2-A 追加 `V2__demo_data.sql`：2 家店铺、4 张券（ID 1–4，对齐前端 mock）、对应秒杀库存与 1 个演示用户。
>
> W2-E 追加 `V3__add_user_role.sql`（`tb_user.role`，0 用户 / 1 管理员）与 `V4__fix_admin_role.sql`（修正 V3 误升级的普通用户，并按手机号补管理员）；W2-F 追加 `V5__add_cancel_time.sql`（`tb_voucher_order.cancel_time`）；W2-G 追加 `V6__add_reconcile_snapshot.sql`；W2-I 追加 `V7__allow_reorder_after_cancel.sql`（取消/退款后释放再抢，V13 起被永久限购替代）；W2-J 追加 `V8__add_ordinary_voucher_stock.sql`（`tb_voucher.stock/sold` + 3 张普通券）；W4-C 追加 `V9__add_settlement_daily.sql`（`tb_settlement_daily`）；W5-C 追加 `V10__add_merchant_role_and_binding.sql`（`tb_user.shop_id`、商户角色与演示商户账号）；W6-A 追加 `V11__merchant_account_management.sql`（`tb_user.status` 与 `uk_shop_id`）；平台抽佣追加 `V12__add_commission_settlement.sql`（`tb_shop.commission_rate`、`tb_settlement_daily` 的费率快照/平台服务费/商户应结）；永久限购追加 `V13__permanent_seckill_limit.sql`（`tb_voucher_order.buyer_key`、`uk_seckill_buyer`，回填历史秒杀单并删除 `active_key`/`uk_active_user_voucher`）；W6-G 追加 `V14__add_voucher_waitlist.sql`（`tb_voucher_waitlist`）；商户钱包追加 `V15__add_merchant_wallet.sql`（`tb_merchant_wallet`、`tb_wallet_ledger`、`tb_withdrawal`）；退款失败人工放弃追加 `V16__add_refund_abandon_audit.sql`（`tb_refund_abandon_audit`）；鉴权加固追加 `V17__add_auth_audit_log.sql`（`tb_auth_audit_log`）。迁移测试断言 `flyway_schema_history` 为 17 条。

#### 4.3.2 `tb_voucher_order`（核心事实表）

```sql
ALTER TABLE tb_voucher_order
  MODIFY COLUMN `status` tinyint NOT NULL DEFAULT 1
    COMMENT '1未支付 2已支付 3已核销 4已取消 5退款中 6已退款',
  ADD COLUMN `verify_code` varchar(32) NULL COMMENT '核销券码，全局唯一',
  ADD COLUMN `request_id`  varchar(64) NULL COMMENT '客户端幂等键，可选',
  ADD COLUMN `amount`      decimal(10,2) NOT NULL COMMENT '支付金额快照（元）',
  ADD COLUMN `cancel_time` datetime(3) NULL COMMENT '取消时间，1→4 时写入',
  ADD COLUMN `buyer_key` varchar(64) NULL
    COMMENT '秒杀券永久限购键 user_id:voucher_id；普通券为 NULL',
  ADD UNIQUE KEY `uk_request_id` (`request_id`),
  ADD UNIQUE KEY `uk_seckill_buyer` (`buyer_key`),
  ADD UNIQUE KEY `uk_verify_code` (`verify_code`),
  ADD KEY `idx_user_status_create` (`user_id`, `status`, `create_time`),
  ADD KEY `idx_status_create` (`status`, `create_time`),
  ADD KEY `idx_voucher_status` (`voucher_id`, `status`),
  ADD KEY `idx_use_time` (`use_time`);
```

要点：
- `uk_seckill_buyer` 是秒杀券"每人永久一单"的**最终事实**：下单时写入 `user_id:voucher_id`，取消（4）/退款（6）后不清空，同一用户对同一秒杀券永久不能再下新单；普通券 `buyer_key` 为 `NULL`（唯一索引允许多个 NULL），同一用户可下多单。Redis 的 `HGET seckill:order:{vid}` 只是快速失败与幂等返回原单号的缓存；唯一索引兜底时，消费端回补本次 Redis 预扣并把占位指回原订单号。历史重复秒杀单在 V13 回填时只保留最早一笔的 `buyer_key`，其余为 `NULL`；`active_key` 与 `uk_active_user_voucher` 已由 V13 删除。
- `verify_code` 只在支付成功后异步生成，未支付为 `NULL`（MySQL 唯一索引允许多个 NULL）。
- `amount` 是**下单时写死的支付金额快照**，退款与结算都取它，不再回查 `tb_voucher.pay_value`；券价后续调整不影响历史订单。
- `uk_request_id` 是接口重试的**最终闸门**：Redis `SETNX idem:{uid}:{rid}` 只做快速失败，并发穿透时由唯一索引兜底；插入冲突即视为同一请求已成功，按 `request_id` 且校验 `user_id` 回查并返回原单，不报 500。
- 订单 ID 由 `RedisIdWorker` 生成（时间戳 << 32 | 自增），天然有序，便于分页与对账排序；19 位十进制超出 JS 安全整数，**接口与前端一律按字符串处理**，示例见 §5.3。
- `idx_use_time` 是**结算聚合的必需索引**：日结单按"某天的 `use_time`"聚合订单，缺它会退化成全表扫。

#### 4.3.3 `tb_seckill_voucher`（对账基准）

```sql
ALTER TABLE tb_seckill_voucher
  ADD COLUMN `init_stock` int NOT NULL DEFAULT 0 COMMENT '活动初始库存，对账基准',
  ADD COLUMN `sold`       int NOT NULL DEFAULT 0 COMMENT 'DB侧占库存订单数：落库 +1，退款成功 -1，对账唯一口径';
```

> `begin_time`、`end_time` 为秒杀活动窗口字段，按 `DATETIME(3)` 存储，用于秒杀活动窗口查询。

> 没有 `init_stock` 就无法对账——这是原表结构最大的设计缺陷：`stock` 既当"剩余"又当"初始"，扣减后基准丢失。
>
> **`sold` 是对账的唯一 DB 口径**（O(1) 读），`COUNT(*)` 只用于每小时巡检复核；两者不一致本身就是 P1 级数据事故。不要在 60s 一轮的对账里写全表 COUNT。

#### 4.3.4 `tb_refund_order`

```sql
CREATE TABLE `tb_refund_order` (
  `id`           bigint unsigned NOT NULL COMMENT '退款单号',
  `order_id`     bigint unsigned NOT NULL COMMENT '订单号',
  `user_id`      bigint unsigned NOT NULL,
  `amount`       decimal(10,2) NOT NULL COMMENT '退款金额（元）',
  `status`       tinyint NOT NULL DEFAULT 0 COMMENT '0待执行 1成功 2失败待人工（重试或放弃）',
  `reason`       varchar(255) DEFAULT NULL,
  `retry_count`  int NOT NULL DEFAULT 0,
  `next_retry_time` datetime(3) DEFAULT NULL,
  `stock_backed` tinyint NOT NULL DEFAULT 0 COMMENT '0未回补 1已回补库存，回补幂等位',
  `create_time`  datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `finish_time`  datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_id`),
  KEY `idx_status_retry` (`status`, `next_retry_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='退款单';
```

`uk_order` 保证**同一订单不会退两次**，即使前端重复点击或消息重复投递。

两套状态不要混用，映射关系固定为：

| 退款单 `status` | 含义 | 对应订单 `status` |
|---|---|---|
| 0 | 待执行 | 5（退款中） |
| 1 | 成功 | 6（已退款） |
| 2 | 失败待人工（重试或放弃） | 5（停留） |

`stock_backed` 是**回补幂等位**：退款消费者重投时不看消息内容，只看这个位——DB 侧回补不会发生第二次。

#### 4.3.5 `tb_local_message`（事务性 outbox）

```sql
CREATE TABLE `tb_local_message` (
  `id`          bigint unsigned NOT NULL AUTO_INCREMENT,
  `biz_type`    varchar(32)  NOT NULL COMMENT 'REFUND / SETTLE / STOCK_BACK',
  `biz_id`      varchar(64)  NOT NULL COMMENT '业务唯一键',
  `payload`     json         NOT NULL,
  `status`      tinyint      NOT NULL DEFAULT 0 COMMENT '0待投递 1已投递 2失败',
  `retry_count` int          NOT NULL DEFAULT 0,
  `next_retry_time` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `create_time` datetime(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `update_time` datetime(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_biz` (`biz_type`, `biz_id`),
  KEY `idx_poll` (`status`, `next_retry_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='本地消息表，保证业务与消息同事务';
```

要点：**业务写入与消息入表在同一个本地事务里**，投递由轮询 worker 完成 → 不依赖 MQ 的事务消息，也不需要 2PC。

> 为什么秒杀主链路**不用** outbox：预扣发生在 Redis 而非 DB，没有本地事务可挂。秒杀链路改用「Lua 预扣 + 在途 ZSet」承担同等职责（见 §6.1），outbox 只服务于 DB 事务内的场景（退款、结算事件）。

#### 4.3.6 `tb_settlement_daily`

```sql
CREATE TABLE `tb_settlement_daily` (
  `id`            bigint unsigned NOT NULL AUTO_INCREMENT,
  `shop_id`       bigint unsigned NOT NULL,
  `stat_date`     date   NOT NULL,
  `order_count`   int    NOT NULL DEFAULT 0 COMMENT '当日核销笔数',
  `used_amount`   decimal(10,2) NOT NULL DEFAULT 0 COMMENT '已核销金额（元）',
  `refund_amount` decimal(10,2) NOT NULL DEFAULT 0 COMMENT '当日退款金额（元）',
  `net_amount`    decimal(10,2) NOT NULL DEFAULT 0 COMMENT '应结算 = used - refund（元）',
  `commission_rate` decimal(5,4) NOT NULL DEFAULT 0.0500 COMMENT '结算时店铺佣金率快照（0~1）',
  `platform_fee`  decimal(10,2) NOT NULL DEFAULT 0.00 COMMENT '平台服务费 = net × commission_rate，四舍五入到分，可为负',
  `merchant_amount` decimal(10,2) NOT NULL DEFAULT 0.00 COMMENT '商户应结 = net - platform_fee',
  `status`        tinyint NOT NULL DEFAULT 0 COMMENT '0草稿 1已确认',
  `create_time`   datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_shop_date` (`shop_id`, `stat_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='商户日结单';
```

抽佣口径：`net = used - refund`；`platform_fee = ROUND(net × 店铺 commission_rate, 2)`（按分四舍五入，净额为负时费用也为负）；`merchant_amount = net - platform_fee`。`commission_rate` 为结算时快照：草稿单重算时按当前店铺费率刷新，已确认单锁定后不随费率变化，确认前校验发现不一致只告警并返回 40903。

#### 4.3.7 `tb_reconcile_snapshot`

```sql
CREATE TABLE `tb_reconcile_snapshot` (
  `id`         bigint unsigned NOT NULL AUTO_INCREMENT,
  `voucher_id` bigint unsigned NOT NULL,
  `stat_time`  datetime(3) NOT NULL,
  `init_stock` int NOT NULL,
  `db_sold`    int NOT NULL,
  `redis_stock` int NOT NULL,
  `in_flight`  int NOT NULL COMMENT '在途台账条数 ZCARD(seckill:pend:{vid})',
  `diff`       int NOT NULL COMMENT 'init - (sold + redis + in_flight - stale_missing)，正常为 0',
  `diff_type`  varchar(16) DEFAULT NULL COMMENT 'CONSISTENT / MISSING_ORDER / EXTRA_ORDER / STOCK_DRIFT / LINGERING',
  `detail`     json DEFAULT NULL,
  `create_time` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_voucher_time` (`voucher_id`, `stat_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='对账快照';
```

### 4.4 订单状态机

```
        pay(1→2)           verify(2→3)
  1 ───────────► 2 ───────────────► 3
  │              │                  │
  │ timeout      │ refund(2→5)      │ refund(3→5)
  ▼              ▼                  ▼
  4 ◄────── (4 终态)            5 ── refund ok ──► 6 (终态)
                                  │
                                  └ refund fail ──► 5（停留，人工处理；不自动回滚）
```

| 迁移 | 触发 | CAS 条件（强一致点） |
|---|---|---|
| 1→2 | 支付回调 | `UPDATE ... SET status=2, pay_time=now WHERE id=? AND status=1`，`affected=0` 则幂等返回 |
| 1→4 | 延时消息（30min） | `... WHERE id=? AND status=1`（30min 由延时消息保证；扫描兜底另按 `create_time < now-35m`） |
| 2→3 | 核销 | `... WHERE id=? AND status=2`，配合券码 SETNX |
| 3→2 | 撤销核销 | `... SET status=2, use_time=NULL WHERE id=? AND status=3`；同事务锁所属日结行，日结已确认拒绝 40903，草稿重算 |
| 2/3→5 | 退款申请 | `... WHERE id=? AND status IN (2,3)` |
| 5→6 | 退款成功 | `... WHERE id=? AND status=5`，同事务写退款单终态 |
| 5→2/3 | **仅人工确认放弃退款**（不是失败自动回滚） | `... WHERE id=? AND status=5`；仅退款单 `status=2` 且 `stock_backed=0` 可执行，同事务写 `tb_refund_abandon_audit`（操作人、原因、时间、恢复状态）；退款单保持 `status=2` 并覆写放弃原因与 `finish_time`，不再自动重试；恢复为 3 时按核销撤销同口径重算当日草稿（已确认日结不覆盖） |

**所有迁移都写成单条带状态条件的 UPDATE，以 `affected rows` 判定是否抢占成功**——不依赖分布式锁，天然并发安全。

退款失败的边界（必须区分，别混为一谈）：

- **申请事务失败**：写退款单或 `2/3→5` 的 CAS 失败，订单从未离开 2/3。这不叫"回滚"，按申请失败返回即可。
- **执行失败**：订单已进入 5，退款网关报错 → 订单**停在 5**，退款单置 `status=2`（失败待人工），不回滚到 2/3。
- `status=5` **禁止核销**：2→3 只允许 `status=2`；`status=5` 也**禁止超时取消**：1→4 只允许 `status=1`。
- 只有"人工确认放弃退款"才允许 5→2/3，且必须写审计日志；禁止任何自动迁移。

---

## 5. 接口设计

### 5.1 通用约定

- 风格：REST + JSON，统一前缀 `/api/v1`。
- 响应：`{"code":0,"msg":"ok","data":{...},"traceId":"..."}`，HTTP 状态码表达传输层语义，业务码表达领域语义。
- 鉴权：`Authorization: <accessToken>`（兼容 `Bearer <accessToken>`）。Access Token 为 15 分钟短效 JWT，同时校验 Redis 会话存在性；刷新与登出见 §5.5。
- 幂等：秒杀接口靠 `(user_id, voucher_id)` 唯一约束；写操作支持可选 `X-Request-Id`。
- 分页：`page`（从 1 开始）+ `size`（≤ 100），返回 `total`。

### 5.2 接口清单

| # | 方法 | 路径 | 说明 | 幂等 |
|---|---|---|---|---|
| 1 | POST | `/api/v1/auth/login` | 验证码登录，返回 access token、refresh token、过期秒数与用户信息 | 是 |
| 2 | GET | `/api/v1/voucher/{id}` | 券详情（缓存读） | 是 |
| 3 | GET | `/api/v1/voucher/list?shopId=` | 商户券列表 | 是 |
| 4 | POST | `/api/v1/seckill/{voucherId}` | **秒杀下单** | 是（唯一索引） |
| 5 | POST | `/api/v1/order` | **普通券下单** `{voucherId}`；`type=0` 直接 DB 扣库存，`type=1` 拒绝；同一用户同一券可下多单 | 否（普通券不限购，每次新建订单） |
| 6 | GET | `/api/v1/order/{orderId}` | 订单详情；DB 无单但台账有条目 → `PENDING`；DB 无单且台账也无条目（预扣已回滚）→ `40400` 且**允许重新下单**（前端别死轮询）；落库后返回 DB 记录 | 是 |
| 7 | GET | `/api/v1/order/page?status=` | 我的订单 | 是 |
| 8 | POST | `/api/v1/order/{orderId}/pay` | 支付（mock 回调） | 是（状态 CAS） |
| 9 | POST | `/api/v1/order/{orderId}/cancel` | 取消未支付 | 是 |
| 10 | POST | `/api/v1/verify` | 商户核销 `{verifyCode, shopId}`（仅管理员或绑定该店的商户 `role=2`） | 一次性 |
| 11 | POST | `/api/v1/order/{orderId}/refund` | 申请退款 | 是（uk_order） |
| 12 | GET | `/api/v1/settlement/daily?shopId=&date=` | 日结单（仅管理员或绑定该店的商户） | 是 |
| 13 | POST | `/api/v1/admin/reconcile/run` | 手动对账 | 是 |
| 14 | GET | `/api/v1/admin/reconcile/diff?voucherId=` | 差异明细 | 是 |
| 15 | POST | `/api/v1/admin/voucher/{id}/publish` | 发布/下架（仅管理员；body `{"action":"PUBLISH"\|"UNPUBLISH"}`） | 是 |
| 16 | GET | `/api/v1/shop/list` | 店铺列表（演示壳首页） | 是 |
| 17 | POST | `/api/v1/admin/dlq/replay?limit=` | 手动重放死信（仅管理员） | 是（按 orderId 去重） |
| 18 | POST | `/api/v1/settlement/{id}/confirm` | 确认日结单（仅管理员；确认前按同口径重算，不一致拒绝并告警） | 是（状态 CAS 0→1） |
| 19 | GET | `/api/v1/admin/voucher/list?shopId=` | 管理端券列表（全状态，仅管理员） | 是 |
| 20 | POST | `/api/v1/admin/voucher` | 创建券（仅管理员；默认下架，库存一次写入） | 否 |
| 21 | GET | `/api/v1/settlement/orders?shopId=&date=&status=&page=&size=` | 商户流水（仅管理员或绑定该店的商户；按 `create_time` 自然日过滤、可选状态、分页 ≤100） | 是 |
| 22 | GET | `/api/v1/admin/merchant/list` | 商户列表（仅管理员） | 是 |
| 23 | POST | `/api/v1/admin/merchant` | 创建商户并绑定店铺（仅管理员；body `{phone, shopId}`，一店一商户） | 否（`uk_shop_id`） |
| 24 | POST | `/api/v1/admin/merchant/{id}/shop` | 修改商户绑定店铺（仅管理员；body `{shopId}`） | 是 |
| 25 | POST | `/api/v1/admin/merchant/{id}/status` | 启用/停用商户（仅管理员；body `{status}`，0 停用 / 1 启用） | 是 |
| 26 | GET | `/api/v1/merchant/voucher/list` | 商户本店券列表（仅商户，按绑定店铺过滤） | 是 |
| 27 | POST | `/api/v1/merchant/voucher` | 商户创建本店券（仅商户；请求 `shopId` 必须等于绑定店铺，否则 40300） | 否 |
| 28 | POST | `/api/v1/merchant/voucher/{id}/publish` | 商户上架/下架本店券（仅商户；body `{"action":"PUBLISH"\|"UNPUBLISH"}`） | 是 |
| 29 | GET | `/api/v1/merchant/reconcile/diff?voucherId=` | 商户查看本店券最近一次对账快照差异（仅商户；只读，不能触发对账） | 是 |
| 30 | PUT | `/api/v1/admin/voucher/{id}` | 管理员编辑券展示信息与活动时间（仅 `status=2` 下架券可改） | 是（状态 CAS） |
| 31 | PUT | `/api/v1/admin/shop/{id}/commission-rate` | 设置店铺平台佣金率（仅管理员；body `{commissionRate}`，0~1，最多 4 位小数；只影响后续草稿重算，不覆盖已确认日结） | 是（覆盖写） |
| 31 | PUT | `/api/v1/merchant/voucher/{id}` | 商户编辑本店券展示信息与活动时间（仅本店、仅 `status=2` 下架券可改） | 是（状态 CAS） |
| 32 | GET | `/api/v1/admin/order/page?shopId=&date=&status=&page=&size=` | 管理员查询全平台订单（仅管理员；按店铺、下单日期自然日、状态筛选，分页 ≤100，只读） | 是 |
| 33 | POST | `/api/v1/seckill/{voucherId}/waitlist` | 加入售罄候补（仅普通用户；仅进行中的秒杀券且 Redis 库存 ≤ 0；已购买过该券不可候补） | 是（`uk_voucher_user`） |
| 34 | GET | `/api/v1/seckill/{voucherId}/waitlist` | 查询当前登录用户的候补状态与名次（`state`/`position`/`waitingCount`/`orderId`） | 是 |
| 35 | DELETE | `/api/v1/seckill/{voucherId}/waitlist` | 退出候补（仅候补中可退出；已递补/已过期返回当前状态） | 是 |
| 36 | GET | `/api/v1/merchant/wallet` | 商户钱包概览（仅商户；可用余额、冻结金额、累计已打款、账户总额） | 是 |
| 37 | GET | `/api/v1/merchant/wallet/ledger?page=&size=` | 商户钱包流水分页（仅商户；按发生时间倒序） | 是 |
| 38 | POST | `/api/v1/merchant/withdrawal` | 商户申请提现（仅商户；body `{amount}`，金额 2 位小数，可用余额不足返回 40903） | 是（转账事务锁钱包行） |
| 39 | GET | `/api/v1/merchant/withdrawal/page?status=&page=&size=` | 商户提现记录分页（仅商户；可按 0/1/2 过滤） | 是 |
| 40 | GET | `/api/v1/admin/withdrawal/page?shopId=&status=&page=&size=` | 管理端提现申请分页（仅管理员） | 是 |
| 41 | POST | `/api/v1/admin/withdrawal/{id}/approve` | 管理员审核通过（视为已打款；幂等） | 是（状态 CAS + 钱包锁） |
| 42 | POST | `/api/v1/admin/withdrawal/{id}/reject` | 管理员审核驳回（body `{reason}`；金额退回可用余额；幂等） | 是（状态 CAS + 钱包锁） |
| 43 | POST | `/api/v1/verify/{orderId}/revoke` | 撤销核销（仅管理员或绑定该店的商户；仅 `status=3` 可撤销；所属日结已确认返回 40903） | 是（状态 CAS 3→2 + 日结行锁） |
| 44 | POST | `/api/v1/admin/refund/{orderId}/abandon` | 管理员人工放弃退款失败订单（body `{reason}`，必填且最多 255 字；仅订单 `status=5` 且退款单 `status=2`、`stock_backed=0`；订单恢复 2/3 并写审计；重复放弃幂等） | 是（订单 CAS 5→2/3 + 退款单 CAS + 审计同事务；恢复 3 时重算草稿） |
| 45 | POST | `/api/v1/auth/refresh` | 刷新令牌轮换（免登录；body `{refreshToken}`；返回新 access token、新 refresh token 与用户信息；停用账号返回 40300；重放旧 refresh 会撤销整个会话并返回 40100） | 是（refresh token 一次性轮换） |
| 46 | POST | `/api/v1/auth/logout` | 登出并撤销当前会话（需有效 access token；同时清除该会话的 refresh token；后续该 access token 访问受保护接口返回 40100） | 是（重复调用时 token 已失效返回 40100） |

分页响应统一为 `data.records[] + data.total`；订单记录补 `voucherTitle`、`shopName`、`payTime`、`useTime`、`verifyCode`，券记录补 `tag`、`cover`，供演示壳直接渲染，不再前端拼假字段。

登录响应包含 `token`（Access JWT）、`refreshToken`、`expiresIn`（秒）与 `data.user`；`data.user` 包含 `id`、`name`、`role`（0 用户 / 1 管理员 / 2 商户）与 `shopId`（仅商户有值）。Access Token 有效期 15 分钟，需通过 `/api/v1/auth/refresh` 使用一次性 Refresh Token 轮换，Refresh Token 轮换后旧值立即失效；商户账号只能访问绑定店铺的日结单与流水、只能核销本店订单、只能创建/上下架/编辑本店券和查看本店券对账差异；停用（`status=0`）的商户不能登录（40300），系统会撤销其全部现有会话：已有 access token 再访问受保护接口返回 40100，refresh 也返回 40300。管理员可访问全部店铺、查看全平台订单、撤销核销、人工放弃退款失败订单并管理商户账号；确认日结单与手动触发对账仍仅管理员可操作。

### 5.3 关键接口详设

**普通券下单** `POST /api/v1/order`

```json
// 请求头：Authorization: 7f3a...
{ "voucherId": 5 }
// 成功 200
{ "code": 0, "msg": "ok", "data": { "orderId": "1896321454187405399", "status": "PENDING", "duplicated": false } }
```

语义：

- 仅 `tb_voucher.type=0` 可走此接口；秒杀券（`type=1`）返回 `40903`，请走 `/seckill/{id}`；
- 事务内：`UPDATE tb_voucher SET stock=stock-1,sold=sold+1 WHERE id=? AND type=0 AND stock>0 AND NOW(3) BETWEEN begin_time AND end_time`，再插 `tb_voucher_order`；
- 普通券**不限购**：同一用户对同一张普通券可以下多单，同一时刻也可以存在多张活动单；每次下单都新建订单并扣减库存，不存在“重复下单返回原单”的幂等分支；
- 普通券不经过 Redis 预扣与下单 MQ，DB 库存即为权威；支付、取消、超时关单与秒杀单共用同一套状态机与 `TimeoutService`，超时回补 `tb_voucher.stock` 而非 Redis。

**秒杀下单** `POST /api/v1/seckill/{voucherId}`

```json
// 请求头：Authorization: 7f3a..., X-Request-Id: 可选
// 成功 200
{ "code": 0, "msg": "ok", "data": { "orderId": "1896321454187405313", "status": "PENDING" } }
// 自己重复提交（同 userId 已有单）：幂等返回首个 orderId，HTTP 200
{ "code": 0, "msg": "ok", "data": { "orderId": "1896321454187405313", "status": "PENDING", "duplicated": true } }
// 无库存 409
{ "code": 40902, "msg": "库存不足", "traceId": "..." }
```

语义：接口在 **Redis 预扣成功**后立即返回 `orderId`，此时订单尚未落库（`PENDING`），消息投递是同步尝试 + 兜底补发（§6.1）；前端轮询 `/order/{orderId}` 即可，落库通常 < 200ms。

**重复提交必须幂等返回同一个 orderId，不能报"您已参与"**：第一次请求网络超时后客户端重试时，订单可能还在 PENDING。Lua 返回 `-2` 时应用层从 `seckill:order:{vid}`（Hash，`userId → orderId`）取回首单号，查 DB 状态后返回 200 + `duplicated=true` + **真实 status**（已落库取 DB，未落库为 PENDING）。取消（4）后重复请求返回原 orderId 与真实状态 `CANCELLED`（`duplicated=true`）；`seckill:order` 哈希保留该用户占位，不释放限购资格；退款（6）同样不影响永久限购。缓存占位丢失时由 `uk_seckill_buyer` 兜底：落库被唯一键忽略后回补本次预扣并把占位指回原订单号。

**支付（演示）** `POST /api/v1/order/{orderId}/pay`

- 仅本人 `PENDING` 订单可支付；DB CAS `1 → 2`，写 `pay_time`，生成 12 位 `[A-Z0-9]` 券码；
- 重复支付幂等返回原券码；非 `PENDING` 返回 `40903`；
- 本卡不接第三方支付，后续接真实支付回调时替换该入口。

**主动取消** `POST /api/v1/order/{orderId}/cancel`

- 仅本人 `PENDING` 订单可取消；DB CAS `1 → 4`，写 `cancel_time`，回补 DB 库存和 Redis 库存/台账；
- 取消只回补库存与清理在途台账，**不删除 `seckill:order:{vid}` 中该用户的占位**：秒杀券每人永久一单，取消/退款后再次请求仍返回原 orderId（`duplicated=true`），库存回补后仅其他用户可继续购买；
- 重复取消幂等返回 200；已支付/已核销/退款中返回 `40903`；
- 支付与取消并发时由 DB CAS 裁决，只有一方成功。

**核销** `POST /api/v1/verify`

```json
// 请求：{ "verifyCode": "K7F2M9QX4B1D", "shopId": 12 }
// 成功：{ "code": 0, "data": { "orderId": "1896321454187405313", "status": 3, "useTime": "..." } }
// 已核销：{ "code": 40904, "msg": "该券已核销" }
// 非本店：{ "code": 40303, "msg": "券不属于当前商户" }
```

**退款** `POST /api/v1/order/{orderId}/refund`

```json
// 请求：{ "reason": "行程有变" }
// 返回：{ "code": 0, "data": { "refundId": 1896..., "status": "PROCESSING" } }
// W2-K 演示：同步退款返回 OrderVO，status=REFUNDED；不返回 refundId。
```

**差异明细** `GET /api/v1/admin/reconcile/diff?voucherId=`

```json
// 管理员接口；商户可通过 GET /api/v1/merchant/reconcile/diff?voucherId= 查看本店券快照，跨店返回 40300
// 返回该券最近一次对账快照，无快照返回 40400
{ "code": 0, "data": {
  "voucherId": 1, "statTime": "2026-12-17T11:00:00",
  "initStock": 100, "dbSold": 30, "redisStock": 68, "inFlight": 2,
  "diff": 0, "diffType": "MISSING_ORDER",
  "details": [ { "reason": "STALE_PENDING", "orderId": 888888888888888889, "userId": 13900000099 } ]
} }
// details 为快照 detail 字段解析后的差异条目，最多 100 条；无差异时为空数组
```

### 5.4 错误码

| 码 | 含义 | HTTP |
|---|---|---|
| 0 | 成功 | 200 |
| 40001 | 参数非法 | 400 |
| 40100 | 未登录 / token 失效 | 401 |
| 40300 | 无权限 | 403 |
| 40303 | 券不属于当前商户 | 403 |
| 40400 | 资源不存在 | 404 |
| 40901 | 重复参与（保留码值；当前秒杀重复提交走 200 + 原单幂等，普通券允许重复下单，不再使用该码） | 409 |
| 40902 | 库存不足 / 活动结束 | 409 |
| 40903 | 状态不允许该操作 | 409 |
| 40904 | 券已核销（终态，幂等返回） | 409 |
| 40905 | 券核销处理中（他人已占位，稍后重试） | 409 |
| 42900 | 触发限流（含登录同 IP 每分钟限流与同手机号失败锁定） | 429 |
| 50000 | 系统异常 | 500 |
| 50300 | 依赖不可用（Redis / DB / MQ） | 503 |

### 5.5 鉴权与令牌

- **登录**：`POST /api/v1/auth/login` 校验手机号、验证码（`flashledger.auth.login-code`，演示固定 `123456`）与账号状态（停用返回 40300），成功后返回 `token`（Access JWT）、`refreshToken`、`expiresIn` 与用户信息（`id/name/role/shopId`）。
- **Access Token**：HS256 JWT，有效期 `flashledger.auth.access-ttl-minutes`（默认 15 分钟），claims 仅 `sub`（userId）、`sid`（会话 ID）、`jti`、`iat`、`exp`；密钥取 `FLASHLEDGER_JWT_SECRET`（至少 32 字节），未设置时使用仅供演示/测试的默认值。`JwtAuthenticationFilter`（Spring Security 过滤器链）校验签名与有效期，再校验 Redis 会话 `auth:session:{sid}` 存在且 `userId` 一致；前端用 `Authorization: <accessToken>`（兼容 `Bearer` 前缀）。
- **Refresh Token**：登录生成 32 字节随机串，仅将 SHA-256 哈希写入 `auth:refresh:{hash}` 与会话 hash 的 `refreshHash`；普通会话绝对 TTL 12h、refresh 7 天，管理员会话 2h、refresh 1 天；Redis 会话空闲 `idle-timeout-minutes`（30 分钟）滑动续期，但不超过绝对到期时间。`POST /api/v1/auth/refresh` 免登录（仅需 body `{refreshToken}`），Lua 原子完成轮换：校验旧 refresh、写入新 refresh、删除旧 key 并记录已使用；旧 refresh 再次出现时撤销整条会话（该会话全部 access/refresh 失效）并返回 40100。refresh 时重新查用户：不存在返回 40100，停用返回 40300 并撤销全部会话。
- **登出与吊销**：`POST /api/v1/auth/logout` 需有效 access token，撤销当前会话并删除该会话 access/refresh；管理员改绑店铺、停用商户成功后调用 `revokeAll(userId)` 撤销该用户全部会话。
- **登录防护**：同手机号连续失败 `flashledger.auth.login-max-failures`（5）次锁定 `auth:login:lock:{phone}` 15 分钟（`login-lock-minutes`），错误计数键 `auth:login:fail:{phone}`；同 IP 每分钟最多 `auth:login:ip-limit-per-minute`（60）次；超限统一返回 42900。登录、刷新、登出均写 `tb_auth_audit_log`（`action`=LOGIN/REFRESH/LOGOUT、`result`=SUCCESS/FAIL、手机号脱敏、IP、User-Agent、`trace_id`、`detail`），审计写入失败只告警不阻断主流程；token 明文不写日志。
- **前端续期与退出**：`frontend/src/lib/session.js` 持久化 `fl_token`、`fl_refresh_token`、`fl_user`，并通过 `fl:session-updated` 事件同步登录态；`frontend/src/lib/api.js` 在 access token 剩余有效期不足 60 秒时先主动调用 `/api/v1/auth/refresh`，收到 401 或业务码 40100 时单飞刷新（并发请求只发一次 refresh）并自动重放原请求一次，重放保留同一 `X-Request-Id`；`/auth/login` 与 `/auth/refresh` 不参与自动刷新重放；刷新返回 40100/40300 时清理本地会话并触发 `fl:unauthorized` 跳转登录，网络/5xx 失败不清会话；退出登录调用 `/api/v1/auth/logout` 后清理本地会话。
- **授权模型**：已迁移到 Spring Security 6 无状态过滤器链，无 Session、无 CSRF、关闭 formLogin/httpBasic/logout。`JwtAuthenticationFilter` 解析 `Authorization`（支持裸 token 与 `Bearer` 前缀），验签并校验 Redis 会话后，每次请求按 `tb_user.role/status` 当前值注入 `ROLE_USER`/`ROLE_MERCHANT`/`ROLE_ADMIN`（账号不存在或停用即视为未登录）；`/api/v1/admin/**` 需 `ROLE_ADMIN`，`/api/v1/merchant/**` 需 `ROLE_MERCHANT`，`/api/v1/auth/login`、`/api/v1/auth/refresh`、`/error` 与 `/actuator/**` 匿名放行，其余 `/api/**` 需登录。核销接口（`hasAnyRole('ADMIN','MERCHANT')`）与日结确认（`hasRole('ADMIN')`）叠加方法级 `@PreAuthorize`；角色与店铺归属仍在业务层校验，停用/改绑即时生效。正常 refresh 轮换不收回旧 access token（仍有效至其 15 分钟过期）；只有登出、重放旧 refresh、停用/改绑商户等会话吊销才会让旧 access token 立即失效。P0 前签发的旧 Redis token（`login:token:*`）全部失效，需重新登录。
- **错误语义**：缺少/非法/过期/已登出/会话被吊销的 access token 返回 40100；已登录但角色或店铺不匹配返回 40300；停用商户 refresh 返回 40300；登录/刷新限流与失败锁定返回 42900。

---

## 6. 核心流程设计

### 6.0 为什么选 RocketMQ（选型对比）

选型不是"哪个流行"，而是**履约链路上有四个刚需**，用 Redis Stream 每一条都要自己补：

| # | 刚需 | 用 Redis Stream 的代价 | RocketMQ 的做法 |
|---|---|---|---|
| 1 | 消费失败要能重投、能兜底 | 重投只能 `ReadOffset.from("0")`（重读本消费者，且会把处理中的消息再读一遍）；正确做法要手写 `XPENDING` + `XAUTOCLAIM` + `delivery-count` 重试上限，约 120 行状态机，且极易写错 | 失败自动重投（默认 16 次、指数退避），超限进 `%DLQ%`，位点由 Broker 托管 |
| 2 | 支付超时、券到期要延时触发 | 无延时消息，只能自建 ZSet 时间轮 + 扫描 Job + 重启恢复 | 延时消息，`DELAY 30m` 一行代码 |
| 3 | 同一订单的事件要保序，且要能分区扩容 | 单 Stream 无法按业务键分片，也保证不了同 orderId 的事件有序 | 顺序消息 + `MessageQueueSelector` 按 orderId / shopId 哈希 |
| 4 | 积压要能看得见 | 只有 `XINFO`，没有位点视图、没有控制台 | Dashboard 直接看位点与队列级堆积 |

四项刚需逐条横评（选型结论见本节末）：

| 候选 | 重投/死信 | 延时消息 | 顺序/分区 | 堆积可视 | 单机吞吐 | 运维成本 | 结论 |
|---|---|---|---|---|---|---|---|
| Redis Stream | 手写（~120 行状态机） | 无，自建时间轮 | 无 | `XINFO` 弱 | 高（复用 Redis） | 低 | 可靠性原语全要自建，**不采用** |
| Kafka | 需外部重试框架（Spring Kafka DLT 或自建） | 无，自建调度 | 有（分区） | 强（lag / consumer group） | 最高（十万~百万级） | 中高（KRaft/ZK、分区与副本规划） | 吞吐过剩；延时与重投要另建一套，**MVP 阶段负担大于收益** |
| RabbitMQ | 有（DLX 死信 + 重投） | 有（`x-delayed-message` 插件） | 有（单队列内） | 中（管理台） | 中（万级，堆积能力弱） | 中（Erlang 栈、镜像队列） | 延时/重投最省事，但堆积与吞吐撑不起"5k QPS 秒杀"的叙事 |
| **RocketMQ** | 内置（16 次退避 + `%DLQ%`） | 内置（4.x `delayLevel` / 5.x `deliveryTimestamp`） | 内置顺序消息 + 队列选择器 | 强（Dashboard 位点/堆积） | 高（十万级） | 中（NameServer+Broker，需调 heap） | **采用**：四项刚需全原生，且不过度设计 |

结论：**这四项在交易履约里全是硬需求**。RocketMQ 是唯一"四项全原生且不过度设计"的候选——Kafka 赢在吞吐，但延时与重投要另建一套；RabbitMQ 赢在易用，但撑不起秒杀叙述；Stream 赢在零部署，但把可靠性逻辑搬进业务代码长期维护。这笔账不划算，所以一开始就选 RocketMQ，仓库里不保留 Stream 实现。

### 6.0.1 券创建与发布/下架

- **创建**（管理员 `POST /api/v1/admin/voucher`；商户 `POST /api/v1/merchant/voucher`）：要求 `beginTime < endTime`；写入 `tb_voucher` 且 `status=2`（下架）。商户请求的 `shopId` 必须等于绑定店铺，否则 40300。`type=1` 同时写 `tb_seckill_voucher`（`init_stock = stock = 请求库存`，`sold=0`），`type=0` 写 `tb_voucher.stock/sold`。库存创建时一次性写入，作为对账基准，不提供修改库存接口。
- **发布**（管理员 `POST /api/v1/admin/voucher/{id}/publish`；商户 `POST /api/v1/merchant/voucher/{id}/publish`，仅本店券），body `{"action":"PUBLISH"}`；允许 `status=2` 或 `status=3`（过期）`→ 1`，已为 `status=1` 幂等返回；要求 `endTime > now`（过期券未延长结束时间前不可发布）。秒杀券发布时用 `SETNX seckill:stock:{id}` 按 DB stock 初始化 Redis 库存（TTL 至结束时间 +1 天）；库存 key 已存在时不覆盖库存值，但按新的结束时间续期 TTL。券加入布隆过滤器并清理详情缓存。
- **下架**（同一发布接口）：body `{"action":"UNPUBLISH"}`；只允许 `status=1 → 2`，已为 `status=2` 幂等返回；不删除 Redis 库存 key（保留在途预留），仅清理详情缓存，用户列表不再可见。
- **自动过期**：定时任务默认每 60 秒（`flashledger.voucher.expire.interval-ms`，首次延迟 `initial-delay-ms`）把 `type=1 AND status=1 AND end_time <= now` 的秒杀券条件更新为 `status=3`（过期），不处理冻结/下架券与普通券；不删除 Redis 库存 key。首页 `GET /api/v1/voucher/list` 查询额外过滤 `end_time > now`（对所有券类型生效），因此即使定时任务尚未执行，过期券也不会出现在列表。
- **编辑**（管理员 `PUT /api/v1/admin/voucher/{id}`；商户 `PUT /api/v1/merchant/voucher/{id}`，仅本店券）：仅 `status=2`（下架）或 `status=3`（过期）可编辑；可修改 `title`、`subTitle`、`rules`、`payValue`、`actualValue`、`beginTime`、`endTime`，要求 `beginTime < endTime`；`stock`/`type`/`shopId`/`status` 不在编辑范围，请求中携带也会被忽略。秒杀券在同一事务内同步更新 `tb_seckill_voucher.begin_time/end_time`，成功后清理详情缓存；过期券编辑后状态仍为 `status=3`，延长结束时间后可重新发布；上架（`status=1`）或冻结（`status=0`）返回 40903，他店券返回 40300。
- **列表**：管理端 `GET /api/v1/admin/voucher/list?shopId=` 返回该商户全部状态的券；商户端 `GET /api/v1/merchant/voucher/list` 仅返回绑定店铺的券。
- **商户账号管理**（仅管理员）：`GET /api/v1/admin/merchant/list` 列表；`POST /api/v1/admin/merchant` 以 `{phone, shopId}` 创建商户（一店一商户，手机号已存在返回 40903）；`POST /api/v1/admin/merchant/{id}/shop` 修改绑定店铺（目标店铺已被其他商户绑定返回 40903）；`POST /api/v1/admin/merchant/{id}/status` 启用/停用（停用保留 `shop_id` 绑定，重新启用即恢复）。停用商户不能登录（40300）；停用后系统撤销该商户全部会话，已有 access token 访问接口返回 40100，refresh 返回 40300；修改绑定店铺后同样撤销该商户全部会话。
- **购买限制**：仅普通用户（`role=0`）可购买券。商户账号（含停用）与管理员账号在 `POST /api/v1/order`、`POST /api/v1/seckill/{voucherId}`、`POST /api/v1/order/{orderId}/pay` 统一返回 40300（商户「商户账号不能购买券」，管理员「管理员账号不能购买券」）；校验发生在查在途订单、扣库存与 Redis 预扣之前。已有商户/管理员订单仍可查看、取消、退款。购买入口仅对普通用户展示。

> 边界要说清：**没有任何 MQ 能给你 exactly-once**（Kafka 的事务消息也只是"消费—生产"闭环）。幂等、唯一索引、对账一样都不能少。换 MQ 换的是投递与重试的"基础设施负担"，不换正确性模型。

### 6.1 秒杀主链路

```
Client ──POST /seckill/{id}──► Controller
                                 │ 1. 登录态校验（Spring Security）
                                 │ 2. 限流（Redis 滑动窗口，userId + IP）
                                 │ 3. 活动时间/状态校验（本地缓存 1s）
                                 ▼
                    orderId = RedisIdWorker.nextId()
                                 │
                                 ▼
        ┌──────────────── Lua: seckill.lua（单脚本原子）────────────────┐
        │ 1) prev=HGET seckill:order:{vid} userId                       │
        │    命中   → return -2（重复下单，先判重再判库存）              │
        │ 2) stock = GET seckill:stock:{vid}                            │
        │    不存在 → return -3（未开始/已结束）                         │
        │    ≤0     → return -1（无库存）                               │
        │ 3) DECRBY stock 1                                             │
        │ 4) HSET   seckill:order:{vid} userId                          │
        │ 5) ZADD   seckill:pend:{vid} now  "userId:orderId"  ← 在途台账 │
        │ return 0                                                      │
        └───────────────────────────────────────────────────────────────┘
                                 │
                            返回 0（预扣成功）
                                 │
                                 ▼
                    同步发送 fl-order-topic（带 orderId）
                      │ 成功                 │ 异常
                      ▼                     ▼
             200 {orderId, PENDING}   200 {orderId, PENDING}
                                      + metric send_fail++
                                      + 交给 PendRetryJob 补发
```

> `producer.send` 是**同步尝试，不是事务**：失败时不回滚 Redis 预扣、不把接口改成 5xx，仍返回 `200 + PENDING`，台账交给补发任务处理（§6.1 补发）。
>
> 参与者结构是 **Hash（`userId → orderId`）**，不是 Set：`-2` 时要能取回首单号做幂等返回（§5.3），Set 只能告诉你"已参与"，给不出 orderId。

**`-2` 不是错误**：返回值带上首个 `orderId`，应用层直接 `200 + duplicated=true` 返回（§5.3），客户端重试天然幂等；只有 `-1/-3` 才是业务失败。

**为什么不在 Lua 里发消息**：RocketMQ 无法在 Lua 脚本中直接调用，因此把"原子性"从"扣减+入队"下沉为"扣减+记账"——**在途台账 `seckill:pend:{vid}` 就是本地消息表**，脚本内 `ZADD` 与扣减同样原子。此后无论投递成功与否，台账条目都在，补发是幂等的（消费端有唯一索引）。

**补发（PendRetryJob，每 5s，带退避）**：

```
条目 = ZRANGEBYSCORE seckill:pend:{vid} 0 (now-5000) LIMIT 500   // score 恒为"预扣时间"
for (uid, orderId) in 条目:
   rec = HGET seckill:retry:{vid} orderId            // "count:nextAtMs"
   if rec.nextAtMs > now → 跳过（退避中，不重复打扰）
   if DB 存在该 orderId → ZREM + HDEL（已落库，只是台账没清）        // 自愈
   else if rec.count < 3 → send；HSET count+1, nextAtMs = now + 5s×2^count
   else → 告警一次；HSET nextAtMs = now+1h（停止补发，标"待对账"）    // 不静默丢
```

- 退避必须落地：`seckill:retry:{vid}` Hash 存 `orderId → "count:nextAtMs"`（TTL 1d）。**没有它，`ZRANGEBYSCORE` 每 5s 会把同一条目反复选中、每 5s 重发一次**——这就是"重试风暴"的教科书写法。
- score 语义不能改：对账用 `now - score > 60s` 判"少单"；一旦把 score 改成"下次重试时间"，这条在途单在对账眼里就消失了（评审方案里 `ZADD XX` 改 score 的那一步，必须配这个 Hash 才完整）。
- 补发是**幂等安全**的：重复消息落库时被唯一索引/`INSERT IGNORE` 挡掉，消费端视为成功。
- 不静默丢：3 次仍失败 → 告警一次 + 台账保留 → 对账补单（§6.5）兜底。
- 失败分支一律**不重试业务**（重试只会放大热点），直接返回业务错误。

#### 6.1.1 售罄候补队列（W6-G）

- **入队**（`POST /api/v1/seckill/{voucherId}/waitlist`）：仅普通用户（`role=0`）；券必须是进行中的秒杀券，且 Redis `seckill:stock:{vid}` 必须存在且 ≤ 0（库存 > 0 返回 40903「当前有库存，请直接抢购」）；已购买过该券（`buyer_key` 已存在）返回 40903。DB `tb_voucher_waitlist` 每个用户每券只有一行（`uk_voucher_user`），重复入队幂等返回名次；历史已取消/已过期的行可重新置为候补中并刷新 `create_time`。
- **队列与名次**：Redis ZSet `seckill:wait:{vid}`，score = 入队时间（`create_time` 的 epoch 毫秒），member = `userId`；`GET` 返回 `state`（`NONE/WAITING/CONVERTED/CANCELLED/EXPIRED`）、`position`（`rank+1`）、`waitingCount`、`orderId`；ZSet 缺失或与 DB 不一致时按 DB 候补中记录按 `create_time` 重建（上限 10000 条）。`DELETE` 在分布式锁 `lock:waitlist:{vid}` 下把 DB 状态置 2 并 `ZREM`。
- **递补触发**：超时取消回补 Redis 库存后、退款回补 Redis 库存（且活动未结束）后，以及 `WaitlistPromoteJob` 定时扫描（默认每 5s）发现存在候补记录的活动券时，都会尝试递补。递补在 `lock:waitlist:{vid}` 下进行：先校验券为进行中的上架秒杀券，过期/下架则把该队列全部置 3 并删除 ZSet；随后在库存 > 0 时按 ZSet 顺序 `popMin` 最早的用户，复用 `SeckillService` 的 Lua 预扣、永久限购校验与 MQ 下单链路，成功后 DB 状态置 1 并记录 `order_id`；若库存不足则按原始 score 放回并结束本轮；用户已购或其他业务失败则置为已过期。MQ 发送失败不影响预扣一致性，仍由 `PendRetryJob` 补发。
- **事务边界**：候补队列的权威状态在 MySQL；Redis 只做公平排序与快速读取，丢了可以从 DB 重建。递补生成的秒杀订单与普通秒杀订单共用同一消费与落库链路，不新增第二套下单路径。

### 6.2 消费模型（重试 / 死信 / 顺序 / 批量）

> 下面用注解形式表达消费语义；项目实际使用原生 `DefaultMQPushConsumer`（Boot 3 兼容性），不引入 `rocketmq-spring-boot-starter`，W2 按原生 API 落地。

```
@RocketMQMessageListener(
    topic = "fl-order-topic",
    consumerGroup = "fl-order-consumer",
    consumeMode = CONCURRENTLY,        // 下单事件彼此无关，并发消费
    consumeThreadNumber = 20,
    maxReconsumeTimes = 5)            // 不是默认 16，理由见下方"重投"

public ConsumeConcurrentlyStatus onMessage(List<MessageExt> msgs):
  try:
    batchWriter.writeBatch(parse(msgs)) // 同步批量落库 + 按 voucherId 聚合扣库存
    return CONSUME_SUCCESS             // 落库成功后才 ACK
  catch TransientException:            // DB 连接断、死锁、超时
    throw                              // → Broker 重投（5 次退避 ≈ 6.7min → %DLQ%）
  catch BusinessException e:           // 数据非法等可判定失败
    metrics.consumeFail(e.reason)
    return CONSUME_SUCCESS             // 不重投（重投也不会成功），交对账处置
```

批处理器 `OrderBatchWriter` 的事务体：

```
tx {
  // 1) 批内先按 orderId 去重（同一条消息被重复投递时不重复计数）
  // 2) 按 voucherId 分组，每组一条 multi-row INSERT；用"该语句的 affected rows"= n 当扣减量
  INSERT IGNORE INTO tb_voucher_order(id,user_id,voucher_id,amount,status,create_time)
    VALUES (...), (...), ...                    -- amount 取消息里的券支付金额快照；n = 真正插入的行数，被 IGNORE 的不计
  UPDATE tb_seckill_voucher
     SET stock = stock - n, sold = sold + n
   WHERE voucher_id = ? AND stock >= n           -- 二次防线；扣减量只能来自 n
  if affected == 0: 该组拆成单条重放，定位失败单后走 §6.2.2
}
// 提交成功（或该单被 IGNORE 视为已存在）之后，才逐条清台账
ZREM seckill:pend:{vid} "userId:orderId"
```

> **扣减量必须是 `n`，不能是消息条数**。重复投递时 Redis 只扣过一次，若按条数扣库存，`sold` 偏大、`stock` 偏小 → 对账 `diff < 0` → 直接被判"多单"并冻结活动。这是批量落库的头号坑，也是这一版专门改掉的地方。

**台账清理规则（这里曾经写错，必须按表执行）**：

| 结果 | 是否 `ZREM` 台账 | 原因 |
|---|---|---|
| 落库成功 | ✅ | 唯一正确时机 |
| 唯一索引命中（幂等） | ✅ | 订单已存在，等价于成功 |
| 抛异常等重投 | ❌ | 台账正是重投期的对账依据，删了会把"正常在途"误判成"少单" |
| 进 DLQ | ❌ | 留给对账补单 + 人工重放 |
| DB 库存不足 `STOCK_EXHAUSTED` | ✅ 且退还预扣、清参与者与重试记录 | 见 §6.2.2；漏清参与者会让用户永久卡死 |

- **重投**：`TransientException` 与未归类异常直接抛出 → Broker 按退避策略重投（`delayLevel = 3 + reconsumeTimes`：10s、30s、1m、2m、3m…）→ 超限进 `%DLQ%fl-order-consumer`。
- **上限取 5 而不是默认 16，因为 16 是"灾难"不是"耐心"**：16 次退避总和 ≈ **4.8 小时**，而秒杀订单 30 分钟就该关单——第 17 分钟还在重投的消息，业务上早已判死，重试只是让它继续在 `%RETRY%` 里占消费线程。5 次 ≈ **6.7 分钟**（10+30+60+120+180s），已超过用户能等的极限，再加只会放大故障时的压力。**宁可快速进 DLQ 被人看见，也不要默默重试 5 小时。** 这还顺手补了一个监控盲区：`fl_mq_consume_lag` 只看业务主题，重投期间它的 `Diff` 恒为 0——4.8 小时里系统"看起来完全健康"。
- **该参数必须全实例一致**：它在客户端设置，却由 Broker 在 `sendMessageBack` 时按请求头执行——同组两个实例配成 5 和 16，同一条消息进 DLQ 的时机就取决于"最后是谁处理的"，故障时行为不可复现。启动日志打一行生效值。
- **重试的前提是"重试有可能成功"**：`BusinessException`（库存不足、订单不存在）重试第 1 次和第 5 次结果完全相同，必须返回 `CONSUME_SUCCESS` 并落状态；只有瞬时故障（连接断、死锁、超时）才允许抛出。
- **死信**：`DlqReplayer` 提供手动重放接口 `POST /api/v1/admin/dlq/replay?limit=`（仅 `role=1` 管理员，走用户 `Authorization` token），重放前先按 orderId 查库去重；每批处理完必须 `persist` 消费位点，重复调用不会重复扫同一批。
- **顺序消息**：`fl-settle-topic`（核销/结算事件）用 `consumeMode = ORDERLY` + 生产者 `MessageQueueSelector` 按 `shopId` 哈希，保证同一商户的事件有序；下单事件不要求顺序（本来就互不相干），保持并发以拿吞吐。
- **静默失败比积压更可怕**：只对"业务可判定"的分支返回 SUCCESS；系统性故障必须重投到 DLQ，而不是假装成功。

#### 6.2.1 批量落库（吞吐的唯一解）

RocketMQ 并发消费默认单条回调；把 `consumeMessageBatchMaxSize` 调到 32 后，一次回调拿一批，批量在回调内同步完成：

```
consumeMessageBatchMaxSize=32
  → 回调内按 orderId 去重 → 按 voucherId 分组
  → 每组单事务：multi-row INSERT IGNORE（取 affected rows = n）+ UPDATE stock-n, sold+n
  → 事务提交后才返回 CONSUME_SUCCESS
```

- 扣减量 `n` 来自 **DB 的 affected rows**（真正插入的行数），不是消息条数——见上文 tx 的注意事项。
- 为什么不用 `executeBatch()` 的 `int[]`：`rewriteBatchedStatements=true` 时驱动会把整批改写成一条语句，逐条计数不可靠（常见返回 `SUCCESS_NO_INFO`）。multi-row `INSERT IGNORE` 的返回值（= 插入行数）最稳，且不需要 `useAffectedRows` 之类的开关。
- `INSERT IGNORE` 的代价：它连"数据超长/类型错误"也一起吞。所以 payload 先过 Bean Validation，并对 `收到条数 − 插入条数 = 重复条数` 打点（`fl_consume_duplicate_total`），重复率突增要查。
- 消费者**落库成功后再 ACK**：事务提交后才返回 `CONSUME_SUCCESS`；瞬时故障返回 `RECONSUME_LATER`，由 Broker 退避重投。台账仍保留，用于 `producer.send` 失败/进程在投递前崩溃的补发；`PendRetryJob` 已按 §6.1 落地，先查库去重、再补发，不再承担"ACK 后落库"的兜底。
- 某组 `n=0` 但组内有行 → 全是重复；`UPDATE` affected=0 → DB 库存不足，按 §6.2.2 补偿（重复单只清台账，新单退还预扣）。
- 配置：`flashledger.rocketmq.consume-batch-size=32`、`max-reconsume-times=5`；批量越大死锁概率越高，`consume-batch-size` 靠压测定，别拍脑袋。
- **`consume-batch-size` 的取值依据**：一次回调越大，multi-row INSERT 摊薄越明显，但单事务持锁时间也越长；32 是 W2 的起点，靠压测调。批量上限同时决定单次故障需要整批重投的消息量，不能盲目拉大。
- **同步落库后，消费线程就是背压**：20 个消费线程在 DB 慢时被事务占住，位点不前进，压力回到 Broker（消息存 72h，不丢）；不再有应用层队列可丢消息。
- **"落库成功才 ACK"是重投/DLQ 的前提**：事务失败抛 `TransientException`，Broker 按退避重投；事务成功后再 ACK，进程在提交前崩溃由 Broker 重投，提交后崩溃由唯一索引幂等。台账只兜 `producer.send` 失败，不再兜"ACK 后落库"。
- **顺序链路不照搬攒批**：`fl-settle-topic` 是 `ORDERLY`，一条卡住即整条队列停摆；结算若也要批量，必须配独立队列与独立写线程，或干脆不攒批（结算量远小于下单量）。
- 为什么必须做：5k QPS 下单条落库是 5000 次往返 + 5000 次行锁；每次回调 32 条后是 ~156 批 × 每组 2 条语句，§9.1 的"1 万 TPS"只有批量撑得住。

#### 6.2.2 DB 库存不足（`STOCK_EXHAUSTED`）的处置

Redis 预扣通过、DB 库存已空，是库存漂移/超卖信号。**不重投**（重投必然失败），而是：

1. `INCR seckill:stock:{vid}` 退还预扣；
2. `ZREM seckill:pend:{vid}` 清台账；
3. `HDEL seckill:order:{vid} userId` **并 `HDEL seckill:retry:{vid}`**——漏了这步，用户重试永远拿 `-2` 和一个永远不会落库的 orderId，前端轮询 PENDING 到天亮；
4. `fl_stock_drift_total` +1 并告警；
5. 返回 SUCCESS，剩余缺口交给对账按 DB 重算（§6.5）。

前端的兜底见 §5.2 接口 5：PENDING 超过 30s 且台账无条目 → `40400`，允许重新下单。

### 6.3 核销

```
支付成功 → 异步生成 verifyCode = Base32(HMAC-SHA256(secret, orderId))[0:12]
          UPDATE order SET verify_code=? WHERE id=? AND status=2   （写失败则重试）

核销请求：
  1) 执行 verify.lua：SETNX seckill:verify:used:{code} orderId（EX 7d），返回 1 / 0
     返回 0（已被占位）→ 查订单状态分流：
        status=3 → 40904 已核销（幂等，返回首次核销结果）
        status=2 → 40905 处理中（前一个请求正在 CAS，让客户端稍后重试，**不要谎报已核销**）
        其他     → 40903 状态不允许
  2) UPDATE tb_voucher_order SET status=3, use_time=now
       WHERE id=? AND status=2                    （CAS）
     affected=0 → DEL seckill:verify:used:{code} → 重查状态后按 40903/40905 返回
  3) 同事务写 outbox(SETTLE, bizId=orderId)；worker 投递 fl-settle-topic
```

- `verify.lua` 挡住"并发重复核销"的绝大部分；DB CAS 是最终裁决；两者不一致时**以 DB 为准**并删除 Redis 预占键。
- 券码不可枚举：HMAC + 12 位 Base32（约 60 bit），且核销按商户维度限流。

撤销核销请求：
```
1) 仅管理员或绑定该店的商户；订单不存在 40400，非 status=3 返回 40903
2) 事务内锁所属日结行（shop_id + use_time 日期）：
     status=1（已确认）→ 40903，不允许撤销
     UPDATE tb_voucher_order SET status=2, use_time=NULL WHERE id=? AND status=3
     affected=1 且存在草稿 → 按同口径重建该日草稿；无草稿无需重建
3) 提交后删除 Redis 预占 key（删除失败仅记日志，不阻断撤销）
```
撤销只允许日结草稿阶段操作；已确认日结锁定后不追溯冲正，避免钱包已入账后出现负向调整。

### 6.4 退款（本地消息表 + 幂等 + 回补）

> 本节流程已由 W4-B 落地；W7-D 增加“已支付未核销且券已过期”的系统自动退款入口，沿用①③④，不经过用户申请控制器，也不新增对外 API。

```
① 申请退款（单事务）
  BEGIN
    INSERT tb_refund_order(id, order_id, user_id, amount, status=0)  -- amount 取原订单 amount 快照；uk_order 挡住重复申请
    UPDATE tb_voucher_order SET status=5 WHERE id=? AND status IN (2,3)
    INSERT tb_local_message(biz_type='REFUND', biz_id=refundId, payload={...}, status=0)
  COMMIT
  捕获 uk_order 冲突 → 查已有退款单，**200 幂等返回同一 refundId**（不要冒 500）
  UPDATE 订单 affected=0（已不在 2/3）→ 40903

② 投递 worker（每 2s 轮询 status=0 且 next_retry_time<=now）
  send fl-refund-topic（以 refundId 为消息 key，保证同一退款进同一队列）
  发送成功 → msg.status=1
  发送失败 → retry_count++，退避 1s/5s/30s/2m/10m；≥5 次 → 告警 + msg.status=2

③ 消费者执行
  调 mock 退款网关（以 refundId 为幂等键）
    成功 → 执行 ④（回补幂等位 + 订单置 6，同一事务）
    失败 → 抛异常触发 MQ 重投（5 次 ≈ 6.7min），仍失败 → 落 status=2 待人工

④ 库存回补（幂等位 stock_backed，重投不会重复加库存）
  BEGIN
    UPDATE tb_refund_order SET stock_backed=1, status=1, finish_time=now
      WHERE id=? AND stock_backed=0          -- affected=0 说明已回补过，整体跳过
    UPDATE tb_seckill_voucher SET stock=stock+1, sold=sold-1 WHERE voucher_id=?
    UPDATE tb_voucher_order SET status=6, refund_time=now WHERE id=? AND status=5
  COMMIT
  若 now < seckill.end_time：Redis INCR seckill:stock:{vid}
    （失败只告警不抛异常——重投会重复回补 DB；Redis 侧靠 §6.5 对账按 DB 重算校正）
  否则：写 tb_local_message(STOCK_BACK) 进入"活动后库存调整"，供运营核对（不污染进行中的活动）
```

关键点：**DB 侧"退款成功 + 库存回补 + 订单置 6"在同一个本地事务**，由 `stock_backed` 保证重投不重复；Redis 侧回补失败不阻塞事务，缺口由对账在 60s 内按 DB 重算收敛。所以"退款成功必回补"在 DB 侧强一致、在 Redis 侧秒级收敛——**弱化的是缓存，不是账**。

**过期自动退款（W7-D）**：定时任务默认每 60 秒（`flashledger.refund.expire-scan.interval-ms`，首次延迟 `initial-delay-ms`，批量 `batch-limit`）扫描 `tb_voucher_order.status=2` 且 `tb_voucher.end_time <= now` 且 `LEFT JOIN tb_refund_order` 无退款单的订单，逐单走系统退款路径：同一事务内创建退款单、订单 CAS `2→5`、写 REFUND 本地消息，理由为“券已过期自动退款”；不校验登录用户，也不覆盖已有退款单（包括失败待人工）的订单。仅已支付（未核销）订单会被选中；退款执行、回补和失败重试仍复用①②③④。自动退款无前端入口。

### 6.5 对账

**口径**（对每个进行中的活动，每 60s）：

```
init_stock  =  tb_seckill_voucher.init_stock（发布时写死，之后只读）
db_sold     =  tb_seckill_voucher.sold        （落库 +1、退款成功 -1，O(1) 读取）
redis_stock =  GET seckill:stock:{vid}
in_flight   =  ZCARD seckill:pend:{vid}       （在途台账总条数，兼作补发依据）
stale_missing = 台账中超过 60s 且 DB 无单的条数

diff = init_stock - (db_sold + redis_stock + in_flight - stale_missing)
```

`stale_missing` 必须从在途里扣掉：超 60s 仍无 DB 单的预扣不是合法在途，不扣会把它算成“账平”，永远不会触发补单。

口径含义：**占库存的订单 = status ∈ {1 未支付, 2 已支付, 3 已核销, 5 退款中}**；status=4（取消）与 6（已退款）都已把库存还回去了，**一律不计入 `db_sold`**——这正是"退款回补把 diff 打成负数"那个经典坑。

> 换成 MQ 后 `in_flight` 不再是 `PEL + lag`（Broker 的位点和"还没落库的订单"没有一一映射），而是**在途台账条数**。这也更准确：台账只在落库成功后删除，一条不多一条不少。

| diff | 判定 | 处置 |
|---|---|---|
| 0 | 一致 | 记录快照，不告警 |
| >0 且台账中**预扣超过 60s** 仍 DB 无单 | 少单（消息丢了/补发耗尽） | 按台账 orderId 补单：`INSERT IGNORE` → 成功后 **`sold + 1`**（口径必须同步，否则下一轮会把差异误判成"漂移"，进而多退 Redis 库存）→ `ZREM` + `HDEL`，补完复算；60s 内视为正常在途，不告警 |
| >0 但台账为空 | 库存漂移（如 Redis 重启丢预扣） | 以 DB 为准重算 DB `stock` 与 Redis 库存 = init - sold，写审计，告警 |
| <0 | 多单（DB 有单但 Redis 未扣） | **冻结活动** + 人工介入（可能是并发写库漏洞） |
| 台账有条目但 DB 已有单 | 台账残留（`ZREM` 失败） | 自动 `ZREM` 自愈，不计差异 |
| 任意 | 差异连续 3 轮未收敛 | 升级 P1 告警 + 停止自动补偿 |

- 幂等：补单走唯一索引，重复补偿无副作用。
- 留痕：每轮写 `tb_reconcile_snapshot`，`detail` 存差异订单列表（上限 100 条）。
- 为什么对账能成立：`in_flight` 覆盖了"已预扣、未落库"的合法中间态；**任何超出该口径的缺口都是真实异常**。

### 6.6 缓存一致性

| 场景 | 方案 | 说明 |
|---|---|---|
| 券详情读 | 缓存优先 + 空值缓存（2min）+ 逻辑过期重建 | 缓存写入设置 TTL，避免缓存键长期驻留 |
| 券信息变更 | 先更库，再删缓存，500ms 后再删一次（延迟双删） | 二次删除兜住并发读回填的旧值 |
| 缓存穿透 | 布隆过滤器只做"券是否存在"的**预热拦截**，不承担一致性 | 职责收敛，避免把布隆过滤器当成通用解法 |
| 秒杀库存 | **不走缓存**，直接读 Redis 预扣键 | 券详情/券面信息仍可走缓存，但秒杀券详情返回的 `stock`/`sold` 每次用 `seckill:stock:{id}` 实时覆盖，`sold = total - stock`；预扣键不存在（已过期或未初始化）时回落缓存中的 DB 值。前端判断售罄与候补入口必须以实时库存为准，避免详情缓存把已售罄券显示成可抢 |

### 6.7 结算（T+1 全量重算，事件只作触发）

| 项 | 设计 |
|---|---|
| 触发 | 每日 00:30 全量重算昨日；`SETTLE` 消息按消息 `useTime` 归属日重算当日草稿，**不作为结账依据** |
| 数据源 | `tb_voucher_order` 明细（唯一事实源），不读任何聚合表/缓存 |
| 口径 | `used_amount` = `use_time` 落在 D 日且 `status=3` 的 `tb_voucher_order.amount` 之和；`refund_amount` = 原订单**已核销过**且在 D 日 `refund_time` 的 `tb_voucher_order.amount` 之和；`net = used - refund`；`platform_fee = ROUND(net × 店铺佣金率, 2)`；`merchant_amount = net - platform_fee` |
| 幂等 | `uk_shop_date` + `INSERT ... ON DUPLICATE KEY UPDATE` 覆盖写，重算不累加；只覆盖草稿行，已确认行不被重算覆盖；重算同步刷新佣金率快照与两项金额 |
| 对账 | 日结单金额与费率快照必须等于"同口径 SQL 重算值"；草稿不一致 → 刷新草稿 + 告警 + 拒绝确认（40903）；已确认行不一致 → 仅告警 + 拒绝再次确认，不覆盖已确认数据（包括费率快照） |
| 确认 | `POST /api/v1/settlement/{id}/confirm`（仅管理员）：确认前同口径重算，一致则 CAS `status 0→1` 且笔数/金额/费率快照全量比对，重复确认幂等返回；确认与撤销核销并发时 CAS 失败返回 40903 由客户端重试 |
| 核销撤销 | 撤销核销只允许在日结草稿阶段；同事务锁日结行并重建草稿，已确认日结返回 40903 |
| 边界 | **已支付未核销就退款（2→5→6）不计入 used，也不计入 refund**——钱没到商户手上，计进去会把结账单算成负数；净额为负时平台服务费同样为负、商户应结可大于净额（公式不做截断）；佣金率范围 0~1 |
| 状态 | 0 草稿（重算产出）→ 1 已确认（锁定，之后重算不再覆盖） |
| 流水 | `GET /api/v1/settlement/orders`：直接读 `tb_voucher_order JOIN tb_voucher`，按 `v.shop_id` 过滤，可选日期按 `create_time` 落在自然日 `[start, end)`，可选 `status`，`create_time DESC, id DESC` 分页（size 默认 20、上限 100）；管理员或绑定该店的商户可读 |

> 跨日时序：T 日核销、T+1 退款，按 `refund_time` 计入 D+1 的 `refund_amount`，不回改 D 日的 `used_amount`——历史结账单不可变，调整项挂在下一天。这是财务系统的通行做法，也是面试里能讲清的一句话。

### 6.8 商户钱包与提现

| 项 | 设计 |
|---|---|
| 账户 | 一店一钱包（`tb_merchant_wallet.shop_id` 为主键），钱包余额随店铺归属，不随商户账号启停变化 |
| 入账 | 日结单确认（`0→1`）的同一事务内，按 `merchant_amount` 给钱包记一笔 `SETTLEMENT` 流水并增加 `available_balance`；草稿不入账；`merchant_amount=0` 不产生流水；金额为负时允许余额为负，用于后续抵扣 |
| 流水幂等 | `tb_wallet_ledger.uk_wallet_biz(shop_id, biz_type, biz_id)` 保证同日结单/同提现单只记一次；确认重复或审核重复不会重复改余额 |
| 提现申请 | 商户提交 `{amount}`（>0、最多 2 位小数）；事务内锁钱包行，校验 `available_balance >= amount` 后执行 `available -= amount, frozen += amount`，生成 `status=0` 提现单；可用余额不足返回 40903 |
| 审核通过 | 管理员通过：`status 0→1`、锁钱包行 `frozen -= amount, total_withdrawn += amount`，写一条负数 `WITHDRAWAL_PAID` 流水；重复通过幂等返回（已驳回返回 40903） |
| 审核驳回 | 管理员驳回（原因必填 ≤200 字）：`status 0→2`、`frozen -= amount, available += amount`，不写资金流水；重复驳回幂等返回（已打款返回 40903） |
| 权限 | 钱包与提现接口 `/api/v1/merchant/**` 仅启用状态的商户（`role=2, status=1, shop_id 非空`）可访问，且只能看到本店数据；提现审核接口 `/api/v1/admin/withdrawal/**` 仅管理员可访问 |
| 边界 | 本卡不接真实打款通道，管理员“通过”即视为已打款；不做商户撤销提现；提现单审核为状态 CAS + 钱包行锁串行化，重复请求不重复扣款 |

---

## 7. 关键技术方案

### 7.1 Redis Key 与 MQ Topic 规范

| Key | 类型 | TTL | 说明 |
|---|---|---|---|
| `seckill:stock:{vid}` | String | 活动结束 +1d | 剩余库存，唯一权威 |
| `seckill:order:{vid}` | **Hash** | 活动结束 +1d | `userId → orderId`：快速失败 + 重复提交幂等返回原单号 |
| `seckill:pend:{vid}` | **ZSet** | 活动结束 +1d | **在途台账**：score=预扣时间（对账基准，不随重试改写），member=`userId:orderId` |
| `seckill:retry:{vid}` | **Hash** | 1d | 补发退避：`orderId → "count:nextAtMs"`，没有它补发会变成每 5s 一次的重试风暴 |
| `seckill:verify:used:{code}` | String | 7d | 核销预占 |
| `ratelimit:{dim}:{id}` | ZSet | 窗口+5s | 滑动窗口 |
| `cache:voucher:{id}` | String | 30min±10% | 券详情 |
| `bloom:voucher` | Bitmap | — | 券存在性 |
| `lock:reconcile:{vid}` | String | 120s | 对账互斥 |
| `seckill:wait:{vid}` | ZSet | —（可由 DB 重建） | 售罄候补队列：score=入队时间，member=`userId` |
| `lock:waitlist:{vid}` | String | 30s | 候补入队/退队/递补互斥 |

| Topic | 用途 | 消费组 | 消费模式 | 队列数 |
|---|---|---|---|---|
| `fl-order-topic` | 秒杀下单 | `fl-order-consumer` | 并发 | 4 |
| `fl-settle-topic` | 核销/结算事件 | `fl-settle-consumer` | **顺序**（按 shopId） | 4 |
| `fl-refund-topic` | 退款执行 | `fl-refund-consumer` | 并发 | 2 |
| `%RETRY%{group}` / `%DLQ%{group}` | 重试 / 死信 | 自动 | — | — |

### 7.2 Lua 脚本清单

| 脚本 | 原子操作 | 返回值约定 |
|---|---|---|
| `seckill.lua` | HGET 判重 → 判库存 → 扣减 → HSET 参与者 → ZADD 在途台账 | 0 成功 / {−2, 原 orderId} 重复 / -1 无库存 / -3 活动不存在 |
| `ratelimit.lua` | ZREMRANGEBYSCORE → ZCARD → ZADD → PEXPIRE | 1 放行 / 0 拒绝 |
| `verify.lua` | SETNX 预占 + 返回旧值 | 1 首次 / 0 已核销 |

脚本约束：**所有 key 通过 KEYS 传入**（利于后续 cluster 改造）；脚本内不做随机源；不调用外部 IO（MQ 由 Java 侧发送，见 §6.1）。

### 7.3 限流

- 粒度：`userId`（主）+ `IP`（辅，防脚本）。
- 算法：ZSet 滑动窗口，窗口 1s，阈值 `QPS_LIMIT`（可配，活动级覆盖）。
- 降级：限流开关 `/admin/ratelimit/switch`；开启后 DB 写入被压在安全水位，业务成功率下降 < 5%。
- 观测：拒绝数、拒绝率、按维度 TOP N。
- **对照实验（结果写进 benchmark 报告）**：同一份 JMeter 计划（5.6.3 非 GUI，Constant Throughput Timer 模拟到达率）、同一库存，跑三组：

  | 组 | 配置 | 记录 |
  |---|---|---|
  | C0 | 关闭限流 | DB 写入峰值 TPS、P99、错误率 |
  | C1 | 开启限流（5/20） | DB 写入峰值（应被压在安全水位）、秒杀成功率、被拒率 |
  | C2 | 阈值减半 | "更严格 → 成功率降多少"，找安全边界 |

  结论必须落成一句话：**限流把 DB 峰值从 X 压到 Y，代价是成功率下降 Z%**（X/Y/Z 填实测）。

### 7.4 分布式锁使用边界（重要设计决策）

| 原实现 | 新方案 | 理由 |
|---|---|---|
| `lock:order:{userId}` Redisson 锁下单 | **移除** | 秒杀每人永久一单由 `HGET seckill:order:{vid}` + `uk_seckill_buyer` 保证；锁只是把并发串行化，徒增 RT |
| Redisson 锁管理库存 | **移除** | 库存扣减在 Lua 内原子 |
| 核销加锁 | **移除** | SETNX + 状态 CAS 已足够 |
| 活动发布/库存初始化/对账互斥 | **保留** Redisson | 低频、跨实例、允许阻塞 |

> 面试点：**能用约束解决的并发，不要用锁解决**。锁是"让并发变串行"，约束是"让并发天然安全"。

### 7.5 ID 与幂等键

- 订单号：`RedisIdWorker`（`timestamp << 32 | dailyIncr`），单调、可排序、可分片；19 位十进制，接口/前端按字符串传递。
- 退款单号：同 ID 生成器，前缀区分。
- 消息幂等键：`orderId`（订单表唯一索引）。
- 接口幂等键：`X-Request-Id` 可选；Redis `SETNX idem:{uid}:{rid}` 10min 只做快速失败，**DB `uk_request_id` 是最终闸门**：插入冲突即同一请求已成功，按 `request_id` 且校验 `user_id` 回查返回原单。

### 7.6 延时任务（超时取消 / 到期作废）

| 场景 | 方案 | 说明 |
|---|---|---|
| 支付超时 30min | **MQ 延时消息**：下单后发延时消息，消费者按 `status=1 AND create_time < now-30m` CAS 取消 → 回补库存。4.x 用 `delayLevel=16`（=30min）；5.x 经典客户端用 `setDeliverTimeMs(now+30min)`，gRPC 客户端才用 `setDeliveryTimestamp`，本项目用经典客户端，**不要混用** | 代码 ≈ 5 行；4.x 档位含 30min，5.x 支持任意时间 |
| 普通券支付超时 30min | **同一条 `fl-timeout-topic`**；`TimeoutService` 按 `voucher.type` 分支：`type=0` 回补 `tb_voucher.stock`，`type=1` 仍回补 Redis + DB 秒杀库存 | 与秒杀单共用延时/扫描链路，避免普通券单独维护一套定时器 |
| 券到期作废 | **定时扫描**（每 5min 扫 `end_time` 已过的活动） | 活动可被运营修改，延时消息一旦发出就撤不回；到期是"状态变更"而非"单条消息"，扫描更稳 |
| **超时取消兜底** | **定时扫描**（每 5min 扫 `status=1 AND create_time < now-35m`） | 延时消息**只负责准时唤醒，不负责保证送达**：Broker 是 `ASYNC_FLUSH` + 单 Master 无副本，宕机会丢；丢了的订单永久停在 `status=1`、Redis 预扣的库存永久被占。扫描是兜底，延时消息只承担 99% 的"准时" |
| 已支付未核销券过期自动退款 | **定时扫描**（默认每 60s 扫 `status=2 AND end_time<=now AND 无退款单`，批量 `batch-limit=200`；配置前缀 `flashledger.refund.expire-scan`） | 过期后用户仍可人工退款或核销，自动转退款中并复用退款执行链路；已有退款单跳过，已核销订单不自动退 |

> **为什么要两套**：两条链路的失败模式不相关——延时消息可能因刷盘丢失、可能消费失败重投耗尽进 `%DLQ%`、可能档位与扫描周期错开几分钟；扫描则可能因重启错过一轮。叠加起来漏单率才足够低。**`PendRetryJob` 覆盖不了这条**：它只补发"发送失败"的消息，对"已 `SEND_OK` 但消息丢失"完全无感知（超时取消消息也不走 `seckill:pend` 台账）。两条链路都必须有告警：`fl_dlq_size > 0` 立即告警，扫描任务连续两轮未执行为 P1。

对比：4.x 固定 18 档（1s…2h），5.x 任意时间但实现靠时间轮；**能用 Broker 的别自己造，能被修改的别用一次性消息**。

---

## 8. 可观测性

### 8.1 指标清单

| 指标 | 类型 | 标签 | 用途 / 告警 |
|---|---|---|---|
| `fl_order_requests_total` | Counter | `result`(ok/duplicate/sold_out/error) | 下单结果分布 |
| `fl_order_latency_seconds` | Timer | — | P50/P95/P99；P99>200ms 告警（= 目标的 2 倍，留抖动余量） |
| `fl_mq_send_fail_total` | Counter | `topic` | 投递失败（补发会兜，但必须可见） |
| `fl_mq_consume_lag` | Gauge | `topic,group` | `maxOffset - consumerOffset` 采样（Admin API），>1000 持续 1m 告警 |
| `fl_mq_retry_topic_size` | Gauge | `group` | `%RETRY%` 堆积，>100 告警 |
| `fl_dlq_size` | Gauge | `topic` | >0 立即告警 |
| `fl_consume_fail_total` | Counter | `reason` | 消费失败归因 |
| `fl_consume_batch_size` | Histogram | `topic` | 批量落库实际批大小；持续偏小说明流量不足或队列打满 |
| `fl_consume_duplicate_total` | Counter | `voucher` | 收到但被 `INSERT IGNORE` 判重的条数；突增说明重投异常或补发风暴 |
| `fl_pend_size` | Gauge | `voucher` | 在途台账条数，持续不降 = 消费卡住 |
| `fl_stock_diff` | Gauge | `voucher` | ≠0 告警 |
| `fl_stock_drift_total` | Counter | `voucher` | DB 库存不足/对账重算次数，>0 必须排查 |
| `fl_reconcile_run_total` | Counter | `result` | 对账成功率 |
| `fl_timeout_cancel_scan_total` | Counter | `hit` | 超时关单扫描命中数（§7.6 兜底链路）；**连续两轮为 0 且无活动在售 → 扫描任务挂了**，P1 |
| `fl_refund_pending` | Gauge | — | 积压退款数（退款单 status=0 条数） |
| `fl_ratelimit_rejected_total` | Counter | `dimension` | 限流生效证据（user/ip） |
| `fl_ratelimit_requests_total` | Counter | `result` | 限流请求结果（allowed/rejected），用于算拒绝率 |
| `fl_metrics_sample_total` | Counter | `job(app/mq), result(success/failed)` | 采样 Job 成功率；持续 failed 说明监控静默失效 |
| JVM / Hikari / Redis | Gauge | — | 资源瓶颈定位 |

> 注意：RocketMQ 的"积压"必须自己算（`maxOffset - consumerOffset`）；这个采样 Job 本身也要暴露成功率，否则监控会静默失效。
>
> 应用内指标全部由 `/actuator/prometheus` 暴露：`fl_pend_size` / `fl_stock_diff` 由 `MetricsSampler` 每 15s 采样，`fl_refund_pending` 同轮写入；限流指标由 `RateLimitAspect` 记录。MQ Admin 采样（`fl_mq_consume_lag`、`fl_mq_retry_topic_size`、`fl_dlq_size`）由 `MqMetricsSampler` 按 4 个消费组（order/timeout/settle/refund）采样，不存在的 topic/group 按 0 处理；两路采样成功率写入 `fl_metrics_sample_total{job=app|mq}`。其中 `fl_mq_retry_topic_size` 取该消费组在 `%RETRY%` 主题上的位点差（`brokerOffset - consumerOffset`），`fl_dlq_size` 取死信主题的 `maxOffset - minOffset`（死信无消费者）。

### 8.2 日志

- 统一 MDC：`traceId`（入口生成/透传）、`orderId`、`userId`、`msgId`。
- 关键日志点：Lua 返回分支、发送结果、消费开始/结束、CAS 失败、对账差异、退款重试、死信重放。
- 对账日志单独 appender 落 `reconcile.log`，便于喂给差异分析。

### 8.3 故障注入演练

| 场景 | 操作 | 通过标准 |
|---|---|---|
| 消费者宕机 | 压测中 `kill -9` 应用 | 30s 内 rebalance 接管；预扣成功的单 100% 落库；无重复 |
| Broker 宕机 | `docker stop rmq-broker` 后拉起 | 下单接口降级为"预扣成功+PENDING"；Broker 恢复后台账补发全部落库；无丢单 |
| Redis 重启 | `shutdown nosave` 后拉起 | 对账 60s 内检出库存漂移并按 DB 重算；不产生超卖 |
| DB 慢查询 | 注入 200ms 延迟 | 消费积压可见、不丢失；恢复后自动追平（retry 生效） |
| 消息重复 | 手工重发同一 orderId | 订单数不变，接口仍返回成功 |
| 人为丢消息 | 打开 `DROP_SEND` 开关（直接不投递，模拟 5% 丢失） | 60s 内对账按台账补单，差异归零；`fl_mq_send_fail_total` 无异常（这是主动丢，不走失败分支） |
| 死信重放 | 造 20 条必失败消息 | 进 DLQ → 修复后重放 → 全部落库且不重复 |

> Redis 重启为什么不违反 G2：预扣成功后**同步 send**；send 成功则消息已在 Broker，send 失败也返回 `200 + PENDING`，由 `PendRetryJob` 按台账补发。Redis 重启只影响"已预扣、尚未 send / send 失败待补发"的请求，而那批请求要么还没拿到 orderId，要么已拿到 orderId 但台账随 Redis 丢失——所以极端窗口是「Redis 丢最后 1s 的 AOF + 该条 send 也失败」，此时对账按 §6.5 的"台账为空但 diff>0 → 按 DB 重算"收敛，结果是**少一单而不是超一单**，可检出、可归因。

---

## 9. 非功能设计

### 9.1 容量估算（单机 4C8G 演示环境）

| 项 | 估算 |
|---|---|
| 峰值 QPS | 5,000（持续 10s，单活动 2,000 券，压测账号 ≥ 5,000 个） |
| Redis 内存 | 库存/参与者/在途 ≈ 数十 KB；延时消息与重试在 Broker 侧 |
| MySQL 写入 | 每单 1 次 INSERT + 1 次 UPDATE；5k QPS 下约 1 万 TPS，需批量落库削峰 |
| 消费者 | 20 线程 × 4 队列，单条 RT < 5ms → 理论 > 5k/s，压测验证 |
| Broker | 1G heap（默认 4G，必须调小）；异步刷盘；单 Master |
| NameServer | 512M heap |

> 资源分配（单机 4C8G，够跑但没余量）：MySQL 1.5G + Redis 512M + NameServer 512M + Broker 1G + App 1G ≈ 4.5G，再加 Windows/WSL 与 IDE 已接近上限。
>
> 所以压测方案要写死：客户端只能跑在宿主机（与 Broker 同机）。报告里必须标注"客户端与 Broker 同机，P99 是下界、仅供横向对比"，不能当裸机指标吹。
>
> 换成 16G 或双机（客户端独立）时，P99 才具备可引用性——这条边界也写进报告。
>
> 账号数必须 ≥ 库存：只有 1,000 个账号却挂 2,000 库存，秒杀每人永久一单下满打满算只能成交 1,000 单，其余流量全打在重复校验上——那种 QPS 数字不是吞吐能力，是拒绝能力。

> Docker 环境用命名卷 `flashledger-broker-store` 挂 `/home/rocketmq/store`，`docker compose down` 不丢 broker 数据；`down -v` 才清。

### 9.2 安全

- 登录态：短效 Access JWT（HS256，15min）+ 一次性轮换 Refresh Token + Redis 会话（`auth:session:{sid}` 存 userId/refreshHash/loginAt/absoluteExpireAt）；Spring Security 6 无状态过滤器链中 `JwtAuthenticationFilter` 验签并校验会话存在性、把 `tb_user.role` 映射为 `ROLE_USER`/`ROLE_MERCHANT`/`ROLE_ADMIN`，URL 规则与管理端/核销/日结确认方法级 `@PreAuthorize` 共同授权；详见 §5.5。登录失败锁定、同 IP 限流与鉴权审计见 §5.5。
- 越权：订单/退款/核销按 `userId`/`shopId` 校验归属。
- 券码：HMAC-SHA256 + 12 位 Base32，不连续、不可枚举。
- 配置：数据库密码、JWT 密钥等真实密钥走环境变量；JWT 密钥优先取 `FLASHLEDGER_JWT_SECRET`（至少 32 字节），`application.yml` 仅保留演示/测试默认值，生产必须覆盖，禁止提交真实密钥；RocketMQ ACL 在 W2 应用接入 MQ 时开启，W1 演示环境只把 9876/10909/10911/10912 绑定 `127.0.0.1`。
- 参数：`@Valid` + 全局异常处理，拒绝非法 voucherId/分页越界。

### 9.3 数据一致性分级

| 数据 | 一致性级别 | 机制 |
|---|---|---|
| 订单状态 | 强一致 | DB 单行 CAS |
| 库存（Redis vs DB） | 最终一致（秒级） | 预扣 + 在途台账 + 对账收敛 |
| 结算金额 | 强一致（T+1 重算幂等） | 唯一键覆盖写 |
| 缓存 vs DB | 最终一致（500ms 窗口） | 延迟双删 |

---

## 10. 工程规范

### 10.1 包结构

顶层按模块，模块内按职责分层。**W1 只建 `common`、`infra`、`seckill` 三个空壳**（`seckill` 下建五层空包），其余模块随对应卡创建。

```
com.flashledger
├── common                  (Result / ResultCode / BizException / 枚举与常量)
├── infra
│   ├── config              (Redis / MyBatis-Plus / RocketMQ / Web 配置)
│   ├── web                 (GlobalExceptionHandler / TraceIdFilter)
│   ├── security            (SecurityConfig / JwtAuthenticationFilter / 401·403 处理器)
│   ├── log                 (TraceId MDC / logback 扩展)
│   ├── mq                  (OrderProducer / TimeoutProducer / DlqReplayer / 消费基座)
│   ├── redis               (Redis 客户端 / Lua 执行器)
│   ├── outbox              (本地消息表轮询投递)
│   ├── metric              (OrderMetrics)
│   └── ratelimit           (RateLimitAspect / ratelimit.lua)
├── seckill                 (controller / service / mapper / listener / dto / job)
├── order                   (controller / service / mapper / listener / dto / job)
├── refund                  (controller / service / mapper / listener / dto)
├── verify                  (controller / service / mapper / listener / dto)
├── settle                  (controller / service / mapper / listener / dto)
├── reconcile               (controller / service / mapper / listener / dto)
├── shop                    (controller / service / mapper / listener / dto)
└── user                    (controller / service / mapper / listener / dto / config；含登录、JWT/Refresh Token 与鉴权审计)
```

### 10.2 质量门禁

- `mvn -q verify`：单测 + 集成测试。**Testcontainers 只起 MySQL 8 与 Redis 7**——RocketMQ 5.x 没有官方 Testcontainers 模块（社区镜像能起容器，但 Broker 就绪判定要靠轮询日志，CI 上极易卡死），不要写进流水线。
- MQ 的可测性靠接口：`OrderProducer` / `TimeoutProducer` 抽成接口，单测注入内存实现（断言"发了哪些消息"），消费逻辑用 `onMessage(List)` 直接喂消息体。
- 端到端靠脚本：`scripts/e2e.sh` 起 compose（NameServer + Broker + MySQL + Redis + App），跑真实投递链路；它属于演示/验收，不属于 `mvn verify`。
- 必须覆盖：重复投递幂等、CAS 冲突、对账差异分类、券码并发核销、补发幂等。
- 提交规范：`feat|fix|perf|docs|test(scope): subject`，**分阶段提交**，保留演进历史（不要一次性 push）。
- CI：GitHub Actions 跑 `mvn verify` + `docker compose up -d` 冒烟。

### 10.3 交付物

`README.md`（定位/架构图/一键启动/3 个关键数字） · `docs/design.md`（本文） · `docs/adr-001-mq.md`（消息中间件选型记录：需求 / 候选 / 决策 / 代价） · `docs/benchmark-report.md` · `docs/fault-injection.md` · `docker-compose.yml` · 90 秒演示录屏。

---

## 11. 里程碑

| 周 | 目标 | 验收 |
|---|---|---|
| W1 | 骨架 + 环境：Maven 工程（顶层按模块的包骨架，只建 `common`/`infra`/`seckill` + 统一 Result/异常/日志）+ `docker compose` 起 MySQL/Redis/NameServer/Broker + Flyway `V1__init.sql`（7 张表，含唯一索引与 `init_stock`/`sold`）+ MQ 冒烟（发一条 → 消费到日志） | `docker compose up -d` 四容器全绿；`mvn verify` 通过；MQ 冒烟消息可见 |
| W2 | 主链路：登录鉴权 + 券详情（布隆/缓存）+ 秒杀（Lua 预扣 + Hash 参与者 + 同步投递 + 批量落库 + 补发 + 对账 + 指标 + 超时取消/死信/普通券下单） | 重复投递订单数不变；丢消息 60s 内自动补单；`kill -9` 零丢零重；普通券下单/取消/超时库存回补一致 |
| W3 | 故障演练（消费者/Broker/Redis）+ 限流 + JMeter 重测 | 出 `fault-injection.md` 与 `benchmark-report.md`（含 P99 与客户端边界说明） |
| W4 | 核销 + 退款 + 结算 + 演示 | 状态机全链路可演示；日结单与流水差异 0 |

**两周兜底**：W1 + W2 的对账与补发 + JMeter 报告；**一周兜底**：骨架 + 对账 + 压测报告（MQ 只做单机最小部署，先保链路通）。

---

## 12. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| **Broker 启动失败（storePath 含中文/空格）** | 演示直接挂 | `storePath=E:\rmq-store`，路径全局无中文；或用 Docker 暴露 `E:/rmq-store:/home/rocketmq/store`；启动预检脚本 `scripts/preflight.sh` |
| Broker 默认 4G heap | 内存不足、压测结果失真 | `runbroker.cmd` 改 `-Xms1g -Xmx1g`；容器加 `-e JAVA_OPT_EXT=-Xms1g -Xmx1g` |
| Broker 单点宕机 | 下单无法投递 | 预扣仍成功 → 返回 PENDING；台账补发自愈；接口明确"最终一致"语义，不假装成功落库 |
| 异步刷盘丢消息 | 少量预扣消息丢失 | 台账保留 → 对账补单；这是"可检出的丢失"，不是静默丢单 |
| 顺序消费单队列吞吐上限 | 结算事件积压 | 按 shopId 分 4 队列；结算本身是 T+1 聚合，允许延迟 |
| 重试风暴（5 次 × 多队列） | 故障放大 | 只对"可重试异常"抛错；业务性失败（库存耗尽）直接 SUCCESS + 告警 |
| 自动补单与正常消费并发 | 重复插入 | 唯一索引 + INSERT IGNORE，天然幂等 |
| 对账 Job 扫全表 | DB 压力 | 只扫进行中活动；`stat_time` 索引；单活动互斥锁 |
| 服务器时钟漂移 | 超时/活动时间错乱 | NTP；时间判断以 DB `NOW()` 为准 |
| 压测客户端成瓶颈 | 数字不可信 | JMeter 独立机器；报告写明客户端规格与施压上限 |

---

## 附录 A · 配置项

```yaml
rocketmq:
  name-server: 127.0.0.1:9876
  producer:
    group: fl-producer
    send-timeout: 3000
  topics:
    order: fl-order-topic
    settle: fl-settle-topic
    refund: fl-refund-topic

flashledger:
  rocketmq:
    name-server: 127.0.0.1:9876
    order-topic: fl-order-topic
    order-tag: ORDER
    producer-group: fl-order-producer
    consumer-group: fl-order-consumer
    consume-batch-size: 32
    max-reconsume-times: 5
    settle-consumer-group: fl-settle-consumer
    settle-consumer-threads: 4
  seckill:
    consumer-threads: 20
  settle:
    daily-cron: "0 30 0 * * ?"
  order:
    pay-timeout-minutes: 30
  reconcile:
    enabled: true
    cron: "0/60 * * * * ?"
    auto-compensate: true
  ratelimit:
    enabled: true
    qps-per-user: 5
    qps-per-ip: 20
  refund:
    max-retry: 5
    backoff: [1s, 5s, 30s, 2m, 10m]
    expire-scan:
      interval-ms: 60000
      initial-delay-ms: 30000
      batch-limit: 200
```

## 附录 B · 术语

| 术语 | 含义 |
|---|---|
| 预扣 | Redis 中原子扣减库存并登记参与者，此时订单可能尚未落库 |
| 在途台账 | `seckill:pend:{vid}` ZSet，记录"已预扣未落库"的 `userId:orderId`；既是补发依据也是对账口径 |
| 对账口径 | `init_stock = db_sold + redis_stock + in_flight`，任何偏离即为异常 |
| 兜底闸门 | DB 唯一索引，所有幂等逻辑的最终裁决点 |
| 死信 | 重投超限的消息，进 `%DLQ%` 待人工重放 |
| rebalance | 消费者上下线时 Broker 重新分配队列，接管期间未 ACK 消息按位点重投 |

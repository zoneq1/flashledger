# ADR-001：消息中间件选型——RocketMQ 5.x

| 项目 | 内容 |
| --- | --- |
| 状态 | 已采纳 |
| 日期 | 2026-12-17 |
| 依据 | 设计文档 §6.0（完整四方横评含 Kafka，见 [design.md](design.md) §6.0） |

## 背景

履约链路对消息中间件有四个刚需：

1. **消费失败可重投、可兜底**：失败自动重试，超过上限进入死信，位点由 Broker 托管。
2. **延时触发**：支付超时、券到期需要 30 分钟量级的延时消息。
3. **同订单/同商户事件保序，且可按业务键分区**：SETTLE 事件按 `shopId` 哈希选择队列。
4. **积压可观测**：能直接看到位点与队列级堆积。

项目约束：单机 Docker Compose 演示、秒杀目标 5k QPS、Java 21 + Spring Boot 3.3。

## 候选对比

以 RabbitMQ 为参照系，对比 RocketMQ、RabbitMQ 与 Redis Stream：

| 候选 | 重投/死信 | 延时消息 | 顺序/分区 | 堆积可视 | 吞吐 | 运维成本 | 结论 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| RocketMQ | 内置（默认 16 次退避 + `%DLQ%`） | 内置（4.x `delayLevel` / 5.x `deliveryTimestamp`） | 内置顺序消息 + `MessageQueueSelector` | 强（Dashboard 位点/堆积） | 高（十万级） | 中（NameServer + Broker，需调 heap） | **采用**：四项刚需全原生，不过度设计 |
| RabbitMQ | 有（DLX 死信 + 重投） | 有（`x-delayed-message` 插件） | 有（单队列内有序） | 中（管理台） | 中（万级，堆积能力弱） | 中（Erlang 栈、镜像队列） | 延时/重投最省事，但堆积与吞吐撑不起 5k QPS 秒杀 |
| Redis Stream | 需手写（`XPENDING` + `XAUTOCLAIM` + `delivery-count` 重试上限，约 120 行状态机） | 无，需自建 ZSet 时间轮 + 扫描 Job | 无，单 Stream 无法按业务键分片 | 弱（仅 `XINFO`） | 高（复用 Redis） | 低 | 可靠性原语全要自建，不采用 |

## 决策

采用 **RocketMQ 5.x**，仓库不保留 Redis Stream 实现，也不描述“从 Stream 迁移”的历史。

## 落地方式

- 下单：主题 `fl-order-topic`，tag `ORDER` / `TIMEOUT`；生产者同步发送，失败写本地消息表由 `OutboxPublisher` 重试；消费者批量落库，`INSERT IGNORE` 幂等。
- 结算：`fl-settle-topic`，tag `SETTLE`，按 `shopId` 哈希选择队列，顺序消费重算日结草稿。
- 退款：`fl-refund-topic`，tag `REFUND`，由本地消息表可靠投递，`stock_backed` 幂等位保证库存只回补一次。
- 死信：消费超过 `max-reconsume-times` 进入 `%DLQ%`，由死信重放器拉取重放。
- 可测性：`OrderProducer` / `TimeoutProducer` / `SettleProducer` / `RefundProducer` 均为接口，单测注入内存实现；消费逻辑用 `onMessage(List)` 直接喂消息体。
- 端到端验收：`scripts/e2e.sh` 起真实 compose 链路，不放入 `mvn verify`。

## 代价与边界

- **没有 exactly-once**：幂等、唯一索引、对账一样都不能少，换 MQ 换的是投递与重试的基础设施负担，不是正确性模型。
- **部署形态**：MQ 只做单 Master + 异步刷盘，不做主从同步、多副本、事务消息；可用性边界见设计文档 §12。
- **运维成本**：需要维护 NameServer + Broker 并调整 heap；Dashboard 用于观察位点与堆积。
- **延时消息**：依赖 Broker 的延时能力，不在业务侧自建时间轮。

## 相关文档

- 设计文档 §6.0：完整四方横评（含 Kafka）、§6.0.1 券创建与发布/下架、§1.4 非目标、§12 可用性边界
- [design.md](design.md)

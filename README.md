# 闪券 FlashLedger — 券交易与履约系统

券交易与履约系统：覆盖秒杀券预扣、异步落单、支付/核销/退款状态机、超时取消、日结对账与库存对账，配套一个可直接演示的 Vue 3 前端。

## 技术栈

- Java 21 / Spring Boot 3.3.x / Maven
- MySQL 8（Flyway 管理表结构）+ Redis 7（库存预扣、令牌、幂等与限流）
- RocketMQ 5.x（下单、核销结算 SETTLE、退款 REFUND、延时取消）
- MyBatis-Plus、Spring Validation、Spring Boot Actuator + Prometheus
- Vue 3 + Vite（构建产物写入 `src/main/resources/static`，由后端直接托管）
- Docker Compose（MySQL / Redis / NameServer / Broker，可选 Nginx edge）

## 架构

```
浏览器 (Vue 3)
   │  可选 Nginx edge :80 → 宿主机 :8080
   ▼
Spring Boot :8080 ── Controller → Service → Mapper → MySQL 8
   │                     │
   │                     ├─ Redis 7：Lua 预扣库存、在途占位、会话/JWT 刷新、限流
   │                     ├─ 本地消息表 + OutboxPublisher → RocketMQ
   │                     └─ 定时任务：超时扫描、对账快照、日结重算
   ▼
RocketMQ 5.x
   ├─ 下单消费者：批量 INSERT IGNORE 落单，失败重投
   ├─ SETTLE 消费者：按商户顺序消费，重算日结草稿
   ├─ REFUND 消费者：退款终态、回补库存（stock_backed 幂等位）
   └─ 延时取消消息：未支付订单 1→4 并回补库存
```

关键设计：

- 秒杀链路先在 Redis 用 Lua 原子预扣并记录在途占位，再发 RocketMQ 异步落单；秒杀券每人永久一单（取消/退款后仍不能重复购买），最终由 DB 唯一键 `uk_seckill_buyer` 兜底；普通券不限购，可重复下单。
- 核销在一个本地事务内完成 `CAS 2→3 + 写 SETTLE 本地消息`；已核销且在所属日结确认前可由管理员或绑定商户撤销（`3→2` 并重建当日草稿，已确认日结返回 40903）。订单退款走 `2→5→6`，`REFUND` 消息经本地消息表可靠投递，`stock_backed` 保证库存只回补一次；退款失败待人工的订单可由管理员人工放弃（`5→2/3`，同事务写 `tb_refund_abandon_audit`，退款单保留失败待人工并记录放弃原因，不补库存、不自动重试）。已支付未核销的订单在券过期后由定时任务自动发起退款（默认每 60 秒扫描，复用 `2→5→6`，已有退款单跳过）。
- 日结单（`tb_settlement_daily`）由 SETTLE 消费和每日定时任务维护：草稿可重算，确认（CAS `0→1`）后排他锁定，重算不一致只告警不改账。平台按店铺佣金率（默认 5%）抽佣，日结单保存费率快照、平台服务费和商户应结；费率变更只影响后续草稿重算，不覆盖已确认日结。日结确认与商户钱包入账同事务，入账由钱包流水唯一键兜底幂等；确认前全量比对快照与金额，并发冲突返回 40903。
- 商户钱包按店铺建账；商户可申请提现，管理员审核通过（视为已打款）或驳回退回可用余额，提现单与钱包余额在同一事务内变更。
- 对账快照定时记录 Redis 与 DB 库存/订单差异，结果写入 `tb_reconcile_snapshot`。

## 目录

```
src/main/java/com/flashledger/
  common/      通用返回、异常、结果码
  user/        用户、登录、JWT/Refresh Token 与鉴权审计
  shop/        店铺
  voucher/     券与秒杀库存
  order/       订单、支付、取消、退款、下单消息
  verify/      核销、撤销核销与 SETTLE 本地消息
  settle/      日结单生成、查询、确认与 SETTLE 消费
  wallet/      商户钱包、资金流水与提现审核
  reconcile/   库存对账与快照
  infra/       Redis、MQ、本地消息表、Spring Security、指标、定时任务
src/main/resources/
  db/migration/     Flyway 迁移（V1–V17）
  lua/              Redis 原子脚本
frontend/           Vue 3 演示前端（Vite 构建到 static/）
deploy/             docker-compose、broker.conf、Nginx edge 配置、.env.example
docs/               设计文档、MQ 选型 ADR、压测报告、压测校准、故障注入记录
```

## 文档导航

- [设计文档（仓库内唯一真源）](docs/design.md)
- [MQ 选型 ADR](docs/adr-001-mq.md)
- [压测报告](docs/benchmark-report.md) · [压测校准](docs/benchmark-calibration.md)
- [故障注入与恢复演练](docs/fault-injection.md)

## 快速启动

前置：JDK 21、Maven 3.9+、Node 18+、Docker（含 Compose 插件）。

1. 启动基础设施（首次会拉取镜像）：

```bash
cd deploy
cp .env.example .env        # 按需修改 DB_PASSWORD
docker compose up -d
```

四容器（mysql / redis / namesrv / broker）健康后继续。需要从 80 端口访问时可加 `--profile edge`。

2. 构建前端（产物写入后端静态目录）：

```bash
cd frontend
npm install
npm run build
```

3. 启动后端：

```bash
# 项目根目录
java -jar target/flashledger-0.0.1-SNAPSHOT.jar
# 或
mvn spring-boot:run
```

若目标 jar 尚不存在，先执行 `mvn -DskipTests package`。启动完成后访问 `http://localhost:8080`（或 edge 的 `http://localhost`）。

## 演示账号

演示环境固定登录验证码为 `123456`（配置项 `flashledger.auth.login-code`）。登录返回 15 分钟 Access JWT 与 7 天 Refresh Token（管理员 1 天）；同手机号连续 5 次验证码错误锁定 15 分钟，同 IP 每分钟最多 60 次登录请求（超限 42900），登录/刷新/登出写入 `tb_auth_audit_log`。生产环境请通过 `FLASHLEDGER_JWT_SECRET` 覆盖演示密钥。

| 手机号 | 角色 | 用途 |
| --- | --- | --- |
| `13800000000` | 普通用户 | 下单、支付、取消/退款、查看订单 |
| `13900000000` | 管理员 | 全平台订单查询（含退款单状态，可人工放弃退款失败订单）、核销台（任意店铺，可撤销未确认日结的核销）、日结单查询与确认、券管理与商户管理（不能购买券） |
| `13700000000` | 商户（绑定店铺 1） | 本店核销、日结单与流水查询、本店券创建/编辑与上下架、本店券对账差异查询；不能确认日结 |

## 主要接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/v1/auth/login` | 手机号 + 验证码登录（返回 access token、refresh token、expiresIn） |
| POST | `/api/v1/auth/refresh` | 用一次性 refresh token 轮换新的 access/refresh token（免登录；重放旧 refresh 撤销整会话） |
| POST | `/api/v1/auth/logout` | 登出并撤销当前会话（需有效 access token） |
| GET | `/api/v1/shop/list` | 店铺列表 |
| GET | `/api/v1/voucher/list` | 券列表（`shopId`），仅返回上架且未过期的券 |
| GET | `/api/v1/voucher/{id}` | 券详情 |
| POST | `/api/v1/seckill/{voucherId}` | 秒杀（Redis 预扣 + MQ 异步落单，幂等） |
| POST | `/api/v1/seckill/{voucherId}/waitlist` | 售罄候补入队（仅普通用户，仅限进行中且无库存的秒杀券） |
| GET | `/api/v1/seckill/{voucherId}/waitlist` | 查询候补状态与名次 |
| DELETE | `/api/v1/seckill/{voucherId}/waitlist` | 退出候补队列 |
| POST | `/api/v1/order` | 普通券下单（同一用户同一券可下多单） |
| GET | `/api/v1/order/page` | 我的订单分页 |
| GET | `/api/v1/order/{orderId}` | 订单详情 |
| POST | `/api/v1/order/{orderId}/pay` | 支付 |
| POST | `/api/v1/order/{orderId}/cancel` | 取消未支付订单 |
| POST | `/api/v1/order/{orderId}/refund` | 申请退款（2→5，异步完成 5→6） |
| POST | `/api/v1/verify` | 管理员或绑定商户核销（`verifyCode` + `shopId`） |
| POST | `/api/v1/verify/{orderId}/revoke` | 管理员或绑定商户撤销核销（仅已核销且所属日结未确认；退回已支付并重建草稿） |
| GET | `/api/v1/settlement/daily` | 管理员或绑定商户查询日结（`shopId` + `date`；含佣金率、平台服务费、商户应结） |
| GET | `/api/v1/settlement/orders` | 管理员或绑定商户查询流水（`shopId`、`date`、`status`、`page`、`size`） |
| POST | `/api/v1/settlement/{id}/confirm` | 管理员确认并锁定日结单 |
| GET | `/api/v1/merchant/voucher/list` | 商户本店券列表 |
| POST | `/api/v1/merchant/voucher` | 商户创建本店券（`shopId` 必须等于绑定店铺） |
| POST | `/api/v1/merchant/voucher/{id}/publish` | 商户本店券上架/下架（`action`） |
| PUT | `/api/v1/merchant/voucher/{id}` | 商户编辑本店下架或过期券的展示信息、金额与活动时间 |
| GET | `/api/v1/merchant/reconcile/diff` | 商户查看本店券对账差异（`voucherId`） |
| GET | `/api/v1/admin/merchant/list` | 管理员查看商户列表 |
| POST | `/api/v1/admin/merchant` | 管理员创建商户并绑定店铺（`phone` + `shopId`） |
| POST | `/api/v1/admin/merchant/{id}/shop` | 管理员修改商户绑定店铺 |
| POST | `/api/v1/admin/merchant/{id}/status` | 管理员启用/停用商户 |
| PUT | `/api/v1/admin/voucher/{id}` | 管理员编辑任意下架或过期券的展示信息、金额与活动时间 |
| GET | `/api/v1/admin/order/page` | 管理员查询全平台订单（`shopId`、`date`、`status`、`page`、`size`，只读） |
| PUT | `/api/v1/admin/shop/{id}/commission-rate` | 管理员设置店铺佣金率（`commissionRate`，0~1，最多 4 位小数） |
| GET | `/api/v1/merchant/wallet` | 商户钱包概览（可用余额、冻结金额、累计已打款） |
| GET | `/api/v1/merchant/wallet/ledger` | 商户钱包流水分页 |
| POST | `/api/v1/merchant/withdrawal` | 商户申请提现（`amount`） |
| GET | `/api/v1/merchant/withdrawal/page` | 商户提现记录分页 |
| GET | `/api/v1/admin/withdrawal/page` | 管理员查看提现申请（`shopId`、`status`、分页） |
| POST | `/api/v1/admin/withdrawal/{id}/approve` | 管理员审核通过（已打款） |
| POST | `/api/v1/admin/withdrawal/{id}/reject` | 管理员驳回提现（`reason`，金额退回可用余额） |
| POST | `/api/v1/admin/refund/{orderId}/abandon` | 管理员人工放弃退款失败订单（`reason` 必填；订单恢复 2/3，退款单保留失败待人工并写审计；重复放弃幂等） |

登录后请求头带 `Authorization: <access token>`（兼容 `Bearer` 前缀）；access token 有效期 15 分钟，过期后用 `POST /api/v1/auth/refresh` 换取新 access token 与新 refresh token，旧 refresh token 再次使用会撤销整个会话并返回 40100；登出撤销当前会话。前端接入自动续期：access token 剩余不足 60 秒时主动刷新，收到 401/40100 时并发请求共用一次刷新并自动重放原请求，刷新失效则清理本地会话并跳转登录，退出登录调用 `/api/v1/auth/logout`。写下单类接口可带 `X-Request-Id` 做幂等。一个店铺只能绑定一个商户账号；商户只能操作绑定店铺的券与对账差异；管理员可查询全平台订单（只读）；管理员与商户账号均不能购买任何券（下单、秒杀、支付返回 40300），但可查看、取消、退款已有订单。秒杀券到达结束时间后由定时任务置为过期（每 60 秒，可用 `flashledger.voucher.expire.*` 配置）并自动从首页隐藏；商户或管理员可修改过期券的结束时间后重新上架。核销后可在所属日结确认前撤销核销，订单退回已支付并重建当日草稿；日结已确认则返回 40903。退款失败待管理员处理的订单（退款单 `status=2`）可在后台订单页填写原因后人工放弃：订单恢复为已支付或已核销（恢复已核销时重建当日草稿、已确认日结不覆盖），退款单保持失败待人工并记录放弃原因，不补库存、不再重试。已支付未核销的订单在券过期后由定时任务（默认每 60 秒，可用 `flashledger.refund.expire-scan.*` 配置）自动发起退款，进入 `2→5→6`；已有退款单的订单跳过。前端按角色展示导航：普通用户（首页、我的订单）、商户（首页、商户工作台、本店核销）、管理员（首页、订单管理、核销、后台）。鉴权由 Spring Security 6 无状态过滤器链统一接管（JWT 过滤器 + URL 规则 + 核销/日结确认方法级 `@PreAuthorize`），账号停用或角色/店铺绑定变更即时生效。

## 测试与验证

```bash
# 单元测试 + 集成测试（Testcontainers 起 MySQL）
mvn -q verify

# 只跑指定测试
mvn -q -Dtest=SettlementServiceTest,OrderActionTest test

# 前端会话自动刷新与登出测试（Node 18+）
cd frontend
npm test
```

当前基线为 197 个测试全部通过（含迁移校验、日结与平台抽佣、退款与退款失败人工放弃、过期券自动退款、核销与撤销冲正、限流、对账、商户权限、购买限制、券过期自动下架、管理员订单查询、秒杀永久限购、售罄候补队列、商户钱包与提现审核、JWT/Refresh Token 鉴权与登录防护、Spring Security 权限矩阵与变更即时生效等）。

## 预检、一键验收与 CI

```bash
# 启动前预检：工具链、deploy/.env、compose 配置、四容器 healthy
bash scripts/preflight.sh

# 端到端验收：独立端口启动 App，真实 MQ 跑通
# 登录 → 创建并发布秒杀券 → 秒杀落库 → 支付 → 核销 → 日结确认 → 对账
bash scripts/e2e.sh
```

- `e2e.sh` 默认使用 18080 端口（避免与已运行的 8080 冲突），App 日志写入 `target/e2e-app.log`，可用 `E2E_PORT`、`E2E_LOG` 覆盖。
- `.github/workflows/ci.yml` 在 push / pull_request 时构建前端并执行 `mvn -B -q verify`（集成测试依赖 Runner 自带的 Docker）。

## 非目标

- 不做与券交易履约无关的社交内容模块，不提供对应接口与表结构。
- 不引入 Elasticsearch / K8s / 分库分表。
- MQ 只做单 Master + 异步刷盘，不做主从同步、多副本、事务消息。
- 不做真实支付渠道：支付网关用 mock。
- 不做多机房 / 多活。

## 指标与边界

- 本机压测（W3-D 校准后，500 线程，ramp=2，Tomcat 600，Hikari 40）：C0/C1/C2 约 4,494 / 4,919 / 4,594 QPS，连接异常为 0；5k QPS 目标受同机 JMeter + Broker + App 资源竞争影响，未达成。完整数据见 [docs/benchmark-calibration.md](docs/benchmark-calibration.md) 与 [docs/benchmark-report.md](docs/benchmark-report.md)。
- 故障注入与恢复演练见 [docs/fault-injection.md](docs/fault-injection.md)。
- 演示环境使用固定验证码、单节点 Redis/MySQL/MQ；生产化需要替换短信通道、通过 `FLASHLEDGER_JWT_SECRET` 配置强 JWT 密钥并多副本部署。

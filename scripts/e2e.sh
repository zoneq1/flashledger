#!/usr/bin/env bash
# FlashLedger 端到端验收：起 compose 四容器 + App，跑真实 MQ 链路
# 登录 → 创建并发布秒杀券 → 秒杀落单 → 支付 → 核销 → 日结确认 → 对账。
# 用法：bash scripts/e2e.sh
# 可选环境变量：E2E_PORT（默认 18080）、E2E_LOG（默认 target/e2e-app.log）、E2E_SHOP_ID（默认 2）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

COMPOSE="deploy/docker-compose.yml"
JAR="target/flashledger-0.0.1-SNAPSHOT.jar"
PORT="${E2E_PORT:-18080}"
SHOP_ID="${E2E_SHOP_ID:-2}"
LOG="${E2E_LOG:-target/e2e-app.log}"
BASE="http://localhost:${PORT}/api/v1"
APP_PID=""

cleanup() {
    local rc=$?
    if [ -n "$APP_PID" ] && kill -0 "$APP_PID" 2>/dev/null; then
        kill "$APP_PID" 2>/dev/null || true
        wait "$APP_PID" 2>/dev/null || true
    fi
    if [ "$rc" -ne 0 ] && [ -f "$LOG" ]; then
        echo "--- App 日志末尾 ---"
        tail -n 60 "$LOG" || true
    fi
    exit "$rc"
}
trap cleanup EXIT

step() { echo "[E2E] $*"; }
die() { echo "E2E FAIL: $*" >&2; exit 1; }

# 简单提取 JSON 字段，避免额外依赖 jq
json_field() {
    # $1=json 文本，$2=字段名；只匹配字符串或数字值
    echo "$1" | sed -n "s/.*\"$2\":\"\\([^\"]*\\)\".*/\\1/p; s/.*\"$2\":\\([0-9][0-9.\\-]*\\).*/\\1/p" | head -n 1
}

# request METHOD URL TOKEN [BODY]：返回 "HTTP状态码 响应体"
request() {
    local method="$1" url="$2" token="$3" body="${4:-}"
    local tmp bodyfile=""
    tmp="$(mktemp)"
    local args=(-sS -o "$tmp" -w '%{http_code}' -X "$method" "$url")
    if [ -n "$token" ]; then
        args+=(-H "Authorization: $token")
    fi
    if [ -n "$body" ]; then
        # 请求体走临时文件，避免 Windows/Git Bash 命令行编码把中文转成非 UTF-8
        bodyfile="$(mktemp)"
        printf '%s' "$body" > "$bodyfile"
        args+=(-H 'Content-Type: application/json' --data-binary "@$bodyfile")
    fi
    local http
    http="$(curl "${args[@]}")" || {
        rm -f "$tmp" "$bodyfile"
        die "curl 请求失败 $url"
    }
    local text
    text="$(cat "$tmp")"
    rm -f "$tmp" "$bodyfile"
    echo "$http $text"
}

expect_code_zero() {
    # $1=响应（含"HTTP 状态码 "前缀），$2=描述；返回响应体 JSON
    local resp="$1" what="$2"
    local http="${resp%% *}"
    local body="${resp#* }"
    local code
    code="$(json_field "$body" code)"
    if [ "$http" != "200" ] || [ "$code" != "0" ]; then
        die "$what 失败 http=$http body=$body"
    fi
    echo "$body"
}

login() {
    local phone="$1"
    local resp body token
    resp="$(request POST "$BASE/auth/login" "" "{\"phone\":\"$phone\",\"code\":\"123456\"}")"
    body="$(expect_code_zero "$resp" "登录 $phone")"
    token="$(echo "$body" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')"
    [ -n "$token" ] || die "登录响应缺少 token: $body"
    echo "$token"
}

# 1. 确保基础容器健康
for svc in mysql redis namesrv broker; do
    cid="$(docker compose -f "$COMPOSE" ps -q "$svc" 2>/dev/null | head -n 1 || true)"
    if [ -n "$cid" ]; then
        status="$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cid" 2>/dev/null || echo unknown)"
        if [ "$status" != "healthy" ]; then
            die "容器 $svc 状态 $status，请先执行 docker compose -f $COMPOSE up -d"
        fi
    fi
done
step "基础容器已运行"

# 2. jar 不存在则先打包
if [ ! -f "$JAR" ]; then
    step "未找到 $JAR，执行打包"
    mvn -q -DskipTests package || die "Maven 打包失败"
fi

# 3. 启动 App（独立端口，避免与已有 8080 实例冲突）
step "启动 App 端口 $PORT，日志 $LOG"
java -jar "$JAR" --server.port="$PORT" > "$LOG" 2>&1 &
APP_PID=$!

UP=0
for _ in $(seq 1 60); do
    if curl -sS "http://localhost:${PORT}/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
        UP=1
        break
    fi
    if ! kill -0 "$APP_PID" 2>/dev/null; then
        die "App 进程提前退出"
    fi
    sleep 2
done
[ "$UP" = "1" ] || die "等待 /actuator/health UP 超时"
step "App 已启动"

# 4. 管理员登录 → 创建并发布秒杀券
ADMIN_TOKEN="$(login 13900000000)"
USER_TOKEN="$(login 13800000000)"
step "登录完成（管理员 + 普通用户）"

# 使用系统本地时间，与服务端 LocalDateTime.now() 所在时区保持一致
BEGIN="$(date -d '-1 hour' '+%Y-%m-%dT%H:%M:%S')"
END="$(date -d '+2 hours' '+%Y-%m-%dT%H:%M:%S')"
TODAY="$(date '+%Y-%m-%d')"
TITLE="E2E秒杀券-$(date +%s)"

CREATE_BODY="{\"shopId\":$SHOP_ID,\"title\":\"$TITLE\",\"subTitle\":\"e2e 自动化验证\",\"rules\":\"仅用于端到端验收\",\"payValue\":9.90,\"actualValue\":20.00,\"type\":1,\"stock\":5,\"beginTime\":\"$BEGIN\",\"endTime\":\"$END\"}"
resp="$(request POST "$BASE/admin/voucher" "$ADMIN_TOKEN" "$CREATE_BODY")"
body="$(expect_code_zero "$resp" "创建券")"
VOUCHER_ID="$(echo "$body" | sed -n 's/.*"data":{"id":\([0-9]*\).*/\1/p')"
[ -n "$VOUCHER_ID" ] || die "创建券响应缺少 id: $body"
step "创建券 voucherId=$VOUCHER_ID title=$TITLE"

resp="$(request POST "$BASE/admin/voucher/$VOUCHER_ID/publish" "$ADMIN_TOKEN" '{"action":"PUBLISH"}')"
expect_code_zero "$resp" "发布券" >/dev/null
step "发布券成功"

# 5. 用户秒杀并等待落单
resp="$(request POST "$BASE/seckill/$VOUCHER_ID" "$USER_TOKEN" '')"
body="$(expect_code_zero "$resp" "秒杀下单")"
ORDER_ID="$(json_field "$body" orderId)"
[ -n "$ORDER_ID" ] || die "秒杀响应缺少 orderId: $body"
step "秒杀成功 orderId=$ORDER_ID"

ORDER_READY=0
VERIFY_CODE=""
for _ in $(seq 1 30); do
    resp="$(request GET "$BASE/order/$ORDER_ID" "$USER_TOKEN")"
    http="${resp%% *}"
    body="${resp#* }"
    code="$(json_field "$body" code)"
    if [ "$http" = "200" ] && [ "$code" = "0" ]; then
        status="$(json_field "$body" status)"
        if [ "$status" = "PENDING" ]; then
            ORDER_READY=1
            break
        fi
    fi
    sleep 1
done
[ "$ORDER_READY" = "1" ] || die "订单未落库或状态不是待支付: $resp"
step "订单已落库（待支付）"

# 6. 支付并取券码
resp="$(request POST "$BASE/order/$ORDER_ID/pay" "$USER_TOKEN" '')"
body="$(expect_code_zero "$resp" "支付")"
VERIFY_CODE="$(json_field "$body" verifyCode)"
[ -n "$VERIFY_CODE" ] || die "支付响应缺少 verifyCode: $body"
step "支付成功 verifyCode=$VERIFY_CODE"

# 7. 管理员核销（触发 SETTLE 本地消息与顺序消费）
resp="$(request POST "$BASE/verify" "$ADMIN_TOKEN" "{\"verifyCode\":\"$VERIFY_CODE\",\"shopId\":$SHOP_ID}")"
expect_code_zero "$resp" "核销" >/dev/null
step "核销成功"

# 8. 等 SETTLE 消费者重算日结草稿后确认
DAILY_ID=""
DAILY_STATUS=""
resp=""
for _ in $(seq 1 30); do
    resp="$(request GET "$BASE/settlement/daily?shopId=$SHOP_ID&date=$TODAY" "$ADMIN_TOKEN")"
    http="${resp%% *}"
    body="${resp#* }"
    code="$(json_field "$body" code)"
    if [ "$http" = "200" ] && [ "$code" = "0" ]; then
        DAILY_ID="$(json_field "$body" id)"
        DAILY_STATUS="$(json_field "$body" status)"
        [ -n "$DAILY_ID" ] && break
    fi
    sleep 1
done
[ -n "$DAILY_ID" ] || die "等待日结记录生成超时: $resp"
if [ "$DAILY_STATUS" = "0" ]; then
    step "日结草稿已生成 id=$DAILY_ID"
else
    step "当日日结已确认 id=$DAILY_ID（若本次核销产生差异，按设计只告警不改账）"
fi

CONFIRMED=0
for _ in $(seq 1 20); do
    resp="$(request POST "$BASE/settlement/$DAILY_ID/confirm" "$ADMIN_TOKEN" '')"
    http="${resp%% *}"
    body="${resp#* }"
    code="$(json_field "$body" code)"
    if [ "$http" = "200" ] && [ "$code" = "0" ]; then
        CONFIRMED=1
        break
    fi
    if [ "$code" = "40903" ]; then
        if [ "$DAILY_STATUS" = "1" ]; then
            # 已确认日结遇到新订单会重算不一致并告警；确认态不允许覆盖，脚本按预期跳过
            step "日结已确认且出现重算不一致（设计预期 40903），继续对账"
            CONFIRMED=2
            break
        fi
        # 草稿仍在被 SETTLE 重算，稍后重试
        sleep 1
        continue
    fi
    die "确认日结失败 http=$http body=$body"
done
if [ "$CONFIRMED" = "1" ]; then
    step "日结确认成功 id=$DAILY_ID"
elif [ "$CONFIRMED" = "2" ]; then
    step "日结已确认，未重复确认 id=$DAILY_ID"
else
    die "确认日结多次重算不一致: $resp"
fi

# 9. 手动对账并查差异明细
resp="$(request POST "$BASE/admin/reconcile/run?voucherId=$VOUCHER_ID" "$ADMIN_TOKEN" '')"
expect_code_zero "$resp" "手动对账" >/dev/null
resp="$(request GET "$BASE/admin/reconcile/diff?voucherId=$VOUCHER_ID" "$ADMIN_TOKEN")"
body="$(expect_code_zero "$resp" "差异明细")"
DIFF_TYPE="$(json_field "$body" diffType)"
step "对账完成 diffType=$DIFF_TYPE"

echo "E2E=OK voucherId=$VOUCHER_ID orderId=$ORDER_ID"

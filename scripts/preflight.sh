#!/usr/bin/env bash
# FlashLedger 启动前预检：只读检查工具链与基础设施，不启动/修改任何服务。
# 用法：bash scripts/preflight.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

COMPOSE="deploy/docker-compose.yml"
ENV_FILE="deploy/.env"
FAILED=0

pass() { echo "PASS $1"; }
fail() { echo "FAIL $1"; FAILED=$((FAILED + 1)); }

# 工具链检查
for cmd in docker java mvn node npm; do
    if command -v "$cmd" >/dev/null 2>&1; then
        pass "command $cmd: $(command -v "$cmd")"
    else
        fail "command $cmd 未安装或未在 PATH 中"
    fi
done

if docker compose version >/dev/null 2>&1; then
    pass "docker compose 可用"
else
    fail "docker compose 不可用"
fi

JAVA_MAJOR="$(java -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1 || true)"
if [ "$JAVA_MAJOR" = "21" ]; then
    pass "java 主版本 21"
else
    fail "需要 Java 21，当前为 ${JAVA_MAJOR:-未知}"
fi

# 环境文件检查：deploy/.env 需存在且 DB_PASSWORD 非空
if [ -f "$ENV_FILE" ]; then
    pass "$ENV_FILE 存在"
    if grep -Eq '^DB_PASSWORD=.+' "$ENV_FILE"; then
        pass "DB_PASSWORD 已配置"
    else
        fail "$ENV_FILE 缺少非空 DB_PASSWORD"
    fi
else
    fail "$ENV_FILE 不存在（可参考 deploy/.env.example 创建）"
fi

# compose 语法与配置检查
if docker compose -f "$COMPOSE" config -q; then
    pass "docker compose 配置有效"
else
    fail "docker compose 配置无效"
fi

# 四个基础容器必须处于 healthy
for svc in mysql redis namesrv broker; do
    cid="$(docker compose -f "$COMPOSE" ps -q "$svc" 2>/dev/null | head -n 1 || true)"
    if [ -z "$cid" ]; then
        fail "容器 $svc 未运行（先执行 docker compose -f $COMPOSE up -d）"
        continue
    fi
    status="$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cid" 2>/dev/null || echo unknown)"
    if [ "$status" = "healthy" ]; then
        pass "容器 $svc healthy"
    else
        fail "容器 $svc 状态 $status（需要 healthy）"
    fi
done

if [ "$FAILED" -gt 0 ]; then
    echo "PREFLIGHT=FAIL count=$FAILED"
    exit 1
fi
echo "PREFLIGHT=OK"

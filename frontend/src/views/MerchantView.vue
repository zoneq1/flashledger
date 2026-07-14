<script setup>
import { computed, onMounted, ref, watch } from 'vue';
import { api } from '../lib/api';
import { authState } from '../lib/auth';
import { amount } from '../lib/format';
import { notify } from '../lib/ui';

const STATUS_LABELS = {
    1: '待支付',
    2: '已支付',
    3: '已核销',
    4: '已取消',
    5: '退款中',
    6: '已退款'
};

function todayString() {
    const now = new Date();
    const offset = now.getTimezoneOffset();
    return new Date(now.getTime() - offset * 60000).toISOString().slice(0, 10);
}

const shopId = computed(() => authState.user?.shopId ?? null);
const shops = ref([]);
const date = ref(todayString());
const status = ref('ALL');
const page = ref(1);
const size = 10;

const daily = ref(null);
const dailyLoading = ref(false);
const dailyNotFound = ref(false);
const dailyForbidden = ref(false);
const dailyError = ref('');

const flow = ref([]);
const total = ref(0);
const flowLoading = ref(false);
const flowForbidden = ref(false);
const flowError = ref('');

const totalPages = computed(() => Math.max(1, Math.ceil(Number(total.value || 0) / size)));
const shopName = computed(() => {
    if (!shopId.value) {
        return '未绑定店铺';
    }
    const hit = shops.value.find((shop) => String(shop.id) === String(shopId.value));
    return hit?.name || `商户 #${shopId.value}`;
});

let requestSeq = 0;

function statusLabel(value) {
    return STATUS_LABELS[Number(value)] || `状态 ${value}`;
}

function dailyStatusLabel(value) {
    return Number(value) === 1 ? '已确认' : '草稿';
}

async function loadDaily() {
    dailyError.value = '';
    dailyForbidden.value = false;
    dailyNotFound.value = false;
    daily.value = null;
    if (!shopId.value) {
        return;
    }
    dailyLoading.value = true;
    try {
        daily.value = await api.getSettlement(shopId.value, date.value);
    } catch (err) {
        if (err.code === 40400) {
            dailyNotFound.value = true;
        } else if (err.code === 40300) {
            dailyForbidden.value = true;
        } else {
            dailyError.value = err.message || '日结单加载失败';
        }
    } finally {
        dailyLoading.value = false;
    }
}

async function loadFlow() {
    flowError.value = '';
    flowForbidden.value = false;
    if (!shopId.value) {
        flow.value = [];
        total.value = 0;
        return;
    }
    const seq = ++requestSeq;
    flowLoading.value = true;
    try {
        const data = await api.getSettlementOrders(shopId.value, date.value, status.value, page.value, size);
        if (seq !== requestSeq) {
            return;
        }
        flow.value = data?.records || [];
        total.value = Number(data?.total || 0);
    } catch (err) {
        if (seq !== requestSeq) {
            return;
        }
        flow.value = [];
        total.value = 0;
        if (err.code === 40300) {
            flowForbidden.value = true;
        } else {
            flowError.value = err.message || '流水加载失败';
        }
    } finally {
        if (seq === requestSeq) {
            flowLoading.value = false;
        }
    }
}

function query() {
    if (!shopId.value) {
        notify('当前账号未绑定店铺', 'error');
        return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date.value)) {
        notify('请选择日期', 'error');
        return;
    }
    page.value = 1;
    loadDaily();
    loadFlow();
}

function goPage(next) {
    if (next < 1 || next > totalPages.value || flowLoading.value) {
        return;
    }
    page.value = next;
    loadFlow();
}

watch(status, () => {
    page.value = 1;
    loadFlow();
});

onMounted(async () => {
    try {
        shops.value = (await api.listShops()) || [];
    } catch {
        shops.value = [];
    }
    query();
});
</script>

<template>
    <div class="merchant-page">
        <header class="merchant-head">
            <div>
                <p class="kicker">MERCHANT DESK / 04</p>
                <h1>本店日结单，<br><em>和每一笔流水。</em></h1>
                <p class="lede">
                    当前绑定店铺：<strong>{{ shopName }}</strong>。
                    商户只能查看本店铺的日结与流水；日结单确认仍由管理员完成。
                </p>
            </div>
            <div class="merchant-badge">
                <span>ROLE / 02</span>
                <span class="num">SHOP {{ shopId ?? '—' }}</span>
            </div>
        </header>

        <form class="merchant-filter" @submit.prevent="query">
            <label>
                <span>日期</span>
                <input v-model="date" type="date" name="date">
            </label>
            <label>
                <span>订单状态</span>
                <select v-model="status" name="status">
                    <option value="ALL">全部</option>
                    <option value="1">待支付</option>
                    <option value="2">已支付</option>
                    <option value="3">已核销</option>
                    <option value="4">已取消</option>
                    <option value="5">退款中</option>
                    <option value="6">已退款</option>
                </select>
            </label>
            <button class="btn btn-primary btn-small" type="submit" :disabled="dailyLoading || flowLoading">
                {{ dailyLoading || flowLoading ? '查询中…' : '查询' }}
            </button>
        </form>

        <section class="merchant-panel">
            <header class="panel-head">
                <div>
                    <h2>日结单</h2>
                    <span class="kicker">DAILY SETTLEMENT</span>
                </div>
                <code>GET /api/v1/settlement/daily</code>
            </header>

            <p v-if="dailyError" class="merchant-error" role="alert">{{ dailyError }}</p>
            <p v-else-if="dailyForbidden" class="merchant-hint">当前账号无权查看该店铺日结单。</p>
            <p v-else-if="dailyNotFound" class="merchant-hint">该日尚无日结单；核销或退款产生后会由结算任务生成草稿。</p>
            <p v-else-if="dailyLoading" class="merchant-hint">加载中…</p>
            <p v-else-if="!daily" class="merchant-hint">请选择日期后查询。</p>

            <div v-if="daily" class="daily-card">
                <div class="daily-meta">
                    <span>{{ daily.date }}</span>
                    <span class="stamp" :class="Number(daily.status) === 1 ? 'stamp-used' : 'stamp-pending'">
                        {{ dailyStatusLabel(daily.status) }}
                    </span>
                </div>
                <div class="daily-grid">
                    <span>核销笔数<strong class="num">{{ daily.orderCount }}</strong></span>
                    <span>核销金额<strong class="num">¥ {{ amount(daily.usedAmount) }}</strong></span>
                    <span>当日退款<strong class="num">¥ {{ amount(daily.refundAmount) }}</strong></span>
                    <span>净额<strong class="num">¥ {{ amount(daily.netAmount) }}</strong></span>
                </div>
            </div>
        </section>

        <section class="merchant-panel">
            <header class="panel-head">
                <div>
                    <h2>订单流水</h2>
                    <span class="kicker">ORDER FLOW</span>
                </div>
                <code>GET /api/v1/settlement/orders</code>
            </header>

            <p v-if="flowError" class="merchant-error" role="alert">{{ flowError }}</p>
            <p v-else-if="flowForbidden" class="merchant-hint">当前账号无权查看该店铺流水。</p>

            <div class="flow-table">
                <div class="flow-row flow-head">
                    <span>订单 / 券</span>
                    <span>金额</span>
                    <span>状态</span>
                    <span>下单时间</span>
                    <span>支付时间</span>
                    <span>核销时间</span>
                    <span>退款时间</span>
                </div>
                <div v-if="flowLoading" class="flow-row flow-empty">加载中…</div>
                <div v-else-if="!flow.length" class="flow-row flow-empty">暂无流水</div>
                <template v-else>
                    <div v-for="item in flow" :key="item.orderId" class="flow-row">
                        <span class="flow-order">
                            <strong>{{ item.voucherTitle }}</strong>
                            <small class="num">#{{ item.orderId }}</small>
                        </span>
                        <span class="num">¥ {{ amount(item.amount) }}</span>
                        <span>
                            <span class="stamp" :class="Number(item.status) === 3 || Number(item.status) === 6 ? 'stamp-used' : 'stamp-pending'">
                                {{ statusLabel(item.status) }}
                            </span>
                        </span>
                        <span class="num">{{ item.createTime || '—' }}</span>
                        <span class="num">{{ item.payTime || '—' }}</span>
                        <span class="num">{{ item.useTime || '—' }}</span>
                        <span class="num">{{ item.refundTime || '—' }}</span>
                    </div>
                </template>
            </div>

            <div class="flow-foot">
                <span class="num">共 {{ total }} 条 · 第 {{ page }} / {{ totalPages }} 页</span>
                <div class="flow-actions">
                    <button class="btn btn-quiet btn-small" type="button" :disabled="page <= 1 || flowLoading" @click="goPage(page - 1)">上一页</button>
                    <button class="btn btn-quiet btn-small" type="button" :disabled="page >= totalPages || flowLoading" @click="goPage(page + 1)">下一页</button>
                </div>
            </div>
        </section>
    </div>
</template>

<style scoped>
.merchant-page {
    animation: page-in 380ms var(--ease);
}

.merchant-head {
    display: flex;
    justify-content: space-between;
    align-items: flex-start;
    gap: 28px;
    padding-bottom: 30px;
    border-bottom: 1px solid var(--line-strong);
}

.merchant-head h1 {
    margin-top: 14px;
    font-size: clamp(38px, 5vw, 64px);
    line-height: 1.04;
}

.merchant-head h1 em {
    color: var(--cobalt);
    font-style: normal;
}

.merchant-head .lede {
    margin-top: 18px;
    max-width: 58ch;
}

.merchant-badge {
    display: flex;
    flex-direction: column;
    align-items: flex-end;
    gap: 10px;
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.08em;
    white-space: nowrap;
}

.merchant-filter {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-end;
    gap: 16px;
    margin-top: 26px;
}

.merchant-filter label {
    display: flex;
    flex-direction: column;
    gap: 6px;
    color: var(--ink-3);
    font-size: 11px;
}

.merchant-filter input,
.merchant-filter select {
    height: 38px;
    padding: 0 10px;
    border: 1px solid var(--line-strong);
    border-radius: 0;
    background: var(--paper-2);
    color: var(--ink);
    font-family: inherit;
    font-size: 13px;
}

.merchant-panel {
    margin-top: 28px;
    padding: 22px;
    border: 1px solid var(--line-strong);
    background: var(--paper-2);
}

.panel-head {
    display: flex;
    justify-content: space-between;
    align-items: flex-start;
    gap: 16px;
    padding-bottom: 14px;
    border-bottom: 1px solid var(--line);
}

.panel-head .kicker {
    display: block;
    margin-top: 4px;
    font-size: 10px;
}

.panel-head code {
    color: var(--ink-3);
    font-family: var(--font-num);
    font-size: 10px;
}

.merchant-error {
    margin-top: 14px;
    padding: 9px 12px;
    border-left: 3px solid var(--stamp);
    background: rgba(192, 57, 43, 0.07);
    color: var(--stamp);
    font-size: 12px;
}

.merchant-hint {
    margin-top: 14px;
    color: var(--ink-2);
    font-size: 12px;
}

.daily-card {
    margin-top: 16px;
}

.daily-meta {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
    color: var(--ink-2);
    font-size: 12px;
}

.daily-grid {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 14px;
    margin-top: 14px;
}

.daily-grid span {
    display: flex;
    flex-direction: column;
    gap: 4px;
    color: var(--ink-3);
    font-size: 11px;
}

.daily-grid strong {
    color: var(--ink);
    font-size: 22px;
    font-weight: 600;
}

.flow-table {
    margin-top: 14px;
    font-size: 12px;
}

.flow-row {
    display: grid;
    grid-template-columns: minmax(150px, 1.6fr) 80px 76px repeat(4, minmax(110px, 1fr));
    gap: 12px;
    align-items: center;
    padding: 10px 0;
    border-bottom: 1px solid var(--line);
}

.flow-head {
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.04em;
}

.flow-order {
    display: flex;
    flex-direction: column;
    gap: 2px;
    min-width: 0;
}

.flow-order strong {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    font-size: 12px;
}

.flow-order small {
    color: var(--ink-3);
    font-size: 10px;
}

.flow-empty {
    display: block;
    padding: 18px 0;
    color: var(--ink-3);
    text-align: center;
}

.flow-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
    margin-top: 14px;
    color: var(--ink-3);
    font-size: 11px;
}

.flow-actions {
    display: flex;
    gap: 8px;
}

@media (max-width: 900px) {
    .merchant-head {
        flex-direction: column;
        gap: 12px;
    }

    .merchant-badge {
        align-items: flex-start;
    }

    .daily-grid {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }

    .flow-table {
        overflow-x: auto;
    }

    .flow-row {
        min-width: 820px;
    }
}
</style>

<script setup>
import { computed, onMounted, ref } from 'vue';
import { api } from '../lib/api';
import { amount, dateTime } from '../lib/format';
import { askConfirm, notify } from '../lib/ui';

const STATUS = {
    1: '待支付',
    2: '已支付',
    3: '已核销',
    4: '已取消',
    5: '退款中',
    6: '已退款'
};
const REFUND_STATUS = {
    0: '待执行',
    1: '已成功',
    2: '失败待人工'
};
const SIZE = 10;

const shops = ref([]);
const shopId = ref('');
const status = ref('ALL');
const date = ref('');
const page = ref(1);
const records = ref([]);
const total = ref(0);
const loading = ref(false);
const error = ref('');
const revoking = ref(null);
const abandoning = ref(null);
const totalPages = computed(() => Math.max(1, Math.ceil(Number(total.value || 0) / SIZE)));
let requestSeq = 0;

function statusLabel(value) {
    return STATUS[value] || '未知';
}

function refundStatusLabel(value) {
    return REFUND_STATUS[value] || '未知';
}

function canAbandon(item) {
    return Number(item.status) === 5 && Number(item.refundStatus) === 2;
}

function isUsed(value) {
    return Number(value) === 3 || Number(value) === 6;
}

async function loadShops() {
    try {
        shops.value = await api.listShops() || [];
    } catch (err) {
        notify(err.message || '店铺加载失败', 'error');
    }
}

async function loadOrders() {
    const seq = ++requestSeq;
    loading.value = true;
    error.value = '';
    try {
        const data = await api.listAdminOrders({
            page: page.value,
            size: SIZE,
            shopId: shopId.value || undefined,
            status: status.value,
            date: date.value || undefined
        });
        if (seq !== requestSeq) {
            return;
        }
        records.value = (data?.records || []).map((item) => ({ ...item, abandonReasonDraft: '' }));
        total.value = Number(data?.total || 0);
    } catch (err) {
        if (seq !== requestSeq) {
            return;
        }
        error.value = err.message || '订单加载失败';
        records.value = [];
        total.value = 0;
    } finally {
        if (seq === requestSeq) {
            loading.value = false;
        }
    }
}

function search() {
    page.value = 1;
    loadOrders();
}

function reset() {
    shopId.value = '';
    status.value = 'ALL';
    date.value = '';
    page.value = 1;
    loadOrders();
}

function goPage(next) {
    if (next < 1 || next > totalPages.value || loading.value) {
        return;
    }
    page.value = next;
    loadOrders();
}

async function abandon(item) {
    const reason = String(item.abandonReasonDraft || '').trim();
    if (!reason) {
        notify('请填写放弃退款原因', 'error');
        return;
    }
    const ok = await askConfirm({
        title: '放弃退款',
        message: `确认放弃订单 #${item.orderId} 的退款？订单将退回已支付或已核销，退款单保留失败待人工记录且不再自动重试。`,
        confirmText: '确认放弃',
        tone: 'danger'
    });
    if (!ok) {
        return;
    }
    abandoning.value = item.orderId;
    try {
        await api.abandonRefund(item.orderId, reason);
        notify('已放弃退款', 'success');
        await loadOrders();
    } catch (err) {
        notify(err.message || '放弃退款失败', 'error');
    } finally {
        abandoning.value = null;
    }
}

async function revoke(item) {
    const ok = await askConfirm({
        title: '撤销核销',
        message: `确认撤销订单 #${item.orderId} 的核销？订单将退回已支付；若所属日结已确认则会被拒绝。`,
        confirmText: '确认撤销',
        tone: 'danger'
    });
    if (!ok) {
        return;
    }
    revoking.value = item.orderId;
    try {
        await api.revokeVerify(item.orderId);
        notify('已撤销核销', 'success');
        await loadOrders();
    } catch (err) {
        notify(err.message || '撤销核销失败', 'error');
    } finally {
        revoking.value = null;
    }
}

onMounted(() => {
    loadShops();
    loadOrders();
});
</script>

<template>
    <div class="orders-page">
        <header class="orders-head">
            <div>
                <p class="kicker">ADMIN ORDERS / 02</p>
                <h1>全平台订单，<br><em>一页看清。</em></h1>
                <p class="lede">
                    按店铺、状态与下单日期筛选全平台订单，支持对已核销订单撤销核销、对退款失败订单人工放弃退款；所属日结单已确认时不可撤销核销。
                </p>
            </div>
            <div class="orders-badge">
                <span>ROLE / 01</span>
                <span class="num">ADMIN</span>
            </div>
        </header>

        <form class="orders-filter" @submit.prevent="search">
            <label>
                <span>店铺</span>
                <select v-model="shopId" name="shopId">
                    <option value="">全部店铺</option>
                    <option v-for="shop in shops" :key="shop.id" :value="String(shop.id)">{{ shop.name }}</option>
                </select>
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
            <label>
                <span>下单日期</span>
                <input v-model="date" type="date" name="date">
            </label>
            <button class="btn btn-primary btn-small" type="submit" :disabled="loading">查询</button>
            <button class="btn btn-ghost btn-small" type="button" :disabled="loading" @click="reset">重置</button>
        </form>

        <p v-if="error" class="orders-error" role="alert">{{ error }}</p>

        <section class="orders-panel">
            <header class="panel-head">
                <span class="kicker">ORDERS / 订单列表</span>
                <span class="num">{{ total }} 条</span>
            </header>

            <div class="order-table">
                <div class="order-row order-head">
                    <span>订单 / 券</span>
                    <span>店铺</span>
                    <span>用户</span>
                    <span>金额</span>
                    <span>状态</span>
                    <span>下单时间</span>
                    <span>支付时间</span>
                    <span>核销 / 退款</span>
                </div>
                <p v-if="!loading && !records.length" class="order-empty">暂无符合条件的订单</p>
                <div v-for="item in records" :key="item.orderId" class="order-row">
                    <div class="order-cell">
                        <strong class="num">{{ item.orderId }}</strong>
                        <small>{{ item.voucherTitle }}</small>
                    </div>
                    <span>{{ item.shopName || '—' }}</span>
                    <span class="num">{{ item.userId }}</span>
                    <span class="num">¥{{ amount(item.amount) }}</span>
                    <span>
                        <span class="stamp" :class="isUsed(item.status) ? 'stamp-used' : 'stamp-pending'">
                            {{ statusLabel(item.status) }}
                        </span>
                    </span>
                    <span class="num">{{ dateTime(item.createTime) }}</span>
                    <span class="num">{{ dateTime(item.payTime) }}</span>
                    <div class="order-cell">
                        <small>核销 {{ dateTime(item.useTime) }}</small>
                        <small>退款 {{ dateTime(item.refundTime) }}</small>
                        <small v-if="item.refundStatus !== null && item.refundStatus !== undefined">
                            退款单 {{ refundStatusLabel(item.refundStatus) }}<template v-if="item.refundReason"> · {{ item.refundReason }}</template>
                        </small>
                        <button v-if="Number(item.status) === 3" class="btn btn-ghost btn-small order-revoke"
                                type="button" :disabled="revoking === item.orderId" @click="revoke(item)">
                            {{ revoking === item.orderId ? '撤销中…' : '撤销核销' }}
                        </button>
                        <div v-if="canAbandon(item)" class="order-abandon">
                            <input v-model="item.abandonReasonDraft" type="text" maxlength="255"
                                   placeholder="放弃原因" :disabled="abandoning === item.orderId">
                            <button class="btn btn-ghost btn-small" type="button"
                                    :disabled="abandoning === item.orderId" @click="abandon(item)">
                                {{ abandoning === item.orderId ? '放弃中…' : '放弃退款' }}
                            </button>
                        </div>
                    </div>
                </div>
            </div>

            <div class="order-foot">
                <span>第 {{ page }} / {{ totalPages }} 页 · 每页 {{ SIZE }} 条</span>
                <div class="order-actions">
                    <button class="btn btn-ghost btn-small" type="button"
                            :disabled="loading || page <= 1" @click="goPage(page - 1)">上一页</button>
                    <button class="btn btn-ghost btn-small" type="button"
                            :disabled="loading || page >= totalPages" @click="goPage(page + 1)">下一页</button>
                </div>
            </div>
        </section>
    </div>
</template>

<style scoped>
.orders-page {
    animation: page-in 380ms var(--ease);
}

.orders-head {
    display: flex;
    justify-content: space-between;
    align-items: flex-end;
    gap: 24px;
    margin-bottom: 20px;
}

.orders-head h1 {
    margin-top: 10px;
    font-size: clamp(32px, 3.6vw, 44px);
    line-height: 1.08;
}

.orders-head h1 em {
    color: var(--cobalt);
    font-style: normal;
}

.orders-head .lede {
    max-width: 620px;
    margin-top: 12px;
}

.orders-badge {
    display: flex;
    flex-direction: column;
    gap: 4px;
    padding: 10px 14px;
    border: 1px solid var(--line);
    border-radius: var(--radius-md);
    background: var(--surface);
    box-shadow: var(--shadow-sm);
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.06em;
    text-align: right;
}

.orders-badge .num {
    color: var(--ink);
    font-family: var(--font-num);
    font-size: 14px;
}

.orders-filter {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-end;
    gap: 12px;
    padding: 14px 16px;
    border: 1px solid var(--line);
    border-radius: 14px;
    background: var(--surface);
    box-shadow: var(--shadow-sm);
}

.orders-filter label {
    display: flex;
    flex-direction: column;
    gap: 6px;
    min-width: 150px;
    color: var(--ink-3);
    font-size: 11px;
}

.orders-filter select,
.orders-filter input {
    height: 38px;
    padding: 0 10px;
    border: 1px solid var(--line-strong);
    border-radius: 8px;
    background: var(--surface);
    color: var(--ink);
    font-family: var(--font-body);
    font-size: 12px;
}

.orders-filter select:focus,
.orders-filter input:focus {
    border-color: var(--cobalt);
    outline: none;
    box-shadow: 0 0 0 3px var(--cobalt-wash);
}

.orders-error {
    margin-top: 14px;
    padding: 10px 12px;
    border-left: 3px solid var(--stamp);
    border-radius: 0 8px 8px 0;
    background: var(--stamp-wash);
    color: var(--stamp);
    font-size: 12px;
}

.orders-panel {
    margin-top: 18px;
    padding: 18px 20px;
    border: 1px solid var(--line);
    border-radius: 16px;
    background: var(--surface);
    box-shadow: var(--shadow-sm);
}

.panel-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
    padding-bottom: 14px;
    border-bottom: 1px solid var(--line);
}

.panel-head .num {
    color: var(--ink-3);
    font-family: var(--font-num);
    font-size: 12px;
}

.order-table {
    margin-top: 6px;
    overflow-x: auto;
    font-size: 12px;
}

.order-row {
    display: grid;
    grid-template-columns:
        minmax(190px, 2fr) minmax(110px, 1.2fr) minmax(106px, 1fr) 80px 86px
        minmax(130px, 1.1fr) minmax(130px, 1.1fr) minmax(190px, 1.4fr);
    align-items: center;
    gap: 12px;
    min-width: 1160px;
    padding: 12px 8px;
    border-bottom: 1px solid var(--line);
    color: var(--ink-2);
    transition: background 160ms var(--ease);
}

.order-row:hover:not(.order-head) {
    background: var(--cobalt-wash);
}

.order-head {
    margin-top: 8px;
    padding: 10px 8px;
    border-radius: 8px;
    border-bottom: 0;
    background: var(--surface-2);
    color: var(--ink-3);
    font-size: 11px;
}

.order-cell {
    display: flex;
    flex-direction: column;
    gap: 3px;
    min-width: 0;
}

.order-cell strong {
    overflow: hidden;
    color: var(--ink);
    font-size: 12px;
    text-overflow: ellipsis;
    white-space: nowrap;
}

.order-cell small {
    color: var(--ink-3);
    font-size: 10px;
    line-height: 1.55;
}

.order-revoke {
    align-self: flex-start;
    margin-top: 2px;
}

.order-abandon {
    display: flex;
    gap: 6px;
    margin-top: 4px;
}

.order-abandon input {
    width: 110px;
    height: 30px;
    padding: 0 7px;
    border: 1px solid var(--line-strong);
    border-radius: 7px;
    background: var(--surface);
    color: var(--ink);
    font-family: var(--font-body);
    font-size: 11px;
}

.order-abandon input:focus {
    border-color: var(--cobalt);
    outline: none;
    box-shadow: 0 0 0 3px var(--cobalt-wash);
}

.order-empty {
    display: block;
    padding: 26px 0;
    color: var(--ink-3);
    text-align: center;
}

.order-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
    margin-top: 14px;
    color: var(--ink-3);
    font-size: 11px;
}

.order-actions {
    display: flex;
    gap: 8px;
}

@media (max-width: 860px) {
    .orders-head {
        flex-direction: column;
        align-items: flex-start;
    }

    .orders-badge {
        align-self: flex-start;
        text-align: left;
    }

    .orders-panel {
        padding: 14px;
    }

    .order-foot {
        flex-direction: column;
        align-items: flex-start;
    }
}
</style>

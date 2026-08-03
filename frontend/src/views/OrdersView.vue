<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import StatusStamp from '../components/StatusStamp.vue';
import { api } from '../lib/api';
import { amount, dateTime, serial } from '../lib/format';
import { askConfirm, notify } from '../lib/ui';

const route = useRoute();
const router = useRouter();

const filters = [
    ['ALL', '全部'],
    ['PENDING', '排队中'],
    ['PAID', '已支付'],
    ['USED', '已核销'],
    ['CANCELLED', '已取消'],
    ['REFUND', '退款中'],
    ['REFUNDED', '已退款']
];

const orders = ref([]);
const total = ref(0);
const loading = ref(true);
const error = ref('');
const filter = ref('ALL');
const selected = ref(null);
const busy = ref(false);

const drawerOpen = computed(() => Boolean(selected.value));
const canPay = computed(() => selected.value?.status === 'PENDING');
const canCancel = computed(() => selected.value?.status === 'PENDING');
const canRefund = computed(() => ['PAID', 'USED'].includes(selected.value?.status));

async function load() {
    loading.value = true;
    error.value = '';
    try {
        const data = await api.listOrders(filter.value);
        orders.value = Array.isArray(data) ? data : (data?.records || []);
        total.value = Array.isArray(data) ? data.length : Number(data?.total || 0);
        const focus = route.query.focus;
        if (focus) {
            const fromList = orders.value.find((item) => String(item.orderId) === String(focus));
            if (fromList) {
                selected.value = fromList;
            } else {
                try {
                    selected.value = await api.getOrder(focus);
                } catch {
                    selected.value = null;
                }
            }
        }
        if (selected.value?.status === 'REFUND') {
            startRefundPolling();
        } else {
            stopRefundPolling();
        }
    } catch (err) {
        error.value = err.message || '订单加载失败';
    } finally {
        loading.value = false;
    }
}

function chooseFilter(value) {
    filter.value = value;
    selected.value = null;
    stopRefundPolling();
    load();
}

function openOrder(order) {
    selected.value = order;
    router.replace({ query: { ...route.query, focus: order.orderId } });
    if (order.status === 'REFUND') {
        startRefundPolling();
    } else {
        stopRefundPolling();
    }
}

function closeDrawer() {
    selected.value = null;
    stopRefundPolling();
    const query = { ...route.query };
    delete query.focus;
    router.replace({ query });
}

let refundTimer = null;

function stopRefundPolling() {
    if (refundTimer) {
        clearInterval(refundTimer);
        refundTimer = null;
    }
}

function startRefundPolling() {
    stopRefundPolling();
    refundTimer = setInterval(async () => {
        if (!selected.value || selected.value.status !== 'REFUND') {
            stopRefundPolling();
            return;
        }
        try {
            const latest = await api.getOrder(selected.value.orderId);
            selected.value = latest;
            if (latest.status !== 'REFUND') {
                stopRefundPolling();
                if (latest.status === 'REFUNDED') {
                    notify('退款已完成，库存已回补', 'success');
                }
                await load();
            }
        } catch {
            // 下一轮继续尝试
        }
    }, 3000);
}

async function refreshSelected() {
    if (!selected.value) {
        return;
    }
    try {
        selected.value = await api.getOrder(selected.value.orderId);
    } catch {
        // 列表刷新会兜底
    }
    await load();
    if (selected.value) {
        const next = orders.value.find((item) => String(item.orderId) === String(selected.value.orderId));
        if (next) {
            selected.value = next;
        }
    }
}

async function pay() {
    if (!selected.value || busy.value) {
        return;
    }
    const ok = await askConfirm({
        title: '模拟支付',
        message: `确认支付 ¥${amount(selected.value.amount)}？演示环境不会真实扣款。`,
        confirmText: '确认支付'
    });
    if (!ok) {
        return;
    }
    busy.value = true;
    try {
        selected.value = await api.payOrder(selected.value.orderId);
        notify('支付成功，票面已生效', 'success');
        await load();
    } catch (err) {
        notify(err.message || '支付失败', 'error');
    } finally {
        busy.value = false;
    }
}

async function cancel() {
    if (!selected.value || busy.value) {
        return;
    }
    const ok = await askConfirm({
        title: '取消订单',
        message: '取消后库存会回补，确认继续？',
        confirmText: '确认取消',
        tone: 'danger'
    });
    if (!ok) {
        return;
    }
    busy.value = true;
    try {
        selected.value = await api.cancelOrder(selected.value.orderId);
        notify('订单已取消，库存已回补', 'success');
        await load();
    } catch (err) {
        notify(err.message || '取消失败', 'error');
    } finally {
        busy.value = false;
    }
}

async function refund() {
    if (!selected.value || busy.value) {
        return;
    }
    const ok = await askConfirm({
        title: '申请退款',
        message: '确认退款？退款将异步处理，处理期间该订单不可核销。',
        confirmText: '确认退款',
        tone: 'danger'
    });
    if (!ok) {
        return;
    }
    busy.value = true;
    try {
        const result = await api.refundOrder(selected.value.orderId, '用户申请退款');
        if (result && result.status === 'REFUNDED') {
            notify('退款已完成，库存已回补', 'success');
        } else {
            notify('退款已提交，处理中', 'info');
        }
        await refreshSelected();
        if (selected.value?.status === 'REFUND') {
            startRefundPolling();
        }
    } catch (err) {
        notify(err.message || '退款申请失败', 'error');
    } finally {
        busy.value = false;
    }
}

onMounted(load);
onBeforeUnmount(stopRefundPolling);
</script>

<template>
    <div class="orders-page">
        <header class="orders-head">
            <div>
                <p class="kicker">LEDGER / 我的订单</p>
                <h1>每一张票，<br><em>都有去向。</em></h1>
            </div>
            <div class="orders-summary">
                <span class="num">{{ serial(total, 2) }}</span>
                <span>张订单在册</span>
            </div>
        </header>

        <nav class="filter-tabs" aria-label="订单状态筛选">
            <button
                v-for="[value, label] in filters"
                :key="value"
                class="filter-tab"
                :class="{ active: filter === value }"
                type="button"
                @click="chooseFilter(value)"
            >
                {{ label }}
            </button>
        </nav>

        <div v-if="loading" class="skeleton-stack">
            <div v-for="index in 5" :key="index" class="skeleton"></div>
        </div>

        <section v-else-if="error" class="error-box">
            <span class="kicker">LEDGER ERROR</span>
            <h2>订单没有加载出来</h2>
            <p>{{ error }}</p>
            <button class="btn" type="button" @click="load">重新加载</button>
        </section>

        <template v-else>
            <div v-if="orders.length" class="ledger">
                <div class="ledger-head">
                    <span>编号 / 下单时间</span>
                    <span>票面</span>
                    <span>金额</span>
                    <span>状态</span>
                    <span></span>
                </div>
                <button
                    v-for="order in orders"
                    :key="order.orderId"
                    class="ledger-row"
                    type="button"
                    @click="openOrder(order)"
                >
                    <span class="ledger-id">
                        <span class="serial">NO. {{ serial(order.orderId) }}</span>
                        <span class="ledger-time num">{{ dateTime(order.createTime) }}</span>
                    </span>
                    <span class="ledger-ticket">
                        <strong>{{ order.voucherTitle }}</strong>
                        <span>{{ order.shopName }}</span>
                    </span>
                    <span class="ledger-amount num">¥{{ amount(order.amount) }}</span>
                    <StatusStamp :status="order.status" />
                    <span class="ledger-open">查看 →</span>
                </button>
            </div>

            <div v-else class="empty">
                <span class="empty-mark">—</span>
                <h3>这一栏还没有订单</h3>
                <p>去清算台挑一张票，订单会落在这里。</p>
                <button class="btn" type="button" @click="router.push('/home')">去看票面</button>
            </div>
        </template>

        <div v-if="drawerOpen" class="drawer-overlay" @click.self="closeDrawer">
            <aside class="drawer" role="dialog" aria-modal="true" aria-label="订单详情">
                <header class="drawer-head">
                    <span class="kicker">ORDER / {{ serial(selected.orderId) }}</span>
                    <button class="drawer-close" type="button" aria-label="关闭" @click="closeDrawer">×</button>
                </header>

                <div class="drawer-ticket">
                    <p class="drawer-shop">{{ selected.shopName }}</p>
                    <h2>{{ selected.voucherTitle }}</h2>
                    <div class="drawer-meta">
                        <StatusStamp :status="selected.status" />
                        <span class="num">¥{{ amount(selected.amount) }}</span>
                    </div>
                </div>

                <div class="drawer-facts">
                    <div>
                        <span>下单</span>
                        <strong class="num">{{ dateTime(selected.createTime) }}</strong>
                    </div>
                    <div>
                        <span>支付</span>
                        <strong class="num">{{ dateTime(selected.payTime) }}</strong>
                    </div>
                    <div>
                        <span>核销</span>
                        <strong class="num">{{ dateTime(selected.useTime) }}</strong>
                    </div>
                    <div v-if="selected.verifyCode">
                        <span>核销码</span>
                        <strong class="num">{{ selected.verifyCode }}</strong>
                    </div>
                </div>

                <ol class="timeline">
                    <li class="done">
                        <span>下单</span>
                        <small class="num">{{ dateTime(selected.createTime) }}</small>
                    </li>
                    <li :class="{ done: selected.status !== 'PENDING' && selected.status !== 'CANCELLED' }">
                        <span>支付</span>
                        <small class="num">{{ dateTime(selected.payTime) }}</small>
                    </li>
                    <li :class="{ done: selected.status === 'USED' }">
                        <span>核销</span>
                        <small class="num">{{ dateTime(selected.useTime) }}</small>
                    </li>
                </ol>

                <p v-if="selected.status === 'PENDING'" class="drawer-note">
                    订单刚提交时可能仍在异步落库，详情稍后重试即可。
                </p>
                <p v-if="selected.status === 'REFUND'" class="drawer-note">
                    退款处理中，页面会自动刷新状态。
                </p>

                <div class="drawer-actions">
                    <button v-if="canPay" class="btn btn-primary" type="button" :disabled="busy" @click="pay">
                        模拟支付
                    </button>
                    <button v-if="canCancel" class="btn" type="button" :disabled="busy" @click="cancel">
                        取消订单
                    </button>
                    <button v-if="canRefund" class="btn btn-danger" type="button" :disabled="busy" @click="refund">
                        退款
                    </button>
                    <button class="btn btn-ghost" type="button" :disabled="busy" @click="refreshSelected">
                        刷新状态
                    </button>
                </div>
            </aside>
        </div>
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
    font-size: clamp(32px, 3.6vw, 46px);
    line-height: 1.08;
}

.orders-head h1 em {
    color: var(--cobalt);
    font-style: normal;
}

.orders-summary {
    display: flex;
    align-items: baseline;
    gap: 8px;
    padding: 10px 14px;
    border: 1px solid var(--line);
    border-radius: var(--radius-md);
    background: var(--surface);
    box-shadow: var(--shadow-sm);
    color: var(--ink-3);
    font-size: 11px;
    white-space: nowrap;
}

.orders-summary .num {
    color: var(--ink);
    font-size: 28px;
    font-weight: 600;
}

.filter-tabs {
    display: flex;
    gap: 6px;
    width: fit-content;
    max-width: 100%;
    margin: 0 0 16px;
    padding: 5px;
    border: 1px solid var(--line);
    border-radius: 12px;
    background: var(--surface);
    box-shadow: var(--shadow-sm);
    overflow-x: auto;
    scrollbar-width: none;
}

.filter-tabs::-webkit-scrollbar {
    display: none;
}

.filter-tab {
    flex: 0 0 auto;
    padding: 7px 12px;
    border: 0;
    border-radius: 8px;
    background: transparent;
    color: var(--ink-2);
    font-size: 12px;
    white-space: nowrap;
    transition: background 180ms var(--ease), color 180ms var(--ease);
}

.filter-tab:hover:not(.active) {
    background: var(--cobalt-wash);
    color: var(--cobalt);
}

.filter-tab.active {
    background: var(--cobalt);
    color: #fff;
    box-shadow: 0 6px 14px -8px rgba(47, 73, 201, 0.7);
}

.ledger {
    margin-top: 0;
    overflow: hidden;
    border: 1px solid var(--line);
    border-radius: 16px;
    background: var(--surface);
    box-shadow: var(--shadow-sm);
}

.ledger-head,
.ledger-row {
    display: grid;
    grid-template-columns: 190px minmax(0, 1fr) 110px 100px 70px;
    gap: 16px;
    align-items: center;
    text-align: left;
}

.ledger-head {
    padding: 11px 18px;
    border-bottom: 1px solid var(--line);
    background: var(--surface-2);
    color: var(--ink-3);
    font-size: 11px;
}

.ledger-row {
    width: 100%;
    padding: 14px 18px;
    border: 0;
    border-bottom: 1px solid var(--line);
    background: transparent;
    color: var(--ink);
    transition: background 180ms var(--ease);
}

.ledger-row:last-child {
    border-bottom: 0;
}

.ledger-row:hover {
    background: var(--cobalt-wash);
}

.ledger-id {
    display: flex;
    flex-direction: column;
    gap: 3px;
    min-width: 0;
}

.ledger-id .serial {
    color: var(--ink-3);
    font-size: 10px;
    overflow: hidden;
    text-overflow: ellipsis;
}

.ledger-time {
    color: var(--ink-2);
    font-size: 11px;
}

.ledger-ticket {
    display: flex;
    flex-direction: column;
    gap: 3px;
    min-width: 0;
}

.ledger-ticket strong {
    font-family: var(--font-body);
    font-size: 14px;
    font-weight: 600;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
}

.ledger-ticket span {
    color: var(--ink-3);
    font-size: 11px;
}

.ledger-amount {
    font-size: 15px;
    font-weight: 500;
    color: var(--ink);
}

.ledger-open {
    color: var(--ink-3);
    font-size: 12px;
    text-align: right;
}

.ledger-row:hover .ledger-open {
    color: var(--cobalt);
}

.drawer-overlay {
    position: fixed;
    inset: 0;
    z-index: 60;
    display: flex;
    justify-content: flex-end;
    background: rgba(18, 38, 31, 0.45);
    backdrop-filter: blur(3px);
}

.drawer {
    width: min(480px, 100%);
    height: 100%;
    overflow-y: auto;
    padding: 24px 26px 30px;
    border-left: 0;
    border-radius: 18px 0 0 18px;
    background: var(--surface);
    box-shadow: -26px 0 60px -30px rgba(0, 0, 0, 0.5);
    animation: drawer-in 260ms var(--ease);
}

@keyframes drawer-in {
    from {
        transform: translateX(24px);
        opacity: 0;
    }
    to {
        transform: translateX(0);
        opacity: 1;
    }
}

.drawer-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 16px;
    padding-bottom: 14px;
    border-bottom: 1px solid var(--line);
}

.drawer-close {
    width: 34px;
    height: 34px;
    border: 1px solid var(--line);
    border-radius: 50%;
    background: transparent;
    color: var(--ink);
    font-size: 20px;
    line-height: 1;
}

.drawer-close:hover {
    background: var(--ink);
    color: var(--paper);
}

.drawer-ticket {
    padding: 20px 0 18px;
    border-bottom: 1px dashed var(--line-strong);
}

.drawer-shop {
    color: var(--ink-3);
    font-size: 11px;
}

.drawer-ticket h2 {
    margin-top: 6px;
    font-size: 28px;
    line-height: 1.2;
}

.drawer-meta {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    margin-top: 14px;
    font-family: var(--font-num);
    font-size: 24px;
}

.drawer-facts {
    display: grid;
    gap: 0;
    padding: 8px 0;
}

.drawer-facts div {
    display: flex;
    justify-content: space-between;
    gap: 20px;
    padding: 10px 0;
    border-bottom: 1px solid var(--line);
    font-size: 12px;
}

.drawer-facts span {
    color: var(--ink-3);
}

.drawer-facts strong {
    font-weight: 500;
    color: var(--ink);
}

.timeline {
    display: grid;
    gap: 0;
    margin-top: 18px;
    padding-left: 16px;
    border-left: 1px solid var(--line-strong);
}

.timeline li {
    position: relative;
    display: flex;
    justify-content: space-between;
    gap: 16px;
    padding: 8px 0;
    color: var(--ink-3);
    font-size: 12px;
}

.timeline li::before {
    content: "";
    position: absolute;
    left: -20px;
    top: 13px;
    width: 7px;
    height: 7px;
    border: 1px solid var(--line-strong);
    border-radius: 50%;
    background: var(--surface);
}

.timeline li.done {
    color: var(--ink);
}

.timeline li.done::before {
    background: var(--cobalt);
    border-color: var(--cobalt);
}

.drawer-note {
    margin-top: 16px;
    padding: 10px 12px;
    border-left: 3px solid var(--cobalt-light);
    border-radius: 0 8px 8px 0;
    background: var(--surface-2);
    color: var(--ink-2);
    font-size: 11px;
    line-height: 1.65;
}

.drawer-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 22px;
    padding-top: 16px;
    border-top: 1px solid var(--line);
}

@media (max-width: 900px) {
    .ledger-head,
    .ledger-row {
        grid-template-columns: 150px minmax(0, 1fr) 90px 90px 56px;
    }
}

@media (max-width: 700px) {
    .orders-head {
        align-items: flex-start;
        flex-direction: column;
    }

    .ledger-head {
        display: none;
    }

    .ledger-row {
        grid-template-columns: minmax(0, 1fr) auto;
        gap: 8px 12px;
        padding: 14px;
    }

    .ledger-id {
        grid-column: 1 / -1;
        grid-row: 1;
    }

    .ledger-ticket {
        grid-column: 1;
        grid-row: 2;
    }

    .ledger-row .stamp {
        grid-column: 2;
        grid-row: 2;
        justify-self: end;
    }

    .ledger-amount {
        grid-column: 2;
        grid-row: 3;
        justify-self: end;
    }

    .ledger-open {
        display: none;
    }

    .filter-tabs {
        width: 100%;
    }

    .drawer {
        padding: 18px 18px 24px;
        border-radius: 0;
    }
}
</style>

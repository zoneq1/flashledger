<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import Countdown from '../components/Countdown.vue';
import { api } from '../lib/api';
import { authState } from '../lib/auth';
import { dateTime, money, serial, toTimestamp } from '../lib/format';
import { notify } from '../lib/ui';

const route = useRoute();
const router = useRouter();
const voucher = ref(null);
const loading = ref(true);
const error = ref('');
const busy = ref(false);
const now = ref(Date.now());
const waitlist = ref(null);
const waitlistBusy = ref(false);
let clock = null;
let waitTimer = null;

const isSeckill = computed(() => Number(voucher.value?.type) === 1);
const role = computed(() => Number(authState.user?.role));
const isAdmin = computed(() => role.value === 1);
const isMerchant = computed(() => role.value === 2);
const canPurchaseRole = computed(() => role.value === 0);
const stock = computed(() => Number(voucher.value?.stock || 0));
const total = computed(() => Number(voucher.value?.total || 0));
const soldOut = computed(() => stock.value <= 0);
const ended = computed(() => {
    const end = toTimestamp(voucher.value?.endTime);
    return Number.isFinite(end) && end <= now.value;
});
const started = computed(() => {
    const begin = toTimestamp(voucher.value?.beginTime);
    return !Number.isFinite(begin) || begin <= now.value;
});
const soldPercent = computed(() => {
    if (total.value <= 0) {
        return 0;
    }
    return Math.max(0, Math.min(100, ((total.value - stock.value) / total.value) * 100));
});
const buyLabel = computed(() => {
    if (isAdmin.value) {
        return '管理员账号不可购买';
    }
    if (isMerchant.value) {
        return '商户账号不可购买';
    }
    if (soldOut.value) {
        if (isSeckill.value && canPurchaseRole.value) {
            if (waitState.value === 'WAITING') {
                return '候补排队中';
            }
            if (waitState.value === 'CONVERTED') {
                return '已候补成功';
            }
            if (waitState.value === 'EXPIRED') {
                return '候补已失效';
            }
            return '已售罄，排队候补';
        }
        return '已售罄';
    }
    if (!started.value) {
        return '未开始';
    }
    if (ended.value) {
        return '已结束';
    }
    return isSeckill.value ? '立即秒杀' : '立即下单';
});
const waitState = computed(() => waitlist.value?.state || 'NONE');
const canJoinWaitlist = computed(() => isSeckill.value && canPurchaseRole.value
    && soldOut.value && started.value && !ended.value
    && (waitState.value === 'NONE' || waitState.value === 'CANCELLED'));
const showWaitPanel = computed(() => isSeckill.value && canPurchaseRole.value
    && ['WAITING', 'CONVERTED', 'EXPIRED'].includes(waitState.value));
const canBuy = computed(() => {
    if (!canPurchaseRole.value || busy.value || waitlistBusy.value || !started.value || ended.value) {
        return false;
    }
    if (!soldOut.value) {
        return true;
    }
    return isSeckill.value && canJoinWaitlist.value;
});

async function load() {
    loading.value = true;
    error.value = '';
    try {
        voucher.value = await api.getVoucher(route.params.id);
        if (isSeckill.value && canPurchaseRole.value) {
            await loadWaitlist();
        }
    } catch (err) {
        error.value = err.message || '票面加载失败';
    } finally {
        loading.value = false;
    }
}

async function loadWaitlist() {
    try {
        waitlist.value = await api.getWaitlist(route.params.id);
        if (waitState.value === 'WAITING') {
            startWaitPolling();
        }
    } catch (err) {
        waitlist.value = null;
    }
}

function startWaitPolling() {
    stopWaitPolling();
    if (!voucher.value) {
        return;
    }
    waitTimer = window.setInterval(async () => {
        try {
            const result = await api.getWaitlist(voucher.value.id);
            waitlist.value = result;
            if (result?.state === 'CONVERTED') {
                stopWaitPolling();
                notify('候补成功，订单已生成，请尽快支付', 'success');
                if (result.orderId) {
                    router.push({ path: '/orders', query: { focus: result.orderId } });
                }
            } else if (result?.state !== 'WAITING') {
                stopWaitPolling();
            }
        } catch (err) {
            // 轮询失败保持队列状态，下一次继续查询
        }
    }, 3000);
}

function stopWaitPolling() {
    if (waitTimer) {
        window.clearInterval(waitTimer);
        waitTimer = null;
    }
}

async function joinWaitlist() {
    if (!canJoinWaitlist.value) {
        return;
    }
    waitlistBusy.value = true;
    try {
        waitlist.value = await api.joinWaitlist(voucher.value.id);
        if (waitState.value === 'CONVERTED' && waitlist.value?.orderId) {
            notify('候补成功，订单已生成，请尽快支付', 'success');
            router.push({ path: '/orders', query: { focus: waitlist.value.orderId } });
            return;
        }
        notify('已加入候补队列，有订单释放时按先后自动递补', 'success');
        if (waitState.value === 'WAITING') {
            startWaitPolling();
        }
    } catch (err) {
        notify(err.message || '加入候补失败', 'error');
    } finally {
        waitlistBusy.value = false;
    }
}

async function leaveWaitlist() {
    waitlistBusy.value = true;
    try {
        waitlist.value = await api.leaveWaitlist(voucher.value.id);
        stopWaitPolling();
        notify('已退出候补队列', 'success');
    } catch (err) {
        notify(err.message || '退出候补失败', 'error');
    } finally {
        waitlistBusy.value = false;
    }
}

async function buy() {
    if (!canBuy.value) {
        return;
    }
    if (soldOut.value) {
        await joinWaitlist();
        return;
    }
    busy.value = true;
    try {
        if (isSeckill.value) {
            const result = await api.seckill(voucher.value.id);
            notify(result.duplicated ? '该券每人限购一单，正在带你去查看订单' : '已锁单，正在落库', 'success');
            router.push({ path: '/orders', query: { focus: result.orderId } });
        } else {
            const order = await api.createOrder(voucher.value.id);
            notify('订单已创建，去收银台完成支付', 'success');
            router.push({ path: '/orders', query: { focus: order.orderId } });
        }
    } catch (err) {
        if (isSeckill.value && err?.code === 40902) {
            // 库存刚被抢空：重新拉取实时库存并切到候补态
            try {
                voucher.value = await api.getVoucher(voucher.value.id);
                await loadWaitlist();
            } catch (reloadErr) {
                // 刷新失败保留当前票面，用户可再次操作
            }
        }
        notify(err.message || '下单失败', 'error');
    } finally {
        busy.value = false;
    }
}

onMounted(() => {
    load();
    clock = window.setInterval(() => {
        now.value = Date.now();
    }, 1000);
});

onUnmounted(() => {
    if (clock) {
        window.clearInterval(clock);
    }
    stopWaitPolling();
});
</script>

<template>
    <div class="voucher-page">
        <button class="crumb" type="button" @click="router.push('/home')">← 回到清算台</button>

        <div v-if="loading" class="skeleton-stack">
            <div v-for="index in 3" :key="index" class="skeleton"></div>
        </div>

        <section v-else-if="error" class="error-box">
            <span class="kicker">TICKET ERROR</span>
            <h2>这张票没有找到</h2>
            <p>{{ error }}</p>
            <button class="btn" type="button" @click="router.push('/home')">返回首页</button>
        </section>

        <div v-else class="voucher-grid">
            <article class="sheet">
                <header class="sheet-head">
                    <div>
                        <p class="kicker">{{ isSeckill ? 'LIMITED RELEASE / 秒杀票' : 'OPEN STOCK / 普通票' }}</p>
                        <p class="sheet-shop">{{ voucher.shopName }}</p>
                    </div>
                    <div class="sheet-serial">
                        <span class="serial">NO. {{ serial(voucher.id) }}</span>
                        <span class="sheet-stamp">{{ isSeckill ? '限时' : '在售' }}</span>
                    </div>
                </header>

                <div class="sheet-title">
                    <h1>{{ voucher.title }}</h1>
                    <p>{{ voucher.subtitle }}</p>
                </div>

                <div class="sheet-body">
                    <div class="sheet-spec">
                        <span class="kicker">SPEC / 票面</span>
                        <dl>
                            <div>
                                <dt>铺位</dt>
                                <dd>{{ voucher.shopName }}</dd>
                            </div>
                            <div>
                                <dt>类型</dt>
                                <dd>{{ isSeckill ? '限时秒杀' : '普通售卖' }}</dd>
                            </div>
                            <div>
                                <dt>开售</dt>
                                <dd class="num">{{ dateTime(voucher.beginTime) }}</dd>
                            </div>
                            <div>
                                <dt>截止</dt>
                                <dd class="num">{{ dateTime(voucher.endTime) }}</dd>
                            </div>
                        </dl>
                    </div>

                    <div class="sheet-stock">
                        <span class="kicker">STOCK / 库存</span>
                        <div class="stock-read">
                            <strong class="num">{{ voucher.stock }}</strong>
                            <span class="num">/ {{ voucher.total }}</span>
                        </div>
                        <span class="meter meter-fat" aria-hidden="true">
                            <i :style="{ width: `${soldPercent}%` }"></i>
                        </span>
                        <p>已售 {{ voucher.sold }} 张，剩余 {{ voucher.stock }} 张</p>
                    </div>
                </div>

                <div class="sheet-note">
                    <span class="kicker">NOTICE</span>
                    <p>
                        {{ isSeckill
                            ? '秒杀锁单后进入异步落库；超时未支付会自动取消并回补库存。'
                            : '普通票按库存直接下单；未支付订单同样会在超时后取消。' }}
                        演示环境不会产生真实扣款。
                    </p>
                </div>
            </article>

            <aside class="counter">
                <div class="counter-head">
                    <span class="kicker">CHECKOUT / 收银</span>
                    <span class="counter-tag">{{ voucher.tag || '在售' }}</span>
                </div>

                <div class="price-block">
                    <div class="price-line">
                        <span class="currency">¥</span>
                        <strong>{{ money(voucher.price) }}</strong>
                    </div>
                    <span class="original">门市价 ¥{{ money(voucher.originalPrice) }}</span>
                    <span class="save-note">立省 ¥{{ money(Number(voucher.originalPrice) - Number(voucher.price)) }}</span>
                </div>

                <div class="counter-rule"></div>

                <dl class="counter-facts">
                    <div>
                        <dt>剩余</dt>
                        <dd class="num">{{ voucher.stock }} 张</dd>
                    </div>
                    <div>
                        <dt>已售</dt>
                        <dd class="num">{{ voucher.sold }} 张</dd>
                    </div>
                    <div v-if="isSeckill && voucher.endTime">
                        <dt>倒计时</dt>
                        <dd><Countdown :end-time="voucher.endTime" /></dd>
                    </div>
                </dl>

                <button class="btn btn-primary btn-block buy-btn" type="button" :disabled="!canBuy" @click="buy">
                    {{ busy || waitlistBusy ? '处理中…' : buyLabel }}
                </button>

                <div v-if="showWaitPanel && waitState === 'WAITING'" class="waitlist-panel">
                    <p><strong>候补排队中</strong> 第 {{ waitlist.position }} 位 · 共 {{ waitlist.waitingCount }} 人等待</p>
                    <button class="btn" type="button" :disabled="waitlistBusy" @click="leaveWaitlist">退出候补</button>
                </div>
                <div v-else-if="showWaitPanel && waitState === 'CONVERTED'" class="waitlist-panel">
                    <p><strong>已候补成功</strong> 系统已为你生成订单，请尽快支付。</p>
                    <button class="btn btn-primary" type="button" @click="router.push({ path: '/orders', query: { focus: waitlist.orderId } })">前往订单</button>
                </div>
                <div v-else-if="showWaitPanel && waitState === 'EXPIRED'" class="waitlist-panel">
                    <p>候补已失效，活动已结束。</p>
                </div>

                <p v-if="isAdmin" class="buy-hint">管理员账号仅用于平台运营，不能购买任何券。</p>
                <p v-else-if="isMerchant" class="buy-hint">商户账号仅用于管理本店券，不能购买任何券。</p>
                <p v-else-if="soldOut" class="buy-hint">{{ isSeckill && canPurchaseRole ? '库存已归零，可加入候补队列；有订单释放时按先后自动递补。' : '库存已归零，等活动补票或换一张。' }}</p>
                <p v-else-if="!started" class="buy-hint">还没到开售时间，先收好这张票面。</p>
                <p v-else-if="ended" class="buy-hint">本场已结束，看看其他在售票。</p>
                <p v-else class="buy-hint">
                    {{ isSeckill ? '提交后先占库存，再由 MQ 异步落库。' : '提交后立即生成待支付订单。' }}
                </p>

                <div class="counter-foot">
                    <span>ORDER → PAY → VERIFY</span>
                    <span class="num">FL-{{ serial(voucher.id) }}</span>
                </div>
            </aside>
        </div>
    </div>
</template>

<style scoped>
.voucher-page {
    animation: page-in 380ms var(--ease);
}

.crumb {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    margin-bottom: 20px;
    padding: 5px 11px;
    border: 1px solid var(--line);
    border-radius: var(--radius-pill);
    background: var(--surface);
    color: var(--ink-2);
    font-size: 12px;
    transition: color 180ms var(--ease), border-color 180ms var(--ease);
}

.crumb:hover {
    border-color: var(--cobalt);
    color: var(--cobalt);
}

.voucher-grid {
    display: grid;
    grid-template-columns: minmax(0, 1.36fr) minmax(320px, 0.64fr);
    gap: clamp(24px, 3.4vw, 44px);
    align-items: start;
}

.sheet {
    position: relative;
    overflow: hidden;
    border: 1px solid var(--line);
    border-radius: var(--radius-lg);
    background: var(--surface);
    box-shadow: var(--shadow-md);
}

.sheet::before {
    content: "";
    position: absolute;
    top: 0;
    bottom: 0;
    right: 0;
    width: 8px;
    background: repeating-linear-gradient(180deg, var(--ink) 0 1px, transparent 1px 9px);
    opacity: 0.16;
}

.sheet-head {
    display: flex;
    justify-content: space-between;
    gap: 20px;
    padding: 22px 28px 16px;
    border-bottom: 1px dashed var(--line-strong);
}

.sheet-shop {
    margin-top: 7px;
    font-family: var(--font-display);
    font-size: 18px;
}

.sheet-serial {
    display: flex;
    flex-direction: column;
    align-items: flex-end;
    gap: 8px;
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.06em;
}

.sheet-stamp {
    padding: 3px 8px;
    border: 1px solid var(--stamp);
    border-radius: 6px;
    color: var(--stamp);
    font-family: var(--font-num);
    font-size: 10px;
    letter-spacing: 0.08em;
    transform: rotate(-3deg);
}

.sheet-title {
    padding: clamp(26px, 3.4vw, 42px) 28px 28px;
    border-bottom: 1px dashed var(--line);
}

.sheet-title h1 {
    font-size: clamp(36px, 4.6vw, 60px);
    line-height: 1.06;
    max-width: 16ch;
}

.sheet-title p {
    margin-top: 12px;
    max-width: 48ch;
    color: var(--ink-2);
    font-size: 14px;
    line-height: 1.75;
}

.sheet-body {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(210px, 0.72fr);
    gap: 28px;
    padding: 26px 28px;
}

.sheet-spec dl {
    display: grid;
    gap: 0;
    margin-top: 10px;
}

.sheet-spec dl div {
    display: grid;
    grid-template-columns: 70px minmax(0, 1fr);
    gap: 12px;
    padding: 9px 0;
    border-bottom: 1px solid var(--line);
}

.sheet-spec dt {
    color: var(--ink-3);
    font-size: 11px;
}

.sheet-spec dd {
    color: var(--ink);
    font-size: 12px;
}

.sheet-stock {
    padding-left: 24px;
    border-left: 1px dashed var(--line-strong);
}

.stock-read {
    display: flex;
    align-items: baseline;
    gap: 4px;
    margin-top: 12px;
    color: var(--ink);
}

.stock-read strong {
    font-size: 54px;
    font-weight: 400;
    line-height: 1;
}

.stock-read span {
    color: var(--ink-3);
    font-size: 14px;
}

.sheet-stock p {
    margin-top: 10px;
    color: var(--ink-3);
    font-size: 11px;
}

.sheet-note {
    padding: 18px 28px 22px;
    border-top: 1px solid var(--line);
    background: var(--surface-2);
}

.sheet-note p {
    margin-top: 6px;
    max-width: 62ch;
    color: var(--ink-2);
    font-size: 12px;
    line-height: 1.75;
}

.counter {
    position: sticky;
    top: 86px;
    overflow: hidden;
    padding: 20px 24px 22px;
    border: 1px solid var(--line);
    border-top: 3px solid var(--cobalt);
    border-radius: var(--radius-lg);
    background: var(--surface);
    box-shadow: var(--shadow-md);
}

.counter-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
    padding-bottom: 12px;
    border-bottom: 1px solid var(--line);
}

.counter-tag {
    padding: 2px 8px;
    border-radius: var(--radius-pill);
    background: var(--cobalt-wash);
    color: var(--cobalt);
    font-size: 10px;
    letter-spacing: 0.02em;
}

.price-block {
    padding: 18px 0 18px;
}

.price-line {
    display: flex;
    align-items: baseline;
    gap: 3px;
    color: var(--cobalt);
}

.price-line .currency {
    font-family: var(--font-num);
    font-size: 18px;
}

.price-line strong {
    font-family: var(--font-num);
    font-size: 56px;
    font-weight: 500;
    line-height: 1;
    letter-spacing: -0.03em;
}

.original {
    color: var(--ink-3);
    font-size: 12px;
    text-decoration: line-through;
}

.save-note {
    margin-left: 10px;
    padding: 2px 7px;
    border-radius: var(--radius-pill);
    background: var(--stamp-wash);
    color: var(--stamp);
    font-size: 11px;
}

.counter-rule {
    height: 1px;
    background: var(--line);
}

.counter-facts {
    display: grid;
    gap: 0;
    padding: 8px 0;
}

.counter-facts div {
    display: flex;
    justify-content: space-between;
    align-items: baseline;
    padding: 9px 0;
    border-bottom: 1px solid var(--line);
}

.counter-facts dt {
    color: var(--ink-3);
    font-size: 11px;
}

.counter-facts dd {
    font-size: 13px;
}

.buy-btn {
    min-height: 50px;
    margin-top: 18px;
    border-radius: 10px;
    font-size: 14px;
    letter-spacing: 0.02em;
}

.buy-hint {
    margin-top: 10px;
    color: var(--ink-3);
    font-size: 11px;
    line-height: 1.65;
}

.waitlist-panel {
    display: flex;
    flex-direction: column;
    gap: 10px;
    margin-top: 14px;
    padding: 12px 13px;
    border: 1px dashed var(--line-strong);
    border-radius: 10px;
    background: var(--surface-2);
}

.waitlist-panel p {
    margin: 0;
    color: var(--ink-2);
    font-size: 12px;
    line-height: 1.6;
}

.counter-foot {
    display: flex;
    justify-content: space-between;
    gap: 12px;
    margin-top: 22px;
    padding-top: 12px;
    border-top: 1px solid var(--line);
    color: var(--ink-3);
    font-size: 9px;
    letter-spacing: 0.06em;
}

@media (max-width: 1020px) {
    .voucher-grid {
        grid-template-columns: 1fr;
    }

    .counter {
        position: static;
        max-width: 620px;
    }
}

@media (max-width: 640px) {
    .sheet-head {
        padding: 18px 18px 14px;
    }

    .sheet-title {
        padding: 24px 18px 22px;
    }

    .sheet-title h1 {
        font-size: clamp(32px, 10vw, 46px);
    }

    .sheet-body {
        grid-template-columns: 1fr;
        padding: 18px;
    }

    .sheet-stock {
        padding-left: 0;
        padding-top: 18px;
        border-left: 0;
        border-top: 1px dashed var(--line-strong);
    }

    .stock-read strong {
        font-size: 44px;
    }

    .sheet-note {
        padding: 16px 18px 20px;
    }

    .counter {
        padding: 18px;
        max-width: none;
    }

    .price-line strong {
        font-size: 46px;
    }

    .counter-foot {
        flex-direction: column;
        gap: 4px;
    }
}
</style>

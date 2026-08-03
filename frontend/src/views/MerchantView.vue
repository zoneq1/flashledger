<script setup>
import { computed, onMounted, ref, watch } from 'vue';
import { api } from '../lib/api';
import { authState } from '../lib/auth';
import { amount } from '../lib/format';
import { askConfirm, notify } from '../lib/ui';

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

function percent(value) {
    return `${(Number(value || 0) * 100).toFixed(2)}%`;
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
const flowRevoking = ref(null);

const totalPages = computed(() => Math.max(1, Math.ceil(Number(total.value || 0) / size)));
const shopName = computed(() => {
    if (!shopId.value) {
        return '未绑定店铺';
    }
    const hit = shops.value.find((shop) => String(shop.id) === String(shopId.value));
    return hit?.name || `商户 #${shopId.value}`;
});

let requestSeq = 0;

const merchantVouchers = ref([]);
const voucherLoading = ref(false);
const voucherBusy = ref(false);
const createBusy = ref(false);
const voucherError = ref('');
const voucherForbidden = ref(false);
const voucherForm = ref(emptyVoucherForm());
const editingVoucherId = ref(null);
const editBusy = ref(false);
const editForm = ref(emptyEditForm());

const diffVoucherId = ref('');
const diffData = ref(null);
const diffLoading = ref(false);
const diffError = ref('');
const diffForbidden = ref(false);
const diffNotFound = ref(false);

const wallet = ref(null);
const walletLoading = ref(false);
const walletError = ref('');
const walletForbidden = ref(false);
const withdrawAmount = ref('');
const withdrawBusy = ref(false);
const ledger = ref([]);
const ledgerTotal = ref(0);
const ledgerLoading = ref(false);
const withdrawals = ref([]);
const withdrawalsLoading = ref(false);

function emptyVoucherForm() {
    return {
        title: '',
        subTitle: '',
        rules: '',
        payValue: '',
        actualValue: '',
        type: '1',
        stock: '',
        beginTime: '',
        endTime: ''
    };
}

function voucherStatusLabel(value) {
    const map = { 0: '冻结', 1: '上架', 2: '下架', 3: '过期' };
    return map[Number(value)] || `状态 ${value}`;
}

function emptyEditForm() {
    return {
        id: null,
        title: '',
        subTitle: '',
        rules: '',
        payValue: '',
        actualValue: '',
        beginTime: '',
        endTime: ''
    };
}

function toIsoTime(value) {
    return value && value.length === 16 ? `${value}:00` : value;
}

function toInputTime(value) {
    return value ? String(value).slice(0, 16).replace(' ', 'T') : '';
}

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

async function revokeFlow(item) {
    const ok = await askConfirm({
        title: '撤销核销',
        message: `确认撤销订单 #${item.orderId} 的核销？订单将退回已支付；若所属日结已确认则不允许撤销。`,
        confirmText: '确认撤销',
        tone: 'danger'
    });
    if (!ok) {
        return;
    }
    flowRevoking.value = item.orderId;
    try {
        await api.revokeVerify(item.orderId);
        notify('已撤销核销', 'success');
        await Promise.all([loadDaily(), loadFlow()]);
    } catch (err) {
        notify(err.message || '撤销核销失败', 'error');
    } finally {
        flowRevoking.value = null;
    }
}

watch(status, () => {
    page.value = 1;
    loadFlow();
});

async function loadVouchers() {
    voucherError.value = '';
    voucherForbidden.value = false;
    if (!shopId.value) {
        merchantVouchers.value = [];
        return;
    }
    voucherLoading.value = true;
    try {
        merchantVouchers.value = (await api.getMerchantVouchers()) || [];
    } catch (err) {
        merchantVouchers.value = [];
        if (err.code === 40300) {
            voucherForbidden.value = true;
        } else {
            voucherError.value = err.message || '券列表加载失败';
        }
    } finally {
        voucherLoading.value = false;
    }
}

async function createVoucher() {
    voucherError.value = '';
    voucherForbidden.value = false;
    if (!shopId.value) {
        voucherError.value = '当前账号未绑定店铺';
        return;
    }
    const form = voucherForm.value;
    if (!form.title.trim() || !form.beginTime || !form.endTime) {
        voucherError.value = '请填写标题与活动时间';
        return;
    }
    if (!(Number(form.stock) > 0)) {
        voucherError.value = '库存必须大于 0';
        return;
    }
    createBusy.value = true;
    try {
        await api.createMerchantVoucher({
            shopId: Number(shopId.value),
            title: form.title.trim(),
            subTitle: form.subTitle.trim(),
            rules: form.rules.trim(),
            payValue: Number(form.payValue),
            actualValue: Number(form.actualValue),
            type: Number(form.type),
            stock: Number(form.stock),
            beginTime: toIsoTime(form.beginTime),
            endTime: toIsoTime(form.endTime)
        });
        voucherForm.value = emptyVoucherForm();
        notify('券已创建（下架状态），发布后上架', 'success');
        await loadVouchers();
    } catch (err) {
        if (err.code === 40300) {
            voucherForbidden.value = true;
        } else {
            voucherError.value = err.message || '创建券失败';
        }
    } finally {
        createBusy.value = false;
    }
}

async function togglePublish(voucher) {
    const action = Number(voucher.status) === 1 ? 'UNPUBLISH' : 'PUBLISH';
    const ok = await askConfirm({
        title: action === 'PUBLISH' ? '发布券' : '下架券',
        message: action === 'PUBLISH'
            ? `发布后券「${voucher.title}」将对用户可见并开始售卖。`
            : `下架后券「${voucher.title}」不再出现在用户券列表，已有订单不受影响。`,
        confirmText: action === 'PUBLISH' ? '发布' : '下架'
    });
    if (!ok) {
        return;
    }
    voucherError.value = '';
    voucherForbidden.value = false;
    voucherBusy.value = true;
    try {
        await api.publishMerchantVoucher(voucher.id, action);
        notify(action === 'PUBLISH' ? '券已发布' : '券已下架', 'success');
        await loadVouchers();
    } catch (err) {
        if (err.code === 40300) {
            voucherForbidden.value = true;
        } else {
            voucherError.value = err.message || '操作失败';
        }
    } finally {
        voucherBusy.value = false;
    }
}

function startEdit(voucher) {
    if (Number(voucher.status) !== 2 && Number(voucher.status) !== 3) {
        voucherError.value = '仅下架或过期状态的券可编辑';
        return;
    }
    voucherError.value = '';
    editingVoucherId.value = voucher.id;
    editForm.value = {
        id: voucher.id,
        title: voucher.title || '',
        subTitle: voucher.subTitle || '',
        rules: voucher.rules || '',
        payValue: voucher.payValue ?? '',
        actualValue: voucher.actualValue ?? '',
        beginTime: toInputTime(voucher.beginTime),
        endTime: toInputTime(voucher.endTime)
    };
}

function cancelEdit() {
    editingVoucherId.value = null;
}

async function saveEdit() {
    const form = editForm.value;
    voucherError.value = '';
    voucherForbidden.value = false;
    if (!form.title || !form.title.trim() || !form.beginTime || !form.endTime) {
        voucherError.value = '请填写标题与活动时间';
        return;
    }
    editBusy.value = true;
    try {
        await api.updateMerchantVoucher(form.id, {
            title: form.title.trim(),
            subTitle: (form.subTitle || '').trim(),
            rules: (form.rules || '').trim(),
            payValue: Number(form.payValue),
            actualValue: Number(form.actualValue),
            beginTime: toIsoTime(form.beginTime),
            endTime: toIsoTime(form.endTime)
        });
        editingVoucherId.value = null;
        notify('券信息已更新', 'success');
        await loadVouchers();
    } catch (err) {
        if (err.code === 40300) {
            voucherForbidden.value = true;
        } else {
            voucherError.value = err.message || '修改券信息失败';
        }
    } finally {
        editBusy.value = false;
    }
}

async function fetchDiff() {
    diffError.value = '';
    diffForbidden.value = false;
    diffNotFound.value = false;
    diffData.value = null;
    const voucherId = String(diffVoucherId.value).trim();
    if (!/^\d+$/.test(voucherId)) {
        diffError.value = '请输入数字券 ID';
        return;
    }
    diffLoading.value = true;
    try {
        diffData.value = await api.getMerchantReconcileDiff(voucherId);
    } catch (err) {
        if (err.code === 40400) {
            diffNotFound.value = true;
        } else if (err.code === 40300) {
            diffForbidden.value = true;
        } else {
            diffError.value = err.message || '查询差异失败';
        }
    } finally {
        diffLoading.value = false;
    }
}

function withdrawalStatusLabel(value) {
    const map = { 0: '待审核', 1: '已打款', 2: '已驳回' };
    return map[Number(value)] || `状态 ${value}`;
}

function ledgerBizLabel(value) {
    const map = { SETTLEMENT: '日结入账', WITHDRAWAL_PAID: '提现打款' };
    return map[value] || value;
}

async function loadWallet() {
    walletError.value = '';
    walletForbidden.value = false;
    walletLoading.value = true;
    try {
        wallet.value = await api.getWallet();
    } catch (err) {
        wallet.value = null;
        if (err.code === 40300) {
            walletForbidden.value = true;
        } else {
            walletError.value = err.message || '钱包加载失败';
        }
    } finally {
        walletLoading.value = false;
    }
}

async function loadLedger() {
    ledgerLoading.value = true;
    try {
        const data = await api.getWalletLedger(1, 20);
        ledger.value = data?.records || [];
        ledgerTotal.value = Number(data?.total || 0);
    } catch (err) {
        ledger.value = [];
        ledgerTotal.value = 0;
        if (err.code === 40300) {
            walletForbidden.value = true;
        } else {
            walletError.value = err.message || '资金流水加载失败';
        }
    } finally {
        ledgerLoading.value = false;
    }
}

async function loadWithdrawals() {
    withdrawalsLoading.value = true;
    try {
        const data = await api.getMerchantWithdrawals('ALL', 1, 20);
        withdrawals.value = data?.records || [];
    } catch (err) {
        withdrawals.value = [];
        if (err.code === 40300) {
            walletForbidden.value = true;
        } else {
            walletError.value = err.message || '提现记录加载失败';
        }
    } finally {
        withdrawalsLoading.value = false;
    }
}

async function submitWithdraw() {
    walletError.value = '';
    walletForbidden.value = false;
    const raw = String(withdrawAmount.value ?? '').trim();
    if (!/^\d+(\.\d{1,2})?$/.test(raw) || Number(raw) <= 0) {
        walletError.value = '提现金额必须大于 0 且最多两位小数';
        return;
    }
    const amountValue = Number(raw);
    if (wallet.value && amountValue > Number(wallet.value.availableBalance || 0)) {
        walletError.value = '可用余额不足';
        return;
    }
    const ok = await askConfirm({
        title: '申请提现',
        message: `将从可用余额中提现 ¥ ${amountValue.toFixed(2)}，提交后由管理员审核。`,
        confirmText: '申请提现'
    });
    if (!ok) {
        return;
    }
    withdrawBusy.value = true;
    try {
        await api.withdraw(amountValue);
        withdrawAmount.value = '';
        notify('提现申请已提交，等待管理员审核', 'success');
        await Promise.all([loadWallet(), loadWithdrawals(), loadLedger()]);
    } catch (err) {
        if (err.code === 40300) {
            walletForbidden.value = true;
        } else {
            walletError.value = err.message || '提现申请失败';
        }
    } finally {
        withdrawBusy.value = false;
    }
}

onMounted(async () => {
    try {
        shops.value = (await api.listShops()) || [];
    } catch {
        shops.value = [];
    }
    query();
    loadVouchers();
    loadWallet();
    loadLedger();
    loadWithdrawals();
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
                    商户可查看本店铺的日结、流水、券与对账差异，并可创建、上下架本店券；
                    日结单确认与手动触发对账仍由管理员完成。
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
                <div class="daily-grid daily-grid-commission">
                    <span>佣金率<strong class="num">{{ percent(daily.commissionRate) }}</strong></span>
                    <span>平台服务费<strong class="num">¥ {{ amount(daily.platformFee) }}</strong></span>
                    <span>商户应结<strong class="num">¥ {{ amount(daily.merchantAmount) }}</strong></span>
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
                    <span>操作</span>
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
                        <span>
                            <button v-if="Number(item.status) === 3" class="btn btn-quiet btn-small"
                                    type="button" :disabled="flowRevoking === item.orderId"
                                    @click="revokeFlow(item)">
                                {{ flowRevoking === item.orderId ? '撤销中…' : '撤销核销' }}
                            </button>
                            <span v-else>—</span>
                        </span>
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

        <section class="merchant-panel">
            <header class="panel-head">
                <div>
                    <h2>钱包与提现</h2>
                    <span class="kicker">MERCHANT WALLET</span>
                </div>
                <code>GET /api/v1/merchant/wallet</code>
            </header>

            <p v-if="walletError" class="merchant-error" role="alert">{{ walletError }}</p>
            <p v-else-if="walletForbidden" class="merchant-hint">当前账号无权访问商户钱包，或商户账号已停用。</p>
            <p v-else-if="walletLoading && !wallet" class="merchant-hint">加载中…</p>

            <div v-if="wallet" class="daily-card">
                <div class="daily-meta">
                    <span>{{ wallet.shopName }} · #{{ wallet.shopId }}</span>
                    <span class="stamp stamp-pending">商户钱包</span>
                </div>
                <div class="daily-grid">
                    <span>可用余额<strong class="num">¥ {{ amount(wallet.availableBalance) }}</strong></span>
                    <span>冻结金额<strong class="num">¥ {{ amount(wallet.frozenBalance) }}</strong></span>
                    <span>累计已打款<strong class="num">¥ {{ amount(wallet.totalWithdrawn) }}</strong></span>
                    <span>账户总额<strong class="num">¥ {{ amount(wallet.totalBalance) }}</strong></span>
                </div>
                <p class="merchant-hint">日结单确认后商户应结自动入账；草稿日结不计入余额。</p>
            </div>

            <form class="merchant-filter" @submit.prevent="submitWithdraw">
                <label>
                    <span>提现金额</span>
                    <input v-model="withdrawAmount" type="text" inputmode="decimal" placeholder="例如 100.00">
                </label>
                <button class="btn btn-primary btn-small" type="submit" :disabled="withdrawBusy || walletLoading">
                    {{ withdrawBusy ? '提交中…' : '申请提现' }}
                </button>
                <button class="btn btn-quiet btn-small" type="button" :disabled="walletLoading" @click="loadWallet">
                    刷新余额
                </button>
            </form>

            <div class="flow-table wallet-table">
                <div class="flow-row flow-head">
                    <span>申请时间</span>
                    <span>金额</span>
                    <span>状态</span>
                    <span>审核时间 / 驳回原因</span>
                </div>
                <div v-if="withdrawalsLoading" class="flow-row flow-empty">加载中…</div>
                <div v-else-if="!withdrawals.length" class="flow-row flow-empty">暂无提现记录</div>
                <template v-else>
                    <div v-for="item in withdrawals" :key="item.id" class="flow-row">
                        <span class="num">{{ item.applyTime || '—' }}</span>
                        <span class="num">¥ {{ amount(item.amount) }}</span>
                        <span class="stamp" :class="Number(item.status) === 1 ? 'stamp-used' : 'stamp-pending'">
                            {{ withdrawalStatusLabel(item.status) }}
                        </span>
                        <span class="num">{{ item.auditTime || '—' }} / {{ item.rejectReason || '—' }}</span>
                    </div>
                </template>
            </div>

            <div class="flow-table wallet-table">
                <div class="flow-row flow-head">
                    <span>时间</span>
                    <span>类型</span>
                    <span>金额</span>
                    <span>变动后总额 / 说明</span>
                </div>
                <div v-if="ledgerLoading" class="flow-row flow-empty">加载中…</div>
                <div v-else-if="!ledger.length" class="flow-row flow-empty">暂无资金流水</div>
                <template v-else>
                    <div v-for="item in ledger" :key="item.id" class="flow-row">
                        <span class="num">{{ item.createTime || '—' }}</span>
                        <span>{{ ledgerBizLabel(item.bizType) }}</span>
                        <span class="num">¥ {{ amount(item.amount) }}</span>
                        <span class="num">¥ {{ amount(item.balanceAfter) }} / {{ item.remark || '—' }}</span>
                    </div>
                </template>
            </div>
            <div class="flow-foot">
                <code>GET /api/v1/merchant/wallet/ledger · POST /api/v1/merchant/withdrawal</code>
                <button class="btn btn-quiet btn-small" type="button" :disabled="withdrawalsLoading || ledgerLoading"
                        @click="loadLedger(); loadWithdrawals()">
                    {{ withdrawalsLoading || ledgerLoading ? '刷新中…' : '刷新记录' }}
                </button>
            </div>
        </section>

        <section class="merchant-panel">
            <header class="panel-head">
                <div>
                    <h2>券管理</h2>
                    <span class="kicker">VOUCHER MANAGEMENT</span>
                </div>
                <code>POST /api/v1/merchant/voucher</code>
            </header>

            <p class="merchant-hint">
                为本店创建券并控制上架与下架；新券默认为下架状态，库存一次性写入。
                仅下架或过期状态的券可修改标题、副标题、规则、金额与活动时间，库存、类型与店铺不可修改；过期券修改时间后可重新上架。
            </p>

            <form class="merchant-filter" @submit.prevent="createVoucher">
                <label>
                    <span>标题</span>
                    <input v-model="voucherForm.title" type="text" placeholder="例如 本店秒杀券">
                </label>
                <label>
                    <span>类型</span>
                    <select v-model="voucherForm.type">
                        <option value="1">秒杀券</option>
                        <option value="0">普通券</option>
                    </select>
                </label>
                <label>
                    <span>库存</span>
                    <input v-model="voucherForm.stock" type="number" min="1" placeholder="100">
                </label>
                <label>
                    <span>支付金额</span>
                    <input v-model="voucherForm.payValue" type="number" step="0.01" min="0.01" placeholder="9.90">
                </label>
                <label>
                    <span>抵扣金额</span>
                    <input v-model="voucherForm.actualValue" type="number" step="0.01" min="0.01" placeholder="20.00">
                </label>
                <label>
                    <span>开始时间</span>
                    <input v-model="voucherForm.beginTime" type="datetime-local">
                </label>
                <label>
                    <span>结束时间</span>
                    <input v-model="voucherForm.endTime" type="datetime-local">
                </label>
                <label>
                    <span>副标题</span>
                    <input v-model="voucherForm.subTitle" type="text" placeholder="选填">
                </label>
                <label>
                    <span>使用规则</span>
                    <input v-model="voucherForm.rules" type="text" placeholder="选填">
                </label>
                <button class="btn btn-primary btn-small" type="submit" :disabled="createBusy">
                    {{ createBusy ? '创建中…' : '创建券' }}
                </button>
            </form>

            <form v-if="editingVoucherId" class="merchant-filter" @submit.prevent="saveEdit">
                <label>
                    <span>编辑标题</span>
                    <input v-model="editForm.title" type="text">
                </label>
                <label>
                    <span>副标题</span>
                    <input v-model="editForm.subTitle" type="text" placeholder="选填">
                </label>
                <label>
                    <span>使用规则</span>
                    <input v-model="editForm.rules" type="text" placeholder="选填">
                </label>
                <label>
                    <span>支付金额</span>
                    <input v-model="editForm.payValue" type="number" step="0.01" min="0.01">
                </label>
                <label>
                    <span>抵扣金额</span>
                    <input v-model="editForm.actualValue" type="number" step="0.01" min="0.01">
                </label>
                <label>
                    <span>开始时间</span>
                    <input v-model="editForm.beginTime" type="datetime-local">
                </label>
                <label>
                    <span>结束时间</span>
                    <input v-model="editForm.endTime" type="datetime-local">
                </label>
                <button class="btn btn-primary btn-small" type="submit" :disabled="editBusy">
                    {{ editBusy ? '保存中…' : '保存修改' }}
                </button>
                <button class="btn btn-quiet btn-small" type="button" :disabled="editBusy" @click="cancelEdit">取消</button>
            </form>

            <p v-if="voucherError" class="merchant-error" role="alert">{{ voucherError }}</p>
            <p v-else-if="voucherForbidden" class="merchant-hint">当前账号无权管理本店券，或商户账号已停用。</p>

            <div class="voucher-table">
                <div class="voucher-row voucher-head-row">
                    <span>券 / 状态</span>
                    <span>库存 / 已售</span>
                    <span>时间窗</span>
                    <span>操作</span>
                </div>
                <div v-if="voucherLoading" class="voucher-row voucher-empty">加载中…</div>
                <div v-else-if="!merchantVouchers.length" class="voucher-row voucher-empty">本店暂无券</div>
                <template v-else>
                    <div v-for="voucher in merchantVouchers" :key="voucher.id" class="voucher-row">
                        <span class="voucher-name">
                            <strong>{{ voucher.title }}</strong>
                            <small>
                                #{{ voucher.id }} · {{ Number(voucher.type) === 1 ? '秒杀券' : '普通券' }}
                                · {{ voucherStatusLabel(voucher.status) }}
                            </small>
                        </span>
                        <span class="num">{{ voucher.stock }} / {{ voucher.sold }}（共 {{ voucher.total }}）</span>
                        <span class="num voucher-time">{{ voucher.beginTime }}<br>{{ voucher.endTime }}</span>
                        <span class="voucher-actions">
                            <button
                                class="btn btn-quiet btn-small"
                                type="button"
                                :disabled="editBusy || (Number(voucher.status) !== 2 && Number(voucher.status) !== 3)"
                                @click="startEdit(voucher)"
                            >
                                编辑
                            </button>
                            <button
                                class="btn btn-quiet btn-small"
                                type="button"
                                :disabled="voucherBusy"
                                @click="togglePublish(voucher)"
                            >
                                {{ Number(voucher.status) === 1 ? '下架' : '上架' }}
                            </button>
                        </span>
                    </div>
                </template>
            </div>

            <div class="flow-foot">
                <code>GET /api/v1/merchant/voucher/list</code>
                <button class="btn btn-quiet btn-small" type="button" :disabled="voucherLoading" @click="loadVouchers">
                    {{ voucherLoading ? '刷新中…' : '刷新列表' }}
                </button>
            </div>
        </section>

        <section class="merchant-panel">
            <header class="panel-head">
                <div>
                    <h2>对账差异</h2>
                    <span class="kicker">RECONCILE DIFF</span>
                </div>
                <code>GET /api/v1/merchant/reconcile/diff</code>
            </header>

            <p class="merchant-hint">
                仅查看本店券最近一次对账快照；触发对账仍由管理员操作。
            </p>

            <form class="merchant-filter" @submit.prevent="fetchDiff">
                <label>
                    <span>券 ID</span>
                    <input v-model="diffVoucherId" type="text" inputmode="numeric" placeholder="例如 1">
                </label>
                <button class="btn btn-primary btn-small" type="submit" :disabled="diffLoading">
                    {{ diffLoading ? '查询中…' : '查询差异' }}
                </button>
            </form>

            <p v-if="diffError" class="merchant-error" role="alert">{{ diffError }}</p>
            <p v-else-if="diffForbidden" class="merchant-hint">只能查询本店铺券的对账差异。</p>
            <p v-else-if="diffNotFound" class="merchant-hint">该券暂无对账快照，或券不存在。</p>

            <div v-if="diffData" class="daily-card">
                <div class="daily-meta">
                    <span class="num">{{ diffData.statTime }}</span>
                    <span v-if="diffData.diffType" class="stamp stamp-pending">{{ diffData.diffType }}</span>
                </div>
                <div class="daily-grid">
                    <span>初始库存<strong class="num">{{ diffData.initStock }}</strong></span>
                    <span>DB 已售<strong class="num">{{ diffData.dbSold }}</strong></span>
                    <span>Redis 库存<strong class="num">{{ diffData.redisStock }}</strong></span>
                    <span>在途 / 差异<strong class="num">{{ diffData.inFlight }} / {{ diffData.diff }}</strong></span>
                </div>
                <ul v-if="diffData.details && diffData.details.length" class="diff-list">
                    <li v-for="(item, index) in diffData.details" :key="index">
                        <span>{{ item.reason }}</span>
                        <span class="num">order {{ item.orderId ?? '—' }} / user {{ item.userId ?? '—' }}</span>
                    </li>
                </ul>
                <p v-else class="merchant-hint">无差异明细</p>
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
    align-items: flex-end;
    gap: 24px;
    margin-bottom: 20px;
}

.merchant-head h1 {
    margin-top: 10px;
    font-size: clamp(32px, 3.6vw, 44px);
    line-height: 1.08;
}

.merchant-head h1 em {
    color: var(--cobalt);
    font-style: normal;
}

.merchant-head .lede {
    max-width: 640px;
    margin-top: 12px;
}

.merchant-badge {
    display: flex;
    flex-direction: column;
    align-items: flex-end;
    gap: 5px;
    padding: 10px 14px;
    border: 1px solid var(--line);
    border-radius: var(--radius-md);
    background: var(--surface);
    box-shadow: var(--shadow-sm);
}

.merchant-badge .num {
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.08em;
}

.merchant-filter {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-end;
    gap: 12px;
    margin: 0 0 18px;
    padding: 14px 16px;
    border: 1px solid var(--line);
    border-radius: 14px;
    background: var(--surface);
    box-shadow: var(--shadow-sm);
}

.merchant-panel .merchant-filter {
    margin: 14px 0 0;
    background: var(--surface-2);
    box-shadow: none;
}

.merchant-filter label {
    display: flex;
    flex-direction: column;
    gap: 6px;
    min-width: 140px;
    color: var(--ink-3);
    font-size: 11px;
}

.merchant-filter input,
.merchant-filter select {
    height: 36px;
    padding: 0 10px;
    border: 1px solid var(--line-strong);
    border-radius: 8px;
    background: var(--surface);
    color: var(--ink);
    font-family: var(--font-body);
    font-size: 12px;
    transition: border-color 160ms var(--ease), box-shadow 160ms var(--ease);
}

.merchant-filter input:focus,
.merchant-filter select:focus {
    border-color: var(--cobalt);
    outline: none;
    box-shadow: 0 0 0 3px var(--cobalt-wash);
}

.merchant-filter .btn {
    min-height: 36px;
    align-self: flex-end;
}

.merchant-panel {
    margin-top: 18px;
    padding: 22px 24px;
    border: 1px solid var(--line);
    border-radius: var(--radius-lg);
    background: var(--surface);
    box-shadow: var(--shadow-sm);
}

.panel-head {
    display: flex;
    justify-content: space-between;
    align-items: flex-start;
    gap: 16px;
    margin-bottom: 16px;
    padding-bottom: 14px;
    border-bottom: 1px solid var(--line);
}

.panel-head h2 {
    margin: 4px 0 0;
    font-family: var(--font-body);
    font-size: 21px;
    font-weight: 600;
    line-height: 1.2;
    letter-spacing: -0.01em;
}

.panel-head .kicker {
    font-size: 9px;
}

.panel-head .num {
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.06em;
    white-space: nowrap;
}

.merchant-error {
    margin-top: 14px;
    padding: 10px 12px;
    border-left: 3px solid var(--stamp);
    border-radius: 0 8px 8px 0;
    background: var(--stamp-wash);
    color: var(--stamp);
    font-size: 12px;
    line-height: 1.65;
}

.merchant-hint {
    margin-top: 10px;
    color: var(--ink-3);
    font-size: 12px;
    line-height: 1.7;
}

.daily-card {
    margin-top: 14px;
    padding: 18px;
    border: 1px solid var(--line);
    border-radius: 14px;
    background: linear-gradient(135deg, var(--surface), var(--surface-2));
}

.daily-meta {
    display: flex;
    align-items: center;
    justify-content: space-between;
    flex-wrap: wrap;
    gap: 10px;
    padding-bottom: 12px;
    border-bottom: 1px solid var(--line);
    color: var(--ink-2);
    font-size: 12px;
}

.daily-meta .num {
    color: var(--ink-3);
    font-size: 11px;
}

.daily-grid {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 14px;
    margin-top: 14px;
}

.daily-grid span {
    color: var(--ink-3);
    font-size: 11px;
    line-height: 1.6;
}

.daily-grid strong {
    display: block;
    margin-top: 4px;
    color: var(--ink);
    font-size: 19px;
    font-weight: 500;
    line-height: 1.2;
}

.daily-grid-commission {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    padding-top: 14px;
    border-top: 1px dashed var(--line-strong);
}

.flow-table,
.voucher-table {
    margin-top: 16px;
    overflow-x: auto;
    border: 1px solid var(--line);
    border-radius: 14px;
    background: var(--surface);
}

.flow-row {
    display: grid;
    grid-template-columns:
        minmax(180px, 2fr) 90px 90px 140px 140px 140px 140px
        minmax(90px, 1fr);
    align-items: center;
    gap: 12px;
    min-width: 1100px;
    padding: 12px 14px;
    border-bottom: 1px solid var(--line);
    color: var(--ink-2);
    font-size: 12px;
}

.flow-row:last-child {
    border-bottom: 0;
}

.flow-row.flow-head {
    background: var(--surface-2);
    color: var(--ink-3);
    font-size: 11px;
}

.flow-row.flow-empty {
    display: block;
    padding: 22px;
    color: var(--ink-3);
    text-align: center;
}

.flow-order {
    display: flex;
    flex-direction: column;
    gap: 3px;
    min-width: 0;
}

.flow-order strong {
    overflow: hidden;
    color: var(--ink);
    font-size: 13px;
    font-weight: 600;
    text-overflow: ellipsis;
    white-space: nowrap;
}

.flow-order small {
    color: var(--ink-3);
    font-size: 10px;
}

.flow-row .num {
    color: var(--ink-2);
    font-size: 11px;
}

.wallet-table .flow-row {
    grid-template-columns: 150px 100px 100px minmax(200px, 1fr);
    min-width: 560px;
}

.flow-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    flex-wrap: wrap;
    gap: 12px;
    margin-top: 12px;
    color: var(--ink-3);
    font-size: 11px;
}

.flow-foot code {
    font-size: 10px;
    color: var(--ink-3);
    letter-spacing: 0.02em;
}

.flow-actions {
    display: flex;
    gap: 8px;
    flex-wrap: wrap;
}

.voucher-row {
    display: grid;
    grid-template-columns: minmax(200px, 2fr) 160px 170px minmax(140px, 1fr);
    align-items: center;
    gap: 12px;
    min-width: 760px;
    padding: 12px 14px;
    border-bottom: 1px solid var(--line);
    color: var(--ink-2);
    font-size: 12px;
}

.voucher-row:last-child {
    border-bottom: 0;
}

.voucher-row.voucher-head-row {
    background: var(--surface-2);
    color: var(--ink-3);
    font-size: 11px;
}

.voucher-row.voucher-empty {
    display: block;
    padding: 22px;
    color: var(--ink-3);
    text-align: center;
}

.voucher-name {
    display: flex;
    flex-direction: column;
    gap: 3px;
    min-width: 0;
}

.voucher-name strong {
    overflow: hidden;
    color: var(--ink);
    font-size: 13px;
    font-weight: 600;
    text-overflow: ellipsis;
    white-space: nowrap;
}

.voucher-name small {
    color: var(--ink-3);
    font-size: 10px;
    line-height: 1.55;
}

.voucher-row .num {
    font-size: 11px;
}

.voucher-time {
    color: var(--ink-3);
    font-size: 10px;
    line-height: 1.65;
}

.voucher-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
}

.diff-list {
    display: grid;
    gap: 6px;
    margin: 14px 0 0;
    padding: 0;
    list-style: none;
}

.diff-list li {
    display: flex;
    justify-content: space-between;
    gap: 12px;
    padding: 9px 10px;
    border: 1px solid var(--line);
    border-radius: 8px;
    background: var(--surface);
    color: var(--ink-2);
    font-size: 11px;
}

.diff-list li .num {
    color: var(--ink-3);
    font-size: 10px;
}

@media (max-width: 900px) {
    .merchant-head {
        flex-direction: column;
        align-items: flex-start;
    }

    .merchant-badge {
        align-items: flex-start;
    }

    .merchant-panel {
        padding: 18px;
    }

    .daily-grid,
    .daily-grid-commission {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }

    .merchant-filter label {
        flex: 1 1 150px;
        min-width: 0;
    }
}

@media (max-width: 640px) {
    .panel-head h2 {
        font-size: 19px;
    }

    .merchant-filter {
        padding: 12px;
    }

    .merchant-panel .merchant-filter {
        padding: 12px;
    }

    .daily-grid,
    .daily-grid-commission {
        grid-template-columns: 1fr;
    }
}
</style>

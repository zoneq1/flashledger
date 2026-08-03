<script setup>
import { computed, onMounted, ref, watch } from 'vue';
import { api } from '../lib/api';
import { askConfirm, notify } from '../lib/ui';

function todayString() {
    const now = new Date();
    const offset = now.getTimezoneOffset();
    return new Date(now.getTime() - offset * 60000).toISOString().slice(0, 10);
}

const shops = ref([]);
const shopId = ref('');
const date = ref(todayString());
const daily = ref(null);
const loading = ref(false);
const busy = ref(false);
const error = ref('');
const notFound = ref(false);
const forbidden = ref(false);
const queried = ref(false);

const currentShop = computed(() => shops.value.find((shop) => String(shop.id) === String(shopId.value)) || null);

const reconcileVoucherId = ref('');
const reconcileData = ref(null);
const reconcileLoading = ref(false);
const reconcileBusy = ref(false);
const reconcileError = ref('');
const reconcileForbidden = ref(false);
const reconcileNotFound = ref(false);

const vouchers = ref([]);
const voucherLoading = ref(false);
const voucherBusy = ref(false);
const createBusy = ref(false);
const voucherError = ref('');
const voucherForbidden = ref(false);
const voucherForm = ref(emptyVoucherForm());
const editingVoucherId = ref(null);
const editBusy = ref(false);
const editForm = ref(emptyEditForm());

const merchants = ref([]);
const merchantLoading = ref(false);
const merchantBusy = ref(false);
const merchantCreateBusy = ref(false);
const merchantError = ref('');
const merchantForbidden = ref(false);
const merchantForm = ref({ phone: '', shopId: '' });

const withdrawals = ref([]);
const withdrawalLoading = ref(false);
const withdrawalBusy = ref(false);
const withdrawalError = ref('');
const withdrawalForbidden = ref(false);
const withdrawalStatus = ref('ALL');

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

function money(value) {
    return `¥ ${Number(value || 0).toFixed(2)}`;
}

function percent(value) {
    return `${(Number(value || 0) * 100).toFixed(2)}%`;
}

function statusLabel(status) {
    return Number(status) === 1 ? '已确认' : '草稿';
}

function voucherStatusLabel(status) {
    const map = { 0: '冻结', 1: '上架', 2: '下架', 3: '过期' };
    return map[Number(status)] || `状态 ${status}`;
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

function toInputTime(value) {
    return value ? String(value).slice(0, 16).replace(' ', 'T') : '';
}

function toIsoTime(value) {
    return value && value.length === 16 ? `${value}:00` : value;
}

async function loadVouchers() {
    voucherError.value = '';
    voucherForbidden.value = false;
    if (!shopId.value) {
        vouchers.value = [];
        return;
    }
    voucherLoading.value = true;
    try {
        vouchers.value = (await api.getAdminVouchers(shopId.value)) || [];
    } catch (err) {
        vouchers.value = [];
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
        voucherError.value = '请选择商户';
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
        await api.createVoucher({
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
        notify('券已创建（下架状态），发布后对上架', 'success');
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
        await api.publishVoucher(voucher.id, action);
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

function startEditVoucher(voucher) {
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

function cancelEditVoucher() {
    editingVoucherId.value = null;
}

async function saveEditVoucher() {
    const form = editForm.value;
    voucherError.value = '';
    voucherForbidden.value = false;
    if (!form.title || !form.title.trim() || !form.beginTime || !form.endTime) {
        voucherError.value = '请填写标题与活动时间';
        return;
    }
    editBusy.value = true;
    try {
        await api.updateVoucher(form.id, {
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

function merchantStatusLabel(status) {
    return Number(status) === 1 ? '启用' : '停用';
}

async function loadMerchants() {
    merchantError.value = '';
    merchantForbidden.value = false;
    merchantLoading.value = true;
    try {
        const list = (await api.listMerchants()) || [];
        merchants.value = list.map((item) => ({
            ...item,
            shopDraft: item.shopId ? String(item.shopId) : '',
            rateDraft: item.commissionRate === undefined || item.commissionRate === null
                ? '' : String(item.commissionRate)
        }));
    } catch (err) {
        merchants.value = [];
        if (err.code === 40300) {
            merchantForbidden.value = true;
        } else {
            merchantError.value = err.message || '商户列表加载失败';
        }
    } finally {
        merchantLoading.value = false;
    }
}

async function createMerchant() {
    merchantError.value = '';
    merchantForbidden.value = false;
    const phone = String(merchantForm.value.phone || '').trim();
    if (!/^1\d{10}$/.test(phone)) {
        merchantError.value = '请输入 11 位手机号';
        return;
    }
    if (!merchantForm.value.shopId) {
        merchantError.value = '请选择绑定店铺';
        return;
    }
    merchantCreateBusy.value = true;
    try {
        await api.createMerchant({ phone, shopId: Number(merchantForm.value.shopId) });
        merchantForm.value = { phone: '', shopId: '' };
        notify('商户已创建，使用该手机号与固定验证码登录', 'success');
        await loadMerchants();
    } catch (err) {
        if (err.code === 40300) {
            merchantForbidden.value = true;
        } else {
            merchantError.value = err.message || '创建商户失败';
        }
    } finally {
        merchantCreateBusy.value = false;
    }
}

async function saveMerchantShop(merchant) {
    merchantError.value = '';
    merchantForbidden.value = false;
    const shopIdValue = Number(merchant.shopDraft);
    if (!shopIdValue) {
        merchantError.value = '请选择绑定店铺';
        return;
    }
    merchantBusy.value = true;
    try {
        await api.updateMerchantShop(merchant.id, shopIdValue);
        notify('商户绑定店铺已更新', 'success');
        await loadMerchants();
    } catch (err) {
        if (err.code === 40300) {
            merchantForbidden.value = true;
        } else {
            merchantError.value = err.message || '修改绑定店铺失败';
        }
    } finally {
        merchantBusy.value = false;
    }
}

async function toggleMerchantStatus(merchant) {
    const nextStatus = Number(merchant.status) === 1 ? 0 : 1;
    const ok = await askConfirm({
        title: nextStatus === 1 ? '启用商户' : '停用商户',
        message: nextStatus === 1
            ? `启用后商户「${merchant.phone}」可重新登录并管理店铺 ${merchant.shopName || merchant.shopId}。`
            : `停用后商户「${merchant.phone}」将无法登录，已有 token 的商户接口也会返回 403。`,
        confirmText: nextStatus === 1 ? '启用' : '停用'
    });
    if (!ok) {
        return;
    }
    merchantError.value = '';
    merchantForbidden.value = false;
    merchantBusy.value = true;
    try {
        await api.updateMerchantStatus(merchant.id, nextStatus);
        notify(nextStatus === 1 ? '商户已启用' : '商户已停用', 'success');
        await loadMerchants();
    } catch (err) {
        if (err.code === 40300) {
            merchantForbidden.value = true;
        } else {
            merchantError.value = err.message || '操作失败';
        }
    } finally {
        merchantBusy.value = false;
    }
}

async function saveCommissionRate(merchant) {
    merchantError.value = '';
    merchantForbidden.value = false;
    if (!merchant.shopId) {
        merchantError.value = '该商户未绑定店铺';
        return;
    }
    const raw = String(merchant.rateDraft ?? '').trim();
    if (!/^(0(\.\d{1,4})?|1(\.0{1,4})?)$/.test(raw)) {
        merchantError.value = '佣金率需为 0~1 之间的数字，最多 4 位小数';
        return;
    }
    merchantBusy.value = true;
    try {
        await api.updateShopCommissionRate(merchant.shopId, Number(raw));
        notify('店铺佣金率已更新', 'success');
        await loadMerchants();
    } catch (err) {
        if (err.code === 40300) {
            merchantForbidden.value = true;
        } else {
            merchantError.value = err.message || '更新佣金率失败';
        }
    } finally {
        merchantBusy.value = false;
    }
}

function withdrawalStatusLabel(value) {
    const map = { 0: '待审核', 1: '已打款', 2: '已驳回' };
    return map[Number(value)] || `状态 ${value}`;
}

async function loadWithdrawals() {
    withdrawalError.value = '';
    withdrawalForbidden.value = false;
    withdrawalLoading.value = true;
    try {
        const data = await api.getAdminWithdrawals(withdrawalStatus.value, 1, 50);
        withdrawals.value = (data?.records || []).map((item) => ({ ...item, reasonDraft: '' }));
    } catch (err) {
        withdrawals.value = [];
        if (err.code === 40300) {
            withdrawalForbidden.value = true;
        } else {
            withdrawalError.value = err.message || '提现申请加载失败';
        }
    } finally {
        withdrawalLoading.value = false;
    }
}

async function approveWithdrawal(item) {
    const ok = await askConfirm({
        title: '确认打款',
        message: `确认后提现单 #${item.id}（店铺 ${item.shopName || item.shopId}，¥ ${Number(item.amount).toFixed(2)}）将标记为已打款，冻结金额扣除。`,
        confirmText: '确认打款'
    });
    if (!ok) {
        return;
    }
    withdrawalError.value = '';
    withdrawalForbidden.value = false;
    withdrawalBusy.value = true;
    try {
        await api.approveWithdrawal(item.id);
        notify('提现已通过并打款', 'success');
        await loadWithdrawals();
    } catch (err) {
        if (err.code === 40300) {
            withdrawalForbidden.value = true;
        } else {
            withdrawalError.value = err.message || '审核失败';
        }
    } finally {
        withdrawalBusy.value = false;
    }
}

async function rejectWithdrawal(item) {
    const reason = String(item.reasonDraft || '').trim();
    if (!reason) {
        withdrawalError.value = '请填写驳回原因';
        return;
    }
    const ok = await askConfirm({
        title: '驳回提现',
        message: `驳回后提现单 #${item.id} 的金额将退回商户可用余额。`,
        confirmText: '驳回'
    });
    if (!ok) {
        return;
    }
    withdrawalError.value = '';
    withdrawalForbidden.value = false;
    withdrawalBusy.value = true;
    try {
        await api.rejectWithdrawal(item.id, reason);
        notify('提现已驳回，金额退回商户可用余额', 'success');
        await loadWithdrawals();
    } catch (err) {
        if (err.code === 40300) {
            withdrawalForbidden.value = true;
        } else {
            withdrawalError.value = err.message || '驳回失败';
        }
    } finally {
        withdrawalBusy.value = false;
    }
}

onMounted(async () => {
    try {
        const list = await api.listShops();
        shops.value = list || [];
        if (shops.value.length && !shopId.value) {
            shopId.value = String(shops.value[0].id);
        }
    } catch (err) {
        error.value = err.message || '店铺加载失败';
    }
    loadMerchants();
    loadWithdrawals();
});

watch(shopId, () => {
    loadVouchers();
});

watch(withdrawalStatus, () => {
    loadWithdrawals();
});

async function query() {
    error.value = '';
    notFound.value = false;
    forbidden.value = false;
    daily.value = null;
    queried.value = true;
    if (!shopId.value) {
        error.value = '请选择商户';
        return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date.value)) {
        error.value = '请选择日期';
        return;
    }
    loading.value = true;
    try {
        daily.value = await api.getSettlement(shopId.value, date.value);
    } catch (err) {
        if (err.code === 40400) {
            notFound.value = true;
        } else if (err.code === 40300) {
            forbidden.value = true;
        } else {
            error.value = err.message || '查询失败';
        }
    } finally {
        loading.value = false;
    }
}

async function fetchDiff() {
    reconcileError.value = '';
    reconcileForbidden.value = false;
    reconcileNotFound.value = false;
    reconcileData.value = null;
    const voucherId = String(reconcileVoucherId.value).trim();
    if (!/^\d+$/.test(voucherId)) {
        reconcileError.value = '请输入数字券 ID';
        return;
    }
    reconcileLoading.value = true;
    try {
        reconcileData.value = await api.getReconcileDiff(voucherId);
    } catch (err) {
        if (err.code === 40400) {
            reconcileNotFound.value = true;
        } else if (err.code === 40300) {
            reconcileForbidden.value = true;
        } else {
            reconcileError.value = err.message || '查询差异失败';
        }
    } finally {
        reconcileLoading.value = false;
    }
}

async function queryDiff() {
    await fetchDiff();
}

async function runReconcile() {
    reconcileError.value = '';
    reconcileForbidden.value = false;
    reconcileNotFound.value = false;
    reconcileData.value = null;
    const voucherId = String(reconcileVoucherId.value).trim();
    if (!/^\d+$/.test(voucherId)) {
        reconcileError.value = '请输入数字券 ID';
        return;
    }
    reconcileBusy.value = true;
    try {
        await api.runReconcile(voucherId);
        notify('对账已触发，正在查询差异', 'success');
    } catch (err) {
        if (err.code === 40300) {
            reconcileForbidden.value = true;
        } else {
            reconcileError.value = err.message || '触发对账失败';
        }
        reconcileBusy.value = false;
        return;
    }
    reconcileBusy.value = false;
    await fetchDiff();
}

async function confirmDaily() {
    if (!daily.value) {
        return;
    }
    const ok = await askConfirm({
        title: '确认日结单',
        message: `确认后 ${date.value} 的日结金额将被锁定，后续重算不会覆盖该日结单。`,
        confirmText: '确认日结'
    });
    if (!ok) {
        return;
    }
    error.value = '';
    busy.value = true;
    try {
        daily.value = await api.confirmSettlement(daily.value.id);
        notify('日结单已确认', 'success');
    } catch (err) {
        error.value = err.message || '确认失败';
        notify(err.message || '确认失败', 'error');
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <div class="admin-page">
        <header class="admin-head">
            <div>
                <p class="kicker">CONTROL ROOM / 04</p>
                <h1>后台的账，<br><em>开始对上了。</em></h1>
                <p class="lede">
                    日结单、对账差异、券发布与商户管理均已接入真实接口：日结按商户、按日汇总核销与当日退款，
                    SETTLE 消费后自动重算草稿，确认后锁定金额；对账页可手动触发并查看最近一次快照；
                    券发布支持创建券、上架与下架；商户管理支持创建商户、绑定店铺与启停账号。
                </p>
            </div>
            <div class="admin-badge">
                <span class="stamp stamp-refund">ADMIN</span>
                <span class="num">W5 / LIVE</span>
            </div>
        </header>

        <div class="admin-grid">
            <section class="ledger-module ledger-module-live">
                <header class="module-head">
                    <span class="module-no num">A</span>
                    <div class="module-title">
                        <h2>日结单</h2>
                        <span class="kicker">DAILY SETTLEMENT</span>
                    </div>
                    <span class="module-status module-status-live">已接入</span>
                </header>

                <p class="module-desc">
                    核销金额按 use_time 计入当日，退款按 refund_time 计入当日；
                    未核销就退款的订单不计入核销金额，只计当日退款。
                </p>

                <form class="settle-form" @submit.prevent="query">
                    <label>
                        <span>商户</span>
                        <select v-model="shopId" :disabled="shops.length === 0">
                            <option v-if="shops.length === 0" value="">暂无商户</option>
                            <option v-for="shop in shops" :key="shop.id" :value="String(shop.id)">{{ shop.name }}</option>
                        </select>
                    </label>
                    <label>
                        <span>日期</span>
                        <input v-model="date" type="date">
                    </label>
                    <button class="btn btn-primary" type="submit" :disabled="loading">
                        {{ loading ? '查询中…' : '查询日结' }}
                    </button>
                </form>

                <p v-if="error" class="settle-error" role="alert">{{ error }}</p>
                <p v-else-if="forbidden" class="settle-hint">当前账号无管理员权限，请使用管理员账号登录。</p>
                <p v-else-if="notFound" class="settle-hint">该商户当日暂无日结记录；核销或退款产生后会由结算任务生成草稿。</p>

                <div v-if="daily" class="settle-result">
                    <div class="settle-meta">
                        <span>{{ currentShop?.name || `商户 ${daily.shopId}` }}</span>
                        <span class="num">{{ daily.date }}</span>
                        <span class="stamp" :class="Number(daily.status) === 1 ? 'stamp-used' : 'stamp-pending'">
                            {{ statusLabel(daily.status) }}
                        </span>
                    </div>
                    <div class="preview-row settle-row">
                        <span>核销笔数<br><strong class="num">{{ daily.orderCount }}</strong></span>
                        <span>核销金额<br><strong class="num">{{ money(daily.usedAmount) }}</strong></span>
                        <span>当日退款<br><strong class="num">{{ money(daily.refundAmount) }}</strong></span>
                        <span>净额<br><strong class="num">{{ money(daily.netAmount) }}</strong></span>
                    </div>
                    <div class="preview-row settle-row settle-row-commission">
                        <span>佣金率<br><strong class="num">{{ percent(daily.commissionRate) }}</strong></span>
                        <span>平台服务费<br><strong class="num">{{ money(daily.platformFee) }}</strong></span>
                        <span>商户应结<br><strong class="num">{{ money(daily.merchantAmount) }}</strong></span>
                    </div>
                </div>

                <div class="module-foot">
                    <code>GET /api/v1/settlement/daily</code>
                    <button
                        v-if="daily && Number(daily.status) === 0"
                        class="btn btn-primary btn-small"
                        type="button"
                        :disabled="busy"
                        @click="confirmDaily"
                    >
                        {{ busy ? '确认中…' : '确认日结' }}
                    </button>
                    <span v-else-if="daily" class="settle-locked">已锁定</span>
                    <button class="text-link" type="button" disabled v-else>待查询</button>
                </div>
            </section>

            <section class="ledger-module ledger-module-live">
                <header class="module-head">
                    <span class="module-no num">B</span>
                    <div class="module-title">
                        <h2>对账差异</h2>
                        <span class="kicker">RECONCILE DIFF</span>
                    </div>
                    <span class="module-status module-status-live">已接入</span>
                </header>

                <p class="module-desc">
                    展示最近一次对账快照：初始库存、DB 已售、Redis 库存、在途台账与差异条目。
                </p>

                <form class="settle-form reconcile-form" @submit.prevent="queryDiff">
                    <label class="reconcile-field">
                        <span>券 ID</span>
                        <input v-model="reconcileVoucherId" type="text" inputmode="numeric" placeholder="例如 1">
                    </label>
                    <div class="reconcile-actions">
                        <button class="btn btn-primary btn-small" type="submit" :disabled="reconcileLoading">
                            {{ reconcileLoading ? '查询中…' : '查询差异' }}
                        </button>
                        <button class="btn btn-quiet btn-small" type="button" :disabled="reconcileBusy" @click="runReconcile">
                            {{ reconcileBusy ? '对账中…' : '触发对账' }}
                        </button>
                    </div>
                </form>

                <p v-if="reconcileError" class="settle-error" role="alert">{{ reconcileError }}</p>
                <p v-else-if="reconcileForbidden" class="settle-hint">当前账号无管理员权限，请使用管理员账号登录。</p>
                <p v-else-if="reconcileNotFound" class="settle-hint">该券暂无对账快照，请先触发一次对账。</p>

                <div v-if="reconcileData" class="settle-result">
                    <div class="settle-meta">
                        <span class="num">{{ reconcileData.statTime }}</span>
                        <span v-if="reconcileData.diffType" class="stamp stamp-pending">{{ reconcileData.diffType }}</span>
                    </div>
                    <div class="preview-row settle-row">
                        <span>初始库存<br><strong class="num">{{ reconcileData.initStock }}</strong></span>
                        <span>DB 已售<br><strong class="num">{{ reconcileData.dbSold }}</strong></span>
                        <span>Redis 库存<br><strong class="num">{{ reconcileData.redisStock }}</strong></span>
                        <span>在途 / 差异<br><strong class="num">{{ reconcileData.inFlight }} / {{ reconcileData.diff }}</strong></span>
                    </div>
                    <ul v-if="reconcileData.details && reconcileData.details.length" class="diff-list">
                        <li v-for="(item, index) in reconcileData.details" :key="index">
                            <span>{{ item.reason }}</span>
                            <span class="num">order {{ item.orderId ?? '—' }} / user {{ item.userId ?? '—' }}</span>
                        </li>
                    </ul>
                    <p v-else class="settle-hint">无差异明细</p>
                </div>

                <div class="module-foot">
                    <code>GET /api/v1/admin/reconcile/diff</code>
                </div>
            </section>

            <section class="ledger-module ledger-module-live">
                <header class="module-head">
                    <span class="module-no num">C</span>
                    <div class="module-title">
                        <h2>券发布</h2>
                        <span class="kicker">VOUCHER PUBLISH</span>
                    </div>
                    <span class="module-status module-status-live">已接入</span>
                </header>

                <p class="module-desc">
                    新建券默认下架，库存一次性写入（秒杀券写入 init_stock 对账基准）；
                    上架后用户列表可见，下架只改状态、保留 Redis 库存。
                    仅下架或过期状态的券可编辑标题、副标题、规则、金额与活动时间，库存、类型与店铺不可修改；过期券修改时间后可重新上架。
                </p>

                <form class="voucher-form" @submit.prevent="createVoucher">
                    <label class="full">
                        <span>标题</span>
                        <input v-model="voucherForm.title" type="text" placeholder="例如 西湖夜游秒杀券">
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
                    <label class="full">
                        <span>副标题</span>
                        <input v-model="voucherForm.subTitle" type="text" placeholder="选填">
                    </label>
                    <label class="full">
                        <span>使用规则</span>
                        <input v-model="voucherForm.rules" type="text" placeholder="选填">
                    </label>
                    <button class="btn btn-primary" type="submit" :disabled="createBusy">
                        {{ createBusy ? '创建中…' : '创建券' }}
                    </button>
                </form>

                <form v-if="editingVoucherId" class="voucher-form" @submit.prevent="saveEditVoucher">
                    <label class="full">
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
                    <button class="btn btn-primary" type="submit" :disabled="editBusy">
                        {{ editBusy ? '保存中…' : '保存修改' }}
                    </button>
                    <button class="btn btn-quiet" type="button" :disabled="editBusy" @click="cancelEditVoucher">取消</button>
                </form>

                <p v-if="voucherError" class="settle-error" role="alert">{{ voucherError }}</p>
                <p v-else-if="voucherForbidden" class="settle-hint">当前账号无管理员权限，请使用管理员账号登录。</p>

                <div class="voucher-list">
                    <div class="voucher-row voucher-head">
                        <span>券 / 状态</span>
                        <span>库存 / 已售</span>
                        <span>时间窗</span>
                        <span>操作</span>
                    </div>
                    <div v-if="voucherLoading" class="voucher-row voucher-empty">加载中…</div>
                    <div v-else-if="!vouchers.length" class="voucher-row voucher-empty">当前商户暂无券</div>
                    <template v-else>
                        <div v-for="voucher in vouchers" :key="voucher.id" class="voucher-row">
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
                                    @click="startEditVoucher(voucher)"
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

                <div class="module-foot">
                    <code>POST /api/v1/admin/voucher · /{id}/publish · PUT /{id}</code>
                    <button class="text-link" type="button" :disabled="voucherLoading" @click="loadVouchers">
                        {{ voucherLoading ? '刷新中…' : '刷新列表' }}
                    </button>
                </div>
            </section>

            <section class="ledger-module ledger-module-live">
                <header class="module-head">
                    <span class="module-no num">D</span>
                    <div class="module-title">
                        <h2>商户管理</h2>
                        <span class="kicker">MERCHANT MANAGEMENT</span>
                    </div>
                    <span class="module-status module-status-live">已接入</span>
                </header>

                <p class="module-desc">
                    创建商户账号并绑定唯一店铺；可修改绑定店铺、启用或停用。
                    停用保留店铺绑定，已有 token 的商户接口也会返回 403。
                </p>

                <form class="settle-form" @submit.prevent="createMerchant">
                    <label>
                        <span>商户手机号</span>
                        <input v-model="merchantForm.phone" type="text" inputmode="numeric" placeholder="11 位手机号">
                    </label>
                    <label>
                        <span>绑定店铺</span>
                        <select v-model="merchantForm.shopId" :disabled="shops.length === 0">
                            <option value="">请选择店铺</option>
                            <option v-for="shop in shops" :key="shop.id" :value="String(shop.id)">{{ shop.name }}</option>
                        </select>
                    </label>
                    <button class="btn btn-primary" type="submit" :disabled="merchantCreateBusy">
                        {{ merchantCreateBusy ? '创建中…' : '创建商户' }}
                    </button>
                </form>

                <p v-if="merchantError" class="settle-error" role="alert">{{ merchantError }}</p>
                <p v-else-if="merchantForbidden" class="settle-hint">当前账号无管理员权限，请使用管理员账号登录。</p>

                <div class="merchant-list">
                    <div class="merchant-row merchant-head">
                        <span>商户 / 手机号</span>
                        <span>绑定店铺</span>
                        <span>佣金率</span>
                        <span>状态</span>
                        <span>操作</span>
                    </div>
                    <div v-if="merchantLoading" class="merchant-row merchant-empty">加载中…</div>
                    <div v-else-if="!merchants.length" class="merchant-row merchant-empty">暂无商户</div>
                    <template v-else>
                        <div v-for="merchant in merchants" :key="merchant.id" class="merchant-row">
                            <span class="voucher-name">
                                <strong>{{ merchant.nickName || merchant.phone }}</strong>
                                <small class="num">{{ merchant.phone }} · #{{ merchant.id }}</small>
                            </span>
                            <span>
                                <select v-model="merchant.shopDraft" :disabled="merchantBusy">
                                    <option value="">未绑定</option>
                                    <option v-for="shop in shops" :key="shop.id" :value="String(shop.id)">{{ shop.name }}</option>
                                </select>
                            </span>
                            <span class="merchant-rate">
                                <input v-model="merchant.rateDraft" type="text" inputmode="decimal" placeholder="0.0500" :disabled="merchantBusy">
                                <button class="btn btn-quiet btn-small" type="button" :disabled="merchantBusy" @click="saveCommissionRate(merchant)">保存</button>
                            </span>
                            <span>
                                <span class="stamp" :class="Number(merchant.status) === 1 ? 'stamp-used' : 'stamp-pending'">
                                    {{ merchantStatusLabel(merchant.status) }}
                                </span>
                            </span>
                            <span class="merchant-actions">
                                <button class="btn btn-quiet btn-small" type="button" :disabled="merchantBusy" @click="saveMerchantShop(merchant)">保存绑定</button>
                                <button class="btn btn-quiet btn-small" type="button" :disabled="merchantBusy" @click="toggleMerchantStatus(merchant)">
                                    {{ Number(merchant.status) === 1 ? '停用' : '启用' }}
                                </button>
                            </span>
                        </div>
                    </template>
                </div>

                <div class="module-foot">
                    <code>POST /api/v1/admin/merchant · /{id}/shop · /{id}/status · PUT /api/v1/admin/shop/{id}/commission-rate</code>
                    <button class="text-link" type="button" :disabled="merchantLoading" @click="loadMerchants">
                        {{ merchantLoading ? '刷新中…' : '刷新列表' }}
                    </button>
                </div>
            </section>

            <section class="ledger-module ledger-module-live">
                <header class="module-head">
                    <span class="module-no num">E</span>
                    <div class="module-title">
                        <h2>提现审核</h2>
                        <span class="kicker">WITHDRAWAL REVIEW</span>
                    </div>
                    <span class="module-status module-status-live">已接入</span>
                </header>

                <p class="module-desc">
                    查看商户提现申请；通过即视为已打款并扣减冻结金额，驳回则把金额退回商户可用余额。
                    审核操作幂等，重复提交不会重复扣款或退款。
                </p>

                <form class="settle-form" @submit.prevent="loadWithdrawals">
                    <label>
                        <span>提现状态</span>
                        <select v-model="withdrawalStatus">
                            <option value="ALL">全部</option>
                            <option value="0">待审核</option>
                            <option value="1">已打款</option>
                            <option value="2">已驳回</option>
                        </select>
                    </label>
                    <button class="btn btn-primary" type="submit" :disabled="withdrawalLoading">
                        {{ withdrawalLoading ? '刷新中…' : '查询' }}
                    </button>
                </form>

                <p v-if="withdrawalError" class="settle-error" role="alert">{{ withdrawalError }}</p>
                <p v-else-if="withdrawalForbidden" class="settle-hint">当前账号无管理员权限，请使用管理员账号登录。</p>

                <div class="merchant-list">
                    <div class="merchant-row merchant-head">
                        <span>提现单 / 店铺</span>
                        <span>金额</span>
                        <span>状态 / 申请时间</span>
                        <span>审核信息</span>
                        <span>操作</span>
                    </div>
                    <div v-if="withdrawalLoading" class="merchant-row merchant-empty">加载中…</div>
                    <div v-else-if="!withdrawals.length" class="merchant-row merchant-empty">暂无提现申请</div>
                    <template v-else>
                        <div v-for="item in withdrawals" :key="item.id" class="merchant-row">
                            <span class="voucher-name">
                                <strong>#{{ item.id }} · {{ item.shopName || `店铺 ${item.shopId}` }}</strong>
                                <small class="num">shop #{{ item.shopId }}</small>
                            </span>
                            <span class="num">{{ money(item.amount) }}</span>
                            <span>
                                <span class="stamp" :class="Number(item.status) === 1 ? 'stamp-used' : 'stamp-pending'">
                                    {{ withdrawalStatusLabel(item.status) }}
                                </span>
                                <small class="num">{{ item.applyTime || '—' }}</small>
                            </span>
                            <span class="voucher-name">
                                <small class="num">{{ item.auditTime || '—' }}</small>
                                <small>{{ item.rejectReason || '—' }}</small>
                            </span>
                            <span v-if="Number(item.status) === 0" class="merchant-actions">
                                <input v-model="item.reasonDraft" type="text" placeholder="驳回原因" :disabled="withdrawalBusy">
                                <button class="btn btn-quiet btn-small" type="button" :disabled="withdrawalBusy" @click="approveWithdrawal(item)">
                                    通过打款
                                </button>
                                <button class="btn btn-quiet btn-small" type="button" :disabled="withdrawalBusy" @click="rejectWithdrawal(item)">
                                    驳回
                                </button>
                            </span>
                            <span v-else class="merchant-hint">已处理</span>
                        </div>
                    </template>
                </div>

                <div class="module-foot">
                    <code>GET /api/v1/admin/withdrawal/page · POST /api/v1/admin/withdrawal/{id}/approve · /reject</code>
                    <button class="text-link" type="button" :disabled="withdrawalLoading" @click="loadWithdrawals">
                        {{ withdrawalLoading ? '刷新中…' : '刷新列表' }}
                    </button>
                </div>
            </section>
        </div>

        <footer class="admin-foot">
            <p>
                权限口径：后台管理（日结确认、对账、券管理与商户管理）只对管理员（role=1）开放；
                商户端券与对账接口由服务端按绑定店铺限制，前端统一展示后端返回的 403 提示。
            </p>
            <span class="num">FL / CONTROL / 2026</span>
        </footer>
    </div>
</template>

<style scoped>
.admin-page {
    animation: page-in 380ms var(--ease);
}

.admin-head {
    display: flex;
    justify-content: space-between;
    align-items: flex-end;
    gap: 24px;
    margin-bottom: 20px;
}

.admin-head h1 {
    margin-top: 10px;
    font-size: clamp(32px, 3.6vw, 44px);
    line-height: 1.08;
}

.admin-head h1 em {
    color: var(--cobalt);
    font-style: normal;
}

.admin-head .lede {
    max-width: 640px;
    margin-top: 12px;
}

.admin-badge {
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

.admin-badge .num {
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.08em;
}

.admin-grid {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 18px;
}

.admin-grid > * {
    min-width: 0;
}

.ledger-module {
    position: relative;
    padding: 24px 26px;
    border: 1px solid var(--line);
    border-radius: var(--radius-lg);
    background: var(--surface);
    box-shadow: var(--shadow-sm);
}

.module-head {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 12px;
    margin-bottom: 16px;
    padding-bottom: 14px;
    border-bottom: 1px solid var(--line);
}

.module-no {
    display: grid;
    place-items: center;
    width: 30px;
    height: 30px;
    flex: 0 0 auto;
    border-radius: 9px;
    background: var(--ink);
    color: var(--paper);
    font-size: 12px;
    font-weight: 500;
}

.module-title {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 4px 12px;
    flex: 1;
    min-width: 0;
}

.module-title h2 {
    margin: 0;
    font-family: var(--font-body);
    font-size: 21px;
    font-weight: 600;
    line-height: 1.2;
    letter-spacing: -0.01em;
}

.module-title .kicker {
    order: 2;
    width: 100%;
    font-size: 9px;
}

.module-status {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    padding: 3px 9px;
    border-radius: var(--radius-pill);
    background: rgba(35, 122, 93, 0.08);
    color: var(--green);
    font-size: 10px;
    letter-spacing: 0.02em;
}

.module-status::before {
    content: "";
    width: 5px;
    height: 5px;
    border-radius: 50%;
    background: currentColor;
}

.module-desc {
    margin: 0 0 16px;
    color: var(--ink-2);
    font-size: 12px;
    line-height: 1.75;
}

.settle-form {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-end;
    gap: 12px;
    padding: 14px;
    border: 1px solid var(--line);
    border-radius: var(--radius-md);
    background: var(--surface-2);
}

.settle-form label,
.voucher-form label {
    display: flex;
    flex-direction: column;
    gap: 6px;
    min-width: 150px;
    color: var(--ink-3);
    font-size: 11px;
}

.settle-form input,
.settle-form select,
.voucher-form input,
.voucher-form select,
.voucher-form textarea,
.reconcile-field input,
.merchant-row select,
.merchant-row input {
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

.voucher-form textarea {
    height: auto;
    min-height: 76px;
    padding: 10px;
    resize: vertical;
}

.settle-form input:focus,
.settle-form select:focus,
.voucher-form input:focus,
.voucher-form select:focus,
.voucher-form textarea:focus,
.reconcile-field input:focus,
.merchant-row select:focus,
.merchant-row input:focus {
    border-color: var(--cobalt);
    outline: none;
    box-shadow: 0 0 0 3px var(--cobalt-wash);
}

.settle-form .btn {
    min-height: 36px;
    align-self: flex-end;
}

.settle-error {
    margin-top: 14px;
    padding: 10px 12px;
    border-left: 3px solid var(--stamp);
    border-radius: 0 8px 8px 0;
    background: var(--stamp-wash);
    color: var(--stamp);
    font-size: 12px;
    line-height: 1.65;
}

.settle-hint {
    margin-top: 12px;
    padding: 10px 12px;
    border-radius: 8px;
    background: var(--surface-2);
    color: var(--ink-3);
    font-size: 12px;
    line-height: 1.7;
}

.settle-result {
    margin-top: 16px;
    padding: 18px;
    border: 1px solid var(--line);
    border-radius: 14px;
    background: linear-gradient(135deg, var(--surface), var(--surface-2));
}

.settle-meta {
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

.settle-meta .num {
    color: var(--ink-3);
    font-size: 11px;
}

.preview-row {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 14px;
    margin-top: 14px;
}

.preview-row span {
    color: var(--ink-3);
    font-size: 11px;
    line-height: 1.6;
}

.preview-row strong {
    display: block;
    margin-top: 4px;
    color: var(--ink);
    font-size: 19px;
    font-weight: 500;
    line-height: 1.2;
}

.settle-row-commission {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    padding-top: 14px;
    border-top: 1px dashed var(--line-strong);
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

.settle-locked {
    display: inline-flex;
    align-items: center;
    padding: 4px 10px;
    border-radius: var(--radius-pill);
    background: rgba(35, 122, 93, 0.08);
    color: var(--green);
    font-size: 11px;
}

.reconcile-form {
    align-items: flex-end;
}

.reconcile-field {
    min-width: 190px;
}

.reconcile-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    align-items: center;
}

.module-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    flex-wrap: wrap;
    gap: 12px;
    margin-top: 16px;
    padding-top: 14px;
    border-top: 1px solid var(--line);
    color: var(--ink-3);
    font-size: 11px;
}

.module-foot code,
.form-foot code {
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.02em;
}

.voucher-form {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    align-items: end;
    gap: 12px;
    margin-top: 14px;
    padding: 16px;
    border: 1px solid var(--line);
    border-radius: 14px;
    background: var(--surface-2);
}

.voucher-form label {
    min-width: 0;
}

.voucher-form .full {
    grid-column: 1 / -1;
}

.voucher-form .btn {
    align-self: end;
    justify-self: start;
}

.voucher-list,
.merchant-list {
    margin-top: 16px;
    overflow-x: auto;
    border: 1px solid var(--line);
    border-radius: 14px;
    background: var(--surface);
}

.voucher-row {
    display: grid;
    grid-template-columns: minmax(200px, 2fr) 150px 180px minmax(140px, 1fr);
    align-items: center;
    gap: 12px;
    min-width: 760px;
    padding: 12px 14px;
    border-bottom: 1px solid var(--line);
    color: var(--ink-2);
    font-family: var(--font-body);
    font-size: 12px;
}

.voucher-row:last-child {
    border-bottom: 0;
}

.voucher-row.voucher-head {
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

.merchant-row {
    display: grid;
    grid-template-columns: minmax(180px, 1.6fr) minmax(120px, 1.1fr) 160px 86px minmax(180px, 1.5fr);
    align-items: center;
    gap: 12px;
    min-width: 980px;
    padding: 12px 14px;
    border-bottom: 1px solid var(--line);
    color: var(--ink-2);
    font-size: 12px;
}

.merchant-row:last-child {
    border-bottom: 0;
}

.merchant-row.merchant-head {
    background: var(--surface-2);
    color: var(--ink-3);
    font-size: 11px;
}

.merchant-row.merchant-empty {
    display: block;
    padding: 22px;
    color: var(--ink-3);
    text-align: center;
}

.merchant-row select,
.merchant-row input {
    width: 100%;
    height: 32px;
}

.merchant-row .voucher-name {
    min-width: 0;
}

.merchant-rate {
    display: flex;
    align-items: center;
    gap: 6px;
}

.merchant-rate input {
    width: 82px;
    flex: 0 0 auto;
}

.merchant-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 6px;
}

.merchant-actions input {
    width: 120px;
}

.merchant-hint {
    color: var(--ink-3);
    font-size: 12px;
}

.text-link {
    border: 0;
    background: transparent;
    color: var(--cobalt);
    cursor: pointer;
    font-size: 12px;
}

.text-link:disabled {
    color: var(--ink-3);
    cursor: default;
}

.admin-foot {
    display: flex;
    justify-content: space-between;
    gap: 12px;
    margin-top: 24px;
    padding-top: 16px;
    border-top: 1px solid var(--line);
    color: var(--ink-3);
    font-size: 11px;
}

.admin-foot .num {
    font-size: 10px;
}

@media (max-width: 900px) {
    .admin-head {
        flex-direction: column;
        align-items: flex-start;
    }

    .admin-badge {
        align-items: flex-start;
    }

    .ledger-module {
        padding: 18px;
    }

    .settle-form label,
    .reconcile-field {
        min-width: 0;
        flex: 1 1 150px;
    }

    .preview-row {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }

    .settle-row-commission {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}

@media (max-width: 640px) {
    .voucher-form {
        grid-template-columns: 1fr;
        padding: 14px;
    }

    .module-title h2 {
        font-size: 19px;
    }
}
</style>

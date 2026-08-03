<script setup>
import { computed, onMounted, ref } from 'vue';
import { api } from '../lib/api';
import { authState } from '../lib/auth';
import { askConfirm, notify } from '../lib/ui';

const shops = ref([]);
const shopId = ref('');
const code = ref('');
const error = ref('');
const busy = ref(false);
const revokeBusy = ref(false);
const loadingShops = ref(false);
const result = ref(null);
const lockedShop = Boolean(authState.user?.role === 2 && authState.user?.shopId);
const lockedShopName = computed(() => {
    const hit = shops.value.find((shop) => String(shop.id) === String(authState.user?.shopId));
    return hit?.name || '';
});

onMounted(async () => {
    loadingShops.value = true;
    try {
        const list = await api.listShops();
        // 商户角色只展示绑定店铺，核销时仍由服务端校验归属
        shops.value = lockedShop
            ? (list || []).filter((shop) => shop.id === authState.user.shopId)
            : (list || []);
        if (shops.value.length && !shopId.value) {
            shopId.value = String(shops.value[0].id);
        }
    } catch (err) {
        error.value = err.message || '店铺加载失败';
    } finally {
        loadingShops.value = false;
    }
});

async function submit() {
    error.value = '';
    result.value = null;
    const normalized = code.value.trim().toUpperCase();
    if (!/^[A-Z0-9]{12}$/.test(normalized)) {
        error.value = '请输入 12 位核销码';
        return;
    }
    if (!shopId.value) {
        error.value = '请选择核销门店';
        return;
    }
    const shopName = shops.value.find((shop) => String(shop.id) === String(shopId.value))?.name
        || `门店 ${shopId.value}`;
    const ok = await askConfirm({
        title: '确认核销',
        message: `确认核销券码 ${normalized}（${shopName}）？核销后可在当日日结确认前撤销。`,
        confirmText: '确认核销',
        tone: 'danger'
    });
    if (!ok) {
        return;
    }
    busy.value = true;
    try {
        result.value = await api.verify({
            verifyCode: normalized,
            shopId: Number(shopId.value)
        });
        notify('核销成功', 'success');
        code.value = '';
    } catch (err) {
        error.value = err.message || '核销失败';
    } finally {
        busy.value = false;
    }
}

async function revoke() {
    if (!result.value?.orderId) {
        return;
    }
    const ok = await askConfirm({
        title: '撤销核销',
        message: `确认撤销订单 #${result.value.orderId} 的核销？订单将退回已支付，所属日结需为草稿。`,
        confirmText: '确认撤销',
        tone: 'danger'
    });
    if (!ok) {
        return;
    }
    revokeBusy.value = true;
    error.value = '';
    try {
        await api.revokeVerify(result.value.orderId);
        notify('已撤销核销，订单退回已支付', 'success');
        result.value = null;
    } catch (err) {
        error.value = err.message || '撤销核销失败';
    } finally {
        revokeBusy.value = false;
    }
}
</script>

<template>
    <div class="verify-page">
        <header class="verify-head">
            <p class="kicker">VERIFY DESK / 03</p>
            <h1>把票交回柜台，<br><em>让它完成一次履约。</em></h1>
            <p class="lede">
                核销台面向管理员与绑定商户。选择门店并输入 12 位核销码，服务端会校验角色、状态机与归属；
                只有已支付（PAID）的订单允许核销；当日日结确认前可撤销核销。
            </p>
        </header>

        <div class="verify-grid">
            <form class="verify-form" @submit.prevent="submit">
                <div class="form-head">
                    <span class="kicker">CHECK-IN / 核销码</span>
                    <span class="desk-status">接口已接入</span>
                </div>

                <label v-if="!lockedShop" class="code-field">
                    <span>核销门店</span>
                    <select v-model="shopId" name="shopId" :disabled="loadingShops || shops.length === 0">
                        <option v-if="shops.length === 0" value="">{{ loadingShops ? '加载中…' : '暂无门店' }}</option>
                        <option v-for="shop in shops" :key="shop.id" :value="String(shop.id)">{{ shop.name }}</option>
                    </select>
                </label>
                <div v-else class="code-field">
                    <span>核销门店</span>
                    <div class="locked-shop">{{ lockedShopName || '—' }}</div>
                </div>

                <label class="code-field">
                    <span>12 位核销码</span>
                    <input
                        v-model="code"
                        name="verifyCode"
                        inputmode="text"
                        maxlength="12"
                        autocomplete="one-time-code"
                        placeholder="000000000000"
                        aria-describedby="verify-help"
                    >
                </label>

                <p id="verify-help" class="code-help">
                    核销码在支付成功后生成；核销成功后订单状态变为已核销。
                </p>

                <p v-if="error" class="verify-error" role="alert">{{ error }}</p>

                <section v-if="result" class="verify-result" aria-live="polite">
                    <span class="kicker">VERIFIED / 核销成功</span>
                    <dl>
                        <div>
                            <dt>订单号</dt>
                            <dd class="num">{{ result.orderId }}</dd>
                        </div>
                        <div>
                            <dt>状态</dt>
                            <dd>已核销（{{ result.status }}）</dd>
                        </div>
                        <div>
                            <dt>核销时间</dt>
                            <dd class="num">{{ result.useTime }}</dd>
                        </div>
                    </dl>
                    <button class="btn btn-ghost btn-small" type="button"
                            :disabled="revokeBusy" @click="revoke">
                        {{ revokeBusy ? '撤销中…' : '撤销核销' }}
                    </button>
                </section>

                <button class="btn btn-primary btn-block verify-submit" type="submit" :disabled="busy">
                    {{ busy ? '校验中…' : '提交核销' }}
                </button>

                <div class="form-foot">
                    <span>POST /api/v1/verify</span>
                    <span class="num">LIVE</span>
                </div>
            </form>

            <aside class="verify-manual">
                <span class="kicker">MANUAL / 核销口径</span>
                <ol>
                    <li>
                        <span class="num">01</span>
                        <div>
                            <strong>先验状态</strong>
                            <p>只有已支付（PAID）的订单允许核销；已核销、已取消、退款中都会被拒绝。</p>
                        </div>
                    </li>
                    <li>
                        <span class="num">02</span>
                        <div>
                            <strong>再验归属</strong>
                            <p>核销请求必须带商户身份，券与店铺不匹配时返回 40303。</p>
                        </div>
                    </li>
                    <li>
                        <span class="num">03</span>
                        <div>
                            <strong>最后落章</strong>
                            <p>CAS 2→3 成功后才算核销；重复提交不会重复扣减，也不会二次盖章。</p>
                        </div>
                    </li>
                </ol>

                <div class="manual-note">
                    核销成功后会在同一本地事务内写入 SETTLE 消息并重算商户日结草稿；
                    已确认的日结单不会被覆盖。撤销核销会退回已支付并冲正当日草稿，日结已确认则拒绝撤销。
                </div>
            </aside>
        </div>
    </div>
</template>

<style scoped>
.verify-page {
    animation: page-in 380ms var(--ease);
}

.verify-head {
    max-width: 820px;
    padding-bottom: 26px;
    margin-bottom: 28px;
    border-bottom: 1px solid var(--line);
}

.verify-head h1 {
    margin-top: 12px;
    font-size: clamp(34px, 4vw, 52px);
    line-height: 1.08;
}

.verify-head h1 em {
    color: var(--cobalt);
    font-style: normal;
}

.verify-head .lede {
    margin-top: 16px;
}

.verify-grid {
    display: grid;
    grid-template-columns: minmax(0, 1.05fr) minmax(280px, 0.95fr);
    gap: clamp(24px, 4vw, 48px);
    align-items: start;
}

.verify-form {
    max-width: none;
    padding: 26px;
    border: 1px solid var(--line);
    border-radius: var(--radius-lg);
    background: var(--surface);
    box-shadow: var(--shadow-md);
}

.form-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 16px;
    padding-bottom: 16px;
    border-bottom: 1px solid var(--line);
}

.desk-status {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    padding: 3px 9px;
    border-radius: var(--radius-pill);
    background: rgba(35, 122, 93, 0.08);
    color: var(--green);
    font-size: 11px;
}

.desk-status::before {
    content: "";
    width: 5px;
    height: 5px;
    border-radius: 50%;
    background: currentColor;
}

.code-field {
    display: block;
    margin-top: 20px;
}

.code-field > span {
    color: var(--ink-2);
    font-size: 12px;
    font-weight: 500;
}

.code-field input {
    display: block;
    width: 100%;
    height: 72px;
    margin-top: 8px;
    padding: 0 16px;
    border: 1px solid var(--line-strong);
    border-radius: 12px;
    background: var(--surface-2);
    color: var(--ink);
    font-family: var(--font-num);
    font-size: 26px;
    letter-spacing: 0.18em;
    text-align: center;
    text-transform: uppercase;
    transition: border-color 180ms var(--ease), box-shadow 180ms var(--ease);
}

.code-field select {
    display: block;
    width: 100%;
    height: 46px;
    margin-top: 8px;
    padding: 0 12px;
    border: 1px solid var(--line-strong);
    border-radius: 10px;
    background: var(--surface);
    color: var(--ink);
    font-family: var(--font-body);
    font-size: 14px;
}

.code-field input:focus,
.code-field select:focus {
    border-color: var(--cobalt);
    outline: none;
    box-shadow: 0 0 0 3px var(--cobalt-wash);
}

.locked-shop {
    display: flex;
    align-items: center;
    height: 46px;
    margin-top: 8px;
    padding: 0 12px;
    border: 1px solid var(--line);
    border-radius: 10px;
    background: var(--surface-2);
    color: var(--ink);
    font-size: 14px;
}

.code-help {
    margin-top: 9px;
    color: var(--ink-3);
    font-size: 11px;
    line-height: 1.65;
}

.verify-error {
    margin-top: 14px;
    padding: 10px 12px;
    border-left: 3px solid var(--stamp);
    border-radius: 0 8px 8px 0;
    background: var(--stamp-wash);
    color: var(--stamp);
    font-size: 12px;
    line-height: 1.6;
}

.verify-result {
    margin-top: 16px;
    padding: 16px;
    border: 1px solid rgba(35, 122, 93, 0.25);
    border-left: 0;
    border-radius: 12px;
    background: rgba(35, 122, 93, 0.06);
}

.verify-result .kicker {
    color: var(--green);
}

.verify-result dl {
    display: grid;
    gap: 8px;
    margin: 10px 0 0;
}

.verify-result dl div {
    display: flex;
    justify-content: space-between;
    gap: 12px;
    font-size: 12px;
}

.verify-result dt {
    color: var(--ink-3);
}

.verify-result dd {
    margin: 0;
    word-break: break-all;
    text-align: right;
}

.verify-result .btn {
    margin-top: 12px;
}

.verify-submit {
    min-height: 48px;
    margin-top: 18px;
    border-radius: 10px;
}

.form-foot {
    display: flex;
    justify-content: space-between;
    gap: 12px;
    margin-top: 16px;
    padding-top: 12px;
    border-top: 1px solid var(--line);
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.04em;
}

.verify-manual {
    padding: 24px;
    border: 1px solid var(--line);
    border-radius: var(--radius-lg);
    background: var(--surface);
    box-shadow: var(--shadow-sm);
}

.verify-manual ol {
    display: grid;
    gap: 0;
    margin-top: 14px;
    padding: 0;
    list-style: none;
}

.verify-manual li {
    display: grid;
    grid-template-columns: 30px minmax(0, 1fr);
    gap: 12px;
    padding: 14px 0;
    border-bottom: 1px solid var(--line);
}

.verify-manual li:last-child {
    border-bottom: 0;
}

.verify-manual li .num {
    display: grid;
    place-items: center;
    width: 28px;
    height: 26px;
    border-radius: 8px;
    background: var(--cobalt-wash);
    color: var(--cobalt);
    font-size: 10px;
    font-weight: 600;
}

.verify-manual strong {
    font-size: 13px;
}

.verify-manual li p {
    margin-top: 4px;
    color: var(--ink-2);
    font-size: 12px;
    line-height: 1.7;
}

.manual-note {
    margin-top: 16px;
    padding: 12px 14px;
    border-left: 3px solid var(--cobalt-light);
    border-radius: 0 8px 8px 0;
    background: var(--surface-2);
    color: var(--ink-2);
    font-size: 12px;
    line-height: 1.75;
}

@media (max-width: 900px) {
    .verify-grid {
        grid-template-columns: 1fr;
        gap: 24px;
    }

    .verify-form {
        max-width: none;
    }
}

@media (max-width: 540px) {
    .verify-form {
        padding: 18px;
    }

    .code-field input {
        height: 62px;
        font-size: 28px;
    }

    .verify-manual {
        padding: 18px;
    }
}
</style>

<script setup>
import { ref } from 'vue';
import { useRouter } from 'vue-router';
import { login } from '../lib/auth';
import { notify } from '../lib/ui';

const router = useRouter();
const phone = ref('13800000000');
const code = ref('123456');
const loading = ref(false);
const error = ref('');

async function submit() {
    error.value = '';
    if (!/^1\d{10}$/.test(phone.value.trim())) {
        error.value = '请输入 11 位手机号';
        return;
    }
    if (!code.value.trim()) {
        error.value = '请输入验证码';
        return;
    }
    loading.value = true;
    try {
        const result = await login(phone.value.trim(), code.value.trim());
        notify('已入场，欢迎来到清算台', 'success');
        router.replace(result.user?.role === 2 ? '/merchant' : '/home');
    } catch (err) {
        error.value = err.message || '登录失败';
    } finally {
        loading.value = false;
    }
}
</script>

<template>
    <div class="login-stage">
        <section class="poster" aria-label="闪券 FlashLedger 介绍">
            <div class="poster-top">
                <span class="serial">FLASH LEDGER / CLEARING HOUSE</span>
                <span class="serial poster-no">NO. 0001</span>
            </div>

            <div class="poster-copy">
                <p class="kicker poster-kicker">券交易 · 履约 · 清算</p>
                <h1>把一张券，<br>从发售送到核销。</h1>
                <p class="poster-lede">
                    Redis 预扣、RocketMQ 异步落库、超时回补与对账兜底。
                    这是买家侧的清算台，也是整条履约链路的入口。
                </p>
            </div>

            <div class="specimen" aria-hidden="true">
                <div class="specimen-stub">
                    <span class="serial">NO. 0128</span>
                    <span>ADMIT ONE</span>
                </div>
                <div class="specimen-body">
                    <span class="specimen-shop">西溪湿地 · 摇橹船</span>
                    <strong>双人票</strong>
                    <span class="specimen-note">周末通用 / 需预约</span>
                </div>
                <div class="specimen-value">
                    <span class="specimen-currency">¥</span>
                    <span class="specimen-price">128</span>
                    <span class="specimen-stamp">已验</span>
                </div>
            </div>

            <div class="poster-foot">
                <span>HANGZHOU / 2026</span>
                <span>NO CASH VALUE</span>
            </div>
        </section>

        <section class="login-panel">
            <div class="login-inner">
                <div class="login-brand">
                    <span class="brand-mark">F</span>
                    <div>
                        <strong>闪券 FlashLedger</strong>
                        <span class="login-brand-sub">清算台入口</span>
                    </div>
                </div>

                <div class="login-heading">
                    <p class="kicker">ACCESS / 01</p>
                    <h2>凭手机号入场</h2>
                    <p class="muted">
                        首次登录自动建档。演示环境验证码固定为
                        <span class="num">123456</span>。
                    </p>
                </div>

                <form class="login-form" @submit.prevent="submit">
                    <label class="field">
                        <span>手机号</span>
                        <input
                            v-model="phone"
                            name="phone"
                            inputmode="numeric"
                            maxlength="11"
                            autocomplete="tel"
                            placeholder="11 位手机号"
                        >
                    </label>
                    <label class="field">
                        <span>验证码</span>
                        <input
                            v-model="code"
                            name="code"
                            inputmode="numeric"
                            maxlength="6"
                            autocomplete="one-time-code"
                            placeholder="6 位验证码"
                        >
                    </label>

                    <p v-if="error" class="login-error" role="alert">{{ error }}</p>

                    <button class="btn btn-primary btn-block login-submit" type="submit" :disabled="loading">
                        {{ loading ? '验票中…' : '进入清算台' }}
                    </button>
                </form>

                <div class="login-foot">
                    <span>DEMO ACCESS</span>
                    <span class="num">13800000000 / 13700000000 / 13900000000 · 123456</span>
                </div>

                <p class="login-note">
                    普通用户 13800000000、商户 13700000000（绑定 1 号店）、管理员 13900000000，验证码均为 123456。
                </p>
            </div>
        </section>
    </div>
</template>

<style scoped>
.login-stage {
    min-height: 100vh;
    display: grid;
    grid-template-columns: minmax(0, 1.12fr) minmax(420px, 0.88fr);
    background: var(--paper);
}

.poster {
    position: relative;
    overflow: hidden;
    display: flex;
    flex-direction: column;
    justify-content: space-between;
    gap: 36px;
    padding: clamp(28px, 5vw, 64px);
    background: var(--ink);
    color: var(--paper);
}

.poster::before {
    content: "";
    position: absolute;
    inset: 0;
    pointer-events: none;
    background-image:
        repeating-linear-gradient(118deg, transparent 0 11px, rgba(231, 238, 232, 0.045) 11px 12px),
        radial-gradient(circle at 82% 12%, rgba(170, 181, 255, 0.18), transparent 34%);
}

.poster::after {
    content: "FLASH / LEDGER / 2026";
    position: absolute;
    top: 50%;
    right: 16px;
    transform: translateY(-50%);
    writing-mode: vertical-rl;
    font-family: var(--font-num);
    font-size: 9px;
    letter-spacing: 0.28em;
    color: rgba(231, 238, 232, 0.32);
}

.poster-top,
.poster-foot {
    position: relative;
    z-index: 1;
    display: flex;
    justify-content: space-between;
    gap: 20px;
    color: rgba(231, 238, 232, 0.58);
    font-size: 10px;
    letter-spacing: 0.1em;
}

.poster-copy {
    position: relative;
    z-index: 1;
    max-width: 640px;
}

.poster-kicker {
    color: var(--cobalt-light);
}

.poster h1 {
    margin-top: 16px;
    font-size: clamp(44px, 5.6vw, 78px);
    line-height: 1.02;
    color: var(--paper);
    letter-spacing: -0.035em;
}

.poster-lede {
    max-width: 40ch;
    margin-top: 22px;
    color: rgba(231, 238, 232, 0.68);
    font-size: 14px;
    line-height: 1.8;
}

.specimen {
    position: relative;
    z-index: 1;
    display: grid;
    grid-template-columns: 84px minmax(0, 1fr) 130px;
    width: min(520px, 100%);
    min-height: 118px;
    background: var(--paper);
    color: var(--ink);
    transform: rotate(-2deg);
    box-shadow: 10px 10px 0 rgba(0, 0, 0, 0.22);
}

.specimen-stub {
    display: flex;
    flex-direction: column;
    justify-content: space-between;
    padding: 12px;
    border-right: 1px dashed var(--line-strong);
    color: var(--ink-2);
    font-size: 9px;
    letter-spacing: 0.1em;
}

.specimen-body {
    display: flex;
    flex-direction: column;
    justify-content: center;
    gap: 4px;
    padding: 14px 16px;
}

.specimen-shop {
    color: var(--ink-2);
    font-size: 11px;
}

.specimen-body strong {
    font-family: var(--font-display);
    font-size: 26px;
    font-weight: 600;
}

.specimen-note {
    color: var(--ink-3);
    font-size: 10px;
}

.specimen-value {
    position: relative;
    display: flex;
    align-items: baseline;
    justify-content: center;
    padding: 12px;
    border-left: 1px dashed var(--line);
    color: var(--cobalt);
}

.specimen-currency {
    font-family: var(--font-num);
    font-size: 13px;
}

.specimen-price {
    font-family: var(--font-num);
    font-size: 40px;
    line-height: 1;
}

.specimen-stamp {
    position: absolute;
    right: 10px;
    bottom: 12px;
    padding: 2px 5px;
    border: 1px solid var(--stamp);
    color: var(--stamp);
    font-family: var(--font-num);
    font-size: 9px;
    letter-spacing: 0.08em;
    transform: rotate(-8deg);
}

.login-panel {
    display: flex;
    align-items: center;
    justify-content: center;
    padding: clamp(28px, 5vw, 64px);
    background: var(--paper-2);
    border-left: 1px solid var(--line-strong);
}

.login-inner {
    width: min(370px, 100%);
}

.login-brand {
    display: flex;
    align-items: center;
    gap: 12px;
    margin-bottom: clamp(44px, 8vh, 92px);
}

.login-brand .brand-mark {
    color: var(--ink);
}

.login-brand div {
    display: flex;
    flex-direction: column;
    line-height: 1.3;
}

.login-brand strong {
    font-family: var(--font-display);
    font-size: 20px;
    font-weight: 600;
}

.login-brand-sub {
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.08em;
}

.login-heading h2 {
    margin-top: 9px;
    font-size: 38px;
}

.login-heading .muted {
    margin-top: 12px;
    font-size: 13px;
}

.login-form {
    display: grid;
    gap: 18px;
    margin-top: 30px;
}

.login-error {
    padding: 9px 12px;
    border-left: 3px solid var(--stamp);
    background: rgba(192, 57, 43, 0.07);
    color: var(--stamp);
    font-size: 12px;
}

.login-submit {
    margin-top: 4px;
    min-height: 48px;
    font-size: 14px;
}

.login-foot {
    display: flex;
    justify-content: space-between;
    gap: 12px;
    margin-top: 26px;
    padding-top: 14px;
    border-top: 1px solid var(--line);
    color: var(--ink-2);
    font-size: 10px;
    letter-spacing: 0.08em;
}

.login-note {
    margin-top: 28px;
    color: var(--ink-3);
    font-size: 11px;
    line-height: 1.7;
}

@media (max-width: 900px) {
    .login-stage {
        grid-template-columns: 1fr;
    }

    .poster {
        min-height: 46vh;
        padding: 28px 24px 36px;
    }

    .poster h1 {
        font-size: clamp(38px, 10vw, 54px);
    }

    .poster-lede {
        font-size: 13px;
    }

    .specimen {
        display: none;
    }

    .login-panel {
        padding: 38px 24px 48px;
        border-left: 0;
        border-top: 1px solid var(--line-strong);
    }

    .login-brand {
        margin-bottom: 36px;
    }
}

@media (max-width: 480px) {
    .poster-top .poster-no,
    .poster-foot span:last-child {
        display: none;
    }

    .login-heading h2 {
        font-size: 32px;
    }
}
</style>
<script setup>
import { computed } from 'vue';
import { RouterLink, useRouter } from 'vue-router';
import { authState, logout } from '../lib/auth';
import { todayLabel } from '../lib/format';

const router = useRouter();
const today = todayLabel();
const userName = computed(() => authState.user?.name || '演示用户');

const nav = computed(() => {
    const role = Number(authState.user?.role);
    if (role === 1) {
        return [
            { to: '/home', idx: '01', label: '首页' },
            { to: '/admin/orders', idx: '02', label: '订单管理' },
            { to: '/verify', idx: '03', label: '核销' },
            { to: '/admin', idx: '04', label: '后台' }
        ];
    }
    if (role === 2) {
        return [
            { to: '/home', idx: '01', label: '首页' },
            { to: '/merchant', idx: '02', label: '商户工作台' },
            { to: '/verify', idx: '03', label: '本店核销' }
        ];
    }
    if (role === 0) {
        return [
            { to: '/home', idx: '01', label: '首页' },
            { to: '/orders', idx: '02', label: '我的订单' }
        ];
    }
    return [{ to: '/home', idx: '01', label: '首页' }];
});

async function signOut() {
    await logout();
    router.replace('/login');
}
</script>

<template>
    <div class="shell">
        <aside class="spine" aria-label="主导航">
            <RouterLink class="spine-brand" to="/home" aria-label="闪券 FlashLedger 首页">
                <span class="brand-mark">F</span>
                <span class="brand-word">FLASH LEDGER</span>
            </RouterLink>

            <nav class="spine-nav">
                <RouterLink v-for="item in nav" :key="item.to" class="spine-link" :to="item.to">
                    <span class="idx">{{ item.idx }}</span>
                    <span>{{ item.label }}</span>
                </RouterLink>
            </nav>

            <div class="spine-foot">
                <span>FL / 2026</span>
                <button class="spine-logout" type="button" @click="signOut">退出</button>
            </div>
        </aside>

        <div class="main">
            <header class="utility">
                <div class="utility-left">
                    <span class="live-dot" aria-hidden="true"></span>
                    <span>清算台在线</span>
                    <span class="utility-sep" aria-hidden="true">/</span>
                    <span class="utility-date">{{ today }}</span>
                </div>
                <div class="utility-right">
                    <span class="user-name">{{ userName }}</span>
                    <button class="text-link" type="button" @click="signOut">退出</button>
                </div>
            </header>
            <main class="page">
                <slot />
            </main>
        </div>
    </div>
</template>
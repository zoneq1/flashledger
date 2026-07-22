import { createRouter, createWebHashHistory } from 'vue-router';
import { authState } from './lib/auth';
import LoginView from './views/LoginView.vue';
import HomeView from './views/HomeView.vue';
import VoucherView from './views/VoucherView.vue';
import OrdersView from './views/OrdersView.vue';
import VerifyView from './views/VerifyView.vue';
import AdminView from './views/AdminView.vue';
import AdminOrdersView from './views/AdminOrdersView.vue';
import MerchantView from './views/MerchantView.vue';

const routes = [
    { path: '/', redirect: '/home' },
    { path: '/login', name: 'login', component: LoginView },
    { path: '/home', name: 'home', component: HomeView },
    { path: '/voucher/:id', name: 'voucher', component: VoucherView },
    { path: '/orders', name: 'orders', component: OrdersView, meta: { roles: [0] } },
    { path: '/verify', name: 'verify', component: VerifyView, meta: { roles: [1, 2] } },
    { path: '/merchant', name: 'merchant', component: MerchantView, meta: { requiresMerchant: true } },
    { path: '/admin', name: 'admin', component: AdminView, meta: { requiresAdmin: true } },
    { path: '/admin/orders', name: 'admin-orders', component: AdminOrdersView, meta: { requiresAdmin: true } },
    { path: '/:pathMatch(.*)*', redirect: '/home' }
];

export const router = createRouter({
    history: createWebHashHistory(),
    routes,
    scrollBehavior() {
        return { top: 0 };
    }
});

router.beforeEach((to) => {
    const authed = Boolean(authState.token);
    if (!authed && to.name !== 'login') {
        return { name: 'login' };
    }
    if (authed && to.name === 'login') {
        return { name: authState.user?.role === 2 ? 'merchant' : 'home' };
    }
    // 角色页面按登录返回的 role 做前端拦截，服务端仍会二次校验
    if (to.meta.requiresAdmin && authState.user?.role !== 1) {
        return { name: 'home' };
    }
    if (to.meta.requiresMerchant && authState.user?.role !== 2) {
        return { name: 'home' };
    }
    if (Array.isArray(to.meta.roles) && !to.meta.roles.includes(Number(authState.user?.role))) {
        return { name: 'home' };
    }
    return true;
});
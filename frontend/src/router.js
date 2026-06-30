import { createRouter, createWebHashHistory } from 'vue-router';
import { authState } from './lib/auth';
import LoginView from './views/LoginView.vue';
import HomeView from './views/HomeView.vue';
import VoucherView from './views/VoucherView.vue';
import OrdersView from './views/OrdersView.vue';
import VerifyView from './views/VerifyView.vue';
import AdminView from './views/AdminView.vue';

const routes = [
    { path: '/', redirect: '/home' },
    { path: '/login', name: 'login', component: LoginView },
    { path: '/home', name: 'home', component: HomeView },
    { path: '/voucher/:id', name: 'voucher', component: VoucherView },
    { path: '/orders', name: 'orders', component: OrdersView },
    { path: '/verify', name: 'verify', component: VerifyView },
    { path: '/admin', name: 'admin', component: AdminView },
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
        return { name: 'home' };
    }
    return true;
});
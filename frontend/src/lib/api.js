const BASE = '/api/v1';
const TOKEN_KEY = 'fl_token';

const ORDER_STATUS_CODES = {
    PENDING: 1,
    PAID: 2,
    USED: 3,
    VERIFIED: 3,
    CANCELLED: 4,
    REFUND: 5,
    REFUNDING: 5,
    REFUNDED: 6
};

export class ApiError extends Error {
    constructor(code, message, traceId = '') {
        super(message);
        this.name = 'ApiError';
        this.code = code;
        this.traceId = traceId;
    }
}

function newRequestId() {
    if (globalThis.crypto && typeof globalThis.crypto.randomUUID === 'function') {
        return globalThis.crypto.randomUUID();
    }
    return `rid-${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

async function request(path, { method = 'GET', body, auth = true, idempotent = false } = {}) {
    const headers = { Accept: 'application/json' };
    if (body !== undefined) {
        headers['Content-Type'] = 'application/json';
    }
    if (auth) {
        const token = localStorage.getItem(TOKEN_KEY);
        if (token) {
            headers.Authorization = token;
        }
    }
    if (idempotent) {
        headers['X-Request-Id'] = newRequestId();
    }

    let response;
    try {
        response = await fetch(BASE + path, {
            method,
            headers,
            body: body === undefined ? undefined : JSON.stringify(body)
        });
    } catch (error) {
        throw new ApiError(50000, `网络异常：${error.message}`);
    }

    let payload = null;
    try {
        payload = await response.json();
    } catch {
        // 非 JSON 响应交给 HTTP 状态处理
    }

    if (!response.ok || !payload || payload.code !== 0) {
        const code = payload && typeof payload.code === 'number' ? payload.code : response.status;
        const message = payload && payload.msg ? payload.msg : `HTTP ${response.status}`;
        if (response.status === 401 || code === 40100) {
            window.dispatchEvent(new Event('fl:unauthorized'));
        }
        throw new ApiError(code, message, (payload && payload.traceId) || response.headers.get('X-Trace-Id') || '');
    }
    return payload.data;
}

function notImplemented(label) {
    return Promise.reject(new ApiError(50000, `演示壳：${label} 待接入`));
}

export const api = {
    login(payload) {
        return request('/auth/login', { method: 'POST', body: payload, auth: false });
    },

    listShops() {
        return request('/shop/list').then((list) => (list || []).map((shop) => ({
            ...shop,
            short: shop.shortName,
            desc: shop.description
        })));
    },

    listVouchers(shopId) {
        const query = shopId === undefined || shopId === null || shopId === ''
            ? ''
            : `?shopId=${encodeURIComponent(shopId)}`;
        return request(`/voucher/list${query}`);
    },

    getVoucher(id) {
        return request(`/voucher/${encodeURIComponent(id)}`);
    },

    listOrders(status) {
        const code = ORDER_STATUS_CODES[status] ?? status;
        const query = status === undefined || status === null || status === '' || status === 'ALL'
            ? ''
            : `&status=${encodeURIComponent(code)}`;
        return request(`/order/page?page=1&size=50${query}`);
    },

    getOrder(orderId) {
        return request(`/order/${encodeURIComponent(orderId)}`);
    },

    seckill(voucherId) {
        return request(`/seckill/${encodeURIComponent(voucherId)}`, { method: 'POST', idempotent: true });
    },

    createOrder(voucherId) {
        return request('/order', {
            method: 'POST',
            body: { voucherId },
            idempotent: true
        });
    },

    payOrder(orderId) {
        return request(`/order/${encodeURIComponent(orderId)}/pay`, { method: 'POST' });
    },

    cancelOrder(orderId) {
        return request(`/order/${encodeURIComponent(orderId)}/cancel`, { method: 'POST' });
    },

    refundOrder(orderId, reason) {
        return request(`/order/${encodeURIComponent(orderId)}/refund`, {
            method: 'POST',
            body: { reason }
        });
    },

    getSettlement(shopId, date) {
        const query = `?shopId=${encodeURIComponent(shopId)}&date=${encodeURIComponent(date)}`;
        return request(`/settlement/daily${query}`);
    },

    getSettlementOrders(shopId, date, status, page = 1, size = 10) {
        const params = new URLSearchParams({
            shopId: String(shopId),
            page: String(page),
            size: String(size)
        });
        if (date) {
            params.set('date', date);
        }
        if (status !== undefined && status !== null && status !== '' && status !== 'ALL') {
            params.set('status', String(status));
        }
        return request(`/settlement/orders?${params.toString()}`);
    },

    confirmSettlement(id) {
        return request(`/settlement/${encodeURIComponent(id)}/confirm`, { method: 'POST' });
    },

    runReconcile(voucherId) {
        const query = voucherId === undefined || voucherId === null || voucherId === ''
            ? ''
            : `?voucherId=${encodeURIComponent(voucherId)}`;
        return request(`/admin/reconcile/run${query}`, { method: 'POST' });
    },

    getReconcileDiff(voucherId) {
        const query = voucherId === undefined || voucherId === null || voucherId === ''
            ? ''
            : `?voucherId=${encodeURIComponent(voucherId)}`;
        return request(`/admin/reconcile/diff${query}`);
    },

    getAdminVouchers(shopId) {
        const query = shopId === undefined || shopId === null || shopId === ''
            ? ''
            : `?shopId=${encodeURIComponent(shopId)}`;
        return request(`/admin/voucher/list${query}`);
    },

    createVoucher(payload) {
        return request('/admin/voucher', { method: 'POST', body: payload });
    },

    publishVoucher(id, action) {
        return request(`/admin/voucher/${encodeURIComponent(id)}/publish`, {
            method: 'POST',
            body: { action }
        });
    },

    updateVoucher(id, payload) {
        return request(`/admin/voucher/${encodeURIComponent(id)}`, {
            method: 'PUT',
            body: payload
        });
    },

    verify(payload) {
        return request('/verify', { method: 'POST', body: payload });
    },

    revokeVerify(orderId) {
        return request(`/verify/${encodeURIComponent(orderId)}/revoke`, { method: 'POST' });
    },

    getMerchantVouchers() {
        return request('/merchant/voucher/list');
    },

    createMerchantVoucher(payload) {
        return request('/merchant/voucher', { method: 'POST', body: payload });
    },

    publishMerchantVoucher(id, action) {
        return request(`/merchant/voucher/${encodeURIComponent(id)}/publish`, {
            method: 'POST',
            body: { action }
        });
    },

    updateMerchantVoucher(id, payload) {
        return request(`/merchant/voucher/${encodeURIComponent(id)}`, {
            method: 'PUT',
            body: payload
        });
    },

    getMerchantReconcileDiff(voucherId) {
        const query = voucherId === undefined || voucherId === null || voucherId === ''
            ? ''
            : `?voucherId=${encodeURIComponent(voucherId)}`;
        return request(`/merchant/reconcile/diff${query}`);
    },

    listMerchants() {
        return request('/admin/merchant/list');
    },

    createMerchant(payload) {
        return request('/admin/merchant', { method: 'POST', body: payload });
    },

    updateMerchantShop(id, shopId) {
        return request(`/admin/merchant/${encodeURIComponent(id)}/shop`, {
            method: 'POST',
            body: { shopId }
        });
    },

    updateMerchantStatus(id, status) {
        return request(`/admin/merchant/${encodeURIComponent(id)}/status`, {
            method: 'POST',
            body: { status }
        });
    },

    updateShopCommissionRate(shopId, commissionRate) {
        return request(`/admin/shop/${encodeURIComponent(shopId)}/commission-rate`, {
            method: 'PUT',
            body: { commissionRate }
        });
    },

    listAdminOrders({ page = 1, size = 10, shopId, status, date } = {}) {
        const params = new URLSearchParams({
            page: String(page),
            size: String(size)
        });
        if (shopId !== undefined && shopId !== null && shopId !== '') {
            params.set('shopId', String(shopId));
        }
        if (status !== undefined && status !== null && status !== '' && status !== 'ALL') {
            params.set('status', String(status));
        }
        if (date) {
            params.set('date', date);
        }
        return request(`/admin/order/page?${params.toString()}`);
    },

    abandonRefund(orderId, reason) {
        return request(`/admin/refund/${encodeURIComponent(orderId)}/abandon`, {
            method: 'POST',
            body: { reason }
        });
    },

    joinWaitlist(voucherId) {
        return request(`/seckill/${encodeURIComponent(voucherId)}/waitlist`, { method: 'POST' });
    },

    getWaitlist(voucherId) {
        return request(`/seckill/${encodeURIComponent(voucherId)}/waitlist`);
    },

    leaveWaitlist(voucherId) {
        return request(`/seckill/${encodeURIComponent(voucherId)}/waitlist`, { method: 'DELETE' });
    },

    getWallet() {
        return request('/merchant/wallet');
    },

    getWalletLedger(page = 1, size = 20) {
        return request(`/merchant/wallet/ledger?page=${page}&size=${size}`);
    },

    withdraw(amount) {
        return request('/merchant/withdrawal', { method: 'POST', body: { amount } });
    },

    getMerchantWithdrawals(status, page = 1, size = 20) {
        const params = new URLSearchParams({ page: String(page), size: String(size) });
        if (status !== undefined && status !== null && status !== '' && status !== 'ALL') {
            params.set('status', String(status));
        }
        return request(`/merchant/withdrawal/page?${params.toString()}`);
    },

    getAdminWithdrawals(status, page = 1, size = 50, shopId) {
        const params = new URLSearchParams({ page: String(page), size: String(size) });
        if (status !== undefined && status !== null && status !== '' && status !== 'ALL') {
            params.set('status', String(status));
        }
        if (shopId !== undefined && shopId !== null && shopId !== '') {
            params.set('shopId', String(shopId));
        }
        return request(`/admin/withdrawal/page?${params.toString()}`);
    },

    approveWithdrawal(id) {
        return request(`/admin/withdrawal/${encodeURIComponent(id)}/approve`, { method: 'POST' });
    },

    rejectWithdrawal(id, reason) {
        return request(`/admin/withdrawal/${encodeURIComponent(id)}/reject`, {
            method: 'POST',
            body: { reason }
        });
    }
};
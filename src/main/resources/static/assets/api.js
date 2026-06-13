/* ==========================================================================
   FlashLedger 前端演示壳 — 数据与接口层
   --------------------------------------------------------------------------
   当前为纯静态演示：USE_MOCK = true 时全部读接口走本地 mock；
   写操作（下单/支付/退款/核销/对账/发布）一律 reject，提示“接口待接入”，
   不伪造成功，避免演示数据与真实履约混淆。

   与后端联调时只改 USE_MOCK = false；真实请求统一走 /api/v1，
   写操作自动带 X-Request-Id（对应文档 §7.5 的接口幂等键）。
   ========================================================================== */

export const USE_MOCK = true;
const BASE = '/api/v1';
const TOKEN_KEY = 'fl_token';

export class ApiError extends Error {
    constructor(code, message, traceId = '') {
        super(message);
        this.name = 'ApiError';
        this.code = code;
        this.traceId = traceId;
    }
}

/* --------------------------------------------------------------------------
   工具
   -------------------------------------------------------------------------- */

const HOUR = 60 * 60 * 1000;
const now = Date.now();
const iso = (ms) => new Date(ms).toISOString();
const ago = (minutes) => iso(now - minutes * 60 * 1000);

function sleep(ms = 260) {
    return new Promise((resolve) => window.setTimeout(resolve, ms));
}

function localDate(date = new Date()) {
    const pad = (n) => String(n).padStart(2, '0');
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

function newRequestId() {
    if (globalThis.crypto && typeof globalThis.crypto.randomUUID === 'function') {
        return globalThis.crypto.randomUUID();
    }
    return `rid-${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

/* --------------------------------------------------------------------------
   Mock 数据
   -------------------------------------------------------------------------- */

const shops = [
    {
        id: 1,
        name: '西溪湿地·摇橹船',
        short: '西溪',
        desc: '在芦苇与水巷之间慢下来，双人摇橹船含景区接驳。',
        area: '西湖区',
        tag: '5A 景区',
        cover: 'cover-1',
        voucherCount: 2,
        openTime: '08:00 - 17:30'
    },
    {
        id: 2,
        name: '西湖夜游·画舫',
        short: '西湖',
        desc: '夜航画舫，看雷峰塔与湖滨灯火，含讲解与茶点。',
        area: '上城区',
        tag: '夜游精选',
        cover: 'cover-2',
        voucherCount: 2,
        openTime: '18:00 - 21:30'
    }
];

const vouchers = [
    {
        id: 1,
        shopId: 1,
        shopName: '西溪湿地·摇橹船',
        title: '西溪湿地摇橹船双人票',
        subtitle: '含船票 2 张，周末通用，需提前 2 小时预约',
        price: 128,
        originalPrice: 180,
        stock: 37,
        total: 200,
        sold: 163,
        beginTime: iso(now - 2 * HOUR),
        endTime: iso(now + 3 * HOUR + 26 * 60 * 1000),
        tag: '限时秒杀',
        cover: 'cover-1',
        notice: '每单限购 1 张；未使用可在有效期内申请退款，核销后不可退。'
    },
    {
        id: 2,
        shopId: 1,
        shopName: '西溪湿地·摇橹船',
        title: '宋城千古情贵宾席（19:00 场）',
        subtitle: '含演出票 1 张，需在开场前 30 分钟取票',
        price: 320,
        originalPrice: 380,
        stock: 12,
        total: 100,
        sold: 88,
        beginTime: iso(now - 30 * 60 * 1000),
        endTime: iso(now + 5 * HOUR),
        tag: '演出票',
        cover: 'cover-3',
        notice: '演出票一经预订不可改签；未取票可在开场前 2 小时申请退款。'
    },
    {
        id: 3,
        shopId: 2,
        shopName: '西湖夜游·画舫',
        title: '西湖夜游船票·含讲解',
        subtitle: '19:30 班次，含 40 分钟湖上讲解与茶点',
        price: 88,
        originalPrice: 120,
        stock: 64,
        total: 300,
        sold: 236,
        beginTime: iso(now - 4 * HOUR),
        endTime: iso(now + 2 * HOUR + 10 * 60 * 1000),
        tag: '夜游精选',
        cover: 'cover-2',
        notice: '雨天正常发船；恶劣天气停航可全额退款。'
    },
    {
        id: 4,
        shopId: 2,
        shopName: '西湖夜游·画舫',
        title: '灵隐飞来峰联票',
        subtitle: '灵隐寺 + 飞来峰景区联票，当日有效',
        price: 45,
        originalPrice: 75,
        stock: 9,
        total: 150,
        sold: 141,
        beginTime: iso(now - 3 * HOUR),
        endTime: iso(now + 8 * HOUR),
        tag: '周末可用',
        cover: 'cover-4',
        notice: '联票需在景区入口核销；核销后不支持退款。'
    }
];

const orders = [
    {
        orderId: '1896321454187405313',
        voucherId: 1,
        voucherTitle: '西溪湿地摇橹船双人票',
        shopName: '西溪湿地·摇橹船',
        amount: 128.0,
        status: 2,
        createTime: ago(18),
        payTime: ago(16),
        useTime: null,
        verifyCode: 'K7F2M9QX4B1D',
        refundReason: ''
    },
    {
        orderId: '1896319876543210987',
        voucherId: 3,
        voucherTitle: '西湖夜游船票·含讲解',
        shopName: '西湖夜游·画舫',
        amount: 88.0,
        status: 1,
        createTime: ago(9),
        payTime: null,
        useTime: null,
        verifyCode: null,
        refundReason: ''
    },
    {
        orderId: '1896315023678945120',
        voucherId: 4,
        voucherTitle: '灵隐飞来峰联票',
        shopName: '西湖夜游·画舫',
        amount: 45.0,
        status: 3,
        createTime: ago(260),
        payTime: ago(258),
        useTime: ago(120),
        verifyCode: 'L3M8N2P6Q9R4',
        refundReason: ''
    },
    {
        orderId: '1896308745123698745',
        voucherId: 2,
        voucherTitle: '宋城千古情贵宾席（19:00 场）',
        shopName: '西溪湿地·摇橹船',
        amount: 320.0,
        status: 5,
        createTime: ago(520),
        payTime: ago(518),
        useTime: null,
        verifyCode: 'S9T4U7V2W5X8',
        refundReason: '行程有变，申请退款'
    },
    {
        orderId: '1896299988776655443',
        voucherId: 1,
        voucherTitle: '西溪湿地摇橹船双人票',
        shopName: '西溪湿地·摇橹船',
        amount: 128.0,
        status: 6,
        createTime: ago(1480),
        payTime: ago(1478),
        useTime: null,
        verifyCode: 'K7F2M9QX4B1D',
        refundReason: '天气原因取消'
    },
    {
        orderId: '1896287654321098765',
        voucherId: 3,
        voucherTitle: '西湖夜游船票·含讲解',
        shopName: '西湖夜游·画舫',
        amount: 88.0,
        status: 4,
        createTime: ago(1900),
        payTime: null,
        useTime: null,
        verifyCode: null,
        refundReason: ''
    }
];

const settlement = {
    date: localDate(),
    summary: {
        orderCount: 42,
        gmv: 5360.0,
        settled: 4986.4,
        refund: 373.6
    },
    records: [
        { orderId: '1896321454187405313', voucherTitle: '西溪湿地摇橹船双人票', amount: 128.0, commission: 6.4, net: 121.6, status: '已结算', time: ago(16) },
        { orderId: '1896315023678945120', voucherTitle: '灵隐飞来峰联票', amount: 45.0, commission: 2.25, net: 42.75, status: '已结算', time: ago(258) },
        { orderId: '1896308745123698745', voucherTitle: '宋城千古情贵宾席', amount: 320.0, commission: 16.0, net: 304.0, status: '退款中', time: ago(518) },
        { orderId: '1896299988776655443', voucherTitle: '西溪湿地摇橹船双人票', amount: 128.0, commission: 6.4, net: 121.6, status: '已退款', time: ago(1478) },
        { orderId: '1896287654321098765', voucherTitle: '西湖夜游船票·含讲解', amount: 88.0, commission: 4.4, net: 83.6, status: '已结算', time: ago(1900) }
    ]
};

const reconcile = {
    shopId: 1,
    date: localDate(),
    summary: {
        init: 600,
        sold: 487,
        redis: 112,
        inFlight: 1,
        diff: 2,
        status: '待处理'
    },
    records: [
        { voucherId: 1, title: '西溪湿地摇橹船双人票', init: 200, sold: 163, redis: 36, inFlight: 1, expected: 0, actual: 0, diff: 0, type: '库存', status: '一致' },
        { voucherId: 3, title: '西湖夜游船票·含讲解', init: 300, sold: 236, redis: 63, inFlight: 0, expected: 1, actual: 2, diff: 1, type: '库存差异', status: '待处理' },
        { voucherId: 2, title: '宋城千古情贵宾席', init: 100, sold: 88, redis: 13, inFlight: 0, expected: -1, actual: 0, diff: 1, type: 'Redis 多了', status: '待处理' }
    ]
};

const publishRows = [
    { id: 1, title: '西溪湿地摇橹船双人票', shopName: '西溪湿地·摇橹船', price: 128, stock: 37, status: '已上架' },
    { id: 2, title: '宋城千古情贵宾席（19:00 场）', shopName: '西溪湿地·摇橹船', price: 320, stock: 12, status: '已上架' },
    { id: 3, title: '西湖夜游船票·含讲解', shopName: '西湖夜游·画舫', price: 88, stock: 64, status: '已上架' },
    { id: 4, title: '灵隐飞来峰联票', shopName: '西湖夜游·画舫', price: 45, stock: 9, status: '已下架' }
];

/* --------------------------------------------------------------------------
   Mock 接口实现
   -------------------------------------------------------------------------- */

async function mockLogin({ phone, code } = {}) {
    await sleep(320);
    if (!/^1\d{10}$/.test(String(phone || '').trim())) {
        throw new ApiError(40001, '请输入 11 位手机号');
    }
    if (!String(code || '').trim()) {
        throw new ApiError(40001, '请输入验证码');
    }
    const suffix = String(phone).slice(-4);
    return {
        token: `mock.${Date.now()}.${suffix}`,
        user: {
            id: 1001,
            name: `演示用户 ${suffix}`,
            phone: String(phone)
        }
    };
}

async function mockListShops() {
    await sleep(220);
    return shops.map((shop) => ({ ...shop }));
}

async function mockListVouchers(shopId) {
    await sleep(240);
    const list = shopId === undefined || shopId === null || shopId === ''
        ? vouchers
        : vouchers.filter((item) => String(item.shopId) === String(shopId));
    return list.map((item) => ({ ...item }));
}

async function mockGetVoucher(id) {
    await sleep(220);
    const voucher = vouchers.find((item) => String(item.id) === String(id));
    if (!voucher) {
        throw new ApiError(40400, '券不存在或已下架');
    }
    return { ...voucher };
}

async function mockListOrders(status) {
    await sleep(260);
    const list = status === undefined || status === null || status === '' || status === 'ALL'
        ? orders
        : orders.filter((item) => Number(item.status) === Number(status));
    return {
        total: list.length,
        records: list.map((item) => ({ ...item }))
    };
}

async function mockGetOrder(orderId) {
    await sleep(220);
    const order = orders.find((item) => String(item.orderId) === String(orderId));
    if (!order) {
        throw new ApiError(40400, '订单不存在');
    }
    return { ...order };
}

async function mockGetSettlement(shopId, date) {
    await sleep(280);
    return {
        shopId: Number(shopId) || 1,
        date: date || settlement.date,
        summary: { ...settlement.summary },
        records: settlement.records.map((item) => ({ ...item }))
    };
}

async function mockGetReconcileDiff(voucherId) {
    await sleep(280);
    return {
        ...reconcile,
        shopId: Number(reconcile.shopId),
        voucherId: voucherId === undefined ? null : Number(voucherId),
        summary: { ...reconcile.summary },
        records: reconcile.records.map((item) => ({ ...item }))
    };
}

async function mockListPublish() {
    await sleep(240);
    return publishRows.map((item) => ({ ...item }));
}

function notImplemented(label) {
    return Promise.reject(new ApiError(50000, `演示壳：${label} 待接入`));
}

/* --------------------------------------------------------------------------
   真实请求
   -------------------------------------------------------------------------- */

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
        // 非 JSON 响应按 HTTP 状态处理，避免吞掉真正的错误
    }

    if (!response.ok || !payload || payload.code !== 0) {
        const code = payload && typeof payload.code === 'number' ? payload.code : response.status;
        const message = payload && payload.msg ? payload.msg : `HTTP ${response.status}`;
        throw new ApiError(code, message, (payload && payload.traceId) || response.headers.get('X-Trace-Id') || '');
    }
    return payload.data;
}

/* --------------------------------------------------------------------------
   对外接口
   -------------------------------------------------------------------------- */

export const api = {
    login(payload) {
        return USE_MOCK ? mockLogin(payload) : request('/auth/login', { method: 'POST', body: payload, auth: false });
    },

    listShops() {
        if (USE_MOCK) {
            return mockListShops();
        }
        return Promise.reject(new ApiError(50000, '文档暂无店铺列表接口，联调前需补 /api/v1/shop/list'));
    },

    listVouchers(shopId) {
        if (USE_MOCK) {
            return mockListVouchers(shopId);
        }
        const query = shopId === undefined || shopId === null || shopId === ''
            ? ''
            : `?shopId=${encodeURIComponent(shopId)}`;
        return request(`/voucher/list${query}`);
    },

    getVoucher(id) {
        return USE_MOCK ? mockGetVoucher(id) : request(`/voucher/${encodeURIComponent(id)}`);
    },

    listOrders(status) {
        if (USE_MOCK) {
            return mockListOrders(status);
        }
        const query = status === undefined || status === null || status === '' || status === 'ALL'
            ? ''
            : `&status=${encodeURIComponent(status)}`;
        return request(`/order/page?page=1&size=50${query}`);
    },

    getOrder(orderId) {
        return USE_MOCK ? mockGetOrder(orderId) : request(`/order/${encodeURIComponent(orderId)}`);
    },

    getSettlement(shopId, date) {
        if (USE_MOCK) {
            return mockGetSettlement(shopId, date);
        }
        return request(`/admin/settlement/daily?shopId=${encodeURIComponent(shopId)}&date=${encodeURIComponent(date)}`);
    },

    getReconcileDiff(voucherId) {
        if (USE_MOCK) {
            return mockGetReconcileDiff(voucherId);
        }
        const query = voucherId === undefined || voucherId === null || voucherId === ''
            ? ''
            : `&voucherId=${encodeURIComponent(voucherId)}`;
        return request(`/admin/reconcile/diff?shopId=1&date=${encodeURIComponent(localDate())}${query}`);
    },

    listPublish() {
        if (USE_MOCK) {
            return mockListPublish();
        }
        return Promise.reject(new ApiError(50000, '文档暂无券发布列表接口，联调前需补'));
    },

    seckill(voucherId) {
        if (USE_MOCK) {
            return notImplemented(`POST /api/v1/seckill/${voucherId}`);
        }
        return request(`/seckill/${encodeURIComponent(voucherId)}`, { method: 'POST', idempotent: true });
    },

    payOrder(orderId) {
        if (USE_MOCK) {
            return notImplemented(`POST /api/v1/order/${orderId}/pay`);
        }
        return request(`/order/${encodeURIComponent(orderId)}/pay`, { method: 'POST', idempotent: true });
    },

    cancelOrder(orderId) {
        if (USE_MOCK) {
            return notImplemented(`POST /api/v1/order/${orderId}/cancel`);
        }
        return request(`/order/${encodeURIComponent(orderId)}/cancel`, { method: 'POST', idempotent: true });
    },

    refundOrder(orderId) {
        if (USE_MOCK) {
            return notImplemented(`POST /api/v1/order/${orderId}/refund`);
        }
        return request(`/order/${encodeURIComponent(orderId)}/refund`, { method: 'POST', idempotent: true });
    },

    verify(payload) {
        if (USE_MOCK) {
            return notImplemented('POST /api/v1/verify');
        }
        return request('/verify', { method: 'POST', body: payload, idempotent: true });
    },

    runReconcile(shopId, date) {
        if (USE_MOCK) {
            return notImplemented('POST /api/v1/admin/reconcile/run');
        }
        return request('/admin/reconcile/run', {
            method: 'POST',
            body: { shopId, date },
            idempotent: true
        });
    },

    publishVoucher(voucherId, publish) {
        if (USE_MOCK) {
            return notImplemented(`POST /api/v1/admin/voucher/${voucherId}/publish`);
        }
        return request(`/admin/voucher/${encodeURIComponent(voucherId)}/publish`, {
            method: 'POST',
            body: { publish },
            idempotent: true
        });
    }
};
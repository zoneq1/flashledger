/* ==========================================================================
   FlashLedger 前端演示壳 — 路由、渲染与交互
   --------------------------------------------------------------------------
   hash 路由，无构建步骤：
     #/login  #/home  #/voucher/:id  #/orders  #/verify  #/admin
   读接口走 api.js（当前 mock）；写操作只提示“接口待接入”，不伪造成功。
   ========================================================================== */

import { api, ApiError } from './api.js';

const TOKEN_KEY = 'fl_token';
const USER_KEY = 'fl_user';

const STATUS_META = {
    1: { label: '待支付', cls: 'st-1' },
    2: { label: '已支付', cls: 'st-2' },
    3: { label: '已核销', cls: 'st-3' },
    4: { label: '已取消', cls: 'st-4' },
    5: { label: '退款中', cls: 'st-5' },
    6: { label: '已退款', cls: 'st-6' },
    PENDING: { label: '排队中', cls: 'st-pending' },
    PAID: { label: '已支付', cls: 'st-2' },
    USED: { label: '已核销', cls: 'st-3' },
    CANCELLED: { label: '已取消', cls: 'st-4' },
    REFUND: { label: '退款中', cls: 'st-5' },
    REFUNDED: { label: '已退款', cls: 'st-6' },
    UNKNOWN: { label: '未知', cls: 'st-4' }
};

const ORDER_FILTERS = [
    ['ALL', '全部'],
    ['1', '待支付'],
    ['2', '已支付'],
    ['3', '已核销'],
    ['4', '已取消'],
    ['5', '退款中'],
    ['6', '已退款']
];

const state = {
    user: readJson(USER_KEY),
    shops: [],
    vouchers: [],
    orders: [],
    orderTotal: 0,
    orderFilter: 'ALL',
    selectedOrder: null,
    adminTab: 'settlement',
    adminData: null
};

const view = document.getElementById('view');
const topbar = document.getElementById('topbar');
const userName = document.getElementById('user-name');
const toastEl = document.getElementById('toast');

let countdownTimer = null;
let toastTimer = null;
let renderVersion = 0;

/* --------------------------------------------------------------------------
   基础工具
   -------------------------------------------------------------------------- */

function readJson(key) {
    try {
        return JSON.parse(localStorage.getItem(key) || 'null');
    } catch {
        return null;
    }
}

function isAuthed() {
    return Boolean(localStorage.getItem(TOKEN_KEY));
}

function clearSession() {
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(USER_KEY);
    state.user = null;
    state.selectedOrder = null;
}

function handleAuthError(error) {
    if (error instanceof ApiError && (error.code === 40100 || error.code === 401)) {
        clearSession();
        location.replace('#/login');
        return true;
    }
    return false;
}

const ESCAPE_MAP = {
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;'
};

function esc(value) {
    return String(value ?? '').replace(/[&<>"']/g, (ch) => ESCAPE_MAP[ch]);
}

function fmtAmount(value) {
    const number = Number(value);
    if (!Number.isFinite(number)) {
        return '0';
    }
    return number.toLocaleString('zh-CN', { maximumFractionDigits: 2 });
}

function fmtMoney(value) {
    const number = Number(value);
    if (!Number.isFinite(number)) {
        return '0.00';
    }
    return number.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
}

function fmtTime(value) {
    if (!value) {
        return '—';
    }
    const date = new Date(value);
    if (Number.isNaN(date.getTime())) {
        return String(value);
    }
    return date.toLocaleString('zh-CN', {
        year: 'numeric',
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
        hour12: false
    });
}

function localDate(date = new Date()) {
    const pad = (n) => String(n).padStart(2, '0');
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

function statusMeta(status) {
    return STATUS_META[String(status)] || { label: String(status ?? '未知'), cls: 'st-4' };
}

function statusChip(status) {
    const meta = statusMeta(status);
    return `<span class="chip ${meta.cls}">${esc(meta.label)}</span>`;
}

function bizChip(text) {
    const map = {
        已结算: 'st-3',
        退款中: 'st-5',
        已退款: 'st-6',
        已上架: 'st-3',
        已下架: 'st-4',
        一致: 'st-3',
        待处理: 'st-5'
    };
    return `<span class="chip ${map[text] || 'st-2'}">${esc(text)}</span>`;
}

function signed(value) {
    const number = Number(value) || 0;
    return number > 0 ? `+${number}` : String(number);
}

function pad2(number) {
    return String(number).padStart(2, '0');
}

function formatDuration(ms) {
    const totalSeconds = Math.max(0, Math.floor(ms / 1000));
    const hours = Math.floor(totalSeconds / 3600);
    const minutes = Math.floor((totalSeconds % 3600) / 60);
    const seconds = totalSeconds % 60;
    return `${pad2(hours)}:${pad2(minutes)}:${pad2(seconds)}`;
}

function showToast(message, type = 'info') {
    toastEl.textContent = message;
    toastEl.className = `toast show ${type}`;
    window.clearTimeout(toastTimer);
    toastTimer = window.setTimeout(() => {
        toastEl.className = 'toast';
    }, 2800);
}

/* --------------------------------------------------------------------------
   路由
   -------------------------------------------------------------------------- */

function parseRoute() {
    const raw = location.hash.replace(/^#/, '') || '/home';
    const [pathPart, queryPart = ''] = raw.split('?');
    const parts = pathPart.split('/').filter(Boolean);
    return {
        name: parts[0] || 'home',
        id: parts[1] || '',
        query: new URLSearchParams(queryPart)
    };
}

function stopCountdown() {
    if (countdownTimer) {
        window.clearInterval(countdownTimer);
        countdownTimer = null;
    }
}

function startCountdown(endTime) {
    stopCountdown();
    const el = view.querySelector('[data-countdown]');
    if (!el) {
        return;
    }
    const end = new Date(endTime).getTime();
    if (!Number.isFinite(end)) {
        el.textContent = '时间待定';
        return;
    }
    const tick = () => {
        const left = end - Date.now();
        if (left <= 0) {
            el.classList.add('ended');
            el.textContent = '已结束';
            stopCountdown();
            return;
        }
        el.innerHTML = `${formatDuration(left)}<small> 后结束</small>`;
    };
    tick();
    countdownTimer = window.setInterval(tick, 1000);
}

async function render() {
    const version = ++renderVersion;
    stopCountdown();

    const route = parseRoute();
    const authed = isAuthed();

    if (!authed && route.name !== 'login') {
        location.replace('#/login');
        return;
    }
    if (authed && route.name === 'login') {
        location.replace('#/home');
        return;
    }

    updateChrome(route, authed);

    if (route.name === 'login') {
        view.innerHTML = loginTemplate();
        return;
    }

    view.innerHTML = loadingTemplate();

    try {
        if (route.name === 'home') {
            await renderHome(version);
        } else if (route.name === 'voucher') {
            await renderVoucherPage(route, version);
        } else if (route.name === 'orders') {
            await renderOrdersPage(route, version);
        } else if (route.name === 'verify') {
            renderVerifyPage();
        } else if (route.name === 'admin') {
            await renderAdminPage(route, version);
        } else {
            location.replace('#/home');
        }
    } catch (error) {
        if (handleAuthError(error)) {
            return;
        }
        if (version === renderVersion) {
            view.innerHTML = errorTemplate(error);
        }
    }
}

function updateChrome(route, authed) {
    topbar.hidden = !authed;
    document.body.classList.toggle('login-mode', !authed);

    if (state.user && state.user.name) {
        userName.textContent = state.user.name;
    } else {
        userName.textContent = '演示用户';
    }

    const navKey = route.name === 'voucher' ? 'home' : route.name;
    document.querySelectorAll('[data-nav]').forEach((link) => {
        link.classList.toggle('active', link.dataset.nav === navKey);
    });
}

/* --------------------------------------------------------------------------
   首页
   -------------------------------------------------------------------------- */

async function renderHome(version) {
    const shops = await api.listShops();
    if (version !== renderVersion) {
        return;
    }
    const groups = await Promise.all((shops || []).map((shop) => api.listVouchers(shop.id)));
    if (version !== renderVersion) {
        return;
    }
    state.shops = shops || [];
    state.vouchers = groups.flat();
    view.innerHTML = homeTemplate(state.shops, state.vouchers);
}

function homeTemplate(shops, vouchers) {
    const totalStock = vouchers.reduce((sum, item) => sum + Number(item.stock || 0), 0);
    const cheapest = vouchers.length
        ? Math.min(...vouchers.map((item) => Number(item.price) || 0))
        : 0;
    const featured = vouchers[0];

    return `
        <section class="hero">
            <div>
                <p class="eyebrow">FLASHLEDGER · 秒杀券</p>
                <h1>今天，去抢一张<br><span>值得出发的券</span></h1>
                <p>高并发券交易履约平台。店铺、券、秒杀与订单已经接入真实接口，退款、核销与对账按 W4 继续接入。</p>
                <div class="hero-stats">
                    <div class="hero-stat">
                        <strong>${shops.length}</strong>
                        <span>合作店铺</span>
                    </div>
                    <div class="hero-stat">
                        <strong>${vouchers.length}</strong>
                        <span>在售券</span>
                    </div>
                    <div class="hero-stat">
                        <strong>${totalStock}</strong>
                        <span>剩余库存</span>
                    </div>
                    <div class="hero-stat">
                        <strong>¥${fmtAmount(cheapest)}</strong>
                        <span>最低到手价</span>
                    </div>
                </div>
            </div>
            <div class="hero-art" aria-hidden="true">
                <div class="ticket-stack">
                    <div class="ticket">
                        <div class="ticket-label">FLASH DEAL</div>
                        <div class="ticket-price">¥${fmtAmount(featured ? featured.price : 0)}<small>起</small></div>
                        <div class="ticket-line"><span>演示券</span><span>限时</span></div>
                    </div>
                    <div class="ticket">
                        <div class="ticket-label">WEEKEND</div>
                        <div class="ticket-price">¥${fmtAmount(vouchers[1] ? vouchers[1].price : 0)}<small>起</small></div>
                        <div class="ticket-line"><span>周末可用</span><span>可退</span></div>
                    </div>
                    <div class="ticket">
                        <div class="ticket-label">NIGHT TOUR</div>
                        <div class="ticket-price">¥${fmtAmount(vouchers[2] ? vouchers[2].price : 0)}<small>起</small></div>
                        <div class="ticket-line"><span>夜游精选</span><span>含讲解</span></div>
                    </div>
                </div>
            </div>
        </section>

        <section class="section">
            <div class="section-head">
                <div>
                    <h2>合作店铺</h2>
                    <p class="muted small">先选店铺，再挑一张今天想去的券。</p>
                </div>
                <span class="muted small">实时数据 · ${shops.length} 家</span>
            </div>
            ${shops.length
                ? `<div class="shop-grid">${shops.map(shopCard).join('')}</div>`
                : emptyTemplate('还没有店铺', '接入 /api/v1/shop/list 后，这里会展示真实店铺。')}
        </section>

        <section class="section">
            <div class="section-head">
                <div>
                    <h2>正在抢</h2>
                    <p class="muted small">价格与库存来自后端，点击券卡进入详情。</p>
                </div>
                <span class="muted small">${vouchers.length} 张券</span>
            </div>
            ${vouchers.length
                ? `<div class="voucher-grid">${vouchers.map(voucherCard).join('')}</div>`
                : emptyTemplate('暂时没有在售券', '等运营把券上架后，这里会出现可抢的券。')}
        </section>
    `;
}

function shopCard(shop) {
    const initial = String(shop.short || shop.name || '店').slice(0, 1);
    return `
        <article class="shop-card">
            <div class="shop-cover ${esc(shop.cover || 'cover-1')}">
                <em>${esc(shop.tag || '合作商户')}</em>
                ${esc(initial)}
            </div>
            <div class="shop-body">
                <h3>${esc(shop.name)}</h3>
                <p>${esc(shop.desc)}</p>
                <div class="shop-meta">
                    <span>${esc(shop.area)}</span>
                    <span>${esc(shop.openTime)}</span>
                    <span>${esc(shop.voucherCount ?? 0)} 张券</span>
                </div>
            </div>
        </article>
    `;
}

function voucherCard(voucher) {
    const soldOut = Number(voucher.stock) <= 0;
    return `
        <article class="voucher-card"
                 data-action="open-voucher"
                 data-id="${esc(voucher.id)}"
                 role="link"
                 tabindex="0"
                 aria-label="${esc(voucher.title)}">
            <div class="voucher-cover ${esc(voucher.cover || 'cover-1')}">
                <span class="voucher-tag">${esc(voucher.tag)}</span>
                <span class="voucher-price">¥${fmtAmount(voucher.price)}<small>起</small></span>
            </div>
            <div class="voucher-body">
                <span class="shop-line">${esc(voucher.shopName)}</span>
                <h3>${esc(voucher.title)}</h3>
                <p class="sub">${esc(voucher.subtitle)}</p>
                <div class="voucher-foot">
                    <span class="strike">门市价 ¥${fmtAmount(voucher.originalPrice)}</span>
                    <span class="stock">${soldOut ? '已抢光' : `剩 ${esc(voucher.stock)} 张`}</span>
                </div>
            </div>
        </article>
    `;
}

/* --------------------------------------------------------------------------
   券详情
   -------------------------------------------------------------------------- */

async function renderVoucherPage(route, version) {
    if (!route.id) {
        location.replace('#/home');
        return;
    }
    const voucher = await api.getVoucher(route.id);
    if (version !== renderVersion) {
        return;
    }
    const shop = state.shops.find((item) => String(item.id) === String(voucher.shopId)) || {
        name: voucher.shopName,
        tag: '合作商户',
        area: '杭州'
    };
    view.innerHTML = voucherTemplate(voucher, shop);
    startCountdown(voucher.endTime);
}

function voucherTemplate(voucher, shop) {
    const begin = new Date(voucher.beginTime).getTime();
    const end = new Date(voucher.endTime).getTime();
    const current = Date.now();
    const notStarted = Number.isFinite(begin) && begin > current;
    const ended = Number.isFinite(end) && end <= current;
    const soldOut = Number(voucher.stock) <= 0;
    const isSeckill = Number(voucher.type) === 1;

    let buttonText = isSeckill ? '立即抢购' : '立即下单';
    let disabled = false;
    if (soldOut) {
        buttonText = '已售罄';
        disabled = true;
    } else if (ended) {
        buttonText = '已结束';
        disabled = true;
    } else if (notStarted) {
        buttonText = '未开始';
        disabled = true;
    }

    const shopName = shop.name || voucher.shopName;
    const shopTag = shop.tag || '合作商户';
    const shopArea = shop.area || '杭州';

    return `
        <div class="breadcrumb">
            <a href="#/home">首页</a>
            <span>/</span>
            <a href="#/home">${esc(shopName)}</a>
            <span>/</span>
            <span>${esc(voucher.title)}</span>
        </div>

        <section class="detail-grid">
            <div class="detail-cover ${esc(voucher.cover || 'cover-1')}">
                <span class="cover-eyebrow">${esc(shopTag)} · ${esc(shopArea)}</span>
                <h2>${esc(voucher.title)}</h2>
                <p>${esc(voucher.subtitle)}</p>
                <div class="cover-bottom">
                    <div>
                        <div class="big-price">¥${fmtAmount(voucher.price)}<small>起</small></div>
                        <div class="cover-note">门市价 ¥${fmtAmount(voucher.originalPrice)}</div>
                    </div>
                    <div class="cover-note">
                        已售 ${esc(voucher.sold)} / ${esc(voucher.total)}<br>
                        剩余库存 ${esc(voucher.stock)} 张
                    </div>
                </div>
            </div>

            <div class="detail-info">
                <span class="shop-line">${esc(shopName)}</span>
                <h1>${esc(voucher.title)}</h1>
                <p class="sub">${esc(voucher.subtitle)}</p>

                <div class="price-row">
                    <span class="price">¥${fmtAmount(voucher.price)}<small>起</small></span>
                    <span class="strike">门市价 ¥${fmtAmount(voucher.originalPrice)}</span>
                </div>

                <div class="detail-meta">
                    <div>
                        <span>剩余库存</span>
                        <strong>${esc(voucher.stock)} 张</strong>
                    </div>
                    <div>
                        <span>已售</span>
                        <strong>${esc(voucher.sold)} 张</strong>
                    </div>
                    <div>
                        <span>开始时间</span>
                        <strong>${fmtTime(voucher.beginTime)}</strong>
                    </div>
                    <div>
                        <span>结束时间</span>
                        <strong>${fmtTime(voucher.endTime)}</strong>
                    </div>
                </div>

                <div class="countdown" data-countdown="${esc(voucher.endTime)}">--:--:-- <small>后结束</small></div>

                <div class="buy-row">
                    <button class="btn btn-primary"
                            type="button"
                            data-action="${isSeckill ? 'seckill' : 'order'}"
                            data-id="${esc(voucher.id)}"
                            ${disabled ? 'disabled' : ''}>${buttonText}</button>
                    <span class="muted small">${disabled ? '当前不可购买，按钮已置灰。' : (isSeckill ? '真实接口：成功后进入订单排队。' : '真实接口：下单后 30 分钟内完成支付。')}</span>
                </div>

                <div class="notice">${esc(voucher.notice)}</div>
            </div>
        </section>

        <section class="section">
            <div class="section-head">
                <div>
                    <h2>购买与履约说明</h2>
                    <p class="muted small">对应文档 §4.3 库存、§4.4 状态机与 §4.3.4 退款口径。</p>
                </div>
            </div>
            <div class="rule-grid">
                <article class="rule-card">
                    <h3>秒杀库存</h3>
                    <p>Redis 预扣 + 数据库最终扣减；支付超时回补库存，退款成功按幂等位回补一次。</p>
                </article>
                <article class="rule-card">
                    <h3>下单幂等</h3>
                    <p>同一用户同一券只允许一个有效订单；接口重试由 X-Request-Id 与数据库唯一索引兜底。</p>
                </article>
                <article class="rule-card">
                    <h3>退款规则</h3>
                    <p>未核销订单可申请退款；退款失败停“退款中”，人工处理，不自动回滚到已支付/已核销。</p>
                </article>
            </div>
        </section>
    `;
}

/* --------------------------------------------------------------------------
   订单
   -------------------------------------------------------------------------- */

async function renderOrdersPage(route, version) {
    const statusParam = route.query.get('status');
    const openId = route.query.get('open');
    const allowed = ORDER_FILTERS.map(([value]) => value);
    state.orderFilter = statusParam && allowed.includes(statusParam) ? statusParam : 'ALL';

    const data = await api.listOrders(state.orderFilter === 'ALL' ? undefined : state.orderFilter);
    if (version !== renderVersion) {
        return;
    }
    state.orders = data.records || [];
    state.orderTotal = Number(data.total ?? state.orders.length);
    state.selectedOrder = null;
    view.innerHTML = ordersTemplate();
    if (openId) {
        await openOrder(openId);
    }
}

function renderOrdersView() {
    view.innerHTML = ordersTemplate();
}

function ordersTemplate() {
    const activeFilter = String(state.orderFilter);
    const filters = ORDER_FILTERS.map(([value, label]) => `
        <button class="filter-chip ${activeFilter === value ? 'active' : ''}"
                type="button"
                data-action="filter-orders"
                data-status="${value}">${label}</button>
    `).join('');

    return `
        <section class="page-head">
            <div>
                <p class="eyebrow">MY ORDERS</p>
                <h1>我的订单</h1>
                <p class="muted">共 ${state.orderTotal} 笔 · 点击任意订单查看履约详情</p>
            </div>
            <button class="btn btn-ghost btn-sm" type="button" data-action="refresh-orders">刷新</button>
        </section>

        <div class="filter-row">${filters}</div>

        ${state.orders.length
            ? `<div class="table-wrap">
                   <table>
                       <thead>
                           <tr>
                               <th>订单号</th>
                               <th>券</th>
                               <th>金额</th>
                               <th>状态</th>
                               <th>下单时间</th>
                           </tr>
                       </thead>
                       <tbody>${state.orders.map(orderRow).join('')}</tbody>
                   </table>
               </div>`
            : emptyTemplate('这个状态没有订单', '切换筛选条件，或去首页挑一张券。')}

        ${state.selectedOrder ? drawerTemplate(state.selectedOrder) : ''}
    `;
}

function orderRow(order) {
    return `
        <tr data-action="open-order" data-id="${esc(order.orderId)}">
            <td><span class="order-id">${esc(order.orderId)}</span></td>
            <td>
                <span class="order-voucher">
                    <strong>${esc(order.voucherTitle)}</strong>
                    <small>${esc(order.shopName)}</small>
                </span>
            </td>
            <td><span class="money">¥${fmtMoney(order.amount)}</span></td>
            <td>${statusChip(order.status)}</td>
            <td>${fmtTime(order.createTime)}</td>
        </tr>
    `;
}

function drawerTemplate(order) {
    const actions = [];
    if (order.status === 'PENDING') {
        actions.push(
            `<button class="btn btn-ghost btn-sm" type="button" data-action="cancel" data-id="${esc(order.orderId)}">取消订单</button>`,
            `<button class="btn btn-primary btn-sm" type="button" data-action="pay" data-id="${esc(order.orderId)}">支付（演示）</button>`
        );
    }
    if (order.status === 'PAID') {
        actions.push(
            `<button class="btn btn-ghost btn-sm" type="button" data-action="refund" data-id="${esc(order.orderId)}">退款（演示）</button>`
        );
    }
    actions.push(
        `<button class="btn btn-ghost btn-sm" type="button" data-action="close-drawer">关闭</button>`
    );

    return `
        <div class="drawer-mask" data-action="close-drawer"></div>
        <aside class="drawer" role="dialog" aria-modal="true" aria-label="订单详情">
            <div class="drawer-head">
                <div>
                    <p class="eyebrow">ORDER DETAIL</p>
                    <h2>订单详情</h2>
                </div>
                <button class="drawer-close" type="button" data-action="close-drawer" aria-label="关闭">×</button>
            </div>

            <div class="drawer-body">
                <dl class="kv"><dt>订单号</dt><dd>${esc(order.orderId)}</dd></dl>
                <dl class="kv"><dt>券</dt><dd>${esc(order.voucherTitle)}</dd></dl>
                <dl class="kv"><dt>店铺</dt><dd>${esc(order.shopName)}</dd></dl>
                <dl class="kv"><dt>金额</dt><dd>¥${fmtMoney(order.amount)}</dd></dl>
                <dl class="kv"><dt>状态</dt><dd>${statusChip(order.status)}</dd></dl>
                <dl class="kv"><dt>下单时间</dt><dd>${fmtTime(order.createTime)}</dd></dl>
                <dl class="kv"><dt>支付时间</dt><dd>${fmtTime(order.payTime)}</dd></dl>
                <dl class="kv"><dt>核销时间</dt><dd>${fmtTime(order.useTime)}</dd></dl>
                <dl class="kv"><dt>券码</dt><dd>${order.verifyCode ? `<span class="order-id">${esc(order.verifyCode)}</span>` : '支付后生成'}</dd></dl>
                ${order.refundReason ? `<dl class="kv"><dt>退款原因</dt><dd>${esc(order.refundReason)}</dd></dl>` : ''}
            </div>

            <div class="drawer-actions">${actions.join('')}</div>
        </aside>
    `;
}

async function openOrder(orderId) {
    try {
        const order = await api.getOrder(orderId);
        state.selectedOrder = order;
        if (parseRoute().name === 'orders') {
            renderOrdersView();
        }
    } catch (error) {
        if (handleAuthError(error)) {
            return;
        }
        showToast(error.message || '订单加载失败', 'error');
    }
}

/* --------------------------------------------------------------------------
   核销台
   -------------------------------------------------------------------------- */

function renderVerifyPage() {
    view.innerHTML = `
        <section class="page-head">
            <div>
                <p class="eyebrow">VERIFY DESK</p>
                <h1>核销台</h1>
                <p class="muted">核销接口在 W4 接入；当前不展示演示数据，也不伪造核销结果。</p>
            </div>
            <span class="chip st-4">W4 待接入</span>
        </section>
        ${emptyTemplate('核销尚未接入', 'W4 接入券码核销与幂等校验后，这里再开放输入。')}
    `;
}

function verifyTemplate() {
    return `
        <section class="page-head">
            <div>
                <p class="eyebrow">VERIFY DESK</p>
                <h1>核销台</h1>
                <p class="muted">输入券码核销；演示壳不会真正调用核销接口。</p>
            </div>
            <span class="chip st-2">演示数据</span>
        </section>

        <div class="verify-grid">
            <section class="panel">
                <p class="eyebrow">INPUT</p>
                <h2>输入券码</h2>
                <p class="muted">券码来自“已支付”订单，支付成功后异步生成；已核销的券再次核销会被拒绝。</p>
                <form class="verify-form" id="verify-form">
                    <label class="field">
                        <span>券码</span>
                        <input class="code-input"
                               name="verifyCode"
                               value="K7F2M9QX4B1D"
                               maxlength="32"
                               autocomplete="off"
                               spellcheck="false"
                               required>
                    </label>
                    <label class="field">
                        <span>门店</span>
                        <select name="shopId">
                            <option value="1">西溪湿地·摇橹船</option>
                            <option value="2">西湖夜游·画舫</option>
                        </select>
                    </label>
                    <button class="btn btn-primary" type="submit">核销券码</button>
                </form>
            </section>

            <section class="panel">
                <p class="eyebrow">RESULT</p>
                <h2>核销结果</h2>
                <p class="muted">真实接入后，这里会展示订单号、券码、核销时间与操作人。</p>
                <div class="verify-result" id="verify-result">
                    <span class="result-icon">?</span>
                    <h3>等待核销</h3>
                    <p>输入券码后点击“核销券码”。当前为演示壳，提交只会提示接口待接入，不会产生核销记录。</p>
                </div>
            </section>
        </div>
    `;
}

async function handleVerify(form) {
    const data = new FormData(form);
    const verifyCode = String(data.get('verifyCode') || '').trim().toUpperCase();
    const shopId = Number(data.get('shopId') || 1);
    const box = document.getElementById('verify-result');
    const button = form.querySelector('button[type="submit"]');

    if (!verifyCode) {
        showToast('请输入券码', 'error');
        return;
    }

    button.disabled = true;
    button.textContent = '核销中…';

    try {
        const result = await api.verify({ verifyCode, shopId });
        box.className = 'verify-result success';
        box.innerHTML = `
            <span class="result-icon">✓</span>
            <h3>核销成功</h3>
            <p>订单 ${esc(result?.orderId || '—')} 已完成核销。</p>
        `;
        showToast('核销成功', 'success');
    } catch (error) {
        box.className = 'verify-result error';
        box.innerHTML = `
            <span class="result-icon">!</span>
            <h3>核销失败</h3>
            <p>${esc(error.message || '接口异常')}</p>
        `;
        showToast(error.message || '核销失败', 'error');
    } finally {
        button.disabled = false;
        button.textContent = '核销券码';
    }
}

/* --------------------------------------------------------------------------
   后台
   -------------------------------------------------------------------------- */

async function renderAdminPage(route, version) {
    if (version !== renderVersion) {
        return;
    }
    view.innerHTML = `
        <section class="page-head">
            <div>
                <p class="eyebrow">OPERATIONS</p>
                <h1>后台</h1>
                <p class="muted">日结、对账、券发布在 W4 接入；当前不展示演示数据。</p>
            </div>
            <span class="chip st-4">W4 待接入</span>
        </section>
        ${emptyTemplate('后台尚未接入', 'W4 接入日结、对账差异与券发布后，这里再开放。')}
    `;
}

function adminTemplate() {
    return `
        <section class="page-head">
            <div>
                <p class="eyebrow">OPERATIONS</p>
                <h1>后台</h1>
                <p class="muted">日结、对账、券发布的最小演示视图，数据来自本地 mock。</p>
            </div>
            <span class="chip st-2">演示数据</span>
        </section>

        <nav class="tabs" aria-label="后台视图">
            ${adminTabButton('settlement', '日结')}
            ${adminTabButton('reconcile', '对账')}
            ${adminTabButton('publish', '发布')}
        </nav>

        ${adminPanel()}
    `;
}

function adminTabButton(tab, label) {
    return `
        <button class="tab ${state.adminTab === tab ? 'active' : ''}"
                type="button"
                data-action="admin-tab"
                data-tab="${tab}">${label}</button>
    `;
}

function adminPanel() {
    if (!state.adminData) {
        return emptyTemplate('暂无数据', '后台数据还没有加载完成。');
    }
    if (state.adminTab === 'settlement') {
        return settlementPanel(state.adminData);
    }
    if (state.adminTab === 'reconcile') {
        return reconcilePanel(state.adminData);
    }
    return publishPanel(state.adminData);
}

function summaryCard(label, value, unit = '', money = false) {
    return `
        <div class="summary-card">
            <div class="label">${esc(label)}</div>
            <div class="value">${money ? '¥' : ''}${fmtAmount(value)}${unit ? `<small>${esc(unit)}</small>` : ''}</div>
        </div>
    `;
}

function settlementPanel(data) {
    const summary = data.summary || {};
    const records = data.records || [];
    return `
        <div class="summary-grid">
            ${summaryCard('订单数', summary.orderCount, '笔')}
            ${summaryCard('成交总额', summary.gmv, '元', true)}
            ${summaryCard('已结算', summary.settled, '元', true)}
            ${summaryCard('退款', summary.refund, '元', true)}
        </div>

        <div class="admin-toolbar">
            <span class="muted">数据日期 ${esc(data.date)} · 店铺 #${esc(data.shopId ?? 1)}</span>
            <span class="muted">日结口径：成交 − 退款 − 佣金</span>
        </div>

        <div class="table-wrap">
            <table>
                <thead>
                    <tr>
                        <th>订单号</th>
                        <th>券</th>
                        <th>成交金额</th>
                        <th>佣金</th>
                        <th>商家净额</th>
                        <th>状态</th>
                        <th>时间</th>
                    </tr>
                </thead>
                <tbody>
                    ${records.map((row) => `
                        <tr>
                            <td><span class="order-id">${esc(row.orderId)}</span></td>
                            <td>${esc(row.voucherTitle)}</td>
                            <td><span class="money">¥${fmtMoney(row.amount)}</span></td>
                            <td>¥${fmtMoney(row.commission)}</td>
                            <td>¥${fmtMoney(row.net)}</td>
                            <td>${bizChip(row.status)}</td>
                            <td>${fmtTime(row.time)}</td>
                        </tr>
                    `).join('')}
                </tbody>
            </table>
        </div>
    `;
}

function reconcilePanel(data) {
    const summary = data.summary || {};
    const records = data.records || [];
    return `
        <div class="summary-grid">
            ${summaryCard('初始库存', summary.init, '张')}
            ${summaryCard('已售', summary.sold, '张')}
            ${summaryCard('Redis 剩余', summary.redis, '张')}
            ${summaryCard('差异', summary.diff, '张')}
        </div>

        <div class="admin-toolbar">
            <span class="muted">对账日期 ${esc(data.date)} · 店铺 #${esc(data.shopId)} · 当前判定 ${bizChip(summary.status || '一致')}</span>
            <button class="btn btn-secondary btn-sm" type="button" data-action="run-reconcile">触发对账</button>
        </div>

        <div class="table-wrap">
            <table>
                <thead>
                    <tr>
                        <th>券</th>
                        <th>初始</th>
                        <th>已售</th>
                        <th>Redis</th>
                        <th>在途</th>
                        <th>期望</th>
                        <th>实际</th>
                        <th>差异</th>
                        <th>判定</th>
                    </tr>
                </thead>
                <tbody>
                    ${records.map((row) => {
                        const diff = Number(row.diff) || 0;
                        const diffClass = diff === 0 ? 'diff-zero' : 'diff-pos';
                        return `
                            <tr>
                                <td>${esc(row.title)}</td>
                                <td>${esc(row.init)}</td>
                                <td>${esc(row.sold)}</td>
                                <td>${esc(row.redis)}</td>
                                <td>${esc(row.inFlight)}</td>
                                <td>${esc(row.expected)}</td>
                                <td>${esc(row.actual)}</td>
                                <td><span class="${diffClass}">${signed(diff)}</span></td>
                                <td>${bizChip(row.status)}</td>
                            </tr>
                        `;
                    }).join('')}
                </tbody>
            </table>
        </div>
    `;
}

function publishPanel(rows) {
    return `
        <div class="admin-toolbar">
            <span class="muted">券发布状态 · 演示壳不会真正上下架</span>
            <span class="muted">${rows.length} 张券</span>
        </div>

        <div class="table-wrap">
            <table>
                <thead>
                    <tr>
                        <th>券</th>
                        <th>店铺</th>
                        <th>价格</th>
                        <th>库存</th>
                        <th>状态</th>
                        <th>操作</th>
                    </tr>
                </thead>
                <tbody>
                    ${rows.map((row) => {
                        const published = row.status === '已上架';
                        return `
                            <tr>
                                <td>${esc(row.title)}</td>
                                <td>${esc(row.shopName)}</td>
                                <td><span class="money">¥${fmtMoney(row.price)}</span></td>
                                <td>${esc(row.stock)}</td>
                                <td>${bizChip(row.status)}</td>
                                <td>
                                    <button class="btn ${published ? 'btn-ghost' : 'btn-secondary'} btn-sm"
                                            type="button"
                                            data-action="publish"
                                            data-id="${esc(row.id)}"
                                            data-publish="${published ? 'false' : 'true'}">
                                        ${published ? '下架' : '上架'}
                                    </button>
                                </td>
                            </tr>
                        `;
                    }).join('')}
                </tbody>
            </table>
        </div>
    `;
}

/* --------------------------------------------------------------------------
   模板：登录 / 空态 / 加载 / 错误
   -------------------------------------------------------------------------- */

function loginTemplate() {
    return `
        <section class="login-page">
            <div class="login-brand">
                <span class="brand-mark big">F</span>
                <p class="eyebrow">FLASHLEDGER / LIVE</p>
                <h1>高并发券交易<br><span>履约平台</span></h1>
                <p>店铺、券、秒杀与订单已接入真实接口；退款、核销与对账在 W4 继续接入。</p>
                <ul class="login-points">
                    <li>登录、店铺、券、秒杀、订单走后端真实接口</li>
                    <li>桌面与移动端自适应，无外部字体、图片与 CDN</li>
                    <li>演示账号：13900000001 / 123456</li>
                </ul>
            </div>
            <div class="login-card">
                <p class="eyebrow">SIGN IN</p>
                <h2>登录</h2>
                <p class="muted">使用演示账号登录；首次登录会自动创建用户。</p>
                <form class="login-form" id="login-form">
                    <label class="field">
                        <span>手机号</span>
                        <input name="phone"
                               value="13900000001"
                               inputmode="numeric"
                               maxlength="11"
                               autocomplete="tel"
                               required>
                    </label>
                    <label class="field">
                        <span>验证码</span>
                        <input name="code"
                               value="123456"
                               inputmode="numeric"
                               maxlength="6"
                               autocomplete="one-time-code"
                               required>
                    </label>
                    <button class="btn btn-primary btn-block" type="submit">登录</button>
                </form>
                <div class="login-note">
                    当前版本已接入买家主链路；支付、退款、核销、后台仍待 W4，未开放入口。
                </div>
            </div>
        </section>
    `;
}

function emptyTemplate(title, text) {
    return `
        <div class="empty">
            <span class="empty-mark">—</span>
            <h3>${esc(title)}</h3>
            <p>${esc(text)}</p>
        </div>
    `;
}

function loadingTemplate() {
    return `
        <div class="skeleton-grid" aria-label="加载中">
            <div class="skeleton"></div>
            <div class="skeleton"></div>
            <div class="skeleton"></div>
            <div class="skeleton"></div>
        </div>
    `;
}

function errorTemplate(error) {
    const detail = error instanceof ApiError
        ? `${error.message}${error.code ? `（${error.code}）` : ''}`
        : (error?.message || '未知错误');
    return `
        <section class="error-box">
            <h2>页面没有加载出来</h2>
            <p>${esc(detail)}</p>
            <button class="btn btn-primary btn-sm" type="button" data-action="retry">重试</button>
        </section>
    `;
}

/* --------------------------------------------------------------------------
   交互：登录 / 订单 / 写操作
   -------------------------------------------------------------------------- */

async function handleLogin(form) {
    const data = new FormData(form);
    const phone = String(data.get('phone') || '').trim();
    const code = String(data.get('code') || '').trim();
    const button = form.querySelector('button[type="submit"]');

    button.disabled = true;
    button.textContent = '登录中…';

    try {
        const result = await api.login({ phone, code });
        localStorage.setItem(TOKEN_KEY, result.token);
        localStorage.setItem(USER_KEY, JSON.stringify(result.user));
        state.user = result.user;
        showToast('登录成功', 'success');
        location.hash = '#/home';
    } catch (error) {
        showToast(error.message || '登录失败', 'error');
    } finally {
        button.disabled = false;
        button.textContent = '登录';
    }
}

async function handleSeckill(voucherId) {
    try {
        const result = await api.seckill(voucherId);
        const orderId = result && result.orderId ? String(result.orderId) : '';
        showToast(result && result.duplicated ? '已抢过，打开原订单' : '抢购成功', 'success');
        location.hash = orderId
            ? `#/orders?open=${encodeURIComponent(orderId)}`
            : '#/orders';
    } catch (error) {
        if (handleAuthError(error)) {
            return;
        }
        showToast(error.message || '抢购失败', 'error');
    }
}

async function handleOrder(voucherId) {
    try {
        const result = await api.createOrder(voucherId);
        const orderId = result && result.orderId ? String(result.orderId) : '';
        showToast(result && result.duplicated ? '已有未完成订单，打开原订单' : '下单成功', 'success');
        location.hash = orderId
            ? `#/orders?open=${encodeURIComponent(orderId)}`
            : '#/orders';
    } catch (error) {
        if (handleAuthError(error)) {
            return;
        }
        showToast(error.message || '下单失败', 'error');
    }
}

async function handleWrite(fn, successMessage) {
    try {
        await fn();
        showToast(successMessage, 'success');
        await render();
    } catch (error) {
        showToast(error.message || '操作失败', 'error');
    }
}

async function handleOrderAction(action, orderId) {
    const labels = {
        pay: '支付成功（演示）',
        cancel: '订单已取消',
        refund: '退款完成（演示）'
    };

    if (action === 'cancel' && !window.confirm('确定取消这笔订单？取消后库存会按规则回补。')) {
        return;
    }
    if (action === 'refund' && !window.confirm('退款后会立即回补库存并允许重新下单，确定继续？')) {
        return;
    }

    const actions = {
        pay: () => api.payOrder(orderId),
        cancel: () => api.cancelOrder(orderId),
        refund: () => api.refundOrder(orderId)
    };
    // 操作完成后订单状态已变化，关闭旧抽屉，让列表重新拉取最新状态
    state.selectedOrder = null;
    await handleWrite(actions[action], labels[action]);
}

/* --------------------------------------------------------------------------
   事件绑定
   -------------------------------------------------------------------------- */

document.addEventListener('click', (event) => {
    const target = event.target.closest('[data-action]');
    if (!target) {
        return;
    }
    const action = target.dataset.action;

    if (action === 'logout') {
        clearSession();
        location.hash = '#/login';
        return;
    }

    if (action === 'retry') {
        render();
        return;
    }

    if (action === 'open-voucher') {
        location.hash = `#/voucher/${encodeURIComponent(target.dataset.id)}`;
        return;
    }

    if (action === 'open-order') {
        openOrder(target.dataset.id);
        return;
    }

    if (action === 'close-drawer') {
        state.selectedOrder = null;
        if (parseRoute().name === 'orders') {
            renderOrdersView();
        }
        return;
    }

    if (action === 'filter-orders') {
        const status = target.dataset.status;
        location.hash = status === 'ALL' ? '#/orders' : `#/orders?status=${encodeURIComponent(status)}`;
        return;
    }

    if (action === 'refresh-orders') {
        render();
        return;
    }

    if (action === 'seckill') {
        handleSeckill(target.dataset.id);
        return;
    }

    if (action === 'order') {
        handleOrder(target.dataset.id);
        return;
    }

    if (action === 'pay' || action === 'cancel' || action === 'refund') {
        handleOrderAction(action, target.dataset.id);
        return;
    }

    if (action === 'admin-tab') {
        location.hash = `#/admin?tab=${encodeURIComponent(target.dataset.tab)}`;
        return;
    }

    if (action === 'run-reconcile') {
        handleWrite(() => api.runReconcile(1, localDate()), '对账任务已触发');
        return;
    }

    if (action === 'publish') {
        const publish = target.dataset.publish === 'true';
        handleWrite(
            () => api.publishVoucher(target.dataset.id, publish),
            publish ? '上架成功' : '下架成功'
        );
    }
});

document.addEventListener('submit', (event) => {
    if (event.target.id === 'login-form') {
        event.preventDefault();
        handleLogin(event.target);
        return;
    }
    if (event.target.id === 'verify-form') {
        event.preventDefault();
        handleVerify(event.target);
    }
});

document.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && state.selectedOrder) {
        state.selectedOrder = null;
        if (parseRoute().name === 'orders') {
            renderOrdersView();
        }
        return;
    }
    if (event.key === 'Enter' && event.target.matches('[data-action][role="link"]')) {
        event.preventDefault();
        event.target.click();
    }
});

window.addEventListener('hashchange', render);

render();
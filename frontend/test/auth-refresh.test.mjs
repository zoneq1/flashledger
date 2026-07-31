import test from 'node:test';
import assert from 'node:assert/strict';

const storageMap = new Map();
const events = [];
const fetchCalls = [];

globalThis.localStorage = {
    getItem(key) {
        return storageMap.has(key) ? storageMap.get(key) : null;
    },
    setItem(key, value) {
        storageMap.set(key, String(value));
    },
    removeItem(key) {
        storageMap.delete(key);
    },
    clear() {
        storageMap.clear();
    }
};

if (typeof globalThis.Event !== 'function') {
    globalThis.Event = class Event {
        constructor(type) {
            this.type = type;
        }
    };
}

if (typeof globalThis.atob !== 'function') {
    globalThis.atob = (value) => Buffer.from(value, 'base64').toString('utf8');
}

globalThis.window = {
    dispatchEvent(event) {
        events.push(event.type);
        return true;
    }
};

const { api } = await import('../src/lib/api.js');

function resetBrowser(initial = {}) {
    storageMap.clear();
    for (const [key, value] of Object.entries(initial)) {
        storageMap.set(key, value);
    }
    events.length = 0;
    fetchCalls.length = 0;
}

function makeToken(expOffsetSeconds = 900) {
    const now = Math.floor(Date.now() / 1000);
    const encode = (value) => Buffer.from(JSON.stringify(value)).toString('base64url');
    return [
        encode({ alg: 'HS256', typ: 'JWT' }),
        encode({ sub: '1', sid: 'sid-1', jti: 'jti-1', iat: now, exp: now + expOffsetSeconds }),
        'sig'
    ].join('.');
}

function jsonResponse(status, payload) {
    return {
        ok: status >= 200 && status < 300,
        status,
        headers: { get: () => '' },
        json: async () => payload
    };
}

function useFetch(handler) {
    globalThis.fetch = async (url, options = {}) => {
        const call = { url, options };
        fetchCalls.push(call);
        return handler(call);
    };
}

const unauthorized = { code: 40100, msg: '登录已失效，请重新登录' };

test('401 后自动刷新并重放原请求', async () => {
    resetBrowser({ fl_token: 'access-1', fl_refresh_token: 'refresh-1', fl_user: '{"id":1}' });
    const freshToken = makeToken();
    useFetch(({ url, options }) => {
        if (url === '/api/v1/auth/refresh') {
            return jsonResponse(200, {
                code: 0,
                data: { token: freshToken, refreshToken: 'refresh-2', expiresIn: 900, user: { id: 1 } }
            });
        }
        if (url === '/api/v1/shop/list') {
            if (options.headers.Authorization === 'access-1') {
                return jsonResponse(401, unauthorized);
            }
            if (options.headers.Authorization === freshToken) {
                return jsonResponse(200, { code: 0, data: [] });
            }
        }
        throw new Error(`unexpected request ${url}`);
    });

    const shops = await api.listShops();

    assert.deepEqual(shops, []);
    assert.equal(localStorage.getItem('fl_token'), freshToken);
    assert.equal(localStorage.getItem('fl_refresh_token'), 'refresh-2');
    const refreshCalls = fetchCalls.filter((call) => call.url === '/api/v1/auth/refresh');
    assert.equal(refreshCalls.length, 1);
    assert.deepEqual(JSON.parse(refreshCalls[0].options.body), { refreshToken: 'refresh-1' });
    const bizCalls = fetchCalls.filter((call) => call.url === '/api/v1/shop/list');
    assert.equal(bizCalls.length, 2);
    assert.equal(bizCalls[0].options.headers.Authorization, 'access-1');
    assert.equal(bizCalls[1].options.headers.Authorization, freshToken);
});

test('并发 401 只发起一次刷新，重放都使用新 token', async () => {
    resetBrowser({ fl_token: 'access-1', fl_refresh_token: 'refresh-1' });
    const freshToken = makeToken();
    useFetch(async ({ url, options }) => {
        if (url === '/api/v1/auth/refresh') {
            await new Promise((resolve) => setTimeout(resolve, 10));
            return jsonResponse(200, {
                code: 0,
                data: { token: freshToken, refreshToken: 'refresh-2', expiresIn: 900 }
            });
        }
        if (url === '/api/v1/shop/list') {
            if (options.headers.Authorization === freshToken) {
                return jsonResponse(200, { code: 0, data: [] });
            }
            return jsonResponse(401, unauthorized);
        }
        throw new Error(`unexpected request ${url}`);
    });

    await Promise.all([api.listShops(), api.listShops()]);

    const refreshCalls = fetchCalls.filter((call) => call.url === '/api/v1/auth/refresh');
    assert.equal(refreshCalls.length, 1);
    const bizCalls = fetchCalls.filter((call) => call.url === '/api/v1/shop/list');
    assert.equal(bizCalls.length, 4);
    assert.equal(bizCalls.filter((call) => call.options.headers.Authorization === freshToken).length, 2);
});

test('刷新失败时清理本地会话并触发一次未授权事件', async () => {
    resetBrowser({ fl_token: 'access-1', fl_refresh_token: 'refresh-1', fl_user: '{"id":1}' });
    useFetch(({ url }) => {
        if (url === '/api/v1/auth/refresh') {
            return jsonResponse(401, unauthorized);
        }
        if (url === '/api/v1/shop/list') {
            return jsonResponse(401, unauthorized);
        }
        throw new Error(`unexpected request ${url}`);
    });

    await assert.rejects(() => api.listShops(), (error) => error.code === 40100);

    assert.equal(localStorage.getItem('fl_token'), null);
    assert.equal(localStorage.getItem('fl_refresh_token'), null);
    assert.equal(localStorage.getItem('fl_user'), null);
    assert.equal(events.filter((event) => event === 'fl:unauthorized').length, 1);
    assert.ok(events.includes('fl:session-updated'));
    assert.equal(fetchCalls.filter((call) => call.url === '/api/v1/shop/list').length, 1);
});

test('登录失败不触发刷新，也不清理已有会话', async () => {
    resetBrowser({ fl_token: 'old-token', fl_refresh_token: 'old-refresh' });
    useFetch(({ url }) => {
        if (url === '/api/v1/auth/login') {
            return jsonResponse(401, { code: 40001, msg: '验证码错误' });
        }
        throw new Error(`unexpected request ${url}`);
    });

    await assert.rejects(() => api.login({ phone: '13800000000', code: '000000' }),
        (error) => error.code === 40001);

    assert.equal(fetchCalls.filter((call) => call.url === '/api/v1/auth/refresh').length, 0);
    assert.deepEqual(events, []);
    assert.equal(localStorage.getItem('fl_token'), 'old-token');
});

test('access token 临近过期时先主动刷新再发请求', async () => {
    resetBrowser({ fl_token: makeToken(10), fl_refresh_token: 'refresh-1' });
    const freshToken = makeToken(900);
    useFetch(({ url, options }) => {
        if (url === '/api/v1/auth/refresh') {
            return jsonResponse(200, {
                code: 0,
                data: { token: freshToken, refreshToken: 'refresh-2', expiresIn: 900 }
            });
        }
        if (url === '/api/v1/shop/list') {
            assert.equal(options.headers.Authorization, freshToken);
            return jsonResponse(200, { code: 0, data: [] });
        }
        throw new Error(`unexpected request ${url}`);
    });

    await api.listShops();

    assert.equal(fetchCalls[0].url, '/api/v1/auth/refresh');
    assert.equal(fetchCalls.filter((call) => call.url === '/api/v1/shop/list').length, 1);
    assert.equal(localStorage.getItem('fl_token'), freshToken);
    assert.equal(localStorage.getItem('fl_refresh_token'), 'refresh-2');
});

test('401 重放保留同一个 X-Request-Id', async () => {
    resetBrowser({ fl_token: 'access-1', fl_refresh_token: 'refresh-1' });
    const freshToken = makeToken();
    useFetch(({ url, options }) => {
        if (url === '/api/v1/auth/refresh') {
            return jsonResponse(200, {
                code: 0,
                data: { token: freshToken, refreshToken: 'refresh-2', expiresIn: 900 }
            });
        }
        if (url === '/api/v1/seckill/1') {
            if (options.headers.Authorization === freshToken) {
                return jsonResponse(200, { code: 0, data: { orderId: 1 } });
            }
            return jsonResponse(401, unauthorized);
        }
        throw new Error(`unexpected request ${url}`);
    });

    await api.seckill(1);

    const bizCalls = fetchCalls.filter((call) => call.url === '/api/v1/seckill/1');
    assert.equal(bizCalls.length, 2);
    assert.ok(bizCalls[0].options.headers['X-Request-Id']);
    assert.equal(bizCalls[0].options.headers['X-Request-Id'], bizCalls[1].options.headers['X-Request-Id']);
});

test('退出登录调用后端登出接口并携带当前 token', async () => {
    resetBrowser({ fl_token: 'access-1', fl_refresh_token: 'refresh-1' });
    useFetch(({ url, options }) => {
        if (url === '/api/v1/auth/logout') {
            assert.equal(options.method, 'POST');
            assert.equal(options.headers.Authorization, 'access-1');
            return jsonResponse(200, { code: 0, data: null });
        }
        throw new Error(`unexpected request ${url}`);
    });

    await api.logout();

    assert.equal(fetchCalls.filter((call) => call.url === '/api/v1/auth/logout').length, 1);
});

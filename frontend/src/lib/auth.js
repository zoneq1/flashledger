import { reactive } from 'vue';
import { api } from './api.js';
import {
    getAccessToken,
    getRefreshToken,
    getStoredUser,
    saveSession,
    clearSession,
    SESSION_EVENT
} from './session.js';

export const authState = reactive({
    token: getAccessToken(),
    user: getStoredUser()
});

function syncAuthState() {
    authState.token = getAccessToken();
    authState.user = getStoredUser();
}

if (typeof window !== 'undefined') {
    window.addEventListener(SESSION_EVENT, syncAuthState);
}

export function isAuthed() {
    return Boolean(getAccessToken());
}

export async function login(phone, code) {
    const result = await api.login({ phone, code });
    saveSession(result);
    syncAuthState();
    return result;
}

/**
 * 仅清理本地会话，供 401 失效事件处理使用，避免再次请求后端形成循环。
 */
export function clearAuth() {
    clearSession();
    syncAuthState();
}

export async function logout() {
    try {
        if (getAccessToken() || getRefreshToken()) {
            await api.logout();
        }
    } catch {
        // 后端会话吊销失败也继续清理本地登录态
    } finally {
        clearAuth();
    }
}

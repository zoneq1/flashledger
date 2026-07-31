const TOKEN_KEY = 'fl_token';
const REFRESH_KEY = 'fl_refresh_token';
const USER_KEY = 'fl_user';
const SESSION_UPDATED_EVENT = 'fl:session-updated';
const EXPIRY_SKEW_MS = 60 * 1000;

export function getAccessToken() {
    return localStorage.getItem(TOKEN_KEY) || '';
}

export function getRefreshToken() {
    return localStorage.getItem(REFRESH_KEY) || '';
}

export function getStoredUser() {
    try {
        return JSON.parse(localStorage.getItem(USER_KEY) || 'null');
    } catch {
        return null;
    }
}

function notifyStoreChanged() {
    window.dispatchEvent(new Event(SESSION_UPDATED_EVENT));
}

export function saveSession(result) {
    if (!result || !result.token) {
        return;
    }
    localStorage.setItem(TOKEN_KEY, result.token);
    if (result.refreshToken) {
        localStorage.setItem(REFRESH_KEY, result.refreshToken);
    }
    if (result.user) {
        localStorage.setItem(USER_KEY, JSON.stringify(result.user));
    }
    notifyStoreChanged();
}

export function clearSession() {
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(REFRESH_KEY);
    localStorage.removeItem(USER_KEY);
    notifyStoreChanged();
}

function decodeJwtPayload(token) {
    try {
        const segments = token.split('.');
        if (segments.length < 2) {
            return null;
        }
        const base64 = segments[1].replace(/-/g, '+').replace(/_/g, '/');
        const padded = base64 + '='.repeat((4 - base64.length % 4) % 4);
        return JSON.parse(atob(padded));
    } catch {
        return null;
    }
}

/**
 * 判断 access token 是否已过期或临近过期；无法解析时交给服务端 401 兜底。
 */
export function isAccessTokenExpiringSoon(token = getAccessToken(), skewMs = EXPIRY_SKEW_MS) {
    if (!token) {
        return true;
    }
    const payload = decodeJwtPayload(token);
    if (!payload || typeof payload.exp !== 'number') {
        return false;
    }
    return payload.exp * 1000 - Date.now() <= skewMs;
}

export const SESSION_EVENT = SESSION_UPDATED_EVENT;

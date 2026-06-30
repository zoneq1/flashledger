import { reactive } from 'vue';
import { api } from './api';

const TOKEN_KEY = 'fl_token';
const USER_KEY = 'fl_user';

function readUser() {
    try {
        return JSON.parse(localStorage.getItem(USER_KEY) || 'null');
    } catch {
        return null;
    }
}

export const authState = reactive({
    token: localStorage.getItem(TOKEN_KEY) || '',
    user: readUser()
});

export function isAuthed() {
    return Boolean(authState.token);
}

export async function login(phone, code) {
    const result = await api.login({ phone, code });
    localStorage.setItem(TOKEN_KEY, result.token);
    localStorage.setItem(USER_KEY, JSON.stringify(result.user));
    authState.token = result.token;
    authState.user = result.user;
    return result;
}

export function logout() {
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(USER_KEY);
    authState.token = '';
    authState.user = null;
}
import { reactive, readonly } from 'vue';

const toastList = reactive([]);
let toastSeq = 0;
const timers = new Map();

export const toastState = readonly(toastList);

export function notify(message, type = 'info') {
    const id = ++toastSeq;
    toastList.push({ id, message, type });
    const timer = window.setTimeout(() => dismissToast(id), 3800);
    timers.set(id, timer);
}

export function dismissToast(id) {
    const index = toastList.findIndex((item) => item.id === id);
    if (index >= 0) {
        toastList.splice(index, 1);
    }
    const timer = timers.get(id);
    if (timer) {
        window.clearTimeout(timer);
        timers.delete(id);
    }
}

export const confirmState = reactive({
    open: false,
    title: '确认操作',
    message: '',
    confirmText: '确认',
    cancelText: '取消',
    tone: 'default',
    resolve: null
});

export function askConfirm(options = {}) {
    return new Promise((resolve) => {
        confirmState.open = true;
        confirmState.title = options.title || '确认操作';
        confirmState.message = options.message || '';
        confirmState.confirmText = options.confirmText || '确认';
        confirmState.cancelText = options.cancelText || '取消';
        confirmState.tone = options.tone || 'default';
        confirmState.resolve = resolve;
    });
}

export function resolveConfirm(value) {
    const resolve = confirmState.resolve;
    confirmState.open = false;
    confirmState.resolve = null;
    if (resolve) {
        resolve(value);
    }
}
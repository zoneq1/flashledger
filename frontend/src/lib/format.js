export const STATUS_META = {
    PENDING: { label: '排队中', tone: 'pending' },
    PAID: { label: '已支付', tone: 'paid' },
    USED: { label: '已核销', tone: 'used' },
    CANCELLED: { label: '已取消', tone: 'cancelled' },
    REFUND: { label: '退款中', tone: 'refund' },
    REFUNDED: { label: '已退款', tone: 'refunded' },
    UNKNOWN: { label: '未知', tone: 'unknown' }
};

export function statusMeta(status) {
    return STATUS_META[status] || STATUS_META.UNKNOWN;
}

export function money(value) {
    const number = Number(value);
    if (!Number.isFinite(number)) {
        return '0';
    }
    return number.toFixed(2).replace(/\.00$/, '');
}

export function amount(value) {
    const number = Number(value);
    return Number.isFinite(number) ? number.toFixed(2) : '0.00';
}

export function dateTime(value) {
    if (!value) {
        return '—';
    }
    return String(value).replace('T', ' ').slice(0, 16);
}

export function toTimestamp(value) {
    if (!value) {
        return NaN;
    }
    return new Date(String(value).replace(' ', 'T')).getTime();
}

export function clamp(value, min, max) {
    return Math.min(Math.max(value, min), max);
}

export function serial(value, length = 4) {
    return String(value ?? '').padStart(length, '0');
}

export function todayLabel(date = new Date()) {
    const pad = (n) => String(n).padStart(2, '0');
    return `${date.getFullYear()}.${pad(date.getMonth() + 1)}.${pad(date.getDate())}`;
}
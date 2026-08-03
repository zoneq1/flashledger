<script setup>
import { computed } from 'vue';
import { money, serial } from '../lib/format';

const props = defineProps({
    voucher: {
        type: Object,
        required: true
    }
});

const emit = defineEmits(['open']);

const isSeckill = computed(() => Number(props.voucher.type) === 1);
const soldOut = computed(() => Number(props.voucher.stock) <= 0);
const stockPercent = computed(() => {
    const total = Number(props.voucher.total) || 0;
    const stock = Number(props.voucher.stock) || 0;
    if (total <= 0) {
        return 0;
    }
    return Math.max(0, Math.min(100, (stock / total) * 100));
});
const lowStock = computed(() => Number(props.voucher.stock) > 0 && Number(props.voucher.stock) <= 10);

function open() {
    emit('open', props.voucher);
}
</script>

<template>
    <article
        class="ticket"
        role="link"
        tabindex="0"
        :aria-label="`${voucher.title}，${voucher.shopName}`"
        @click="open"
        @keydown.enter.prevent="open"
        @keydown.space.prevent="open"
    >
        <div class="ticket-stub">
            <span class="serial">NO. {{ serial(voucher.id) }}</span>
            <span class="stub-type">{{ isSeckill ? '秒杀票' : '普通票' }}</span>
            <span class="stub-mark" aria-hidden="true">FL</span>
        </div>

        <div class="ticket-main">
            <div class="ticket-line">
                <span class="ticket-shop">{{ voucher.shopName }}</span>
                <span class="ticket-tag">{{ voucher.tag || '在售' }}</span>
            </div>
            <h3>{{ voucher.title }}</h3>
            <p class="ticket-sub">{{ voucher.subtitle }}</p>
            <div class="ticket-meta">
                <span>已售 {{ voucher.sold }} / {{ voucher.total }}</span>
                <span>{{ isSeckill ? '限时开抢' : '随时可下单' }}</span>
            </div>
        </div>

        <div class="ticket-value">
            <div class="price-line">
                <span class="currency">¥</span>
                <strong>{{ money(voucher.price) }}</strong>
            </div>
            <span class="original">门市 ¥{{ money(voucher.originalPrice) }}</span>
            <div class="stock-line" :class="{ 'is-low': lowStock, 'is-out': soldOut }">
                <span>{{ soldOut ? '已售罄' : `剩 ${voucher.stock} 张` }}</span>
                <span class="stock-total">/ {{ voucher.total }}</span>
            </div>
            <span class="meter" :class="{ 'is-low': lowStock }" aria-hidden="true">
                <i :style="{ width: `${stockPercent}%` }"></i>
            </span>
            <span class="ticket-cta">{{ soldOut ? '查看票面' : '查看并下单' }}</span>
        </div>
    </article>
</template>

<style scoped>
.ticket {
    position: relative;
    display: grid;
    grid-template-columns: 92px minmax(0, 1fr) 196px;
    min-height: 124px;
    border: 1px solid var(--line);
    border-radius: var(--radius-md);
    background: var(--surface);
    cursor: pointer;
    box-shadow: var(--shadow-sm);
    transition: transform 200ms var(--ease), border-color 200ms var(--ease), box-shadow 200ms var(--ease);
}

.ticket::before,
.ticket::after {
    content: "";
    position: absolute;
    left: 84px;
    z-index: 2;
    width: 16px;
    height: 16px;
    border: 1px solid var(--line);
    border-radius: 50%;
    background: var(--paper);
}

.ticket::before {
    top: -9px;
}

.ticket::after {
    bottom: -9px;
}

.ticket:hover {
    transform: translateY(-2px);
    border-color: var(--line-strong);
    box-shadow: var(--shadow-md);
}

.ticket-stub {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    justify-content: space-between;
    gap: 8px;
    padding: 16px 13px;
    border-right: 1px dashed var(--line-strong);
    border-radius: var(--radius-md) 0 0 var(--radius-md);
    background: linear-gradient(180deg, rgba(233, 227, 213, 0.55), rgba(248, 245, 237, 0.7));
}

.ticket-stub .serial {
    font-size: 9px;
    letter-spacing: 0.03em;
    color: var(--ink-3);
}

.stub-type {
    font-family: var(--font-display);
    font-size: 16px;
    color: var(--ink);
}

.stub-mark {
    font-family: var(--font-num);
    font-size: 9px;
    letter-spacing: 0.16em;
    color: var(--ink-soft);
}

.ticket-main {
    min-width: 0;
    padding: 16px 20px;
    display: flex;
    flex-direction: column;
    justify-content: center;
    gap: 5px;
}

.ticket-line {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
}

.ticket-shop {
    color: var(--ink-2);
    font-size: 12px;
}

.ticket-tag {
    padding: 2px 8px;
    border-radius: var(--radius-pill);
    background: var(--cobalt-wash);
    color: var(--cobalt);
    font-size: 10px;
    letter-spacing: 0.02em;
    white-space: nowrap;
}

.ticket h3 {
    font-family: var(--font-display);
    font-size: 21px;
    font-weight: 600;
    overflow: hidden;
    display: -webkit-box;
    -webkit-line-clamp: 1;
    -webkit-box-orient: vertical;
}

.ticket-sub {
    color: var(--ink-2);
    font-size: 12px;
    line-height: 1.55;
    overflow: hidden;
    display: -webkit-box;
    -webkit-line-clamp: 1;
    -webkit-box-orient: vertical;
}

.ticket-meta {
    display: flex;
    gap: 16px;
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.02em;
}

.ticket-value {
    display: flex;
    flex-direction: column;
    justify-content: center;
    gap: 5px;
    padding: 14px 16px 14px 18px;
    border-left: 1px dashed var(--line);
}

.price-line {
    display: flex;
    align-items: baseline;
    gap: 2px;
    color: var(--cobalt);
}

.price-line .currency {
    font-family: var(--font-num);
    font-size: 13px;
}

.price-line strong {
    font-family: var(--font-num);
    font-size: 31px;
    font-weight: 500;
    line-height: 1;
    letter-spacing: -0.02em;
}

.original {
    color: var(--ink-3);
    font-size: 11px;
    text-decoration: line-through;
}

.stock-line {
    display: flex;
    align-items: baseline;
    gap: 4px;
    color: var(--ink-2);
    font-family: var(--font-num);
    font-size: 11px;
}

.stock-line.is-low {
    color: var(--stamp);
}

.stock-line.is-out {
    color: var(--ink-3);
}

.stock-total {
    color: var(--ink-3);
    font-size: 10px;
}

.ticket-value .meter {
    width: 100%;
    margin: 2px 0;
}

.ticket-cta {
    align-self: flex-start;
    margin-top: 4px;
    padding: 3px 9px;
    border-radius: var(--radius-pill);
    border: 1px solid var(--line);
    color: var(--ink-2);
    font-size: 11px;
    transition: color 180ms var(--ease), border-color 180ms var(--ease), background 180ms var(--ease);
}

.ticket:hover .ticket-cta {
    border-color: var(--cobalt);
    background: var(--cobalt-wash);
    color: var(--cobalt);
}

@media (max-width: 920px) {
    .ticket {
        grid-template-columns: 82px minmax(0, 1fr) 170px;
    }

    .ticket::before,
    .ticket::after {
        left: 74px;
    }
}

@media (max-width: 660px) {
    .ticket {
        grid-template-columns: 1fr;
    }

    .ticket::before,
    .ticket::after {
        display: none;
    }

    .ticket-stub {
        flex-direction: row;
        align-items: center;
        justify-content: space-between;
        gap: 10px;
        padding: 10px 14px;
        border-right: 0;
        border-bottom: 1px dashed var(--line-strong);
        border-radius: var(--radius-md) var(--radius-md) 0 0;
    }

    .stub-type {
        font-size: 13px;
    }

    .ticket-main {
        padding: 14px;
    }

    .ticket-value {
        border-left: 0;
        border-top: 1px dashed var(--line);
        padding: 12px 14px 14px;
    }

    .price-line strong {
        font-size: 27px;
    }
}
</style>

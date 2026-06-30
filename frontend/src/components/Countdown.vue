<script setup>
import { computed, onUnmounted, ref, watch } from 'vue';
import { toTimestamp } from '../lib/format';

const props = defineProps({
    endTime: {
        type: String,
        default: ''
    }
});

const now = ref(Date.now());
let timer = null;

function tick() {
    now.value = Date.now();
}

watch(() => props.endTime, () => {
    tick();
    if (timer) {
        window.clearInterval(timer);
    }
    timer = window.setInterval(tick, 1000);
});

tick();
timer = window.setInterval(tick, 1000);

onUnmounted(() => {
    if (timer) {
        window.clearInterval(timer);
    }
});

const end = computed(() => toTimestamp(props.endTime));
const remaining = computed(() => end.value - now.value);

const text = computed(() => {
    if (!Number.isFinite(end.value)) {
        return '--:--:--';
    }
    if (remaining.value <= 0) {
        return '已结束';
    }
    const total = Math.floor(remaining.value / 1000);
    const hours = Math.floor(total / 3600);
    const minutes = Math.floor((total % 3600) / 60);
    const seconds = total % 60;
    const pad = (value) => String(value).padStart(2, '0');
    return `${pad(hours)}:${pad(minutes)}:${pad(seconds)}`;
});

const ended = computed(() => Number.isFinite(end.value) && remaining.value <= 0);
</script>

<template>
    <span class="countdown num" :class="{ 'is-ended': ended }">{{ text }}</span>
</template>

<style scoped>
.countdown {
    display: inline-block;
    font-size: 18px;
    letter-spacing: 0.06em;
    color: var(--cobalt);
}

.countdown.is-ended {
    color: var(--ink-3);
}
</style>
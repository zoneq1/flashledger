<script setup>
import { computed } from 'vue';
import { statusMeta } from '../lib/format';

const props = defineProps({
    status: {
        type: String,
        default: 'UNKNOWN'
    }
});

const meta = computed(() => statusMeta(props.status));
</script>

<template>
    <span class="stamp" :class="`stamp-${meta.tone}`">{{ meta.label }}</span>
</template>

<style scoped>
.stamp::before {
    content: "";
    width: 5px;
    height: 5px;
    flex: 0 0 auto;
    border-radius: 50%;
    background: currentColor;
    opacity: 0.75;
}
</style>

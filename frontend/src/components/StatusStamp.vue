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
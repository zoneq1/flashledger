<script setup>
import { computed } from 'vue';
import { useRoute } from 'vue-router';
import AppFrame from './components/AppFrame.vue';
import ToastStack from './components/ToastStack.vue';
import ConfirmDialog from './components/ConfirmDialog.vue';
import { authState } from './lib/auth';

const route = useRoute();
const authed = computed(() => Boolean(authState.token));
</script>

<template>
    <AppFrame v-if="authed && route.name !== 'login'">
        <router-view />
    </AppFrame>
    <router-view v-else />
    <ToastStack />
    <ConfirmDialog />
</template>
<script setup>
import { toastState, dismissToast } from '../lib/ui';
</script>

<template>
    <div class="toast-stack" aria-live="polite" aria-atomic="false">
        <TransitionGroup name="toast">
            <div
                v-for="toast in toastState"
                :key="toast.id"
                class="toast"
                :class="`toast-${toast.type}`"
                role="status"
            >
                <span class="toast-mark" aria-hidden="true">{{ toast.type === 'error' ? '!' : '·' }}</span>
                <span class="toast-text">{{ toast.message }}</span>
                <button class="toast-close" type="button" aria-label="关闭提示" @click="dismissToast(toast.id)">×</button>
            </div>
        </TransitionGroup>
    </div>
</template>

<style scoped>
.toast-stack {
    position: fixed;
    bottom: 24px;
    right: 24px;
    z-index: 120;
    width: min(360px, calc(100vw - 32px));
    display: grid;
    gap: 8px;
    pointer-events: none;
}

.toast {
    display: flex;
    align-items: flex-start;
    gap: 10px;
    padding: 12px 14px;
    border: 1px solid var(--line);
    border-radius: 12px;
    background: var(--surface);
    color: var(--ink);
    box-shadow: var(--shadow-md);
    pointer-events: auto;
    font-size: 13px;
}

.toast-mark {
    display: grid;
    place-items: center;
    width: 22px;
    height: 22px;
    flex: 0 0 auto;
    border-radius: 50%;
    background: var(--cobalt-wash);
    color: var(--cobalt);
    font-family: var(--font-num);
    font-size: 15px;
    line-height: 1;
}

.toast-error .toast-mark {
    background: var(--stamp-wash);
    color: var(--stamp);
}

.toast-success .toast-mark {
    background: rgba(35, 122, 93, 0.1);
    color: var(--green);
}

.toast-text {
    flex: 1;
    line-height: 1.5;
    word-break: break-word;
}

.toast-close {
    border: 0;
    background: transparent;
    color: var(--ink-3);
    cursor: pointer;
    font-size: 16px;
    line-height: 1.2;
    padding: 0 2px;
}

.toast-close:hover {
    color: var(--ink);
}

.toast-enter-active,
.toast-leave-active {
    transition: opacity 220ms var(--ease), transform 220ms var(--ease);
}

.toast-enter-from,
.toast-leave-to {
    opacity: 0;
    transform: translateX(12px);
}

@media (max-width: 760px) {
    .toast-stack {
        bottom: 16px;
        right: 12px;
    }
}
</style>

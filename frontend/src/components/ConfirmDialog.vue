<script setup>
import { nextTick, ref, watch } from 'vue';
import { confirmState, resolveConfirm } from '../lib/ui';

const confirmButton = ref(null);

watch(() => confirmState.open, async (open) => {
    if (open) {
        await nextTick();
        confirmButton.value?.focus();
    }
});

function close(value) {
    resolveConfirm(value);
}
</script>

<template>
    <Transition name="mask">
        <div v-if="confirmState.open" class="confirm-mask" @click.self="close(false)">
            <section
                class="confirm"
                role="dialog"
                aria-modal="true"
                aria-labelledby="confirm-title"
                @keydown.esc.stop="close(false)"
            >
                <span class="kicker">操作确认 / CONFIRM</span>
                <h2 id="confirm-title">{{ confirmState.title }}</h2>
                <p class="confirm-message">{{ confirmState.message }}</p>
                <div class="confirm-actions">
                    <button class="btn btn-ghost" type="button" @click="close(false)">
                        {{ confirmState.cancelText }}
                    </button>
                    <button
                        ref="confirmButton"
                        class="btn"
                        :class="confirmState.tone === 'danger' ? 'btn-danger' : 'btn-primary'"
                        type="button"
                        @click="close(true)"
                    >
                        {{ confirmState.confirmText }}
                    </button>
                </div>
            </section>
        </div>
    </Transition>
</template>

<style scoped>
.confirm-mask {
    position: fixed;
    inset: 0;
    z-index: 110;
    display: grid;
    place-items: center;
    padding: 20px;
    background: rgba(16, 32, 28, 0.52);
    backdrop-filter: blur(2px);
}

.confirm {
    width: min(430px, 100%);
    padding: 26px;
    border: 1px solid var(--line-strong);
    background: var(--paper-2);
    box-shadow: 10px 10px 0 rgba(16, 32, 28, 0.12);
}

.confirm h2 {
    margin-top: 8px;
    font-size: 28px;
}

.confirm-message {
    margin-top: 12px;
    color: var(--ink-2);
    font-size: 13px;
    line-height: 1.7;
}

.confirm-actions {
    display: flex;
    justify-content: flex-end;
    gap: 10px;
    margin-top: 24px;
}

.btn-danger {
    border-color: var(--stamp);
    background: var(--stamp);
    color: #fff;
}

.btn-danger:hover {
    border-color: var(--ink);
    background: var(--ink);
}
</style>
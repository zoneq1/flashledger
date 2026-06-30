<script setup>
const modules = [
    {
        no: 'A',
        title: '日结单',
        en: 'DAILY SETTLEMENT',
        desc: '按商户、按日汇总支付、退款与净额；W4 接入结算任务后才有真实数字。',
        endpoint: 'GET /api/v1/admin/settlement/daily',
        columns: ['商户', '支付笔数', '退款', '净额']
    },
    {
        no: 'B',
        title: '对账差异',
        en: 'RECONCILE DIFF',
        desc: '展示库存快照、数据库与 Redis 的差异；修复动作留到 W4 运营台。',
        endpoint: 'GET /api/v1/admin/reconcile/diff',
        columns: ['快照时间', 'DB 库存', 'Redis 库存', '差异']
    },
    {
        no: 'C',
        title: '券发布',
        en: 'VOUCHER PUBLISH',
        desc: '新建券、设置库存与开售时间；当前没有发布接口，不在前端伪造批次。',
        endpoint: 'GET /api/v1/admin/voucher/list',
        columns: ['批次', '状态', '初始库存', '已售']
    }
];
</script>

<template>
    <div class="admin-page">
        <header class="admin-head">
            <div>
                <p class="kicker">CONTROL ROOM / 04</p>
                <h1>后台的账，<br><em>先留好位置。</em></h1>
                <p class="lede">
                    这里将承接日结、对账与券发布。当前只做信息架构与空态，
                    不调用未实现接口，也不展示编造的运营数字。
                </p>
            </div>
            <div class="admin-badge">
                <span class="stamp stamp-refund">ADMIN</span>
                <span class="num">W4 / PENDING</span>
            </div>
        </header>

        <div class="admin-grid">
            <section v-for="module in modules" :key="module.no" class="ledger-module">
                <header class="module-head">
                    <span class="module-no num">{{ module.no }}</span>
                    <div class="module-title">
                        <h2>{{ module.title }}</h2>
                        <span class="kicker">{{ module.en }}</span>
                    </div>
                    <span class="module-status">未接入</span>
                </header>

                <p class="module-desc">{{ module.desc }}</p>

                <div class="ledger-preview" aria-label="空台账">
                    <div class="preview-row preview-head">
                        <span v-for="column in module.columns" :key="column">{{ column }}</span>
                    </div>
                    <div class="preview-row preview-empty">
                        <span class="num">—</span>
                        <span>等待 W4 数据</span>
                    </div>
                </div>

                <div class="module-foot">
                    <code>{{ module.endpoint }}</code>
                    <button class="text-link" type="button" disabled>待接入</button>
                </div>
            </section>
        </div>

        <footer class="admin-foot">
            <p>
                权限口径：后台接口只对 ADMIN 开放；当前前端不绕过登录守卫，
                也不在本地拼造管理员身份。
            </p>
            <span class="num">FL / CONTROL / 2026</span>
        </footer>
    </div>
</template>

<style scoped>
.admin-page {
    animation: page-in 380ms var(--ease);
}

.admin-head {
    display: flex;
    justify-content: space-between;
    align-items: flex-start;
    gap: 28px;
    padding-bottom: 30px;
    border-bottom: 1px solid var(--line-strong);
}

.admin-head h1 {
    margin-top: 14px;
    font-size: clamp(38px, 5vw, 64px);
    line-height: 1.04;
}

.admin-head h1 em {
    color: var(--cobalt);
    font-style: normal;
}

.admin-head .lede {
    margin-top: 18px;
    max-width: 58ch;
}

.admin-badge {
    display: flex;
    flex-direction: column;
    align-items: flex-end;
    gap: 10px;
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.08em;
    white-space: nowrap;
}

.admin-grid {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 24px;
    margin-top: 34px;
}

.ledger-module {
    display: flex;
    flex-direction: column;
    min-height: 320px;
    padding: 18px 18px 16px;
    border: 1px solid var(--line-strong);
    border-top: 3px solid var(--ink);
    background: var(--paper-2);
}

.module-head {
    display: flex;
    align-items: flex-start;
    gap: 10px;
}

.module-no {
    color: var(--cobalt);
    font-size: 11px;
    letter-spacing: 0.1em;
}

.module-title {
    flex: 1;
}

.module-title h2 {
    font-size: 22px;
}

.module-title .kicker {
    font-size: 9px;
}

.module-status {
    padding: 2px 6px;
    border: 1px solid var(--line-strong);
    color: var(--ink-3);
    font-family: var(--font-num);
    font-size: 9px;
    letter-spacing: 0.08em;
    white-space: nowrap;
}

.module-desc {
    min-height: 62px;
    margin-top: 14px;
    color: var(--ink-2);
    font-size: 12px;
    line-height: 1.7;
}

.ledger-preview {
    margin-top: 8px;
    border-top: 1px solid var(--line-strong);
}

.preview-row {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 8px;
    padding: 8px 0;
    border-bottom: 1px solid var(--line);
    font-size: 10px;
}

.preview-head {
    color: var(--ink-3);
    letter-spacing: 0.04em;
}

.preview-empty {
    grid-template-columns: 28px 1fr;
    align-items: center;
    min-height: 62px;
    color: var(--ink-3);
}

.preview-empty .num {
    font-size: 22px;
    line-height: 1;
    color: var(--line-strong);
}

.module-foot {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    margin-top: auto;
    padding-top: 12px;
    border-top: 1px solid var(--line);
}

.module-foot code {
    overflow: hidden;
    color: var(--ink-3);
    font-family: var(--font-num);
    font-size: 9px;
    text-overflow: ellipsis;
    white-space: nowrap;
}

.text-link:disabled {
    color: var(--ink-3);
    text-decoration: none;
    cursor: not-allowed;
}

.admin-foot {
    display: flex;
    justify-content: space-between;
    gap: 24px;
    margin-top: 36px;
    padding-top: 14px;
    border-top: 1px solid var(--line);
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.04em;
}

.admin-foot p {
    max-width: 62ch;
    line-height: 1.7;
}

@media (max-width: 1080px) {
    .admin-grid {
        grid-template-columns: 1fr 1fr;
    }
}

@media (max-width: 760px) {
    .admin-head {
        flex-direction: column;
        gap: 18px;
    }

    .admin-badge {
        align-items: flex-start;
        flex-direction: row;
    }

    .admin-grid {
        grid-template-columns: 1fr;
    }

    .admin-foot {
        flex-direction: column;
        gap: 8px;
    }
}
</style>
<script setup>
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import TicketRow from '../components/TicketRow.vue';
import { api } from '../lib/api';
import { money, serial, todayLabel } from '../lib/format';

const router = useRouter();
const shops = ref([]);
const vouchers = ref([]);
const loading = ref(true);
const error = ref('');
const today = todayLabel();

const groups = computed(() => shops.value.map((shop) => ({
    ...shop,
    tickets: vouchers.value.filter((voucher) => String(voucher.shopId) === String(shop.id))
})));

const stats = computed(() => {
    const stock = vouchers.value.reduce((sum, item) => sum + Number(item.stock || 0), 0);
    const prices = vouchers.value.map((item) => Number(item.price)).filter((value) => Number.isFinite(value));
    return {
        shops: shops.value.length,
        vouchers: vouchers.value.length,
        stock,
        cheapest: prices.length ? Math.min(...prices) : 0
    };
});

async function load() {
    loading.value = true;
    error.value = '';
    try {
        const list = await api.listShops();
        const groupsByShop = await Promise.all((list || []).map((shop) => api.listVouchers(shop.id)));
        shops.value = list || [];
        vouchers.value = groupsByShop.flat();
    } catch (err) {
        error.value = err.message || '票面加载失败';
    } finally {
        loading.value = false;
    }
}

function openVoucher(voucher) {
    router.push(`/voucher/${voucher.id}`);
}

onMounted(load);
</script>

<template>
    <div class="home">
        <section class="desk-head">
            <div class="desk-copy">
                <p class="kicker">CLEARING DESK / {{ today }}</p>
                <h1>今天的票，<br><em>按编号排好。</em></h1>
                <p class="lede">
                    店铺、券、秒杀与订单都来自真实接口。先看剩余库存，再决定今天去哪。
                </p>
                <button class="text-link desk-link" type="button" @click="router.push('/orders')">
                    查看我的订单
                </button>
            </div>

            <dl class="desk-tape" aria-label="当前票面概况">
                <div>
                    <dt>合作店铺</dt>
                    <dd class="num">{{ serial(stats.shops, 2) }}</dd>
                </div>
                <div>
                    <dt>在售票面</dt>
                    <dd class="num">{{ serial(stats.vouchers, 2) }}</dd>
                </div>
                <div>
                    <dt>剩余库存</dt>
                    <dd class="num">{{ stats.stock }}</dd>
                </div>
                <div>
                    <dt>最低到手</dt>
                    <dd class="num">¥{{ money(stats.cheapest) }}</dd>
                </div>
            </dl>
        </section>

        <div v-if="loading" class="skeleton-stack" aria-label="正在加载票面">
            <div v-for="index in 4" :key="index" class="skeleton"></div>
        </div>

        <section v-else-if="error" class="error-box">
            <span class="kicker">LOAD ERROR</span>
            <h2>票面没有加载出来</h2>
            <p>{{ error }}</p>
            <button class="btn btn-sm" type="button" @click="load">重新加载</button>
        </section>

        <template v-else>
            <section v-for="(shop, shopIndex) in groups" :key="shop.id" class="shop-block">
                <header class="shop-head">
                    <span class="shop-index num">{{ serial(shopIndex + 1, 2) }}</span>
                    <div class="shop-title">
                        <h2>{{ shop.name }}</h2>
                        <p>
                            {{ shop.area || '杭州' }}
                            <span aria-hidden="true">/</span>
                            {{ shop.openTime || '营业时间以门店为准' }}
                        </p>
                    </div>
                    <span class="shop-count num">{{ serial(shop.tickets.length, 2) }} 张</span>
                </header>

                <div v-if="shop.tickets.length" class="ticket-stack-list">
                    <TicketRow
                        v-for="voucher in shop.tickets"
                        :key="voucher.id"
                        :voucher="voucher"
                        @open="openVoucher"
                    />
                </div>
                <div v-else class="empty shop-empty">
                    <span class="empty-mark">—</span>
                    <h3>这家店暂时没有在售票</h3>
                    <p>等运营上架后，票面会出现在这里。</p>
                </div>
            </section>

            <div v-if="!groups.length" class="empty">
                <span class="empty-mark">—</span>
                <h3>还没有可展示的店铺</h3>
                <p>后端返回空列表；检查店铺与券数据是否已初始化。</p>
            </div>

            <footer class="desk-foot">
                <span>W4 继续接入：核销、结算、对账</span>
                <span class="num">FL / CLEARING / 2026</span>
            </footer>
        </template>
    </div>
</template>

<style scoped>
.home {
    animation: page-in 420ms var(--ease);
}

@keyframes page-in {
    from {
        opacity: 0;
        transform: translateY(8px);
    }
    to {
        opacity: 1;
        transform: translateY(0);
    }
}

.desk-head {
    display: grid;
    grid-template-columns: minmax(0, 1.3fr) minmax(260px, 0.7fr);
    gap: clamp(32px, 6vw, 88px);
    align-items: end;
    padding-bottom: clamp(28px, 4vw, 44px);
    border-bottom: 1px solid var(--line-strong);
}

.desk-copy h1 {
    margin-top: 14px;
    font-size: clamp(38px, 5.6vw, 72px);
    line-height: 1.03;
}

.desk-copy h1 em {
    color: var(--cobalt);
    font-style: normal;
}

.desk-copy .lede {
    margin-top: 18px;
}

.desk-link {
    margin-top: 16px;
    font-size: 13px;
}

.desk-tape {
    display: grid;
    grid-template-columns: 1fr 1fr;
    border-top: 1px solid var(--line-strong);
    border-left: 1px solid var(--line);
}

.desk-tape div {
    padding: 14px 14px 12px;
    border-right: 1px solid var(--line);
    border-bottom: 1px solid var(--line);
}

.desk-tape dt {
    color: var(--ink-3);
    font-size: 11px;
}

.desk-tape dd {
    margin-top: 3px;
    font-family: var(--font-num);
    font-size: 26px;
    line-height: 1.1;
    color: var(--ink);
}

.shop-block {
    margin-top: 38px;
}

.shop-head {
    display: flex;
    align-items: baseline;
    gap: 14px;
    padding-bottom: 10px;
    border-bottom: 1px solid var(--line-strong);
}

.shop-index {
    color: var(--cobalt);
    font-size: 11px;
    letter-spacing: 0.1em;
}

.shop-title {
    display: flex;
    align-items: baseline;
    gap: 14px;
    flex-wrap: wrap;
}

.shop-title h2 {
    font-size: clamp(22px, 2.4vw, 30px);
}

.shop-title p {
    color: var(--ink-3);
    font-family: var(--font-num);
    font-size: 10px;
    letter-spacing: 0.06em;
}

.shop-count {
    margin-left: auto;
    color: var(--ink-3);
    font-size: 11px;
}

.ticket-stack-list {
    display: grid;
    gap: 10px;
    margin-top: 12px;
}

.shop-empty {
    margin-top: 12px;
    padding: 28px 16px;
}

.desk-foot {
    display: flex;
    justify-content: space-between;
    gap: 20px;
    margin-top: 52px;
    padding-top: 14px;
    border-top: 1px solid var(--line);
    color: var(--ink-3);
    font-size: 10px;
    letter-spacing: 0.06em;
}

.error-box {
    padding: 34px 28px;
    border: 1px solid var(--line-strong);
    border-left: 3px solid var(--stamp);
    background: rgba(246, 249, 244, 0.55);
}

.error-box h2 {
    margin: 6px 0 8px;
}

.error-box p {
    color: var(--ink-2);
    margin-bottom: 18px;
}

@media (max-width: 900px) {
    .desk-head {
        grid-template-columns: 1fr;
        gap: 28px;
        align-items: start;
    }

    .desk-tape {
        max-width: 460px;
    }
}

@media (max-width: 640px) {
    .desk-copy h1 {
        font-size: clamp(36px, 12vw, 50px);
    }

    .shop-head {
        flex-wrap: wrap;
    }

    .shop-title {
        flex: 1;
        gap: 4px 12px;
    }

    .shop-count {
        margin-left: 0;
        width: 100%;
    }

    .desk-foot {
        flex-direction: column;
        gap: 4px;
    }
}
</style>
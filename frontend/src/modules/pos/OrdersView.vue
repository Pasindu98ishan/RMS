<script setup lang="ts">
/**
 * /pos/orders - all open orders on one full-height screen with search, type and status chips and a
 * newest / oldest sort (P1-ORD-07, P1-ORD-09). Tap a card to open the order. Live: reloads on
 * ORDER_CHANGED / TABLE_STATUS_CHANGED.
 */
import { onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { ordersApi } from '@/api/orders'
import type { OrderSummary } from '@/api/types'
import { useClock } from '@/composables/useClock'
import { useNotify } from '@/composables/useNotify'
import { usePosEvents } from '@/composables/usePosEvents'
import OrderList from './OrderList.vue'
import { newFilterState } from './orderFilters'

const router = useRouter()
const notify = useNotify()

const open = ref<OrderSummary[]>([])
const loaded = ref(false)
const loadError = ref<string | null>(null)
const filters = ref(newFilterState())
const now = useClock(30_000)

async function load() {
  try {
    const res = await ordersApi.list({ held: false, size: 200 })
    open.value = res.items
    loadError.value = null
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : 'Could not load the orders.'
    notify.error(e, 'Could not load the orders')
  } finally {
    loaded.value = true
  }
}
onMounted(load)
usePosEvents(load)

function openOrder(id: string) {
  void router.push({ name: 'pos-order', params: { id } })
}
</script>

<template>
  <div class="orders-screen" data-testid="pos-orders-screen">
    <header class="head">
      <RouterLink to="/pos" class="back" data-testid="pos-orders-back">
        <i class="pi pi-arrow-left" aria-hidden="true" /> Back to floor
      </RouterLink>
      <h1 data-testid="pos-orders-title">Open orders ({{ open.length }})</h1>
    </header>
    <p v-if="loadError && !loaded" class="field-error" role="alert">{{ loadError }}</p>
    <section class="panel">
      <OrderList
        v-model:filters="filters"
        kind="open"
        :orders="open"
        :now="now"
        :loaded="loaded"
        @open="openOrder"
      />
    </section>
  </div>
</template>

<style scoped>
.orders-screen {
  display: flex;
  flex-direction: column;
  gap: 12px;
  height: calc(100vh - 92px - var(--pos-alerts-h, 0px));
  height: calc(100dvh - 92px - var(--pos-alerts-h, 0px));
  min-height: 420px;
  max-width: 900px;
  margin: 0 auto;
}

.head {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.head h1 {
  font-size: 1.3rem;
  margin: 0;
}

.back {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: var(--rms-touch);
  padding: 0 14px;
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  color: inherit;
  text-decoration: none;
  font-weight: 600;
}

.panel {
  flex: 1 1 0;
  min-height: 0;
  background: #fff;
  border: 1px solid var(--rms-border);
  border-radius: 12px;
  padding: 12px;
}
</style>

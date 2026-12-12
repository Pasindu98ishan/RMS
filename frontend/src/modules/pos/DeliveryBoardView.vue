<script setup lang="ts">
/**
 * /pos/delivery - delivery orders by stage: sent / ready / assigned / picked up / delivered
 * (P1-DEL). Assign rider, picked up and delivered are available on the card when the server allows
 * them for that order (allowedActions); the card opens the order for everything else.
 */
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import Button from 'primevue/button'
import { ordersApi } from '@/api/orders'
import type { OrderAction, OrderStatus, OrderSummary } from '@/api/types'
import { useNotify } from '@/composables/useNotify'
import { usePosEvents } from '@/composables/usePosEvents'
import { formatMoney } from '@/utils/money'
import { formatClock } from '@/utils/time'
import RiderDialog from './RiderDialog.vue'
import { statusChipClass, statusLabel } from './orderUi'

interface Column {
  key: string
  title: string
  statuses: OrderStatus[]
}

const COLUMNS: Column[] = [
  { key: 'sent', title: 'Sent', statuses: ['SENT_TO_KITCHEN', 'PREPARING'] },
  { key: 'ready', title: 'Ready', statuses: ['READY'] },
  { key: 'assigned', title: 'Rider assigned', statuses: ['ASSIGNED'] },
  { key: 'picked-up', title: 'Picked up', statuses: ['PICKED_UP'] },
  { key: 'delivered', title: 'Delivered', statuses: ['DELIVERED'] },
]
const ALL_STATUSES = COLUMNS.flatMap((c) => c.statuses)

const router = useRouter()
const notify = useNotify()
const orders = ref<OrderSummary[]>([])
const loaded = ref(false)
const busyId = ref<string | null>(null)

const isDelivery = (o: OrderSummary) =>
  (o.orderType === 'CREDIT' ? o.serviceMode : o.orderType) === 'DELIVERY'

async function load() {
  try {
    const page = await ordersApi.list({ status: ALL_STATUSES, size: 200 })
    orders.value = page.items.filter(isDelivery)
  } catch (e) {
    notify.error(e, 'Could not load the delivery board')
  } finally {
    loaded.value = true
  }
}
onMounted(load)
usePosEvents(load)

const columns = computed(() =>
  COLUMNS.map((c) => ({
    ...c,
    orders: orders.value
      .filter((o) => c.statuses.includes(o.status))
      .sort((a, b) => a.createdAt.localeCompare(b.createdAt)),
  })),
)

const open = (id: string) => void router.push({ name: 'pos-order', params: { id } })

/** Reads the order for its version and allowedActions; opens the order screen when the action is not allowed. */
async function act(
  o: OrderSummary,
  action: OrderAction,
  run: (version: number) => Promise<unknown>,
  done: string,
) {
  if (busyId.value) return
  busyId.value = o.id
  try {
    const full = await ordersApi.get(o.id)
    if (!full.allowedActions.includes(action)) {
      open(o.id)
      return
    }
    await run(full.version)
    notify.success(done)
    await load()
  } catch (e) {
    notify.error(e, 'Could not update the order')
  } finally {
    busyId.value = null
  }
}

// ---- rider dialog
const riderFor = ref<OrderSummary | null>(null)
const riderOpen = computed({
  get: () => riderFor.value !== null,
  set: (v: boolean) => {
    if (!v) riderFor.value = null
  },
})
const riderError = ref<string | null>(null)

async function assign(riderId: string) {
  const o = riderFor.value
  if (!o || busyId.value) return
  busyId.value = o.id
  riderError.value = null
  try {
    const full = await ordersApi.get(o.id)
    await ordersApi.assignRider(o.id, riderId, full.version)
    riderFor.value = null
    notify.success('Rider assigned')
    await load()
  } catch (e) {
    riderError.value = e instanceof Error ? e.message : 'Could not assign the rider.'
    // Server wording as-is when we have it.
    riderError.value = (e as { userMessage?: string }).userMessage ?? riderError.value
  } finally {
    busyId.value = null
  }
}
</script>

<template>
  <div class="board-page">
    <header class="top">
      <RouterLink to="/pos" class="back" aria-label="Back to the floor" data-testid="delivery-back">
        <i class="pi pi-arrow-left" aria-hidden="true" />
      </RouterLink>
      <h1>Delivery board</h1>
    </header>

    <div class="board" data-testid="delivery-board">
      <section
        v-for="c in columns"
        :key="c.key"
        class="col"
        :aria-label="c.title"
        :data-testid="`delivery-col-${c.key}`"
      >
        <h2>
          {{ c.title }} <span class="count">{{ c.orders.length }}</span>
        </h2>
        <p v-if="loaded && !c.orders.length" class="muted small">None</p>
        <article v-for="o in c.orders" :key="o.id" class="card" :data-testid="`delivery-card-${o.orderNo}`">
          <button type="button" class="open" :data-testid="`delivery-open-${o.orderNo}`" @click="open(o.id)">
            <strong>#{{ o.orderNo }}</strong>
            <span class="chip" :class="statusChipClass(o.status)">{{ statusLabel(o.status) }}</span>
          </button>
          <div class="who">{{ o.customerName }}</div>
          <div class="small muted">{{ formatClock(new Date(o.createdAt)) }} - {{ formatMoney(o.total) }}</div>
          <div v-if="o.riderName" class="small" :data-testid="`delivery-rider-${o.orderNo}`">
            <i class="pi pi-user" aria-hidden="true" /> {{ o.riderName }}
          </div>
          <div class="btns">
            <Button
              v-if="['SENT_TO_KITCHEN', 'PREPARING', 'READY', 'ASSIGNED'].includes(o.status)"
              :label="o.riderName ? 'Change rider' : 'Assign rider'"
              icon="pi pi-user"
              size="small"
              outlined
              :disabled="busyId === o.id"
              :data-testid="`delivery-assign-${o.orderNo}`"
              @click="((riderError = null), (riderFor = o))"
            />
            <Button
              v-if="o.status === 'READY' || o.status === 'ASSIGNED'"
              label="Picked up"
              icon="pi pi-box"
              size="small"
              :disabled="busyId === o.id"
              :data-testid="`delivery-picked-up-${o.orderNo}`"
              @click="act(o, 'MARK_PICKED_UP', (v) => ordersApi.markPickedUp(o.id, v), 'Marked picked up')"
            />
            <Button
              v-if="o.status === 'PICKED_UP'"
              label="Delivered"
              icon="pi pi-check"
              size="small"
              severity="success"
              :disabled="busyId === o.id"
              :data-testid="`delivery-delivered-${o.orderNo}`"
              @click="act(o, 'MARK_DELIVERED', (v) => ordersApi.markDelivered(o.id, v), 'Marked delivered')"
            />
          </div>
        </article>
      </section>
    </div>

    <RiderDialog v-model:visible="riderOpen" :busy="busyId !== null" :error="riderError" @confirm="assign" />
  </div>
</template>

<style scoped>
.board-page {
  display: flex;
  flex-direction: column;
  gap: 10px;
  height: calc(100vh - 92px - var(--pos-alerts-h, 0px));
}

.top {
  display: flex;
  align-items: center;
  gap: 12px;
}

.top h1 {
  font-size: 1.3rem;
  margin: 0;
}

.back {
  display: grid;
  place-items: center;
  width: var(--rms-touch);
  height: var(--rms-touch);
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  color: inherit;
}

.board {
  display: grid;
  grid-template-columns: repeat(5, minmax(220px, 1fr));
  gap: 10px;
  flex: 1;
  min-height: 0;
  overflow-x: auto;
}

.col {
  background: #fff;
  border: 1px solid var(--rms-border);
  border-radius: 12px;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  overflow-y: auto;
}

.col h2 {
  font-size: 0.95rem;
  margin: 0;
}

.count {
  margin-left: 4px;
  padding: 0 7px;
  border-radius: 999px;
  background: #eef1f4;
  font-size: 0.8rem;
}

.card {
  border: 1px solid var(--rms-border);
  border-radius: 10px;
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  background: #fafbfc;
}

.open {
  display: flex;
  justify-content: space-between;
  align-items: center;
  min-height: var(--rms-touch);
  border: 0;
  background: transparent;
  font: inherit;
  cursor: pointer;
  padding: 0;
}

.who {
  font-weight: 600;
}

.btns {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 4px;
}

.btns :deep(.p-button) {
  min-height: var(--rms-touch);
}
</style>

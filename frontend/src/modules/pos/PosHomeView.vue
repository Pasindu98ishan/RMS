<script setup lang="ts">
/**
 * /pos - floor plan with live table status, quick new-order buttons, and a short list of the open
 * orders (P1-ORD-01, P1-ORD-02, P1-ORD-09). Wide screens (1024+): floor on the left, buttons and the
 * order list filling the right column. Smaller screens: everything stacked and the page scrolls.
 * The "Held orders (n)" button shows the held list above the open list; "Open orders" opens the full
 * screen /pos/orders with search and filters; "Ready (n)" lists the orders whose food is ready to hand
 * over (P1-KDS-03, kitchenReady from the server). Live: reloads on ORDER_CHANGED / TABLE_STATUS_CHANGED.
 */
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import { floorApi } from '@/api/floor'
import { ordersApi } from '@/api/orders'
import type { FloorLayout, Order, OrderSummary, OrderType, TableStatusEntry } from '@/api/types'
import { useClock } from '@/composables/useClock'
import { useMediaQuery } from '@/composables/useMediaQuery'
import { useNotify } from '@/composables/useNotify'
import { usePosEvents } from '@/composables/usePosEvents'
import { useAuthStore } from '@/stores/auth'
import { usePosAlertsStore } from '@/stores/posAlerts'
import { useTerminalStore } from '@/stores/terminal'
import { formatMoney } from '@/utils/money'
import FloorPlan from './FloorPlan.vue'
import NewOrderDialog from './NewOrderDialog.vue'
import OrderCard from './OrderCard.vue'

const auth = useAuthStore()
const terminal = useTerminalStore()
const alerts = usePosAlertsStore()
const router = useRouter()
const notify = useNotify()

const layout = ref<FloorLayout | null>(null)
const statuses = ref<TableStatusEntry[]>([])
const open = ref<OrderSummary[]>([])
const held = ref<OrderSummary[]>([])
const loadError = ref<string | null>(null)
const loaded = ref(false)
const now = useClock(30_000)

async function load() {
  try {
    const [lay, st, op, hd] = await Promise.all([
      floorApi.layout(),
      ordersApi.tableStatuses(),
      ordersApi.list({ held: false, size: 200 }),
      ordersApi.list({
        held: true,
        ...(terminal.terminalId ? { terminalId: terminal.terminalId } : {}),
        size: 50,
      }),
    ])
    layout.value = lay
    statuses.value = st
    open.value = op.items
    held.value = hd.items
    loadError.value = null
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : 'Could not load the floor.'
    notify.error(e, 'Could not load the floor')
  } finally {
    loaded.value = true
  }
}
onMounted(load)
usePosEvents(load)

// ---- layout: side column (1024+) or stacked; a grid of tables instead of the scaled plan on small screens
const wide = useMediaQuery('(min-width: 1024px)')
const compactFloor = useMediaQuery('(max-width: 899px)')
const showHeld = ref(false)
const readyOpen = ref(false)
const readyOldestFirst = computed(() => [...alerts.readyOrders].sort((a, b) => a.orderNo - b.orderNo))

/** Newest first, so a new order is at the top of the short list. */
const openNewestFirst = computed(() => [...open.value].sort((a, b) => b.orderNo - a.orderNo))
const heldNewestFirst = computed(() => [...held.value].sort((a, b) => b.orderNo - a.orderNo))

// ---- new order
const canCreate = computed(() => auth.has('ORDER_CREATE'))
const canNonDineIn = computed(() => auth.has('ORDER_CREATE_NON_DINE_IN'))
const dialog = ref<{ type: OrderType; tableId: string | null } | null>(null)
const dialogOpen = computed({
  get: () => dialog.value !== null,
  set: (v: boolean) => {
    if (!v) dialog.value = null
  },
})
const freeTables = computed(() => {
  const free = new Set(statuses.value.filter((s) => s.status === 'FREE').map((s) => s.tableId))
  return (layout.value?.tables ?? [])
    .filter((t) => free.has(t.id))
    .map((t) => ({ id: t.id, number: t.number, section: t.section }))
})

function startOrder(type: OrderType, tableId: string | null = null) {
  dialog.value = { type, tableId }
}

function openOrder(id: string) {
  readyOpen.value = false
  void router.push({ name: 'pos-order', params: { id } })
}

function onCreated(order: Order) {
  openOrder(order.id)
}

// ---- table taps
const chooser = ref<TableStatusEntry | null>(null)
const chooserOpen = computed({
  get: () => chooser.value !== null,
  set: (v: boolean) => {
    if (!v) chooser.value = null
  },
})

function onTable(tableId: string) {
  const s = statuses.value.find((x) => x.tableId === tableId)
  if (!s || s.status === 'FREE' || !s.orders.length) {
    if (canCreate.value) startOrder('DINE_IN', tableId)
    return
  }
  if (s.orders.length === 1) openOrder(s.orders[0]!.orderId)
  else chooser.value = s
}
</script>

<template>
  <div class="pos-home" :class="wide ? 'wide' : 'narrow'" data-testid="pos-home">
    <div class="actions" data-testid="pos-actions">
      <Button
        v-if="canCreate"
        label="New dine-in"
        icon="pi pi-table"
        class="big"
        data-testid="pos-new-dine-in"
        @click="startOrder('DINE_IN')"
      />
      <template v-if="canNonDineIn">
        <Button
          label="New takeaway"
          icon="pi pi-shopping-bag"
          class="big"
          data-testid="pos-new-takeaway"
          @click="startOrder('TAKEAWAY')"
        />
        <Button
          label="New delivery"
          icon="pi pi-car"
          class="big"
          data-testid="pos-new-delivery"
          @click="startOrder('DELIVERY')"
        />
        <Button
          label="New credit"
          icon="pi pi-id-card"
          class="big"
          data-testid="pos-new-credit"
          @click="startOrder('CREDIT')"
        />
      </template>
      <RouterLink to="/pos/orders" class="big linkbtn" data-testid="pos-open-orders">
        <i class="pi pi-list" aria-hidden="true" />Open orders
      </RouterLink>
      <button
        type="button"
        class="big linkbtn"
        :class="{ on: showHeld }"
        :aria-expanded="showHeld"
        data-testid="pos-held-orders"
        @click="showHeld = !showHeld"
      >
        <i class="pi pi-pause" aria-hidden="true" />Held orders ({{ held.length }})
      </button>
      <button
        type="button"
        class="big linkbtn"
        :class="{ ready: alerts.readyOrders.length }"
        data-testid="pos-ready-orders"
        @click="readyOpen = true"
      >
        <i class="pi pi-bell" aria-hidden="true" />Ready ({{ alerts.readyOrders.length }})
      </button>
      <RouterLink to="/pos/delivery" class="big linkbtn" data-testid="pos-delivery-board">
        <i class="pi pi-car" aria-hidden="true" />Delivery board
      </RouterLink>
      <RouterLink
        v-if="auth.has('MENU_AVAILABILITY')"
        to="/pos/availability"
        class="big linkbtn"
        data-testid="pos-availability"
      >
        <i class="pi pi-ban" aria-hidden="true" />Sold-out board
      </RouterLink>
    </div>

    <section class="floor" aria-label="Floor">
      <div class="floor-head">
        <h2>Floor</h2>
        <div class="legend" aria-hidden="true">
          <span class="lg free">Free</span>
          <span class="lg occ">Occupied</span>
          <span class="lg bill">Bill printed</span>
        </div>
      </div>
      <p v-if="loadError && !loaded" class="field-error" role="alert">{{ loadError }}</p>
      <div class="floor-body">
        <FloorPlan :layout="layout" :statuses="statuses" :compact="compactFloor" @select="onTable" />
      </div>
    </section>

    <section class="orders" aria-label="Orders">
      <div v-if="showHeld" class="held" data-testid="held-orders">
        <h2>Held orders ({{ held.length }})</h2>
        <div class="scroll">
          <OrderCard
            v-for="o in heldNewestFirst"
            :key="o.id"
            :order="o"
            :now="now"
            prefix="pos-held"
            compact
            @open="openOrder"
          />
          <p v-if="loaded && !held.length" class="empty" data-testid="held-empty">No held orders.</p>
        </div>
      </div>
      <div class="open" data-testid="open-orders">
        <h2>Open orders ({{ open.length }})</h2>
        <div class="scroll">
          <OrderCard
            v-for="o in openNewestFirst"
            :key="o.id"
            :order="o"
            :now="now"
            prefix="pos-order-row"
            compact
            @open="openOrder"
          />
          <p v-if="loaded && !open.length" class="empty" data-testid="open-empty">
            No open orders - tap a table to start.
          </p>
        </div>
      </div>
    </section>

    <NewOrderDialog
      v-if="dialog"
      v-model:visible="dialogOpen"
      :type="dialog.type"
      :preset-table-id="dialog.tableId"
      :free-tables="freeTables"
      @created="onCreated"
    />

    <Dialog
      v-model:visible="readyOpen"
      modal
      header="Ready to hand over"
      :draggable="false"
      :style="{ width: 'min(480px, calc(100vw - 24px))' }"
      data-testid="ready-orders-dialog"
    >
      <div class="ready-list">
        <OrderCard
          v-for="o in readyOldestFirst"
          :key="o.id"
          :order="o"
          :now="now"
          prefix="pos-ready"
          compact
          @open="openOrder"
        />
        <p v-if="!alerts.readyOrders.length" class="empty" data-testid="ready-empty">
          No orders are ready right now.
        </p>
      </div>
    </Dialog>

    <Dialog
      v-model:visible="chooserOpen"
      modal
      :header="chooser ? `Table ${chooser.tableNumber}` : ''"
      :draggable="false"
      :style="{ width: 'min(420px, calc(100vw - 24px))' }"
      data-testid="table-chooser"
    >
      <p class="muted">This table has more than one open order.</p>
      <button
        v-for="o in chooser?.orders ?? []"
        :key="o.orderId"
        type="button"
        class="row"
        :data-testid="`table-chooser-order-${o.orderNo}`"
        @click="openOrder(o.orderId)"
      >
        <span>#{{ o.orderNo }} - {{ o.guests }} guests</span>
        <span class="amt">{{ formatMoney(o.total) }}</span>
      </button>
    </Dialog>
  </div>
</template>

<style scoped>
.pos-home {
  display: grid;
  gap: 12px;
}

/* 1024+: floor left; buttons on top of the right column, the order list fills the rest of it. */
.pos-home.wide {
  height: calc(100vh - 92px - var(--pos-alerts-h, 0px));
  height: calc(100dvh - 92px - var(--pos-alerts-h, 0px));
  min-height: 420px;
  grid-template-columns: minmax(0, 1fr) 400px;
  grid-template-rows: auto minmax(0, 1fr);
  grid-template-areas:
    'floor actions'
    'floor orders';
}

/* Below 1024: buttons, floor, then the order list; the page scrolls. */
.pos-home.narrow {
  grid-template-columns: minmax(0, 1fr);
  grid-template-areas:
    'actions'
    'floor'
    'orders';
}

.actions {
  grid-area: actions;
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  align-content: start;
}

.narrow .actions {
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
}

.linkbtn.ready {
  background: var(--rms-ok-soft);
  border-color: var(--rms-ok);
  color: var(--rms-ok);
}

.ready-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 60vh;
  overflow-y: auto;
}

.linkbtn.on {
  background: var(--rms-primary-soft);
  border-color: var(--rms-primary);
  color: var(--rms-primary);
}

.big {
  min-height: var(--rms-touch);
  font-weight: 700;
  justify-content: center;
  text-align: center;
  line-height: 1.15;
}

.linkbtn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  color: inherit;
  text-decoration: none;
  padding: 0 10px;
  font-size: 0.95rem;
}

.floor,
.orders {
  background: #fff;
  border: 1px solid var(--rms-border);
  border-radius: 12px;
  padding: 12px;
  min-height: 0;
}

.wide .floor {
  grid-area: floor;
  display: flex;
  flex-direction: column;
}

/* The list fills the free height of the column: held panel (if shown) takes what it needs up to 40%,
   the open list takes the rest. Each scrolls inside itself, so nothing is drawn over anything else. */
.orders {
  grid-area: orders;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.narrow .orders {
  height: max(420px, 70dvh);
}

.floor {
  grid-area: floor;
}

.held,
.open {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-height: 0;
}

.held {
  flex: 0 1 auto;
  max-height: 40%;
}

.open {
  flex: 1 1 0;
  min-height: 160px;
}

.orders h2 {
  font-size: 1.05rem;
  flex: 0 0 auto;
}

.scroll {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding-right: 2px;
}

.empty {
  margin: 8px 0;
  color: var(--rms-muted);
  text-align: center;
}

.floor-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;
}

.floor h2 {
  font-size: 1.1rem;
}

.floor-body {
  flex: 1;
  min-height: 0;
}

.legend {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.lg {
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 0.75rem;
  font-weight: 700;
  border: 1px solid;
}

.lg.free {
  background: #eceff2;
  border-color: #b7c0c8;
}

.lg.occ {
  background: #fde7b8;
  border-color: #d89a1c;
}

.lg.bill {
  background: #cfe0ff;
  border-color: #3b6fe0;
}

.row {
  width: 100%;
  min-height: var(--rms-touch);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  text-align: left;
  padding: 6px 10px;
  margin-bottom: 6px;
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  font: inherit;
  cursor: pointer;
}

.row:hover {
  background: var(--rms-primary-soft);
}

.amt {
  font-variant-numeric: tabular-nums;
  font-size: 0.85rem;
}
</style>

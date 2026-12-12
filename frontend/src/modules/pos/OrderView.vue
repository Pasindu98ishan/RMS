<script setup lang="ts">
/**
 * /pos/order/:id - the order screen (P1-ORD-03..08, P1-DIN, P1-DEL). Left: search, category tabs and
 * the item grid. Right: header, price list, lines, server totals and the action buttons. What the
 * buttons offer is decided by the server's allowedActions; every amount shown is the server's.
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import InputText from 'primevue/inputtext'
import ConfirmDialog from '@/components/ConfirmDialog.vue'
import PinPrompt from '@/components/PinPrompt.vue'
import { VERSION_CONFLICT_TEXT } from '@/api/errors'
import type { Approval, CustomItemInput, OrderLine, OrderStatus, PosMenuItem, PriceList } from '@/api/types'
import { OPEN_ORDER_STATUSES, ORDER_TYPE_NAMES } from '@/api/types'
import { useNotify } from '@/composables/useNotify'
import { usePosEvents } from '@/composables/usePosEvents'
import { kitchenOrderId, orderChange } from '@/realtime/types'
import { useAuthStore } from '@/stores/auth'
import { useOrderStore } from '@/stores/order'
import { usePosMenuStore } from '@/stores/posMenu'
import { formatMoney } from '@/utils/money'
import CustomItemDialog from './CustomItemDialog.vue'
import KotList from './KotList.vue'
import ModifierDialog from './ModifierDialog.vue'
import OrderActions from './OrderActions.vue'
import OrderCart from './OrderCart.vue'
import OrderDetailsDialog from './OrderDetailsDialog.vue'
import RiderDialog from './RiderDialog.vue'
import TableOpsDialog, { type TableOp, type TableOpResult } from './TableOpsDialog.vue'
import { orderTitle, statusChipClass, statusLabel } from './orderUi'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const store = useOrderStore()
const menu = usePosMenuStore()
const notify = useNotify()

const orderId = computed(() => String(route.params.id))
const order = computed(() => store.order)
const loadError = ref<string | null>(null)

async function load() {
  loadError.value = null
  try {
    if (store.order?.id !== orderId.value) store.clear()
    await Promise.all([store.load(orderId.value), menu.load().catch(() => undefined)])
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : 'Could not load the order.'
  }
}

onMounted(() => {
  void load()
  window.addEventListener('keydown', onKey)
})
onBeforeUnmount(() => window.removeEventListener('keydown', onKey))
watch(orderId, () => void load())

usePosEvents(
  async (m) => {
    if (m.kind === 'reconnected') {
      await store.load(orderId.value).catch(() => undefined)
      return
    }
    const c = orderChange(m)
    if (c) await store.onRemoteChange(c.orderId, c.version).catch(() => undefined)
    // A kitchen step (KOT_STATUS_CHANGED / ORDER_READY) carries no order version: reload.
    else if (kitchenOrderId(m)) await store.onRemoteChange(orderId.value).catch(() => undefined)
  },
  (m) =>
    m.kind === 'reconnected' ||
    orderChange(m)?.orderId === orderId.value ||
    kitchenOrderId(m) === orderId.value,
)

async function onResent(kotNo: number) {
  notify.success('Sent to the kitchen again', `New ticket KOT ${kotNo} (marked RESENT)`)
  await store.load(orderId.value).catch(() => undefined)
}

// ---- derived
const closed = computed(
  () => !!order.value && !(OPEN_ORDER_STATUSES as readonly OrderStatus[]).includes(order.value.status),
)
const mode = computed(() =>
  order.value
    ? order.value.orderType === 'CREDIT'
      ? (order.value.serviceMode ?? 'DINE_IN')
      : order.value.orderType
    : null,
)
const canAdd = computed(() => store.can('ADD_LINE'))
const takeawayNote = computed(
  () =>
    mode.value === 'TAKEAWAY' &&
    order.value?.status === 'OPEN' &&
    !store.can('SEND_TO_KITCHEN') &&
    !order.value.held,
)

// ---- menu
const term = ref('')
const searchEl = () => document.getElementById('menu-search-input') as HTMLInputElement | null
const categoryId = ref<string | null>(null)
const activeCategory = computed(() => categoryId.value ?? menu.categories[0]?.id ?? null)
const items = computed(() => menu.search(term.value, activeCategory.value))

function priceOf(item: PosMenuItem): string | null {
  return order.value?.priceList === 'FOREIGN' ? (item.foreignPrice ?? null) : item.localPrice
}

const itemState = (item: PosMenuItem) =>
  !item.available ? 'Sold out' : priceOf(item) === null ? 'No foreign price' : null

// ---- queued adds: quick successive taps never get lost
let chain: Promise<unknown> = Promise.resolve()
function enqueue(fn: () => Promise<unknown>) {
  chain = chain.then(fn).catch(() => undefined)
  return chain
}

function onItem(item: PosMenuItem) {
  if (!canAdd.value || itemState(item)) return
  if (menu.groupsFor(item).length) {
    store.error = null
    pickItem.value = item
    return
  }
  void enqueue(async () => {
    // A plain pending line of the same item just gets one more.
    const same = store.order?.lines.find(
      (l) => l.status === 'PENDING' && l.menuItemId === item.id && !l.modifiers.length && !l.note,
    )
    if (same && store.can('EDIT_LINES')) await store.changeQty(same, 1)
    else await store.addItem(item.id, 1, [])
  })
}

// ---- dialogs
const pickItem = ref<PosMenuItem | null>(null)
const editLine = ref<OrderLine | null>(null)
const customOpen = ref(false)
const removeLine = ref<OrderLine | null>(null)
const tableOp = ref<TableOp | null>(null)
const riderOpen = ref(false)
const detailsOpen = ref(false)
const pendingPriceList = ref<PriceList | null>(null)

const modOpen = computed({
  get: () => pickItem.value !== null || editLine.value !== null,
  set: (v: boolean) => {
    if (!v) {
      pickItem.value = null
      editLine.value = null
    }
  },
})
const modTitle = computed(() => pickItem.value?.name ?? editLine.value?.name ?? '')
const modGroups = computed(() => {
  if (pickItem.value) return menu.groupsFor(pickItem.value)
  const mi = editLine.value?.menuItemId ? menu.itemsById.get(editLine.value.menuItemId) : undefined
  return mi ? menu.groupsFor(mi) : []
})
const modInitial = computed(() =>
  editLine.value
    ? {
        optionIds: editLine.value.modifiers.map((m) => m.modifierOptionId),
        qty: editLine.value.qty,
        ...(editLine.value.note ? { note: editLine.value.note } : {}),
      }
    : undefined,
)

const apiError = computed(() => {
  const e = store.error
  if (!e) return null
  if (e.isVersionConflict) return VERSION_CONFLICT_TEXT
  // A 422 says "Some fields are missing or invalid"; the field message is what helps the cashier.
  return e.fieldErrors[0]?.message ?? e.userMessage
})
const anyDialog = computed(
  () =>
    modOpen.value ||
    customOpen.value ||
    removeLine.value !== null ||
    tableOp.value !== null ||
    riderOpen.value ||
    detailsOpen.value ||
    pendingPriceList.value !== null,
)
const bannerError = computed(() => (anyDialog.value ? null : apiError.value))

async function onModConfirm(v: { optionIds: string[]; qty: number; note: string }) {
  const ok = editLine.value
    ? await store.updateLine(editLine.value.id, v.qty, v.optionIds, v.note)
    : await store.addItem(pickItem.value!.id, v.qty, v.optionIds, v.note)
  if (ok) modOpen.value = false
}

async function onCustomConfirm(v: { item: CustomItemInput; qty: number }) {
  if (await store.addCustom(v.item, v.qty)) {
    customOpen.value = false
  }
}

async function onRemoveConfirm() {
  if (removeLine.value && (await store.removeLine(removeLine.value.id))) removeLine.value = null
}

async function onTableOp(r: TableOpResult) {
  if (r.op === 'MOVE') {
    if (await store.move(r.tableId)) {
      tableOp.value = null
      notify.success('Order moved', `Now on table ${store.order?.dineIn?.tableNumber ?? ''}`)
    }
  } else if (r.op === 'MERGE') {
    if (await store.merge(r.targetOrderId)) {
      tableOp.value = null
      notify.success('Orders merged')
      await router.replace({ name: 'pos-order', params: { id: store.order!.id } })
    }
  } else {
    const created = await store.split(r.lineIds, r.tableId, r.guests)
    if (created) {
      tableOp.value = null
      notify.success('Order split', `New order #${created.orderNo}`)
    }
  }
}

async function onDetails(body: Parameters<typeof store.updateHeader>[0]) {
  if (await store.updateHeader(body)) {
    detailsOpen.value = false
    notify.success('Order details saved')
  }
}

async function onRider(riderId: string) {
  if (await store.assignRider(riderId)) {
    riderOpen.value = false
    notify.success('Rider assigned')
  }
}

// ---- price list
function onPriceList(pl: PriceList) {
  if (!order.value || pl === order.value.priceList || !store.can('CHANGE_PRICE_LIST')) return
  store.error = null
  if (store.hasSentLines) pendingPriceList.value = pl
  else void store.changePriceList(pl)
}

async function onPriceApproval(approval: Approval) {
  if (pendingPriceList.value && (await store.changePriceList(pendingPriceList.value, approval))) {
    pendingPriceList.value = null
    notify.success('Price list changed')
  }
}

// ---- simple actions
async function send() {
  if (await store.send())
    notify.success('Sent to kitchen', `${store.order?.kots.length ?? 0} KOT(s) on this order`)
}

async function hold() {
  if (await store.hold()) {
    notify.success('Order held')
    await router.push({ name: 'pos-home' })
  }
}

async function recall() {
  if (await store.recall()) notify.success('Order recalled')
}

async function served() {
  if (await store.markServed()) notify.success('Marked served')
}

async function pickedUp() {
  if (await store.markPickedUp()) notify.success('Marked picked up')
}

async function delivered() {
  if (await store.markDelivered()) notify.success('Marked delivered')
}

// ---- shortcuts: F2 search, F9 send
function onKey(e: KeyboardEvent) {
  if (e.key === 'F2') {
    e.preventDefault()
    searchEl()?.focus()
  } else if (e.key === 'F9' && store.can('SEND_TO_KITCHEN') && !anyDialog.value) {
    e.preventDefault()
    void send()
  } else if (e.key === 'Escape' && term.value && document.activeElement === searchEl()) {
    term.value = ''
  }
}
</script>

<template>
  <div class="order-screen" data-testid="order-screen" :aria-busy="store.loading">
    <p v-if="loadError && !order" class="field-error" role="alert" data-testid="order-load-error">
      {{ loadError }}
      <RouterLink to="/pos">Back to the floor</RouterLink>
    </p>

    <template v-if="order">
      <!-- ============================================ menu -->
      <section class="menu" aria-label="Menu">
        <div class="menu-bar">
          <RouterLink to="/pos" class="back" aria-label="Back to the floor" data-testid="order-back">
            <i class="pi pi-arrow-left" aria-hidden="true" />
          </RouterLink>
          <InputText
            id="menu-search-input"
            v-model="term"
            class="search"
            placeholder="Search item or code (F2)"
            aria-label="Search the menu"
            autocomplete="off"
            :disabled="!canAdd"
            data-testid="menu-search"
          />
        </div>
        <div class="cats" role="tablist" aria-label="Categories">
          <button
            v-for="c in menu.categories"
            :key="c.id"
            type="button"
            role="tab"
            class="cat"
            :class="{ on: !term && activeCategory === c.id }"
            :aria-selected="!term && activeCategory === c.id"
            :data-testid="`menu-cat-${c.name}`"
            @click="((categoryId = c.id), (term = ''))"
          >
            {{ c.name }}
          </button>
        </div>
        <p v-if="!menu.categories.length && !menu.loading" class="muted pad" data-testid="menu-empty">
          The menu is not available. Check that you may create orders.
        </p>
        <div class="grid" :class="{ off: !canAdd }" data-testid="menu-grid">
          <button
            v-for="it in items"
            :key="it.id"
            type="button"
            class="tile"
            :class="{ unavailable: itemState(it) }"
            :disabled="!canAdd || !!itemState(it)"
            :data-testid="`menu-item-${it.code}`"
            @click="onItem(it)"
          >
            <span class="tname">{{ it.name }}</span>
            <span class="tcode">{{ it.code }}</span>
            <span v-if="itemState(it)" class="tstate" :data-testid="`menu-item-state-${it.code}`">{{
              itemState(it)
            }}</span>
            <span v-else class="tprice">{{ formatMoney(priceOf(it)) }}</span>
          </button>
          <p v-if="term && !items.length" class="muted pad" data-testid="menu-no-match">
            No item matches "{{ term }}".
          </p>
        </div>
      </section>

      <!-- ============================================ order -->
      <section class="side" aria-label="Order">
        <header class="head">
          <div class="title">
            <h1 data-testid="order-title">{{ orderTitle(order) }}</h1>
            <span class="muted small" data-testid="order-no">#{{ order.orderNo }}</span>
            <span v-if="order.takeaway?.tokenNo" class="token-big" data-testid="order-token"
              >Token {{ order.takeaway.tokenNo }}</span
            >
          </div>
          <div class="chips">
            <span class="chip chip-muted" data-testid="order-type">{{
              ORDER_TYPE_NAMES[order.orderType]
            }}</span>
            <span class="chip" :class="statusChipClass(order.status)" data-testid="order-status">{{
              statusLabel(order.status)
            }}</span>
            <span v-if="order.held" class="chip chip-warn" data-testid="order-held">On hold</span>
            <span v-if="order.kitchenReady" class="chip chip-ok" data-testid="order-kitchen-ready"
              >Food ready</span
            >
            <span v-if="order.kots.length" class="chip chip-info" data-testid="order-kot-count">{{
              order.kots.length
            }}</span>
          </div>
        </header>

        <div class="info small" data-testid="order-info">
          <template v-if="order.dineIn">
            <span>Table {{ order.dineIn.tableNumber }}</span>
            <span>{{ order.dineIn.guests }} guests</span>
            <span v-if="order.dineIn.waiterName">Waiter {{ order.dineIn.waiterName }}</span>
          </template>
          <template v-if="order.takeaway">
            <span v-if="order.takeaway.takeawayName">{{ order.takeaway.takeawayName }}</span>
          </template>
          <template v-if="order.customer">
            <span>{{ order.customer.name }}</span>
            <a :href="`tel:${order.customer.phone}`" data-testid="order-customer-phone">{{
              order.customer.phone
            }}</a>
          </template>
          <template v-if="order.delivery">
            <span>{{ order.delivery.address }}</span>
            <span>{{ order.delivery.deliveryAreaName }}</span>
            <span v-if="order.delivery.rider" data-testid="order-rider"
              >Rider {{ order.delivery.rider.name }}</span
            >
          </template>
        </div>

        <div class="plist" role="group" aria-label="Price list">
          <button
            v-for="p in ['LOCAL', 'FOREIGN'] as const"
            :key="p"
            type="button"
            class="pl"
            :class="{ on: order.priceList === p }"
            :aria-pressed="order.priceList === p"
            :disabled="!store.can('CHANGE_PRICE_LIST') || !!store.busy"
            :data-testid="`price-list-${p}`"
            @click="onPriceList(p)"
          >
            {{ p === 'LOCAL' ? 'Local prices' : 'Foreign prices' }}
          </button>
        </div>

        <KotList :order="order" :can-resend="auth.has('ORDER_CREATE') && !closed" @resent="onResent" />

        <div
          v-if="order.status === 'MERGED' && order.mergedIntoOrderId"
          class="banner banner-info"
          data-testid="order-merged"
        >
          Merged into another order.
          <RouterLink :to="{ name: 'pos-order', params: { id: order.mergedIntoOrderId } }"
            >Open it</RouterLink
          >
        </div>
        <div v-else-if="closed" class="banner banner-info" data-testid="order-closed">
          This order is {{ statusLabel(order.status).toLowerCase() }}.
        </div>
        <div v-if="order.held" class="banner banner-warn" data-testid="order-held-banner">
          This order is on hold. Recall it to add items.
        </div>
        <div v-if="takeawayNote" class="banner banner-info" data-testid="takeaway-note">
          Takeaway orders go to the kitchen after payment.
        </div>
        <div v-if="bannerError" class="banner banner-danger" role="alert" data-testid="order-error">
          {{ bannerError }}
        </div>

        <OrderCart
          :order="order"
          :editable="store.can('EDIT_LINES')"
          :can-remove="auth.has('LINE_CANCEL_BEFORE_KOT')"
          :busy="!!store.busy"
          @inc="(l) => void store.changeQty(l, 1)"
          @dec="(l) => void store.changeQty(l, -1)"
          @edit="(l) => ((store.error = null), (editLine = l))"
          @remove="(l) => ((store.error = null), (removeLine = l))"
        />

        <OrderActions
          :allowed="order.allowedActions"
          :busy="!!store.busy"
          :custom-item="auth.has('ORDER_CUSTOM_ITEM')"
          :pending-count="store.pendingLines.length"
          @send="send"
          @hold="hold"
          @recall="recall"
          @served="served"
          @move="((store.error = null), (tableOp = 'MOVE'))"
          @merge="((store.error = null), (tableOp = 'MERGE'))"
          @split="((store.error = null), (tableOp = 'SPLIT'))"
          @assign-rider="((store.error = null), (riderOpen = true))"
          @picked-up="pickedUp"
          @delivered="delivered"
          @details="((store.error = null), (detailsOpen = true))"
          @custom-item="((store.error = null), (customOpen = true))"
        />
      </section>

      <!-- ============================================ dialogs -->
      <ModifierDialog
        v-model:visible="modOpen"
        :title="modTitle"
        :groups="modGroups"
        :confirm-label="editLine ? 'Save line' : 'Add to order'"
        :busy="store.busy === 'addLine' || store.busy === 'updateLine'"
        :error="modOpen ? apiError : null"
        v-bind="modInitial ? { initial: modInitial } : {}"
        @confirm="onModConfirm"
      />
      <CustomItemDialog
        v-model:visible="customOpen"
        :stations="menu.stations"
        :busy="store.busy === 'addLine'"
        :error="customOpen ? apiError : null"
        @confirm="onCustomConfirm"
      />
      <ConfirmDialog
        :visible="removeLine !== null"
        title="Remove this line?"
        :message="removeLine ? `${removeLine.qty} x ${removeLine.name} will be removed.` : ''"
        confirm-label="Remove"
        danger
        :busy="store.busy === 'removeLine'"
        :error="removeLine ? apiError : null"
        @update:visible="(v: boolean) => !v && (removeLine = null)"
        @confirm="onRemoveConfirm"
      />
      <TableOpsDialog
        v-if="tableOp"
        :visible="tableOp !== null"
        :op="tableOp"
        :order="order"
        :busy="store.busy === 'move' || store.busy === 'merge' || store.busy === 'split'"
        :error="apiError"
        @update:visible="(v: boolean) => !v && (tableOp = null)"
        @confirm="onTableOp"
      />
      <OrderDetailsDialog
        v-model:visible="detailsOpen"
        :order="order"
        :busy="store.busy === 'update'"
        :error="detailsOpen ? apiError : null"
        @confirm="onDetails"
      />
      <RiderDialog
        v-model:visible="riderOpen"
        :current-rider-id="order.delivery?.rider?.id ?? null"
        :busy="store.busy === 'rider'"
        :error="riderOpen ? apiError : null"
        @confirm="onRider"
      />
      <PinPrompt
        :visible="pendingPriceList !== null"
        title="Change price list"
        message="This order has already been sent to the kitchen. A manager or owner must approve the change."
        :busy="store.busy === 'priceList'"
        :error="pendingPriceList ? apiError : null"
        @update:visible="(v: boolean) => !v && (pendingPriceList = null)"
        @submit="onPriceApproval"
        @cancel="pendingPriceList = null"
      />
    </template>
  </div>
</template>

<style scoped>
.order-screen {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 460px;
  gap: 12px;
  height: calc(100vh - 92px - var(--pos-alerts-h, 0px));
  min-height: 560px;
}

.menu,
.side {
  background: #fff;
  border: 1px solid var(--rms-border);
  border-radius: 12px;
  padding: 10px;
  display: flex;
  flex-direction: column;
  min-height: 0;
  min-width: 0;
}

.menu-bar {
  display: flex;
  gap: 8px;
  margin-bottom: 8px;
}

.back {
  display: grid;
  place-items: center;
  width: var(--rms-touch);
  min-height: var(--rms-touch);
  border-radius: 8px;
  border: 1px solid var(--rms-border);
  color: inherit;
}

.search {
  flex: 1;
  min-height: var(--rms-touch);
  font-size: 1.05rem;
}

.cats {
  display: flex;
  gap: 6px;
  overflow-x: auto;
  padding-bottom: 6px;
}

.cat {
  flex: 0 0 auto;
  min-height: var(--rms-touch);
  padding: 0 16px;
  border-radius: 999px;
  border: 1px solid var(--rms-border);
  background: #f3f6f8;
  font: inherit;
  font-weight: 600;
  cursor: pointer;
}

.cat.on {
  background: var(--rms-primary);
  border-color: var(--rms-primary);
  color: #fff;
}

.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(130px, 1fr));
  grid-auto-rows: 88px;
  gap: 8px;
  overflow-y: auto;
  padding: 4px 2px;
  flex: 1;
  min-height: 0;
  align-content: start;
}

.grid.off {
  opacity: 0.5;
}

.tile {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  text-align: left;
  padding: 8px 10px;
  border: 1px solid var(--rms-border);
  border-radius: 10px;
  background: #fff;
  font: inherit;
  cursor: pointer;
  min-height: var(--rms-touch);
}

.tile:active:not(:disabled) {
  background: var(--rms-primary-soft);
}

.tile.unavailable {
  background: #eef1f4;
  color: var(--rms-muted);
  cursor: not-allowed;
}

.tname {
  font-weight: 700;
  line-height: 1.15;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.tcode {
  font-size: 0.72rem;
  color: var(--rms-muted);
}

.tprice,
.tstate {
  font-size: 0.85rem;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.tstate {
  color: var(--rms-danger);
}

.pad {
  padding: 12px;
}

.head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 8px;
}

.token-big {
  display: inline-block;
  margin-left: 8px;
  padding: 0 10px;
  border-radius: 8px;
  background: var(--rms-primary);
  color: #fff;
  font-size: 1.35rem;
  font-weight: 800;
}

.title h1 {
  font-size: 1.1rem;
  margin: 0;
}

.chips {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.info {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin: 4px 0 8px;
  color: var(--rms-muted);
}

.plist {
  display: flex;
  gap: 6px;
  margin-bottom: 8px;
}

.pl {
  flex: 1;
  min-height: var(--rms-touch);
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  font: inherit;
  font-weight: 600;
  cursor: pointer;
}

.pl.on {
  background: var(--rms-primary-soft);
  border-color: var(--rms-primary);
  color: var(--rms-primary);
}

.pl:disabled:not(.on) {
  opacity: 0.55;
  cursor: not-allowed;
}

.banner {
  margin-bottom: 8px;
}
</style>

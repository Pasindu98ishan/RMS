<script setup lang="ts">
/**
 * One order in a /pos list: big number and type, who it is for, status as text, total, how long
 * ago it was opened, line count, and marks for held / credit / sent to the kitchen. The whole card
 * is the button (48 px+ touch target). Amounts are the server's.
 */
import { computed } from 'vue'
import type { OrderSummary } from '@/api/types'
import { formatMoney } from '@/utils/money'
import { formatAgo, formatDateTime } from '@/utils/time'
import { hasBeenSent } from './orderFilters'
import { orderTypeLabel, orderWho, statusChipClass, statusLabel, typeIcon } from './orderUi'

const props = defineProps<{
  order: OrderSummary
  now: Date
  /** `pos-order-row` for the open list, `pos-held` for the held list (existing QA test ids), `pos-ready` for the Ready list. */
  prefix: 'pos-order-row' | 'pos-held' | 'pos-ready'
  /** The short row of the /pos side list: number, who, type, status, total. No age, lines or marks. */
  compact?: boolean
}>()
const emit = defineEmits<{ open: [id: string] }>()

const no = computed(() => props.order.orderNo)
const sent = computed(() => hasBeenSent(props.order))
/** Takeaway token shown large (CR-1); the rest of "who" after it. */
const whoRest = computed(() => {
  if (!props.order.tokenNo) return orderWho(props.order)
  // eslint-disable-next-line @typescript-eslint/no-unused-vars
  const { tokenNo, ...rest } = props.order
  const w = orderWho(rest)
  return w === 'No name' ? '' : w
})
/** Inner ids: the Ready list has its own, so an order shown in both lists stays unambiguous. */
const inner = computed(() => (props.prefix === 'pos-ready' ? 'pos-ready' : 'pos-order-row'))
/** Not `pos-held-…` for held rows: QA selects the held rows by that prefix. */
const statusId = computed(() => (props.prefix === 'pos-held' ? 'held-order-status' : `${inner.value}-status`))
</script>

<template>
  <button
    type="button"
    class="card"
    :class="{ held: order.held, credit: order.orderType === 'CREDIT', compact }"
    :data-testid="`${prefix}-${no}`"
    @click="emit('open', order.id)"
  >
    <span class="no">
      <i :class="typeIcon(order.orderType)" aria-hidden="true" />
      <strong>#{{ no }}</strong>
    </span>
    <span class="body">
      <span class="who" :data-testid="`${inner}-who-${no}`"
        ><strong v-if="order.tokenNo" class="token" :data-testid="`${inner}-token-${no}`"
          >Token {{ order.tokenNo }}</strong
        >{{ order.tokenNo && whoRest ? ' ' : '' }}{{ whoRest }}</span
      >
      <span class="meta">
        {{ orderTypeLabel(order) }}
        <template v-if="!compact">
          <span aria-hidden="true">&middot;</span>
          <span :title="formatDateTime(order.createdAt)" :data-testid="`pos-order-row-age-${no}`"
            >opened {{ formatAgo(order.createdAt, now) }}</span
          >
          <span aria-hidden="true">&middot;</span>
          <span :data-testid="`pos-order-row-lines-${no}`"
            >{{ order.lineCount }} {{ order.lineCount === 1 ? 'line' : 'lines' }}</span
          >
        </template>
      </span>
      <span v-if="!compact && (order.held || order.orderType === 'CREDIT' || sent)" class="marks">
        <span v-if="order.held" class="chip chip-warn" :data-testid="`pos-order-row-held-${no}`">
          <i class="pi pi-pause" aria-hidden="true" /> On hold
        </span>
        <span
          v-if="order.orderType === 'CREDIT'"
          class="chip chip-info"
          :data-testid="`pos-order-row-credit-${no}`"
        >
          <i class="pi pi-id-card" aria-hidden="true" /> Credit
        </span>
        <span v-if="sent" class="chip chip-muted" :data-testid="`pos-order-row-sent-${no}`">
          <i class="pi pi-send" aria-hidden="true" /> Sent to kitchen
        </span>
      </span>
    </span>
    <span class="right">
      <span
        v-if="order.kitchenReady"
        class="chip chip-ok"
        :data-testid="`${inner}-ready-${no}`"
        title="All kitchens have finished this order"
        ><i class="pi pi-bell" aria-hidden="true" /> Food ready</span
      >
      <span class="chip" :class="statusChipClass(order.status)" :data-testid="`${statusId}-${no}`">{{
        statusLabel(order.status)
      }}</span>
      <strong class="total" :data-testid="`${inner}-total-${no}`">{{ formatMoney(order.total) }}</strong>
    </span>
  </button>
</template>

<style scoped>
.token {
  font-size: 1.15rem;
  font-weight: 800;
}

.card {
  flex-shrink: 0;
  width: 100%;
  min-height: 72px;
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  gap: 10px;
  align-items: center;
  text-align: left;
  padding: 8px 12px;
  border: 1px solid var(--rms-border);
  border-radius: 10px;
  background: #fff;
  font: inherit;
  color: inherit;
  cursor: pointer;
}

.card:hover,
.card:focus-visible {
  background: var(--rms-primary-soft);
  border-color: var(--rms-primary);
  outline: none;
}

.card.compact {
  min-height: 56px;
  padding: 6px 10px;
}

.card.held {
  border-left: 5px solid #d89a1c;
}

.card.credit {
  border-left: 5px solid var(--rms-info);
}

.no {
  display: flex;
  flex-direction: column;
  align-items: center;
  min-width: 52px;
  gap: 2px;
  color: var(--rms-muted);
}

.no strong {
  font-size: 1.3rem;
  line-height: 1;
  color: var(--rms-text);
}

.body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.who {
  font-weight: 700;
  font-size: 1rem;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.meta {
  font-size: 0.82rem;
  color: var(--rms-muted);
  display: flex;
  flex-wrap: wrap;
  gap: 0 6px;
}

.marks {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 2px;
}

.right {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4px;
}

.total {
  font-variant-numeric: tabular-nums;
  font-size: 0.95rem;
  white-space: nowrap;
}
</style>

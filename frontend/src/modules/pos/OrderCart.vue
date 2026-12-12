<script setup lang="ts">
/**
 * The order's lines and totals. Every amount is the server's value (never computed here). Pending
 * lines can be changed when `editable`; sent lines are read-only (cancel after KOT is M1.4). Counter
 * items (CR-3) are marked "From counter": no kitchen makes them, the cashier hands them over.
 */
import { computed } from 'vue'
import Button from 'primevue/button'
import type { LineStatus, Order, OrderLine } from '@/api/types'
import { formatMoney } from '@/utils/money'

const props = defineProps<{
  order: Order
  /** EDIT_LINES is allowed. */
  editable: boolean
  /** The user may remove a pending line (LINE_CANCEL_BEFORE_KOT). */
  canRemove: boolean
  busy?: boolean
}>()
const emit = defineEmits<{
  inc: [line: OrderLine]
  dec: [line: OrderLine]
  edit: [line: OrderLine]
  remove: [line: OrderLine]
}>()

const LINE_STATUS: Record<LineStatus, { label: string; cls: string }> = {
  PENDING: { label: 'Not sent', cls: 'chip-muted' },
  SENT: { label: 'Sent', cls: 'chip-warn' },
  CANCELLED: { label: 'Cancelled', cls: 'chip-danger' },
}

const zero = (m: string) => m === '0.00'
const showTax = computed(() => !zero(props.order.taxTotal) || !zero(props.order.taxRate))
</script>

<template>
  <div class="cart" data-testid="order-cart">
    <p v-if="!order.lines.length" class="empty muted" data-testid="cart-empty">
      No items yet. Tap an item on the left to add it.
    </p>
    <ul class="lines">
      <li
        v-for="l in order.lines"
        :key="l.id"
        class="line"
        :class="{ cancelled: l.status === 'CANCELLED' }"
        :data-testid="`cart-line-${l.lineNo}`"
      >
        <div class="main">
          <div class="name">
            <strong>{{ l.name }}</strong>
            <span v-if="l.custom" class="chip chip-info">Custom</span>
            <span
              v-if="l.counterItem"
              class="chip chip-ok"
              title="No kitchen: hand it over from the counter"
              :data-testid="`cart-line-counter-${l.lineNo}`"
              >From counter</span
            >
            <span
              class="chip"
              :class="LINE_STATUS[l.status].cls"
              :data-testid="`cart-line-status-${l.lineNo}`"
              >{{ LINE_STATUS[l.status].label }}</span
            >
          </div>
          <div v-if="l.modifiers.length" class="small muted" :data-testid="`line-mods-${l.lineNo}`">
            {{ l.modifiers.map((m) => m.name).join(', ') }}
          </div>
          <div v-if="l.note" class="small note" :data-testid="`line-note-${l.lineNo}`">
            Note: {{ l.note }}
          </div>
        </div>
        <div class="qty">
          <template v-if="editable && l.status === 'PENDING'">
            <Button
              icon="pi pi-minus"
              aria-label="One less"
              outlined
              :disabled="busy || l.qty <= 1"
              :data-testid="`line-dec-${l.lineNo}`"
              @click="emit('dec', l)"
            />
            <span class="n" :data-testid="`line-qty-${l.lineNo}`">{{ l.qty }}</span>
            <Button
              icon="pi pi-plus"
              aria-label="One more"
              outlined
              :disabled="busy || l.qty >= 99"
              :data-testid="`line-inc-${l.lineNo}`"
              @click="emit('inc', l)"
            />
          </template>
          <span v-else class="n" :data-testid="`line-qty-${l.lineNo}`">{{ l.qty }}</span>
        </div>
        <div class="amount" :data-testid="`line-amount-${l.lineNo}`">{{ formatMoney(l.lineAmount) }}</div>
        <div v-if="editable && l.status === 'PENDING'" class="tools">
          <Button
            icon="pi pi-pencil"
            aria-label="Edit line"
            text
            :disabled="busy"
            :data-testid="`line-edit-${l.lineNo}`"
            @click="emit('edit', l)"
          />
          <Button
            v-if="canRemove"
            icon="pi pi-trash"
            aria-label="Remove line"
            text
            severity="danger"
            :disabled="busy"
            :data-testid="`line-remove-${l.lineNo}`"
            @click="emit('remove', l)"
          />
        </div>
      </li>
    </ul>

    <dl class="totals" data-testid="order-totals">
      <div>
        <dt>Subtotal</dt>
        <dd data-testid="cart-subtotal">{{ formatMoney(order.subtotal) }}</dd>
      </div>
      <div v-if="!zero(order.serviceCharge) || !zero(order.serviceChargeRate)">
        <dt>Service charge ({{ order.serviceChargeRate }}%)</dt>
        <dd data-testid="cart-service-charge">{{ formatMoney(order.serviceCharge) }}</dd>
      </div>
      <div v-if="order.delivery">
        <dt>Delivery fee ({{ order.delivery.deliveryAreaName }})</dt>
        <dd data-testid="cart-delivery-fee">{{ formatMoney(order.delivery.deliveryFee) }}</dd>
      </div>
      <div v-if="!zero(order.discountTotal)">
        <dt>Discount</dt>
        <dd data-testid="cart-discount">-{{ formatMoney(order.discountTotal) }}</dd>
      </div>
      <div v-if="showTax">
        <dt>Tax ({{ order.taxRate }}%)</dt>
        <dd data-testid="cart-tax">{{ formatMoney(order.taxTotal) }}</dd>
      </div>
      <div class="grand">
        <dt>Total</dt>
        <dd data-testid="cart-total">{{ formatMoney(order.total) }}</dd>
      </div>
    </dl>
  </div>
</template>

<style scoped>
.cart {
  display: flex;
  flex-direction: column;
  min-height: 0;
  flex: 1;
}

.empty {
  padding: 24px 8px;
  text-align: center;
}

.lines {
  list-style: none;
  margin: 0;
  padding: 0;
  overflow-y: auto;
  flex: 1;
  min-height: 0;
}

.line {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto auto auto;
  gap: 8px;
  align-items: center;
  padding: 8px 4px;
  border-bottom: 1px solid var(--rms-border);
}

.line.cancelled {
  opacity: 0.55;
  text-decoration: line-through;
}

.name {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.note {
  color: #7c3a06;
}

.qty {
  display: flex;
  align-items: center;
  gap: 6px;
}

.n {
  min-width: 2ch;
  text-align: center;
  font-weight: 800;
  font-size: 1.1rem;
}

.amount {
  min-width: 90px;
  text-align: right;
  font-variant-numeric: tabular-nums;
  font-weight: 600;
}

.tools {
  display: flex;
}

.totals {
  margin: 8px 0 0;
  padding: 8px 4px 0;
  border-top: 2px solid var(--rms-border);
}

.totals > div {
  display: flex;
  justify-content: space-between;
  padding: 2px 0;
}

.totals dd {
  margin: 0;
  font-variant-numeric: tabular-nums;
}

.grand {
  font-size: 1.25rem;
  font-weight: 800;
  padding-top: 6px !important;
}
</style>

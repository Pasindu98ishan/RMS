<script setup lang="ts">
/** Move, merge and split for a dine-in order (P1-DIN-05). Needs ORDER_TABLE_OPS; the server decides. */
import { computed, ref, watch } from 'vue'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import InputNumber from 'primevue/inputnumber'
import FormField from '@/components/FormField.vue'
import { floorApi } from '@/api/floor'
import { ordersApi } from '@/api/orders'
import type { FloorLayout, Order, TableStatusEntry } from '@/api/types'
import { formatMoney } from '@/utils/money'

export type TableOp = 'MOVE' | 'MERGE' | 'SPLIT'
export type TableOpResult =
  | { op: 'MOVE'; tableId: string }
  | { op: 'MERGE'; targetOrderId: string }
  | { op: 'SPLIT'; lineIds: string[]; tableId: string; guests: number }

const props = defineProps<{
  visible: boolean
  op: TableOp
  order: Order
  busy?: boolean
  error?: string | null
}>()
const emit = defineEmits<{
  'update:visible': [value: boolean]
  confirm: [value: TableOpResult]
}>()

const layout = ref<FloorLayout | null>(null)
const statuses = ref<TableStatusEntry[]>([])
const loadError = ref<string | null>(null)
const tableId = ref<string | null>(null)
const targetId = ref<string | null>(null)
const lineIds = ref<string[]>([])
const guests = ref<number | null>(1)
const touched = ref(false)

watch(
  () => [props.visible, props.op] as const,
  async ([open]) => {
    if (!open) return
    tableId.value = null
    targetId.value = null
    lineIds.value = []
    guests.value = 1
    touched.value = false
    loadError.value = null
    try {
      const [l, s] = await Promise.all([floorApi.layout(), ordersApi.tableStatuses()])
      layout.value = l
      statuses.value = s
    } catch (e) {
      loadError.value = e instanceof Error ? e.message : 'Could not load the tables.'
    }
  },
  { immediate: true },
)

const sectionOf = computed(() => new Map((layout.value?.tables ?? []).map((t) => [t.id, t.section])))
const freeTables = computed(() =>
  statuses.value
    .filter((s) => s.status === 'FREE')
    .map((s) => ({ id: s.tableId, number: s.tableNumber, section: sectionOf.value.get(s.tableId) ?? '' })),
)
/** A split may stay on this order's own table or go to a free one. */
const splitTables = computed(() => {
  const own = props.order.dineIn
  return own
    ? [{ id: own.tableId, number: own.tableNumber, section: 'this table' }, ...freeTables.value]
    : freeTables.value
})
const mergeTargets = computed(() =>
  statuses.value.flatMap((s) =>
    s.orders.filter((o) => o.orderId !== props.order.id).map((o) => ({ ...o, tableNumber: s.tableNumber })),
  ),
)
const liveLines = computed(() => props.order.lines.filter((l) => l.status !== 'CANCELLED'))

const errors = computed(() => {
  const e: Record<string, string> = {}
  if (!touched.value) return e
  if (props.op === 'MOVE' && !tableId.value) e.tableId = 'Choose the new table.'
  if (props.op === 'MERGE' && !targetId.value) e.target = 'Choose the order to merge into.'
  if (props.op === 'SPLIT') {
    if (!lineIds.value.length) e.lines = 'Choose the lines to move.'
    else if (lineIds.value.length >= liveLines.value.length)
      e.lines = 'At least one line must stay on this order.'
    if (!tableId.value) e.tableId = 'Choose a table for the new order.'
    if (!guests.value || guests.value < 1) e.guests = 'Enter the guests for the new order.'
  }
  return e
})

function toggleLine(id: string) {
  lineIds.value = lineIds.value.includes(id) ? lineIds.value.filter((x) => x !== id) : [...lineIds.value, id]
}

function submit() {
  touched.value = true
  if (Object.keys(errors.value).length || props.busy) return
  if (props.op === 'MOVE') emit('confirm', { op: 'MOVE', tableId: tableId.value as string })
  else if (props.op === 'MERGE') emit('confirm', { op: 'MERGE', targetOrderId: targetId.value as string })
  else
    emit('confirm', {
      op: 'SPLIT',
      lineIds: lineIds.value,
      tableId: tableId.value as string,
      guests: guests.value as number,
    })
}

const title = computed(
  () =>
    ({ MOVE: 'Move to another table', MERGE: 'Merge into another order', SPLIT: 'Split order' })[props.op],
)
</script>

<template>
  <Dialog
    :visible="visible"
    modal
    :header="title"
    :draggable="false"
    :closable="!busy"
    :style="{ width: 'min(520px, calc(100vw - 24px))' }"
    :data-testid="`table-op-dialog-${op.toLowerCase()}`"
    @update:visible="(v: boolean) => emit('update:visible', v)"
  >
    <form class="form" novalidate @submit.prevent="submit">
      <p v-if="loadError" class="field-error" role="alert">{{ loadError }}</p>

      <FormField v-if="op === 'MERGE'" label="Merge into" name="target" :error="errors.target">
        <p v-if="!mergeTargets.length" class="muted" data-testid="merge-none">
          No other open dine-in orders.
        </p>
        <div class="choices">
          <button
            v-for="o in mergeTargets"
            :key="o.orderId"
            type="button"
            class="choice"
            :class="{ on: targetId === o.orderId }"
            :aria-pressed="targetId === o.orderId"
            :data-testid="`merge-target-${o.orderNo}`"
            @click="targetId = o.orderId"
          >
            <strong>Table {{ o.tableNumber }}</strong>
            <span>#{{ o.orderNo }} - {{ formatMoney(o.total) }}</span>
          </button>
        </div>
      </FormField>

      <template v-if="op === 'SPLIT'">
        <FormField label="Lines to move" name="lines" :error="errors.lines">
          <ul class="lines">
            <li v-for="l in liveLines" :key="l.id">
              <label class="line" :data-testid="`split-line-${l.lineNo}`">
                <input
                  type="checkbox"
                  :checked="lineIds.includes(l.id)"
                  :data-testid="`split-check-${l.lineNo}`"
                  @change="toggleLine(l.id)"
                />
                <span>{{ l.qty }} x {{ l.name }}</span>
                <span class="amt">{{ formatMoney(l.lineAmount) }}</span>
              </label>
            </li>
          </ul>
        </FormField>
      </template>

      <FormField
        v-if="op === 'MOVE' || op === 'SPLIT'"
        :label="op === 'MOVE' ? 'New table' : 'Table for the new order'"
        for="to-table"
        name="tableId"
        :error="errors.tableId"
      >
        <select id="to-table" v-model="tableId" class="native-select" data-testid="table-op-table">
          <option :value="null" disabled>Choose a table</option>
          <option v-for="t in op === 'MOVE' ? freeTables : splitTables" :key="t.id" :value="t.id">
            Table {{ t.number }}{{ t.section ? ` (${t.section})` : '' }}
          </option>
        </select>
      </FormField>

      <FormField
        v-if="op === 'SPLIT'"
        label="Guests on the new order"
        for="to-guests"
        name="guests"
        :error="errors.guests"
      >
        <InputNumber
          v-model="guests"
          input-id="to-guests"
          :min="1"
          :max="99"
          show-buttons
          button-layout="horizontal"
          :pt="{ pcInputText: { root: { 'data-testid': 'split-guests' } } }"
        />
      </FormField>

      <p v-if="error" class="field-error" role="alert" data-testid="table-op-error">{{ error }}</p>
      <div class="actions">
        <Button
          type="button"
          label="Cancel"
          text
          severity="secondary"
          :disabled="busy"
          data-testid="table-op-cancel"
          @click="emit('update:visible', false)"
        />
        <Button
          type="submit"
          :label="op === 'MOVE' ? 'Move' : op === 'MERGE' ? 'Merge' : 'Split'"
          icon="pi pi-check"
          :loading="busy"
          :disabled="busy"
          data-testid="table-op-confirm"
        />
      </div>
    </form>
  </Dialog>
</template>

<style scoped>
.form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.native-select {
  min-height: var(--rms-touch);
}

.choices {
  display: grid;
  gap: 6px;
}

.choice {
  min-height: var(--rms-touch);
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 6px 12px;
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  font: inherit;
  cursor: pointer;
}

.choice.on {
  border-color: var(--rms-primary);
  background: var(--rms-primary-soft);
}

.lines {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 4px;
}

.line {
  min-height: var(--rms-touch);
  display: grid;
  grid-template-columns: 28px 1fr auto;
  gap: 8px;
  align-items: center;
  padding: 0 10px;
  border: 1px solid var(--rms-border);
  border-radius: 8px;
}

.line input {
  width: 22px;
  height: 22px;
}

.amt {
  font-variant-numeric: tabular-nums;
}

.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>

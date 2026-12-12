<script setup lang="ts">
/**
 * Read-only floor plan for the POS: tables placed from the M1.1 positions (1000 x 700 grid, scaled
 * with the container) and coloured by live status. The colour is never the only signal: each table
 * shows a text label too (FREE grey, OCCUPIED amber, BILL_PRINTED blue).
 */
import { computed } from 'vue'
import { gridToPercent } from '@/modules/admin/floor/floorMath'
import type { FloorLayout, TableStatus, TableStatusEntry } from '@/api/types'
import { formatMoney } from '@/utils/money'
import { TABLE_STATUS_LABEL } from './orderUi'

const props = defineProps<{
  layout: FloorLayout | null
  statuses: TableStatusEntry[]
  /** Phones and small tablets: a grid of table cards instead of the scaled plan. */
  compact?: boolean
}>()
const emit = defineEmits<{ select: [tableId: string] }>()

const byTable = computed(() => new Map(props.statuses.map((s) => [s.tableId, s])))

const naturalOrder = (a: string, b: string) => a.localeCompare(b, undefined, { numeric: true })

const tables = computed(() =>
  [...(props.layout?.tables ?? [])]
    .sort((a, b) => (props.compact ? naturalOrder(a.number, b.number) : 0))
    .map((t) => {
      const s = byTable.value.get(t.id)
      const status: TableStatus = s?.status ?? 'FREE'
      const orders = s?.orders ?? []
      return {
        ...t,
        status,
        label: TABLE_STATUS_LABEL[status],
        first: orders[0] ?? null,
        count: orders.length,
        pos: gridToPercent(t),
      }
    }),
)
</script>

<template>
  <div class="plan" :class="{ compact }" data-testid="pos-floor" role="group" aria-label="Floor plan">
    <button
      v-for="t in tables"
      :key="t.id"
      type="button"
      class="tbl"
      :class="`st-${t.status.toLowerCase()}`"
      :style="compact ? undefined : { left: t.pos.left, top: t.pos.top }"
      :data-testid="`pos-table-${t.number}`"
      :data-status="t.status"
      :aria-label="`Table ${t.number}, ${t.label}`"
      :title="`Table ${t.number}`"
      @click="emit('select', t.id)"
    >
      <span class="num" :class="{ long: t.number.length > 4 }">{{ t.number }}</span>
      <span class="lbl" :data-testid="`pos-table-status-${t.number}`">{{ t.label }}</span>
      <span v-if="t.first" class="meta">
        {{ t.count > 1 ? `${t.count} orders` : `#${t.first.orderNo}` }}
      </span>
      <span v-else class="meta">{{ t.seats }} seats</span>
      <span v-if="t.first && t.count === 1" class="sr-only">{{ formatMoney(t.first.total) }}</span>
    </button>
    <p v-if="layout && !layout.tables.length" class="empty">No tables on the floor plan yet.</p>
  </div>
</template>

<style scoped>
.plan {
  position: relative;
  width: min(100%, calc((100vh - 150px - var(--pos-alerts-h, 0px)) * 1000 / 700));
  aspect-ratio: 1000 / 700;
  background:
    linear-gradient(#e5eaee 1px, transparent 1px) 0 0 / 10% 10%,
    linear-gradient(90deg, #e5eaee 1px, transparent 1px) 0 0 / 10% 10%,
    #fafbfc;
  border: 1px solid var(--rms-border);
  border-radius: 12px;
  overflow: hidden;
}

/* Compact: a wrapping grid of cards, scrolls with its panel. */
.plan.compact {
  width: 100%;
  aspect-ratio: auto;
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(104px, 1fr));
  gap: 8px;
  padding: 8px;
  background: #fafbfc;
  overflow: visible;
}

.plan.compact .tbl {
  position: static;
  transform: none;
  width: auto;
  min-height: 84px;
}

.tbl {
  overflow: hidden;
  position: absolute;
  transform: translate(-50%, -50%);
  width: max(8%, 76px);
  min-height: 64px;
  padding: 4px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 1px;
  border-radius: 12px;
  border: 2px solid;
  font: inherit;
  cursor: pointer;
  line-height: 1.15;
}

.num {
  max-width: 100%;
  font-size: 1.25rem;
  font-weight: 800;
  /* Long numbers (up to 10 characters) are cut with an ellipsis; the full number is in the title and aria-label. */
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.num.long {
  font-size: 0.95rem;
}

.lbl {
  max-width: 100%;
  text-align: center;
  overflow-wrap: anywhere;
  font-size: 0.72rem;
  font-weight: 700;
  text-transform: uppercase;
  letter-spacing: 0.02em;
}

.meta {
  font-size: 0.72rem;
}

.st-free {
  background: #eceff2;
  border-color: #b7c0c8;
  color: #3b4650;
}

.st-occupied {
  background: #fde7b8;
  border-color: #d89a1c;
  color: #6b4200;
}

.st-bill_printed {
  background: #cfe0ff;
  border-color: #3b6fe0;
  color: #12307f;
}

.tbl:focus-visible {
  outline: 3px solid var(--rms-primary);
  outline-offset: 2px;
}

.empty {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  color: var(--rms-muted);
  margin: 0;
}
</style>

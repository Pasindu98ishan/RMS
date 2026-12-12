<script setup lang="ts">
/**
 * The open or held orders of /pos: search, type and status chips with counts, sort, then the cards.
 * It fills the height it is given: the filter bar stays put and the cards scroll below it.
 */
import { computed } from 'vue'
import InputText from 'primevue/inputtext'
import type { OrderSummary } from '@/api/types'
import OrderCard from './OrderCard.vue'
import {
  applyFilters,
  isFiltered,
  newFilterState,
  sortOrders,
  STATUS_GROUPS,
  TYPE_FILTERS,
  type OrderFilterState,
} from './orderFilters'

const props = defineProps<{
  orders: OrderSummary[]
  kind: 'open' | 'held'
  now: Date
  loaded: boolean
}>()
const emit = defineEmits<{ open: [id: string] }>()
const filters = defineModel<OrderFilterState>('filters', { required: true })

const prefix = computed(() => (props.kind === 'open' ? 'pos-order-row' : 'pos-held'))

const shown = computed(() => sortOrders(applyFilters(props.orders, filters.value), filters.value.sort))

/** Each chip group counts what the other filters leave, so the numbers match what a tap shows. */
const typeCounts = computed(() => {
  const base = applyFilters(props.orders, filters.value, 'type')
  const n = (type: string) => (type === 'ALL' ? base.length : base.filter((o) => o.orderType === type).length)
  return Object.fromEntries(TYPE_FILTERS.map((t) => [t.key, n(t.key)]))
})

const statusChips = computed(() => {
  const base = applyFilters(props.orders, filters.value, 'status')
  return STATUS_GROUPS.map((g) => ({
    ...g,
    count: base.filter((o) => g.statuses.includes(o.status)).length,
  })).filter((g) => g.count > 0 || filters.value.status === g.key)
})
const allCount = computed(() => applyFilters(props.orders, filters.value, 'status').length)

const set = (patch: Partial<OrderFilterState>) => (filters.value = { ...filters.value, ...patch })
const clear = () => (filters.value = { ...newFilterState(), sort: filters.value.sort })
const toggleSort = () => set({ sort: filters.value.sort === 'newest' ? 'oldest' : 'newest' })
</script>

<template>
  <section class="olist" :data-testid="kind === 'open' ? 'open-orders' : 'held-orders'">
    <h2 class="sr-only">{{ kind === 'open' ? 'Open orders' : 'Held orders' }}</h2>
    <div class="tools">
      <div class="searchrow">
        <InputText
          :model-value="filters.query"
          type="search"
          class="search"
          placeholder="Order no, table or customer"
          aria-label="Search orders"
          autocomplete="off"
          data-testid="orders-search"
          @update:model-value="(v: string | undefined) => set({ query: v ?? '' })"
        />
        <button
          type="button"
          class="sort"
          :aria-label="
            filters.sort === 'newest'
              ? 'Newest first, switch to oldest first'
              : 'Oldest first, switch to newest first'
          "
          data-testid="orders-sort"
          @click="toggleSort"
        >
          <i
            :class="filters.sort === 'newest' ? 'pi pi-sort-amount-down' : 'pi pi-sort-amount-up'"
            aria-hidden="true"
          />
          <span>{{ filters.sort === 'newest' ? 'Newest' : 'Oldest' }}</span>
        </button>
      </div>
      <div class="chips" role="group" aria-label="Order type">
        <button
          v-for="t in TYPE_FILTERS"
          :key="t.key"
          type="button"
          class="fchip"
          :class="{ on: filters.type === t.key }"
          :aria-pressed="filters.type === t.key"
          :data-testid="`orders-filter-type-${t.key}`"
          @click="set({ type: t.key })"
        >
          {{ t.label }}
          <span class="n" :data-testid="`orders-filter-type-count-${t.key}`">{{ typeCounts[t.key] }}</span>
        </button>
      </div>
      <div
        v-if="kind === 'open' && statusChips.length > 1"
        class="chips"
        role="group"
        aria-label="Order status"
      >
        <button
          type="button"
          class="fchip"
          :class="{ on: filters.status === 'all' }"
          :aria-pressed="filters.status === 'all'"
          data-testid="orders-filter-status-all"
          @click="set({ status: 'all' })"
        >
          Any status <span class="n">{{ allCount }}</span>
        </button>
        <button
          v-for="g in statusChips"
          :key="g.key"
          type="button"
          class="fchip"
          :class="{ on: filters.status === g.key }"
          :aria-pressed="filters.status === g.key"
          :data-testid="`orders-filter-status-${g.key}`"
          @click="set({ status: g.key })"
        >
          {{ g.label }} <span class="n">{{ g.count }}</span>
        </button>
      </div>
    </div>

    <div class="scroll">
      <OrderCard
        v-for="o in shown"
        :key="o.id"
        :order="o"
        :now="now"
        :prefix="prefix"
        @open="(id) => emit('open', id)"
      />
      <p
        v-if="loaded && !orders.length"
        class="empty"
        :data-testid="kind === 'open' ? 'open-empty' : 'held-empty'"
      >
        <i :class="kind === 'open' ? 'pi pi-inbox' : 'pi pi-pause'" aria-hidden="true" />
        {{ kind === 'open' ? 'No open orders - tap a table to start.' : 'No held orders.' }}
      </p>
      <p v-else-if="loaded && !shown.length" class="empty" data-testid="orders-no-match">
        <i class="pi pi-search" aria-hidden="true" />
        No orders match.
        <button
          v-if="isFiltered(filters)"
          type="button"
          class="linkbtn"
          data-testid="orders-clear-filters"
          @click="clear"
        >
          Clear filters
        </button>
      </p>
    </div>
  </section>
</template>

<style scoped>
.olist {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-height: 0;
  height: 100%;
}

.tools {
  display: flex;
  flex-direction: column;
  gap: 6px;
  flex: 0 0 auto;
}

.searchrow {
  display: flex;
  gap: 6px;
}

.search {
  flex: 1;
  min-width: 0;
  min-height: var(--rms-touch);
}

.sort {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: var(--rms-touch);
  padding: 0 12px;
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  font: inherit;
  font-weight: 600;
  cursor: pointer;
}

.chips {
  display: flex;
  gap: 6px;
  overflow-x: auto;
  padding-bottom: 2px;
  scrollbar-width: thin;
}

.fchip {
  flex: 0 0 auto;
  min-height: 40px;
  padding: 0 12px;
  border: 1px solid var(--rms-border);
  border-radius: 999px;
  background: #f3f6f8;
  font: inherit;
  font-size: 0.9rem;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.fchip.on {
  background: var(--rms-primary);
  border-color: var(--rms-primary);
  color: #fff;
}

.n {
  margin-left: 2px;
  padding: 0 6px;
  border-radius: 999px;
  background: rgba(0, 0, 0, 0.08);
  font-size: 0.78rem;
}

.fchip.on .n {
  background: rgba(255, 255, 255, 0.25);
}

.scroll {
  flex: 1 1 0;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-right: 2px;
}

.empty {
  margin: auto;
  padding: 24px 12px;
  text-align: center;
  color: var(--rms-muted);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.empty i {
  font-size: 1.8rem;
}

.linkbtn {
  min-height: var(--rms-touch);
  padding: 0 16px;
  border: 1px solid var(--rms-primary);
  border-radius: 8px;
  background: #fff;
  color: var(--rms-primary);
  font: inherit;
  font-weight: 600;
  cursor: pointer;
}
</style>

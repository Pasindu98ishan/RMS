<script setup lang="ts">
/**
 * The order's kitchen tickets on the order screen (P1-KDS-04): station, KOT number, status from the
 * kitchen (server), RESENT mark, and "Resend" per ticket (a copy goes to the same station's screen).
 */
import { computed, ref } from 'vue'
import ConfirmDialog from '@/components/ConfirmDialog.vue'
import { kitchenApi } from '@/api/kitchen'
import { errorMessage } from '@/api/errors'
import type { Kot, KotStatus, Order } from '@/api/types'
import { formatClock } from '@/utils/time'

const props = defineProps<{ order: Order; canResend: boolean }>()
const emit = defineEmits<{ resent: [kotNo: number] }>()

const KOT_STATUS: Record<KotStatus, { label: string; cls: string }> = {
  NEW: { label: 'New', cls: 'chip-muted' },
  PREPARING: { label: 'Preparing', cls: 'chip-warn' },
  READY: { label: 'Ready', cls: 'chip-ok' },
  HANDED_OVER: { label: 'Handed over', cls: 'chip-info' },
  CANCELLED: { label: 'Cancelled', cls: 'chip-danger' },
}

/** Newest first: the latest send is what the cashier asks about. */
const kots = computed(() => [...props.order.kots].sort((a, b) => b.kotNo - a.kotNo))

const target = ref<Kot | null>(null)
const busy = ref(false)
const error = ref<string | null>(null)

function ask(k: Kot) {
  error.value = null
  target.value = k
}

async function resend() {
  const k = target.value
  if (!k || busy.value) return
  busy.value = true
  error.value = null
  try {
    const copy = await kitchenApi.resend(k.id)
    target.value = null
    emit('resent', copy.kotNo)
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section v-if="kots.length" class="kots" aria-label="Kitchen tickets" data-testid="order-kots">
    <div
      v-for="k in kots"
      :key="k.id"
      class="kot"
      :data-testid="`order-kot-${k.kotNo}`"
      :data-status="k.status"
    >
      <span class="st">{{ k.kitchenStationName }}</span>
      <span class="no">KOT {{ k.kotNo }}</span>
      <span class="muted small">{{ formatClock(new Date(k.sentAt)) }}</span>
      <span v-if="k.resent" class="chip chip-info" :data-testid="`order-kot-resent-${k.kotNo}`">Resent</span>
      <span class="chip" :class="KOT_STATUS[k.status].cls" :data-testid="`order-kot-status-${k.kotNo}`">{{
        KOT_STATUS[k.status].label
      }}</span>
      <button
        v-if="canResend && k.status !== 'CANCELLED'"
        type="button"
        class="resend"
        :data-testid="`order-kot-resend-${k.kotNo}`"
        @click="ask(k)"
      >
        <i class="pi pi-replay" aria-hidden="true" /> Resend
      </button>
    </div>

    <ConfirmDialog
      :visible="target !== null"
      :title="`Resend KOT ${target?.kotNo ?? ''} to the kitchen?`"
      :message="
        target
          ? `A copy marked RESENT appears on the ${target.kitchenStationName} screen. Use this when the kitchen lost or missed the ticket.`
          : ''
      "
      confirm-label="Resend to kitchen"
      :busy="busy"
      :error="error"
      @update:visible="(v: boolean) => !v && (target = null)"
      @confirm="resend"
    />
  </section>
</template>

<style scoped>
.kots {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-height: 150px;
  overflow-y: auto;
  margin-bottom: 8px;
  padding: 4px 0;
  border-top: 1px solid var(--rms-border);
  border-bottom: 1px solid var(--rms-border);
}

.kot {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 48px;
  font-size: 0.9rem;
}

.st {
  font-weight: 700;
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.no {
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.resend {
  min-height: 48px;
  padding: 0 10px;
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  font: inherit;
  font-weight: 600;
  cursor: pointer;
}
</style>

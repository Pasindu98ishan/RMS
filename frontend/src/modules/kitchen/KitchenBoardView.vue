<script setup lang="ts">
/**
 * /kitchen - the KDS board (P1-KOT-*, P1-KDS-01..08): this station's open tickets, oldest first, one
 * big button per ticket, Undo for 10 s, alerts for cancelled lines. Nothing else on purpose.
 */
import { computed, onMounted, watch } from 'vue'
import { useClock } from '@/composables/useClock'
import { useNotify } from '@/composables/useNotify'
import { useAuthStore } from '@/stores/auth'
import { useKdsStore } from '@/stores/kds'
import KotCard from './KotCard.vue'
import TicketRail from './TicketRail.vue'

const auth = useAuthStore()
const kds = useKdsStore()
const notify = useNotify()
const clock = useClock(1000)

const nowMs = computed(() => kds.serverNow(clock.value.getTime()))
const canOperate = computed(() => auth.has('KDS_OPERATE'))

watch(clock, (d) => kds.prune(d.getTime()))
onMounted(() => void kds.load().catch(() => undefined))

watch(
  () => kds.notice,
  (n) => {
    if (n) {
      notify.info('Ticket updated', n)
      kds.notice = null
    }
  },
)

watch(
  () => kds.actionError,
  (e) => {
    if (e) notify.error(e, 'Not changed')
  },
)
</script>

<template>
  <div class="board" data-testid="kds-board">
    <div v-if="kds.cancelAlerts.length" class="alerts" role="alert" data-testid="kds-cancel-alerts">
      <div
        v-for="a in kds.cancelAlerts"
        :key="a.id"
        class="alert"
        :data-testid="`kds-cancel-alert-${a.kotNo}`"
      >
        <i class="pi pi-exclamation-triangle" aria-hidden="true" />
        <span
          >CANCELLED - KOT {{ a.kotNo }}: <strong>{{ a.name }}</strong></span
        >
        <button type="button" class="ok" data-testid="kds-cancel-alert-ok" @click="kds.dismissAlert(a.id)">
          OK
        </button>
      </div>
    </div>

    <p v-if="kds.loadError && !kds.loaded" class="error" role="alert" data-testid="kds-load-error">
      {{ kds.loadError.userMessage }}
    </p>

    <TicketRail v-if="kds.board.length" :count="kds.board.length" testid="kds-grid">
      <KotCard
        v-for="k in kds.board"
        :key="k.id"
        :kot="k"
        :now-ms="nowMs"
        :busy="kds.isBusy(k.id)"
        :can-operate="canOperate"
        @step="kds.step(k)"
        @undo="kds.undo(k)"
        @clear="kds.clearCancelled(k)"
      />
    </TicketRail>
    <div v-else-if="kds.loaded" class="empty" data-testid="kds-empty">
      <i class="pi pi-inbox" aria-hidden="true" />
      <p>No tickets</p>
    </div>
    <div v-else-if="!kds.loadError" class="empty" aria-busy="true">
      <i class="pi pi-spin pi-spinner" aria-hidden="true" />
    </div>
  </div>
</template>

<style scoped>
/* Colours from the --kds-* variables of KitchenLayout. */
.board {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.empty {
  flex: 1;
  display: grid;
  place-content: center;
  text-align: center;
  color: var(--kds-rail-text);
}

.empty i {
  font-size: 4rem;
}

.empty p {
  margin: 8px 0 0;
  font-family: var(--kds-font-display);
  font-size: 2.2rem;
  font-weight: 700;
}

.error {
  background: var(--kds-brick);
  color: #fff;
  padding: 12px 16px;
  border-radius: 6px;
  font-size: 1.2rem;
  font-weight: 700;
}

.alerts {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 14px;
}

.alert {
  display: flex;
  align-items: center;
  gap: 12px;
  background: var(--kds-brick);
  color: #fff;
  border-radius: 6px;
  padding: 8px 12px;
  font-size: 1.3rem;
  font-weight: 700;
}

.alert span {
  flex: 1;
}

.ok {
  min-height: 52px;
  min-width: 96px;
  border-radius: 6px;
  border: 0;
  background: var(--kds-paper);
  color: var(--kds-ink);
  font-family: var(--kds-font-display);
  font-size: 1.4rem;
  font-weight: 700;
  cursor: pointer;
}
</style>

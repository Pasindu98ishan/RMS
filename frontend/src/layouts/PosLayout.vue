<script setup lang="ts">
/**
 * POS shell (cashier / reception touch PCs, 1366x768). Header: terminal, user, shift status,
 * kitchen status dots (live, M1.3), sound, alerts bell (screens.md). Below the header: "Kitchen N
 * offline" (sound every 30 s) and "Receipt not printed - retry". ORDER_READY shows a toast with a
 * sound. Shift status is wired in M1.5.
 */
import { computed, onBeforeUnmount, onMounted } from 'vue'
import { RouterLink, RouterView } from 'vue-router'
import { useToast } from 'primevue/usetoast'
import SoundPrompt from '@/components/SoundPrompt.vue'
import SoundToggle from '@/components/SoundToggle.vue'
import UserMenu from '@/components/UserMenu.vue'
import TerminalBadge from '@/components/TerminalBadge.vue'
import { PRINT_JOB_TYPE_LABEL, type PrintJob, type StationConnection } from '@/api/types'
import { useClock } from '@/composables/useClock'
import { useNotify } from '@/composables/useNotify'
import { useAuthStore } from '@/stores/auth'
import { usePosAlertsStore } from '@/stores/posAlerts'
import { usePosMenuStore } from '@/stores/posMenu'
import { useRealtimeStore } from '@/stores/realtime'
import { ADMIN_AREA, canAccess } from '@/router/access'
import { formatClock } from '@/utils/time'

const auth = useAuthStore()
const realtime = useRealtimeStore()
const posMenu = usePosMenuStore()
const alerts = usePosAlertsStore()
const toast = useToast()
const notify = useNotify()
const now = useClock(15_000)

let offs: Array<() => void> = []
// Live updates and alerts for every POS screen, and the menu for the order screen (needs ORDER_CREATE).
onMounted(() => {
  offs = [
    realtime.subscribe((m) => alerts.onRealtime(m)),
    alerts.onOrderReady((n) =>
      toast.add({ severity: 'success', summary: 'Order ready', detail: n.text, life: 10_000 }),
    ),
  ]
  realtime.start()
  void alerts.loadAll()
  if (auth.has('ORDER_CREATE')) {
    void posMenu.load().catch(() => undefined)
    posMenu.startAutoRefresh()
  }
})
onBeforeUnmount(() => {
  offs.forEach((off) => off())
  realtime.stop()
  alerts.reset()
  posMenu.stopAutoRefresh()
})
const clock = computed(() => formatClock(now.value))
const canAdmin = computed(() => canAccess({ anyOf: ADMIN_AREA }, auth.has))

const CONNECTION_TEXT: Record<StationConnection, string> = {
  ONLINE: 'online',
  OFFLINE: 'offline',
  UNKNOWN: 'status unknown',
}

/** K1..K3 from the server; grey placeholders until it answers. */
const stations = computed(() =>
  alerts.stations.length
    ? alerts.stations.map((s) => ({
        key: `k${s.stationNumber}`,
        label: `K${s.stationNumber}`,
        name: s.stationName,
        connection: s.connection,
      }))
    : [1, 2, 3].map((n) => ({
        key: `k${n}`,
        label: `K${n}`,
        name: `Kitchen ${n}`,
        connection: 'UNKNOWN' as StationConnection,
      })),
)

const offlineText = computed(() =>
  alerts.offlineStations.map((s) => `Kitchen ${s.stationNumber} (${s.stationName})`).join(', '),
)

const failedJob = computed(() => alerts.visibleFailedJobs[0] ?? null)
/** Height the alert bars take, so full-height screens shrink instead of scrolling. */
const alertsHeight = computed(
  () => `${(alerts.offlineStations.length ? 52 : 0) + (failedJob.value ? 52 : 0)}px`,
)
const canRetry = computed(() => auth.has('BILL_REPRINT'))

async function retry(job: PrintJob) {
  try {
    await alerts.retry(job)
    notify.success('Sent to the printer again')
  } catch (e) {
    notify.error(e, 'Could not retry')
  }
}
</script>

<template>
  <div class="pos touch" :style="{ '--pos-alerts-h': alertsHeight }">
    <header class="pos-bar">
      <RouterLink to="/pos" class="logo" aria-label="POS home" data-testid="nav-pos">RMS</RouterLink>
      <TerminalBadge dark />
      <span class="chip chip-muted shift" data-testid="shift-status" title="Shifts arrive in M1.5">
        <i class="pi pi-clock" aria-hidden="true" /> No shift open
      </span>
      <div class="kitchens" aria-label="Kitchen status" data-testid="kitchen-status">
        <span
          v-for="s in stations"
          :key="s.key"
          class="kdot"
          :class="s.connection.toLowerCase()"
          :data-testid="`kitchen-status-${s.key}`"
          :data-state="s.connection"
          :title="`${s.name}: ${CONNECTION_TEXT[s.connection]}`"
        >
          <span class="dot" aria-hidden="true" />{{ s.label }}
          <span class="sr-only">{{ s.name }} {{ CONNECTION_TEXT[s.connection] }}</span>
        </span>
      </div>
      <span
        v-if="realtime.state === 'disconnected' || realtime.state === 'connecting'"
        class="chip chip-warn"
        role="status"
        data-testid="realtime-offline"
        title="Live updates are reconnecting; screens refresh when the connection returns"
      >
        <i class="pi pi-wifi" aria-hidden="true" /> Live updates offline
      </span>
      <div class="spacer" />
      <span class="clock" aria-label="Time in Colombo">{{ clock }}</span>
      <SoundToggle testid="pos-sound-toggle" compact />
      <button type="button" class="bell" aria-label="Alerts" data-testid="alerts-bell" disabled>
        <i class="pi pi-bell" aria-hidden="true" />
      </button>
      <RouterLink v-if="canAdmin" to="/admin" class="admin-link" data-testid="nav-admin">
        <i class="pi pi-cog" aria-hidden="true" /><span>Admin</span>
      </RouterLink>
      <UserMenu dark />
    </header>
    <div
      v-if="alerts.offlineStations.length"
      class="alert-bar danger"
      role="alert"
      data-testid="kitchen-offline-banner"
    >
      <i class="pi pi-exclamation-triangle" aria-hidden="true" />
      <span
        ><strong>{{ alerts.offlineStations.length > 1 ? 'Kitchens offline' : 'Kitchen offline' }}:</strong>
        {{ offlineText }}. New tickets are not reaching that screen - tell the kitchen.</span
      >
    </div>
    <div v-if="failedJob" class="alert-bar warn" role="alert" data-testid="print-failed-banner">
      <i class="pi pi-print" aria-hidden="true" />
      <span
        ><strong>Receipt not printed</strong> ({{ PRINT_JOB_TYPE_LABEL[failedJob.type] }})<template
          v-if="failedJob.error"
          >: {{ failedJob.error }}</template
        ></span
      >
      <button
        v-if="canRetry"
        type="button"
        class="bar-btn primary"
        :disabled="alerts.retrying === failedJob.id"
        data-testid="print-failed-retry"
        @click="retry(failedJob)"
      >
        <i class="pi pi-refresh" aria-hidden="true" /> Retry
      </button>
      <button
        type="button"
        class="bar-btn"
        data-testid="print-failed-later"
        @click="alerts.snooze(failedJob)"
      >
        Later
      </button>
    </div>
    <main class="pos-main">
      <RouterView />
    </main>
    <SoundPrompt testid="pos-sound-enable" />
  </div>
</template>

<style scoped>
.pos {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  background: #eef2f5;
}

.pos-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 6px 12px;
  min-height: 60px;
  background: #0b3b38;
  color: #fff;
}

.logo {
  display: grid;
  place-items: center;
  width: 48px;
  height: 48px;
  border-radius: 10px;
  background: var(--rms-primary);
  color: #fff;
  font-weight: 800;
  font-size: 0.8rem;
  text-decoration: none;
}

.shift {
  min-height: 32px;
}

.kitchens {
  display: flex;
  gap: 6px;
}

.kdot {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 9px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.1);
  font-size: 0.8rem;
  font-weight: 600;
}

.kdot .dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: #9ca3af;
}

.kdot.online .dot {
  background: #22c55e;
}

.kdot.offline {
  background: #b91c1c;
}

.kdot.offline .dot {
  background: #fecaca;
}

.spacer {
  flex: 1;
}

.clock {
  font-variant-numeric: tabular-nums;
  font-size: 1.1rem;
  font-weight: 600;
}

.bell,
.admin-link {
  min-width: 48px;
  min-height: 48px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  border-radius: 10px;
  border: 1px solid rgba(255, 255, 255, 0.25);
  background: transparent;
  color: #fff;
  font: inherit;
  text-decoration: none;
  padding: 0 10px;
}

.bell:disabled {
  opacity: 0.55;
}

.alert-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 2px 16px;
  height: 52px;
  overflow: hidden;
  font-weight: 600;
}

.alert-bar span {
  flex: 1;
}

.alert-bar.danger {
  background: var(--rms-danger);
  color: #fff;
}

.alert-bar.warn {
  background: var(--rms-warn-soft);
  color: #7a3b05;
  border-bottom: 2px solid var(--rms-warn);
}

.bar-btn {
  min-height: 48px;
  min-width: 88px;
  padding: 0 14px;
  border-radius: 8px;
  border: 1px solid currentColor;
  background: transparent;
  color: inherit;
  font: inherit;
  font-weight: 700;
  cursor: pointer;
}

.bar-btn.primary {
  background: var(--rms-warn);
  border-color: var(--rms-warn);
  color: #fff;
}

.pos-main {
  flex: 1;
  padding: 16px;
  min-height: 0;
}
</style>

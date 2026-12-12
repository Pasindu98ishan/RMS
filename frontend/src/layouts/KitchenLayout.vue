<script setup lang="ts">
/**
 * Kitchen display shell (10-15" tablets, 1280x800 landscape, m1.3-scope.md decision 12): station name,
 * Tickets / Done, connection indicator, clock, sound. Live connection to /topic/kitchen.{stationId}
 * with auto-reconnect and a full reload after it; heartbeat every 10 s; screen kept awake; kitchen
 * install manifest. No idle logout (the session has no idle timeout).
 */
import { computed, onBeforeUnmount, onMounted } from 'vue'
// Self-hosted (the KDS must work without internet): ticket numbers, items and buttons / body text.
import '@fontsource/barlow-condensed/latin-600.css'
import '@fontsource/barlow-condensed/latin-700.css'
import '@fontsource/atkinson-hyperlegible/latin-400.css'
import '@fontsource/atkinson-hyperlegible/latin-400-italic.css'
import '@fontsource/atkinson-hyperlegible/latin-700.css'
import '@fontsource/atkinson-hyperlegible/latin-700-italic.css'
import { RouterLink, RouterView } from 'vue-router'
import SoundPrompt from '@/components/SoundPrompt.vue'
import SoundToggle from '@/components/SoundToggle.vue'
import UserMenu from '@/components/UserMenu.vue'
import { useClock } from '@/composables/useClock'
import { enterFullScreen, useKitchenShell } from '@/composables/useKitchenShell'
import { useOnline } from '@/composables/useOnline'
import { useWakeLock } from '@/composables/useWakeLock'
import { kitchenTopic } from '@/realtime/types'
import { useAuthStore } from '@/stores/auth'
import { useKdsStore } from '@/stores/kds'
import { useRealtimeStore } from '@/stores/realtime'
import { formatClock } from '@/utils/time'

const auth = useAuthStore()
const kds = useKdsStore()
const realtime = useRealtimeStore()
const now = useClock()
const online = useOnline()
useWakeLock()
useKitchenShell()

const clock = computed(() => formatClock(new Date(now.value.getTime() + kds.offsetMs)))
const stationId = computed(() => auth.terminal?.kitchenStationId ?? null)
const stationName = computed(() => auth.terminal?.kitchenStationName ?? auth.terminal?.name ?? 'Kitchen')
/** Only a kitchen terminal's screen reports for its station. */
const isStationScreen = computed(() => auth.terminal?.type === 'KITCHEN' && !!stationId.value)

/** Connected = live updates up, heartbeat answered, network present. */
const connection = computed<'ok' | 'connecting' | 'down'>(() => {
  if (!online.value || realtime.state === 'disconnected' || kds.heartbeatOk === false) return 'down'
  if (realtime.state === 'connected') return 'ok'
  return 'connecting'
})
const connectionLabel = computed(
  () => ({ ok: 'Online', connecting: 'Connecting', down: 'Offline' })[connection.value],
)

let off: (() => void) | null = null
onMounted(() => {
  off = realtime.subscribe((m) => kds.onRealtime(m))
  if (stationId.value) realtime.start([kitchenTopic(stationId.value)])
  // The Tickets (n) count is right on the Done screen too.
  void kds.load().catch(() => undefined)
  if (isStationScreen.value && auth.has('KDS_OPERATE')) kds.startHeartbeat()
})
onBeforeUnmount(() => {
  off?.()
  realtime.stop()
  kds.reset()
})
</script>

<template>
  <div class="kds">
    <header class="kds-bar">
      <h1 class="station" data-testid="header-terminal">{{ stationName }}</h1>
      <nav class="tabs" aria-label="Kitchen screens">
        <RouterLink to="/kitchen" class="tab" exact-active-class="on" data-testid="kds-nav-board"
          >Tickets ({{ kds.board.length }})</RouterLink
        >
        <RouterLink to="/kitchen/done" class="tab" exact-active-class="on" data-testid="kds-nav-done"
          >Done</RouterLink
        >
      </nav>
      <button
        v-if="kds.moreTickets > 0"
        type="button"
        class="more-tickets"
        data-testid="kds-more-tickets"
        @click="kds.showNextTickets()"
      >
        {{ kds.moreTickets }} more {{ kds.moreTickets === 1 ? 'ticket' : 'tickets' }} &rarr;
      </button>
      <div class="spacer" />
      <span
        class="conn"
        :class="connection"
        role="status"
        data-testid="connection-status"
        :data-state="connection"
      >
        <span class="dot" aria-hidden="true" />{{ connectionLabel }}
      </span>
      <span class="clock" aria-label="Time in Colombo" data-testid="kds-clock">{{ clock }}</span>
      <SoundToggle testid="kds-sound-toggle" />
      <UserMenu dark compact />
    </header>
    <div v-if="connection === 'down'" class="offline" role="alert" data-testid="offline-banner">
      <i class="pi pi-wifi" aria-hidden="true" /> Offline - reconnecting. Tickets sent meanwhile appear when
      the connection is back. Tell the cashier if this lasts.
    </div>
    <main class="kds-main">
      <RouterView />
    </main>
    <SoundPrompt dark testid="kds-sound-enable" @enabled="enterFullScreen" />
  </div>
</template>

<style scoped>
/*
 * "Paper tickets on the pass rail": warm charcoal rail, off-white paper tickets, status as a band.
 * Every KDS colour lives here as --kds-*; POS and admin styling is untouched.
 * Contrast: paper on rail 16:1, rail text 7.8:1, white on brick 6.6:1.
 */
.kds {
  --kds-rail: #1c1a17;
  --kds-head: #141310;
  --kds-line: #2e2b26;
  --kds-rail-text: #b5ada1;
  --kds-paper: #fbf7ef;
  --kds-ink: #1f1d1a;
  --kds-muted: #5c574f;
  --kds-band-new: #2b2926;
  --kds-saffron: #e3a21a;
  --kds-note: #fdf0cf;
  --kds-teal: #0f766e;
  --kds-stone: #a8a29e;
  --kds-brick: #b42318;
  --kds-brick-dim: #7a1810;
  --kds-online: #16a34a;
  --kds-font-display: 'Barlow Condensed', 'Arial Narrow', sans-serif;
  --kds-font-body: 'Atkinson Hyperlegible', system-ui, sans-serif;

  /* One screen, no page scroll: the ticket grid scrolls inside if there are more than fit (CR-2). */
  height: 100vh;
  height: 100dvh;
  overflow: hidden;
  background: var(--kds-rail);
  color: var(--kds-paper);
  font-family: var(--kds-font-body);
  display: flex;
  flex-direction: column;
}

.kds-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 6px 12px;
  background: var(--kds-head);
  border-bottom: 1px solid var(--kds-line);
}

.station {
  font-family: var(--kds-font-display);
  font-size: 1.9rem;
  font-weight: 700;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 34vw;
}

.tabs {
  display: flex;
  gap: 6px;
}

.tab {
  min-height: 52px;
  min-width: 104px;
  padding: 0 16px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
  border: 1px solid var(--kds-line);
  color: var(--kds-paper);
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 1.35rem;
  text-decoration: none;
}

.tab.on {
  background: var(--kds-paper);
  color: var(--kds-ink);
  border-color: var(--kds-paper);
}

.spacer {
  flex: 1;
}

/* CR-2: off-screen tickets; a tap scrolls the row to the next one. Ink on saffron 7.6:1. */
.more-tickets {
  min-height: 52px;
  padding: 0 16px;
  border-radius: 6px;
  border: 0;
  background: var(--kds-saffron);
  color: var(--kds-ink);
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 1.35rem;
  cursor: pointer;
  white-space: nowrap;
}

.conn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-weight: 700;
  font-size: 1.1rem;
}

.conn .dot {
  width: 16px;
  height: 16px;
  border-radius: 50%;
  background: var(--kds-stone);
}

.conn.ok .dot {
  background: var(--kds-online);
}

.conn.down .dot {
  background: var(--kds-brick);
  box-shadow: 0 0 0 2px var(--kds-paper);
}

.clock {
  font-family: var(--kds-font-display);
  font-size: 2rem;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.kds-bar :deep(.sound-toggle) {
  border-color: var(--kds-line);
}

.kds-bar :deep(.sound-toggle.off) {
  background: transparent;
  border: 2px solid var(--kds-brick);
}

.offline {
  background: var(--kds-brick);
  color: #fff;
  padding: 10px 16px;
  font-size: 1.2rem;
  font-weight: 700;
}

.kds-main {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 14px;
}
</style>

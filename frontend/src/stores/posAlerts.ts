import { defineStore } from 'pinia'
import { computed, ref, watch } from 'vue'
import { kitchenApi } from '@/api/kitchen'
import { ordersApi } from '@/api/orders'
import { printingApi } from '@/api/printing'
import type { OrderReadyEvent, OrderSummary, PrintJob, StationConnection, StationStatus } from '@/api/types'
import { ALERTS_TOPIC, POS_TOPIC, type RealtimeMessage } from '@/realtime/types'
import { useAuthStore } from './auth'
import { useSoundStore } from './sound'
import { useTerminalStore } from './terminal'

export interface ReadyNotice {
  orderId: string
  orderNo: number
  text: string
}

const OFFLINE_SOUND = 'kitchen-offline'

/** "#12 - Table 5", "#14 - Ajith - Token 14", "#15". */
export function readyText(d: OrderReadyEvent['data']): string {
  const where = d.tableNumber
    ? [`Table ${d.tableNumber}`]
    : [d.customerName, d.tokenNo ? `Token ${d.tokenNo}` : undefined].filter(Boolean)
  return [`#${d.orderNo}`, ...where].join(' - ')
}

/**
 * POS alerts (P1-KDS-03, P1-KDS-06, P1-BILL-05):
 *  - kitchen station dots: GET /kitchen/stations/status at start and after a reconnect, kept fresh by
 *    STATION_OFFLINE / STATION_ONLINE; while any station is offline an alert sound repeats every 30 s;
 *  - ready orders: listOrders(kitchenReady=true), reloaded on order events; ORDER_READY plays a sound
 *    and notifies the listeners (the layout shows a toast);
 *  - this terminal's failed print jobs (FAILED list + PRINT_FAILED), with retry.
 */
export const usePosAlertsStore = defineStore('posAlerts', () => {
  const auth = useAuthStore()
  const terminal = useTerminalStore()
  const sound = useSoundStore()

  const stations = ref<StationStatus[]>([])
  const readyOrders = ref<OrderSummary[]>([])
  const failedJobs = ref<PrintJob[]>([])
  /** Failed jobs the cashier put off with "Later" (until the next failure). */
  const snoozed = ref<Set<string>>(new Set())
  const retrying = ref<string | null>(null)
  const readyListeners = new Set<(n: ReadyNotice) => void>()
  let readyTimer: ReturnType<typeof setTimeout> | null = null

  const offlineStations = computed(() => stations.value.filter((s) => s.connection === 'OFFLINE'))
  const visibleFailedJobs = computed(() => failedJobs.value.filter((j) => !snoozed.value.has(j.id)))

  watch(
    () => offlineStations.value.length > 0,
    (any) => (any ? sound.repeat(OFFLINE_SOUND, 'alert', 30_000) : sound.stopRepeat(OFFLINE_SOUND)),
  )

  async function loadStations() {
    if (!auth.hasAny(['ORDER_VIEW', 'KDS_VIEW_ALL'])) return
    try {
      stations.value = (await kitchenApi.stationStatuses()).sort((a, b) => a.stationNumber - b.stationNumber)
    } catch {
      /* dots stay as they were; the next reconnect retries */
    }
  }

  async function loadReady() {
    if (!auth.has('ORDER_VIEW')) return
    try {
      const page = await ordersApi.list({ kitchenReady: true, size: 100 })
      readyOrders.value = page.items
    } catch {
      /* keep the last list */
    }
  }

  async function loadFailedPrints() {
    if (!auth.hasAny(['ORDER_VIEW', 'BILL_REPRINT']) || !terminal.terminalId) return
    try {
      failedJobs.value = await printingApi.list({
        status: 'FAILED',
        terminalId: terminal.terminalId,
        size: 20,
      })
    } catch {
      /* keep the last list */
    }
  }

  function loadAll() {
    return Promise.all([loadStations(), loadReady(), loadFailedPrints()])
  }

  function setConnection(stationId: string, connection: StationConnection, lastHeartbeatAt?: string) {
    const i = stations.value.findIndex((s) => s.stationId === stationId)
    if (i < 0) {
      void loadStations()
      return
    }
    const s = stations.value[i]!
    stations.value.splice(i, 1, { ...s, connection, ...(lastHeartbeatAt ? { lastHeartbeatAt } : {}) })
  }

  function reloadReadySoon(ms = 300) {
    if (readyTimer) clearTimeout(readyTimer)
    readyTimer = setTimeout(() => {
      readyTimer = null
      void loadReady()
    }, ms)
  }

  function onRealtime(m: RealtimeMessage) {
    if (m.kind === 'reconnected') {
      void loadAll()
      return
    }
    const e = m.event
    if (m.topic === POS_TOPIC) {
      if (e.event === 'ORDER_READY' && 'orderNo' in e.data && 'orderType' in e.data) {
        const d = e.data as OrderReadyEvent['data']
        const notice = { orderId: d.orderId, orderNo: d.orderNo, text: readyText(d) }
        sound.play('ready')
        readyListeners.forEach((l) => l(notice))
        reloadReadySoon(0)
      } else if (e.event === 'ORDER_CHANGED' || e.event === 'KOT_STATUS_CHANGED') {
        reloadReadySoon()
      }
      return
    }
    if (m.topic !== ALERTS_TOPIC) return
    if (e.event === 'STATION_OFFLINE' && 'stationId' in e.data) {
      setConnection(e.data.stationId, 'OFFLINE', e.data.lastHeartbeatAt)
    } else if (e.event === 'STATION_ONLINE' && 'stationId' in e.data) {
      setConnection(e.data.stationId, 'ONLINE', e.data.lastHeartbeatAt)
    } else if (e.event === 'PRINT_FAILED' && 'jobId' in e.data) {
      if (e.data.terminalId !== terminal.terminalId) return
      snoozed.value = new Set()
      sound.play('alert')
      void loadFailedPrints()
    }
  }

  /** Listens for ORDER_READY notices (returns an unsubscribe function). */
  function onOrderReady(l: (n: ReadyNotice) => void): () => void {
    readyListeners.add(l)
    return () => readyListeners.delete(l)
  }

  /** Puts a failed job back in the queue. Throws the API error for the caller to show. */
  async function retry(job: PrintJob): Promise<void> {
    if (retrying.value) return
    retrying.value = job.id
    try {
      await printingApi.retry(job.id)
      failedJobs.value = failedJobs.value.filter((j) => j.id !== job.id)
    } finally {
      retrying.value = null
    }
  }

  function snooze(job: PrintJob) {
    snoozed.value = new Set([...snoozed.value, job.id])
  }

  function reset() {
    sound.stopRepeat(OFFLINE_SOUND)
    if (readyTimer) clearTimeout(readyTimer)
    readyTimer = null
    stations.value = []
    readyOrders.value = []
    failedJobs.value = []
    snoozed.value = new Set()
  }

  return {
    stations,
    readyOrders,
    failedJobs,
    visibleFailedJobs,
    offlineStations,
    retrying,
    loadAll,
    loadStations,
    loadReady,
    loadFailedPrints,
    onRealtime,
    onOrderReady,
    retry,
    snooze,
    reset,
  }
})

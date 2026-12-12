import { defineStore } from 'pinia'
import { computed, ref, shallowRef } from 'vue'
import { kitchenApi } from '@/api/kitchen'
import { isApiError, type ApiError } from '@/api/errors'
import type { KitchenKot } from '@/api/types'
import {
  clockOffset,
  HEARTBEAT_INTERVAL_MS,
  newIds,
  newlyCancelled,
  nextStatus,
  sortOldestFirst,
  undoRemainingMs,
} from '@/modules/kitchen/kdsLogic'
import type { RealtimeMessage } from '@/realtime/types'
import { useSoundStore } from './sound'

export interface CancelAlert {
  id: string
  kotNo: number
  name: string
}

/**
 * The kitchen screen of one station (P1-KDS-01..08). Open KOTs come from GET /kots; every kitchen
 * event and every reconnect reloads them (events are hints). A tap steps one KOT and the answer
 * replaces it; a handed-over KOT stays on screen while its undo window lasts. New tickets play a
 * sound, newly cancelled lines raise an alert. The heartbeat runs every 10 s and also gives the
 * server's clock, so waiting times and the undo window follow the server.
 *
 * Ordering rules (BUG-1-014): a ticket is never replaced by an older copy (KOT `version`), so a
 * reload that started before a tap cannot put back the old status; taps on one ticket run one after
 * the other, and each works from the newest copy the store holds; a tap made on a state that has
 * already moved on is dropped (a double tap); an answer that did not move the ticket reloads it.
 */
export const useKdsStore = defineStore('kds', () => {
  const sound = useSoundStore()

  const kots = ref<KitchenKot[]>([])
  /** Handed over by this screen, kept on screen until their undo window ends. */
  const handed = ref<KitchenKot[]>([])
  /** CANCELLED tickets a cook cleared from the screen (Q-M13-3). */
  const cleared = ref<Set<string>>(new Set())
  const loaded = ref(false)
  const loadError = shallowRef<ApiError | null>(null)
  /** Tickets with a call in flight (the card shows a spinner). */
  const busyIds = ref<Set<string>>(new Set())
  const actionError = shallowRef<ApiError | null>(null)
  /** A tap the server did not apply (the ticket had changed): the card is reloaded and this explains it. */
  const notice = ref<string | null>(null)
  const cancelAlerts = ref<CancelAlert[]>([])
  /** Server clock minus local clock (ms). */
  const offsetMs = ref(0)
  /** null until the first heartbeat answered. */
  const heartbeatOk = ref<boolean | null>(null)
  /** Tickets off-screen to the right of the ticket row (CR-2); the header shows "N more tickets →". */
  const moreTickets = ref(0)
  let railNext: (() => void) | null = null

  /** The ticket row registers how to bring the next off-screen ticket into view (null to unregister). */
  function setRail(more: number, next: (() => void) | null) {
    moreTickets.value = more
    railNext = next
  }
  /** Header chip tapped: scroll the row to the next off-screen ticket. */
  function showNextTickets() {
    railNext?.()
  }

  let heartbeatTimer: ReturnType<typeof setInterval> | null = null
  let reloadTimer: ReturnType<typeof setTimeout> | null = null
  let loading: Promise<void> | null = null
  let reloadAgain = false
  /** Local time each ticket was last changed by a tap answer (keeps it through an older reload). */
  const changedAt = new Map<string, number>()
  /** Per-ticket chain of taps. */
  const queues = new Map<string, Promise<unknown>>()

  const serverNow = (localMs = Date.now()) => localMs + offsetMs.value

  /** What the board shows: open KOTs plus the ones still undoable after a handover, oldest first. */
  const board = computed(() => {
    const ids = new Set(kots.value.map((k) => k.id))
    return sortOldestFirst([
      ...kots.value.filter((k) => !cleared.value.has(k.id)),
      ...handed.value.filter((k) => !ids.has(k.id)),
    ])
  })

  /** The newest copy of a ticket the store holds. */
  function latest(id: string): KitchenKot | undefined {
    return kots.value.find((k) => k.id === id) ?? handed.value.find((k) => k.id === id)
  }

  const isBusy = (id: string) => busyIds.value.has(id)

  /**
   * Merges a fresh list into what the screen holds: a ticket we hold in a newer version stays;
   * a handed-over copy that is newer keeps the ticket off the list; a ticket missing from the list
   * but changed by a tap after this reload started stays (its answer is newer than the list).
   */
  function merge(next: KitchenKot[], startedAt: number): KitchenKot[] {
    const held = new Map(kots.value.map((k) => [k.id, k]))
    const handedById = new Map(handed.value.map((k) => [k.id, k]))
    const out: KitchenKot[] = []
    for (const k of next) {
      const h = handedById.get(k.id)
      if (h && h.version >= k.version) continue
      const mine = held.get(k.id)
      // Equal versions: a tap answered after this reload started wins (the list may predate it).
      const keepMine =
        mine &&
        (mine.version > k.version || (mine.version === k.version && (changedAt.get(k.id) ?? 0) > startedAt))
      out.push(keepMine ? mine : k)
    }
    const listed = new Set(next.map((k) => k.id))
    for (const k of kots.value) if (!listed.has(k.id) && (changedAt.get(k.id) ?? 0) > startedAt) out.push(k)
    return sortOldestFirst(out)
  }

  /**
   * Reloads the open KOTs. Not the first load: new tickets ding, newly cancelled lines alert. A call
   * while a reload is running makes one more reload afterwards (the running one may predate the
   * change that asked for it).
   */
  function load(): Promise<void> {
    if (loading) {
      reloadAgain = true
      return loading
    }
    loading = (async () => {
      try {
        do {
          reloadAgain = false
          const startedAt = Date.now()
          const next = merge(await kitchenApi.listKots(), startedAt)
          const first = !loaded.value
          const before = new Set(kots.value.map((k) => k.id))
          const fresh = first ? [] : newIds(before, next)
          const cancelled = first ? [] : newlyCancelled(kots.value, next)
          kots.value = next
          loaded.value = true
          loadError.value = null
          if (fresh.length) sound.play('ticket')
          if (cancelled.length) {
            cancelAlerts.value = [
              ...cancelAlerts.value,
              ...cancelled.map((c) => ({ id: `${c.kotNo}:${c.name}:${Date.now()}`, ...c })),
            ]
            sound.play('alert')
          }
        } while (reloadAgain)
      } catch (e) {
        loadError.value = isApiError(e) ? e : null
        if (!isApiError(e)) throw e
      } finally {
        loading = null
      }
    })()
    return loading
  }

  /** Puts a ticket answer in place, unless the store already holds a newer copy. */
  function replace(k: KitchenKot) {
    const current = latest(k.id)
    if (current && current.version > k.version) return
    changedAt.set(k.id, Date.now())
    const i = kots.value.findIndex((x) => x.id === k.id)
    if (k.status === 'HANDED_OVER') {
      if (i >= 0) kots.value.splice(i, 1)
      handed.value = [...handed.value.filter((x) => x.id !== k.id), k]
      return
    }
    handed.value = handed.value.filter((x) => x.id !== k.id)
    if (i >= 0) kots.value.splice(i, 1, k)
    else kots.value = sortOldestFirst([...kots.value, k])
  }

  /** Drops handed-over tickets whose undo window is over (called by the board's clock). */
  function prune(localMs = Date.now()) {
    const now = serverNow(localMs)
    if (handed.value.some((k) => undoRemainingMs(k.undoUntil, now) === 0))
      handed.value = handed.value.filter((k) => undoRemainingMs(k.undoUntil, now) > 0)
  }

  /** Runs taps of one ticket one after the other (queued, not dropped). */
  function enqueue(id: string, task: () => Promise<boolean>): Promise<boolean> {
    const run = (queues.get(id) ?? Promise.resolve()).then(task, task)
    const tail = run.catch(() => undefined)
    queues.set(id, tail)
    void tail.then(() => {
      if (queues.get(id) === tail) queues.delete(id)
    })
    return run
  }

  async function call(id: string, request: () => Promise<KitchenKot>): Promise<KitchenKot | null> {
    busyIds.value = new Set([...busyIds.value, id])
    actionError.value = null
    try {
      const k = await request()
      replace(k)
      return k
    } catch (e) {
      if (!isApiError(e)) throw e
      actionError.value = e
      // Someone else moved it (or the undo window closed): show the server's truth.
      if (e.status === 409 || e.status === 404) await load().catch(() => undefined)
      return null
    } finally {
      const next = new Set(busyIds.value)
      next.delete(id)
      busyIds.value = next
    }
  }

  /** The server answered without moving the ticket: show its current state and say so. */
  async function refreshTicket(id: string) {
    notice.value = 'This ticket had already changed. It now shows its current status - tap again if needed.'
    try {
      replace(await kitchenApi.getKot(id))
    } catch {
      await load().catch(() => undefined)
    }
  }

  /**
   * One tap: NEW -> PREPARING -> READY -> HANDED_OVER, from the status the card showed (`kot`). The
   * next status is worked out from the newest copy when the tap's turn comes; if that copy is no
   * longer in the status the cook saw, the tap was a repeat and is dropped.
   */
  function step(kot: KitchenKot): Promise<boolean> {
    const seen = kot.status
    return enqueue(kot.id, async () => {
      const current = latest(kot.id) ?? kot
      if (current.status !== seen) return false
      const to = nextStatus(current.status)
      if (!to) return false
      const answer = await call(kot.id, () => kitchenApi.step(kot.id, to))
      if (!answer) return false
      if (answer.status !== to) {
        await refreshTicket(kot.id)
        return false
      }
      return true
    })
  }

  function undo(kot: KitchenKot): Promise<boolean> {
    const seen = kot.status
    return enqueue(kot.id, async () => {
      const current = latest(kot.id) ?? kot
      if (current.status !== seen) return false
      return (await call(kot.id, () => kitchenApi.undo(kot.id))) !== null
    })
  }

  function clearCancelled(kot: KitchenKot) {
    cleared.value = new Set([...cleared.value, kot.id])
  }

  function dismissAlert(id: string) {
    cancelAlerts.value = cancelAlerts.value.filter((a) => a.id !== id)
  }

  /** Kitchen topic messages and reconnects reload the list (debounced). */
  function onRealtime(m: RealtimeMessage, debounceMs = 200) {
    if (m.kind === 'event' && !m.topic.startsWith('/topic/kitchen.')) return
    if (reloadTimer) clearTimeout(reloadTimer)
    reloadTimer = setTimeout(() => {
      reloadTimer = null
      void load().catch(() => undefined)
    }, debounceMs)
  }

  async function heartbeat(): Promise<void> {
    const sent = Date.now()
    try {
      const hb = await kitchenApi.heartbeat()
      offsetMs.value = clockOffset(hb.serverTime, sent, Date.now())
      const wasDown = heartbeatOk.value === false
      heartbeatOk.value = true
      // Back after a gap: reload, so tickets sent meanwhile appear (P1-KDS-07).
      if (wasDown) await load().catch(() => undefined)
    } catch {
      heartbeatOk.value = false
    }
  }

  /** Heartbeat now and every 10 s while the board is open (P1-KDS-06). */
  function startHeartbeat(intervalMs = HEARTBEAT_INTERVAL_MS) {
    if (heartbeatTimer) return
    void heartbeat()
    heartbeatTimer = setInterval(() => void heartbeat(), intervalMs)
  }

  function stopHeartbeat() {
    if (heartbeatTimer) clearInterval(heartbeatTimer)
    heartbeatTimer = null
  }

  function reset() {
    stopHeartbeat()
    if (reloadTimer) clearTimeout(reloadTimer)
    reloadTimer = null
    kots.value = []
    handed.value = []
    cleared.value = new Set()
    loaded.value = false
    loadError.value = null
    actionError.value = null
    cancelAlerts.value = []
    heartbeatOk.value = null
    notice.value = null
    busyIds.value = new Set()
    changedAt.clear()
    queues.clear()
  }

  return {
    kots,
    handed,
    board,
    loaded,
    loadError,
    busyIds,
    isBusy,
    actionError,
    notice,
    cancelAlerts,
    offsetMs,
    heartbeatOk,
    moreTickets,
    setRail,
    showNextTickets,
    serverNow,
    load,
    step,
    undo,
    prune,
    clearCancelled,
    dismissAlert,
    onRealtime,
    heartbeat,
    startHeartbeat,
    stopHeartbeat,
    reset,
  }
})

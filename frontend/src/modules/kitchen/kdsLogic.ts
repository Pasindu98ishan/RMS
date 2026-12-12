/**
 * Kitchen screen rules as pure functions (m1.3-scope.md §3, P1-KDS-01/02/05). No Vue, no API: the KDS
 * store and the board use them, Vitest covers them.
 */
import { addDays, colomboDate, TIME_ZONE } from '@/utils/time'

/** KOT statuses (contract KotStatus). */
export type KdsStatus = 'NEW' | 'PREPARING' | 'READY' | 'HANDED_OVER' | 'CANCELLED'
export type KdsNextStatus = 'PREPARING' | 'READY' | 'HANDED_OVER'

/** The fields these rules read; the generated KitchenKot satisfies it. */
export interface KotTimes {
  id: string
  kotNo: number
  status: KdsStatus
  sentAt: string
  readyAt?: string
  targetPrepMinutes: number
  undoUntil?: string
}

/** Undo is offered for 10 s after a tap (decision 1); the server's `undoUntil` decides. */
export const UNDO_WINDOW_MS = 10_000
/** The KDS sends a heartbeat this often (decision 3). */
export const HEARTBEAT_INTERVAL_MS = 10_000

const NEXT: Partial<Record<KdsStatus, KdsNextStatus>> = {
  NEW: 'PREPARING',
  PREPARING: 'READY',
  READY: 'HANDED_OVER',
}

/** The one step a tap makes (forward only); null when nothing is left to do. */
export function nextStatus(status: KdsStatus): KdsNextStatus | null {
  return NEXT[status] ?? null
}

/** Label of the big button: Start -> Ready -> Handed over. */
export function actionLabel(status: KdsStatus): string | null {
  switch (status) {
    case 'NEW':
      return 'Start'
    case 'PREPARING':
      return 'Ready'
    case 'READY':
      return 'Handed over'
    default:
      return null
  }
}

/** Status text on the card (colour is never the only signal). */
export const STATUS_LABEL: Record<KdsStatus, string> = {
  NEW: 'New',
  PREPARING: 'Preparing',
  READY: 'Ready',
  HANDED_OVER: 'Handed over',
  CANCELLED: 'Cancelled',
}

/** Oldest first (sent time, then KOT number), as the screen shows them (P1-KDS-01). */
export function sortOldestFirst<T extends Pick<KotTimes, 'sentAt' | 'kotNo'>>(kots: T[]): T[] {
  return [...kots].sort((a, b) => Date.parse(a.sentAt) - Date.parse(b.sentAt) || a.kotNo - b.kotNo)
}

/** Newest handover first, for the done list. */
export function sortNewestHandedOver<T extends { handedOverAt?: string; sentAt: string }>(kots: T[]): T[] {
  const t = (k: T) => Date.parse(k.handedOverAt ?? k.sentAt)
  return [...kots].sort((a, b) => t(b) - t(a))
}

/**
 * Seconds the ticket has been waiting: from sent until now, frozen at readyAt once READY (P1-KDS-05).
 * `nowMs` is the server-corrected clock (see clockOffset).
 */
export function waitingSeconds(kot: Pick<KotTimes, 'sentAt' | 'readyAt' | 'status'>, nowMs: number): number {
  const start = Date.parse(kot.sentAt)
  if (Number.isNaN(start)) return 0
  const end =
    (kot.status === 'READY' || kot.status === 'HANDED_OVER') && kot.readyAt ? Date.parse(kot.readyAt) : nowMs
  return Math.max(0, Math.floor((end - start) / 1000))
}

/** Waiting longer than the station's target and still being cooked: shown red (P1-KDS-05). */
export function isOverdue(kot: KotTimes, nowMs: number): boolean {
  if (kot.status !== 'NEW' && kot.status !== 'PREPARING') return false
  return waitingSeconds(kot, nowMs) > kot.targetPrepMinutes * 60
}

/**
 * Waiting time for the ticket (CR-4): "07:32" under an hour, "1 h 05 m" under a day, "3 d" beyond.
 * The minutes are padded so the width hardly changes while it counts.
 */
export function formatWait(seconds: number): string {
  const s = Math.max(0, Math.floor(seconds))
  if (s < 3600) return `${String(Math.floor(s / 60)).padStart(2, '0')}:${String(s % 60).padStart(2, '0')}`
  if (s < 86_400) return `${Math.floor(s / 3600)} h ${String(Math.floor((s % 3600) / 60)).padStart(2, '0')} m`
  return `${Math.floor(s / 86_400)} d`
}

/**
 * A ticket sent on an earlier day (CR-4): "Yesterday" or the date ("5 Dec"), else null. Days are
 * calendar days in Asia/Colombo (business day == calendar day until day-end arrives in M1.5).
 */
export function olderDayLabel(sentAtIso: string, nowMs: number): string | null {
  const sent = new Date(sentAtIso)
  if (Number.isNaN(sent.getTime())) return null
  const day = (d: Date) => colomboDate(d)
  const today = day(new Date(nowMs))
  const sentDay = day(sent)
  if (sentDay >= today) return null
  if (sentDay === addDays(today, -1)) return 'Yesterday'
  return new Intl.DateTimeFormat('en-GB', { timeZone: TIME_ZONE, day: 'numeric', month: 'short' }).format(
    sent,
  )
}

/** How many list items reach below the visible bottom of their scroll box (CR-2 "▼ N more items"). */
export function itemsBelow(itemBottoms: readonly number[], visibleBottom: number): number {
  return itemBottoms.filter((b) => b > visibleBottom + 1).length
}

/** Milliseconds of undo left (0 = none), on the server-corrected clock, never more than the window. */
export function undoRemainingMs(undoUntil: string | undefined, nowMs: number): number {
  if (!undoUntil) return 0
  const until = Date.parse(undoUntil)
  if (Number.isNaN(until)) return 0
  return Math.min(UNDO_WINDOW_MS, Math.max(0, until - nowMs))
}

/**
 * Server time minus local time, from a heartbeat answer, so timers and the undo window follow the
 * server even when the tablet's clock is off. Half the round trip is added to the server's time.
 */
export function clockOffset(serverTimeIso: string, sentAtMs: number, receivedAtMs: number): number {
  const server = Date.parse(serverTimeIso)
  if (Number.isNaN(server)) return 0
  return Math.round(server + (receivedAtMs - sentAtMs) / 2 - receivedAtMs)
}

/** Ids in `next` that were not in `before`: tickets that just arrived (sound on a new ticket). */
export function newIds(before: ReadonlySet<string>, next: Array<{ id: string }>): string[] {
  return next.filter((k) => !before.has(k.id)).map((k) => k.id)
}

/** Line ids cancelled in `next` but not in `before` (alert for KOT_LINE_CANCELLED, P1-KDS-04). */
export function newlyCancelled(
  before: Array<{ id: string; lines: Array<{ orderLineId: string; cancelled: boolean }> }>,
  next: Array<{
    id: string
    kotNo: number
    lines: Array<{ orderLineId: string; name: string; cancelled: boolean }>
  }>,
): Array<{ kotNo: number; name: string }> {
  const was = new Set<string>()
  const known = new Set<string>()
  for (const k of before)
    for (const l of k.lines) {
      known.add(`${k.id}:${l.orderLineId}`)
      if (l.cancelled) was.add(`${k.id}:${l.orderLineId}`)
    }
  const out: Array<{ kotNo: number; name: string }> = []
  for (const k of next)
    for (const l of k.lines) {
      const key = `${k.id}:${l.orderLineId}`
      if (l.cancelled && known.has(key) && !was.has(key)) out.push({ kotNo: k.kotNo, name: l.name })
    }
  return out
}

/** Cards across the rail (CR-2): as many as fit at 290 px or more each (4 at 1280 px), at least 1. */
export function railColumns(width: number, minCard = 290, gap = 14): number {
  return Math.max(1, Math.floor((width + gap) / (minCard + gap)))
}

/** Tickets whose right edge is beyond the visible right edge of the rail ("N more tickets →"). */
export function ticketsBeyond(cardRights: readonly number[], visibleRight: number): number {
  return itemsBelow(cardRights, visibleRight)
}

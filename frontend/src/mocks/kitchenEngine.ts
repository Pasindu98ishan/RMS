/**
 * Mock kitchen engine (m1.3-scope.md §1, §3): KOT steps with timestamps, the 10 s undo window, the
 * order status mapping (P1-ORD-09) and the kitchenReady flag (P1-KDS-03). Pure functions over the
 * mock order; the handlers persist and publish. The real backend is authoritative.
 */
import type { KitchenKot, Kot, KotNextStatus, KotStatus, OrderStatus } from '@/api/types'
import { modeOf, type MockOrder } from './orderEngine'

export const UNDO_MS = 10_000

/** What the mock keeps per KOT beyond the order's Kot (times, undo, version). */
export interface KotMeta {
  version: number
  preparingAt?: string
  readyAt?: string
  handedOverAt?: string
  /** The last step, while it can be undone. */
  undo?: { from: KotStatus; until: string }
}

const NEXT: Partial<Record<KotStatus, KotNextStatus>> = {
  NEW: 'PREPARING',
  PREPARING: 'READY',
  READY: 'HANDED_OVER',
}
const PREV: Partial<Record<KotStatus, KotStatus>> = {
  PREPARING: 'NEW',
  READY: 'PREPARING',
  HANDED_OVER: 'READY',
}

export const OPEN_KOT: readonly KotStatus[] = ['NEW', 'PREPARING', 'READY']
const FINISHED_ORDER: readonly OrderStatus[] = ['CLOSED', 'MERGED', 'VOID']

export function liveKots(o: MockOrder): Kot[] {
  return o.kots.filter((k) => k.status !== 'CANCELLED')
}

/** At least one READY and none still NEW / PREPARING (contract KitchenReady). */
export function computeKitchenReady(o: MockOrder): boolean {
  const live = liveKots(o)
  return (
    live.some((k) => k.status === 'READY') &&
    !live.some((k) => k.status === 'NEW' || k.status === 'PREPARING')
  )
}

/**
 * Re-derives the order status from its KOTs after a step or an undo (P1-ORD-09):
 * takeaway / delivery: first PREPARING -> PREPARING, all READY -> READY (delivery with a rider: ASSIGNED);
 * dine-in: keeps SENT_TO_KITCHEN while cooking, all HANDED_OVER -> SERVED. Returns whether the order
 * just became kitchen-ready (fire ORDER_READY).
 */
export function syncOrder(o: MockOrder): { becameReady: boolean } {
  const before = o.kitchenReady
  const live = liveKots(o)
  const mode = modeOf(o)
  const started = live.some((k) => k.status !== 'NEW')
  const allReady = live.length > 0 && live.every((k) => k.status === 'READY' || k.status === 'HANDED_OVER')
  const allHanded = live.length > 0 && live.every((k) => k.status === 'HANDED_OVER')

  if (mode === 'DINE_IN') {
    if (allHanded && o.status === 'SENT_TO_KITCHEN') o.status = 'SERVED'
    else if (!allHanded && o.status === 'SERVED') o.status = 'SENT_TO_KITCHEN'
  } else if (['SENT_TO_KITCHEN', 'PREPARING', 'READY', 'ASSIGNED'].includes(o.status)) {
    if (allReady) {
      if (o.status !== 'ASSIGNED') o.status = mode === 'DELIVERY' && o.delivery?.rider ? 'ASSIGNED' : 'READY'
    } else {
      o.status = started ? 'PREPARING' : 'SENT_TO_KITCHEN'
    }
  }
  o.kitchenReady = computeKitchenReady(o)
  return { becameReady: o.kitchenReady && !before }
}

export type StepResult =
  { ok: true; unchanged: boolean } | { ok: false; status: 409; code: string; detail: string }

/** One forward step; a repeat of the current status is a harmless double tap. */
export function stepKot(o: MockOrder, k: Kot, meta: KotMeta, to: KotNextStatus, now: Date): StepResult {
  if (FINISHED_ORDER.includes(o.status))
    return { ok: false, status: 409, code: 'ILLEGAL_STATUS_TRANSITION', detail: 'This order is closed.' }
  if (k.status === to) return { ok: true, unchanged: true }
  if (NEXT[k.status] !== to) {
    return {
      ok: false,
      status: 409,
      code: 'ILLEGAL_STATUS_TRANSITION',
      detail: `KOT ${k.kotNo} is ${k.status.toLowerCase().replace(/_/g, ' ')}; it cannot go to ${to.toLowerCase().replace(/_/g, ' ')}.`,
    }
  }
  const at = now.toISOString()
  meta.undo = { from: k.status, until: new Date(now.getTime() + UNDO_MS).toISOString() }
  k.status = to
  if (to === 'PREPARING') meta.preparingAt = at
  if (to === 'READY') meta.readyAt = at
  if (to === 'HANDED_OVER') meta.handedOverAt = at
  meta.version += 1
  return { ok: true, unchanged: false }
}

/** Puts the KOT back one step if the last step is less than 10 s old (decision 1). */
export function undoKot(k: Kot, meta: KotMeta, now: Date): StepResult {
  if (k.status === 'NEW' || !PREV[k.status] || !meta.undo)
    return {
      ok: false,
      status: 409,
      code: k.status === 'NEW' ? 'ILLEGAL_STATUS_TRANSITION' : 'UNDO_EXPIRED',
      detail: k.status === 'NEW' ? 'There is nothing to undo.' : 'Too late to undo (10 seconds).',
    }
  if (Date.parse(meta.undo.until) <= now.getTime())
    return { ok: false, status: 409, code: 'UNDO_EXPIRED', detail: 'Too late to undo (10 seconds).' }
  const from = k.status
  k.status = meta.undo.from
  if (from === 'PREPARING') delete meta.preparingAt
  if (from === 'READY') delete meta.readyAt
  if (from === 'HANDED_OVER') delete meta.handedOverAt
  delete meta.undo
  meta.version += 1
  return { ok: true, unchanged: false }
}

/** The KitchenKot read model: ordering point and "other kitchens" computed on read (decision 6). */
export function kitchenKotOut(
  o: MockOrder,
  k: Kot,
  meta: KotMeta,
  station: { name: string; targetPrepMinutes: number } | undefined,
  stationName: (id: string) => string,
  now: Date,
): KitchenKot {
  const others = [
    ...new Set(
      liveKots(o)
        .filter((x) => x.kitchenStationId !== k.kitchenStationId)
        .map((x) => stationName(x.kitchenStationId)),
    ),
  ]
  const customerName = o.customer?.name ?? o.takeaway?.takeawayName
  const out: KitchenKot = {
    id: k.id,
    kotNo: k.kotNo,
    orderId: o.id,
    orderNo: o.orderNo,
    orderType: o.orderType,
    status: k.status,
    resent: Boolean(k.resent),
    kitchenStationId: k.kitchenStationId,
    kitchenStationName: station?.name ?? k.kitchenStationName,
    targetPrepMinutes: station?.targetPrepMinutes ?? 15,
    sentAt: k.sentAt,
    otherKitchens: others.length > 0,
    lines: k.lines.map((l) => ({
      orderLineId: l.orderLineId,
      name: l.name,
      qty: l.qty,
      modifierNames: l.modifierNames ?? [],
      cancelled: l.cancelled,
      ...(l.note ? { note: l.note } : {}),
    })),
    version: meta.version,
  }
  if (o.serviceMode) out.serviceMode = o.serviceMode
  if (o.dineIn) out.tableNumber = o.dineIn.tableNumber
  if (customerName) out.customerName = customerName
  if (o.takeaway?.tokenNo) out.tokenNo = o.takeaway.tokenNo
  if (o.orderingPoint) out.orderingPointName = o.orderingPoint.name
  if (others.length) out.otherKitchenNames = others
  if (meta.preparingAt) out.preparingAt = meta.preparingAt
  if (meta.readyAt) {
    out.readyAt = meta.readyAt
    out.prepSeconds = Math.max(0, Math.round((Date.parse(meta.readyAt) - Date.parse(k.sentAt)) / 1000))
  }
  if (meta.handedOverAt) out.handedOverAt = meta.handedOverAt
  if (meta.undo && Date.parse(meta.undo.until) > now.getTime()) out.undoUntil = meta.undo.until
  return out
}

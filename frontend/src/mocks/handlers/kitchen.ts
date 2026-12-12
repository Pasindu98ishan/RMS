/**
 * Mock kitchen API (contract 0.5.0, m1.3-scope.md): station-scoped KOT lists, steps with the order
 * status mapping and ORDER_READY, 10 s undo, resend, heartbeat and station status. The offline check
 * (30 s without a heartbeat) runs in every mock tab (startKitchenScheduler).
 */
import type { Kot } from '@/api/types'
import { audit, db, nextNumber, newId, nowIso, persist } from '../db'
import { publishKot, publishOrderReady, publishOrders, publishStation } from '../events'
import { http, latency, mustCaller, notFound, problem, validation, type Caller } from '../http'
import { OPEN_KOT, kitchenKotOut, stepKot, syncOrder, undoKot, type KotMeta } from '../kitchenEngine'
import type { MockOrder } from '../orderEngine'
import { recalc } from '../orderEngine'

export const HEARTBEAT_SECONDS = 10
export const OFFLINE_AFTER_SECONDS = 30
const DONE_WINDOW_MS = 2 * 3600_000

function permsOf(request: Request): string[] {
  const token = request.headers.get('Authorization')?.replace(/^Bearer\s+/i, '') ?? ''
  return db.accessTokens[token]?.permissions ?? []
}

const stationName = (id: string) => db.stations.find((s) => s.id === id)?.name ?? ''

function findKot(kotId: string): { o: MockOrder; k: Kot } | null {
  for (const o of db.orders) {
    const k = o.kots.find((x) => x.id === kotId)
    if (k) return { o, k }
  }
  return null
}

const metaOf = (k: Kot): KotMeta => (db.kotMeta[k.id] ??= { version: 1 })

function kotOut(o: MockOrder, k: Kot) {
  return kitchenKotOut(
    o,
    k,
    metaOf(k),
    db.stations.find((s) => s.id === k.kitchenStationId),
    stationName,
    new Date(),
  )
}

/**
 * The station a call may read: a Kitchen terminal's own station (another one only with KDS_VIEW_ALL);
 * other callers must name one. Returns a Response on refusal.
 */
function stationFor(c: Caller, request: Request, asked: string | null): string | Response {
  const own = c.terminal?.type === 'KITCHEN' ? c.terminal.kitchenStationId : undefined
  const viewAll = permsOf(request).includes('KDS_VIEW_ALL')
  const id = asked ?? own
  if (!id) return validation([{ field: 'stationId', message: 'Choose a kitchen station' }])
  if (!db.stations.some((s) => s.id === id))
    return validation([{ field: 'stationId', message: 'Unknown kitchen station' }])
  if (own && id !== own && !viewAll)
    return problem(403, 'FORBIDDEN', 'This screen shows its own kitchen station only.')
  if (!own && !viewAll) return problem(403, 'FORBIDDEN', 'You may not view kitchen screens.')
  return id
}

/** Stepping: only a Kitchen terminal of the KOT's own station (or a non-kitchen terminal with KDS_OPERATE). */
function mayOperate(c: Caller, k: Kot): Response | null {
  const own = c.terminal?.type === 'KITCHEN' ? c.terminal.kitchenStationId : undefined
  if (own && own !== k.kitchenStationId)
    return problem(403, 'FORBIDDEN', 'This ticket belongs to another kitchen station.')
  return null
}

function afterKotChange(o: MockOrder, k: Kot): void {
  const { becameReady } = syncOrder(o)
  recalc(o)
  o.version += 1
  o.updatedAt = nowIso()
  persist()
  publishKot(o, k, 'KOT_UPDATED')
  publishOrders([o])
  if (becameReady) publishOrderReady(o)
}

export const kitchenHandlers = [
  http.get('/kots', async ({ query, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const station = stationFor(c, request, query.get('stationId'))
    if (station instanceof Response) return response.untyped(station)
    const status = query.get('status')
    const list = db.orders
      .flatMap((o) => o.kots.map((k) => ({ o, k })))
      .filter(({ k }) => k.kitchenStationId === station && OPEN_KOT.includes(k.status))
      .filter(({ k }) => !status || k.status === status)
      .sort((a, b) => a.k.sentAt.localeCompare(b.k.sentAt) || a.k.kotNo - b.k.kotNo)
      .map(({ o, k }) => kotOut(o, k))
    return response(200).json(list)
  }),

  http.get('/kots/done', async ({ query, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const station = stationFor(c, request, query.get('stationId'))
    if (station instanceof Response) return response.untyped(station)
    const since = Date.now() - DONE_WINDOW_MS
    const list = db.orders
      .flatMap((o) => o.kots.map((k) => ({ o, k })))
      .filter(({ k }) => k.kitchenStationId === station && k.status === 'HANDED_OVER')
      .filter(({ k }) => Date.parse(metaOf(k).handedOverAt ?? '') >= since)
      .map(({ o, k }) => kotOut(o, k))
      .sort((a, b) => (b.handedOverAt ?? '').localeCompare(a.handedOverAt ?? ''))
    return response(200).json(list)
  }),

  http.get('/kots/{kotId}', async ({ params, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const f = findKot(params.kotId)
    if (!f) return response.untyped(notFound('ticket'))
    const station = stationFor(c, request, f.k.kitchenStationId)
    if (station instanceof Response) return response.untyped(station)
    return response(200).json(kotOut(f.o, f.k))
  }),

  http.post('/kots/{kotId}/status', async ({ params, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const f = findKot(params.kotId)
    if (!f) return response.untyped(notFound('ticket'))
    const refused = mayOperate(c, f.k)
    if (refused) return response.untyped(refused)
    const body = await request.json()
    if (!['PREPARING', 'READY', 'HANDED_OVER'].includes(body?.status))
      return response.untyped(
        validation([{ field: 'status', message: 'Send PREPARING, READY or HANDED_OVER' }]),
      )
    const r = stepKot(f.o, f.k, metaOf(f.k), body.status, new Date())
    if (!r.ok)
      return response.untyped(problem(r.status, r.code, r.detail, undefined, 'Not allowed in this status'))
    if (!r.unchanged) afterKotChange(f.o, f.k)
    return response(200).json(kotOut(f.o, f.k))
  }),

  http.post('/kots/{kotId}/undo', async ({ params, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const f = findKot(params.kotId)
    if (!f) return response.untyped(notFound('ticket'))
    const refused = mayOperate(c, f.k)
    if (refused) return response.untyped(refused)
    const r = undoKot(f.k, metaOf(f.k), new Date())
    if (!r.ok) return response.untyped(problem(r.status, r.code, r.detail, undefined, 'Cannot undo'))
    afterKotChange(f.o, f.k)
    return response(200).json(kotOut(f.o, f.k))
  }),

  http.post('/kots/{kotId}/resend', async ({ params, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const f = findKot(params.kotId)
    if (!f) return response.untyped(notFound('ticket'))
    if (['CLOSED', 'MERGED', 'VOID'].includes(f.o.status))
      return response.untyped(
        problem(409, 'ILLEGAL_STATUS_TRANSITION', 'This order is closed; its tickets cannot be resent.'),
      )
    const lines = f.k.lines.filter((l) => !l.cancelled)
    if (!lines.length)
      return response.untyped(
        problem(409, 'ILLEGAL_STATUS_TRANSITION', 'Every line of this ticket is cancelled.'),
      )
    const copy: Kot = {
      id: newId(),
      kotNo: nextNumber('KOT', f.o.businessDate),
      resent: true,
      kitchenStationId: f.k.kitchenStationId,
      kitchenStationName: stationName(f.k.kitchenStationId),
      status: 'NEW',
      sentAt: nowIso(),
      lines: structuredClone(lines),
    }
    f.o.kots.push(copy)
    db.kotMeta[copy.id] = { version: 1 }
    syncOrder(f.o)
    f.o.version += 1
    f.o.updatedAt = nowIso()
    audit('CREATE', 'KOT', {
      actor: c.user,
      terminal: c.terminal,
      entityId: copy.id,
      before: { kotNo: f.k.kotNo },
      after: { kotNo: copy.kotNo, resent: true, orderNo: f.o.orderNo },
      reason: 'Resend to kitchen',
    })
    persist()
    publishKot(f.o, copy, 'KOT_CREATED')
    publishOrders([f.o])
    return response(201).json(kotOut(f.o, copy))
  }),

  http.post('/kitchen/heartbeat', async ({ request, response }) => {
    const c = mustCaller(request)
    const stationId = c.terminal?.type === 'KITCHEN' ? c.terminal.kitchenStationId : undefined
    if (!stationId)
      return response.untyped(problem(403, 'FORBIDDEN', 'Only a kitchen screen sends heartbeats.'))
    if (db.heartbeatPaused[stationId])
      return response.untyped(problem(503, 'MOCK_PAUSED', 'Heartbeat paused (rmsMock.pauseHeartbeat).'))
    const at = nowIso()
    const before = db.heartbeats[stationId]
    db.heartbeats[stationId] = { lastAt: at, connection: 'ONLINE' }
    persist()
    const s = db.stations.find((x) => x.id === stationId)
    if (s && before?.connection === 'OFFLINE') publishStation('STATION_ONLINE', s, at)
    return response(200).json({
      stationId,
      serverTime: at,
      intervalSeconds: HEARTBEAT_SECONDS,
      offlineAfterSeconds: OFFLINE_AFTER_SECONDS,
    })
  }),

  http.get('/kitchen/stations/status', async ({ response }) => {
    await latency()
    checkStations()
    return response(200).json(
      db.stations
        .filter((s) => s.active)
        .sort((a, b) => a.number - b.number)
        .map((s) => {
          const hb = db.heartbeats[s.id]
          return {
            stationId: s.id,
            stationNumber: s.number,
            stationName: s.name,
            active: s.active,
            connection: hb?.connection ?? 'UNKNOWN',
            ...(hb ? { lastHeartbeatAt: hb.lastAt } : {}),
          }
        }),
    )
  }),
]

/** The server's offline check: an ONLINE station without a heartbeat for 30 s goes OFFLINE. */
export function checkStations(now = Date.now()): void {
  let changed = false
  for (const s of db.stations) {
    const hb = db.heartbeats[s.id]
    if (hb?.connection === 'ONLINE' && now - Date.parse(hb.lastAt) > OFFLINE_AFTER_SECONDS * 1000) {
      hb.connection = 'OFFLINE'
      changed = true
      publishStation('STATION_OFFLINE', s, hb.lastAt)
    }
  }
  if (changed) persist()
}

let scheduler: ReturnType<typeof setInterval> | null = null

/** Runs the offline check every 5 s in this tab (decision 3). */
export function startKitchenScheduler(): void {
  if (scheduler) return
  scheduler = setInterval(() => checkStations(), 5000)
}

/**
 * Dev helper (rmsMock.cancelLine): marks line N of order M cancelled on its KOT and tells the station,
 * as a cancel after send will in M1.4 (P1-KDS-04 display only).
 */
export function mockCancelLine(orderNo: number, lineNo: number): boolean {
  const o = db.orders.find((x) => x.orderNo === orderNo && x.status !== 'MERGED')
  const line = o?.lines.find((l) => l.lineNo === lineNo)
  if (!o || !line) return false
  const k = o.kots.find((x) => x.lines.some((l) => l.orderLineId === line.id && !l.cancelled))
  if (!k) return false
  k.lines.forEach((l) => {
    if (l.orderLineId === line.id) l.cancelled = true
  })
  line.status = 'CANCELLED'
  recalc(o)
  o.version += 1
  o.updatedAt = nowIso()
  persist()
  publishKot(o, k, 'KOT_LINE_CANCELLED')
  publishOrders([o])
  return true
}

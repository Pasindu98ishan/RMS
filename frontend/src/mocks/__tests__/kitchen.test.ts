/**
 * The mock kitchen and print backend (contract 0.5.0, m1.3-scope.md): station scope, steps with the
 * order status mapping and ORDER_READY, undo window, resend, heartbeat / offline, print queue.
 */
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { setupServer } from 'msw/node'
import { handlers } from '../handlers'
import { db, resetDb } from '../db'
import { MOCK_PASSWORD } from '../seed'
import { checkStations } from '../handlers/kitchen'
import { createMockTransport } from '@/realtime/mockTransport'
import { ALERTS_TOPIC, kitchenTopic, POS_TOPIC, type ServerEvent } from '@/realtime/types'

const server = setupServer(...handlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterAll(() => server.close())
beforeEach(() => resetDb())

const BASE = `${location.origin}/api/v1`
interface Session {
  token: string
  terminalId: string
}

async function login(username: string, terminalName: string): Promise<Session> {
  const t = db.terminals.find((x) => x.name === terminalName)!
  const res = await fetch(`${BASE}/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Terminal-Id': t.id },
    body: JSON.stringify({ username, password: MOCK_PASSWORD, deviceToken: t.deviceToken }),
  })
  const body = await res.json()
  return { token: body.accessToken, terminalId: t.id }
}

async function call(s: Session, method: string, path: string, body?: unknown) {
  const res = await fetch(`${BASE}${path}`, {
    method,
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${s.token}`,
      'X-Terminal-Id': s.terminalId,
      ...(path.endsWith('/send') || path === '/orders' ? { 'Idempotency-Key': crypto.randomUUID() } : {}),
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  })
  return { status: res.status, body: res.status === 204 ? null : await res.json() }
}

/** Records what the mock publishes, per topic. */
function listen(topics: string[]) {
  const got: Array<{ topic: string; event: ServerEvent }> = []
  const t = createMockTransport()
  // The same tab hears its own events twice (local + BroadcastChannel); clients drop duplicates by id.
  t.start({
    topics,
    onMessage: (topic, event) => {
      if (!got.some((g) => g.event.id === event.id)) got.push({ topic, event })
    },
    onState: () => {},
  })
  return { got, stop: () => t.stop(), names: () => got.map((g) => g.event.event) }
}

const station = (n: number) => db.stations.find((s) => s.number === n)!
const item = (stationNo: number) =>
  db.items.find(
    (i) => i.stationId === station(stationNo).id && i.available && i.active && !i.groupIds.length,
  )!
const freeTable = () =>
  db.tables.find((t) => !db.orders.some((o) => o.dineIn?.tableId === t.id && o.status !== 'CLOSED'))!

/** A dine-in order with one item for each of the given stations, sent to the kitchen. */
async function sentOrder(cashier: Session, stations: number[]) {
  let o = (
    await call(cashier, 'POST', '/orders', {
      orderType: 'DINE_IN',
      dineIn: { tableId: freeTable().id, guests: 2 },
    })
  ).body
  for (const n of stations)
    o = (
      await call(cashier, 'POST', `/orders/${o.id}/lines`, {
        menuItemId: item(n).id,
        qty: 1,
        version: o.version,
      })
    ).body
  return (await call(cashier, 'POST', `/orders/${o.id}/send`, { version: o.version })).body
}

describe('mock kitchen', { timeout: 20_000 }, () => {
  afterEach(() => vi.useRealTimers())

  it('P1-KOT-01 P1-KOT-03 an order for 3 stations makes 3 KOTs; each screen sees only its own, with the "other kitchens" note', async () => {
    const cashier = await login('cashier1', 'Cashier counter')
    const rec = listen([kitchenTopic(station(1).id), kitchenTopic(station(2).id)])
    const order = await sentOrder(cashier, [1, 2, 3])
    expect(order.kots).toHaveLength(3)
    expect(rec.got.filter((g) => g.event.event === 'KOT_CREATED').map((g) => g.topic)).toEqual([
      kitchenTopic(station(1).id),
      kitchenTopic(station(2).id),
    ])
    rec.stop()

    const k1 = await login('kitchen1', 'Kitchen 1 screen')
    const list = (await call(k1, 'GET', '/kots')).body as Array<{
      orderId: string
      kitchenStationId: string
      otherKitchens: boolean
      otherKitchenNames: string[]
    }>
    const mine = list.filter((k) => k.orderId === order.id)
    expect(mine).toHaveLength(1)
    expect(list.every((k) => k.kitchenStationId === station(1).id)).toBe(true)
    expect(mine[0]!.otherKitchens).toBe(true)
    expect(mine[0]!.otherKitchenNames).toEqual([station(2).name, station(3).name])
    // Another station's list is refused for a kitchen terminal.
    expect((await call(k1, 'GET', `/kots?stationId=${station(2).id}`)).status).toBe(403)
  })

  it('P1-KDS-03 P1-ORD-09 ORDER_READY fires only after the last station is READY; all handed over -> SERVED', async () => {
    const cashier = await login('cashier1', 'Cashier counter')
    const order = await sentOrder(cashier, [1, 2])
    const k1 = await login('kitchen1', 'Kitchen 1 screen')
    const k2 = await login('kitchen2', 'Kitchen 2 screen')
    const kot1 = order.kots.find((k: { kitchenStationId: string }) => k.kitchenStationId === station(1).id)
    const kot2 = order.kots.find((k: { kitchenStationId: string }) => k.kitchenStationId === station(2).id)
    const rec = listen([POS_TOPIC])

    expect((await call(k1, 'POST', `/kots/${kot1.id}/status`, { status: 'PREPARING' })).body.status).toBe(
      'PREPARING',
    )
    const ready1 = await call(k1, 'POST', `/kots/${kot1.id}/status`, { status: 'READY' })
    expect(ready1.body.undoUntil).toBeTruthy()
    expect(ready1.body.prepSeconds).toBeGreaterThanOrEqual(0)
    expect(rec.names()).not.toContain('ORDER_READY')
    // Kitchen 1 may not step Kitchen 2's ticket.
    expect((await call(k1, 'POST', `/kots/${kot2.id}/status`, { status: 'PREPARING' })).status).toBe(403)
    // A jump is refused; a repeat is a harmless double tap.
    expect((await call(k2, 'POST', `/kots/${kot2.id}/status`, { status: 'READY' })).status).toBe(409)
    await call(k2, 'POST', `/kots/${kot2.id}/status`, { status: 'PREPARING' })
    expect((await call(k2, 'POST', `/kots/${kot2.id}/status`, { status: 'PREPARING' })).status).toBe(200)
    await call(k2, 'POST', `/kots/${kot2.id}/status`, { status: 'READY' })
    expect(rec.names().filter((n) => n === 'ORDER_READY')).toHaveLength(1)
    expect(rec.names()).toContain('KOT_STATUS_CHANGED')

    let o = (await call(cashier, 'GET', `/orders/${order.id}`)).body
    expect(o.kitchenReady).toBe(true)
    expect(o.status).toBe('SENT_TO_KITCHEN') // dine-in keeps its status while cooking
    const readyList = (await call(cashier, 'GET', '/orders?kitchenReady=true')).body
    expect(readyList.items.map((x: { id: string }) => x.id)).toContain(order.id)

    await call(k1, 'POST', `/kots/${kot1.id}/status`, { status: 'HANDED_OVER' })
    await call(k2, 'POST', `/kots/${kot2.id}/status`, { status: 'HANDED_OVER' })
    o = (await call(cashier, 'GET', `/orders/${order.id}`)).body
    expect(o.status).toBe('SERVED')
    expect(o.kitchenReady).toBe(false)
    const done = (await call(k1, 'GET', '/kots/done')).body
    expect(done.map((k: { id: string }) => k.id)).toContain(kot1.id)
    rec.stop()
  })

  it('P1-KDS-02 undo works within 10 s and is refused after', async () => {
    const cashier = await login('cashier1', 'Cashier counter')
    const order = await sentOrder(cashier, [1])
    const k1 = await login('kitchen1', 'Kitchen 1 screen')
    const kot = order.kots[0]
    await call(k1, 'POST', `/kots/${kot.id}/status`, { status: 'PREPARING' })
    const undone = await call(k1, 'POST', `/kots/${kot.id}/undo`)
    expect(undone.status).toBe(200)
    expect(undone.body.status).toBe('NEW')
    expect((await call(k1, 'POST', `/kots/${kot.id}/undo`)).status).toBe(409)

    await call(k1, 'POST', `/kots/${kot.id}/status`, { status: 'PREPARING' })
    db.kotMeta[kot.id]!.undo!.until = new Date(Date.now() - 1).toISOString()
    const late = await call(k1, 'POST', `/kots/${kot.id}/undo`)
    expect(late.status).toBe(409)
    expect(late.body.code).toBe('UNDO_EXPIRED')
  })

  it('P1-KDS-04 resend makes a RESENT copy with a new KOT number on the same station', async () => {
    const cashier = await login('cashier1', 'Cashier counter')
    const order = await sentOrder(cashier, [3])
    const rec = listen([kitchenTopic(station(3).id)])
    const r = await call(cashier, 'POST', `/kots/${order.kots[0].id}/resend`)
    expect(r.status).toBe(201)
    expect(r.body.resent).toBe(true)
    expect(r.body.kotNo).toBeGreaterThan(order.kots[0].kotNo)
    expect(r.body.kitchenStationId).toBe(station(3).id)
    expect(rec.names()).toEqual(['KOT_CREATED'])
    const o = (await call(cashier, 'GET', `/orders/${order.id}`)).body
    expect(o.kots.filter((k: { resent?: boolean }) => k.resent)).toHaveLength(1)
    // A kitchen user cannot resend (ORDER_CREATE).
    const k3 = await login('kitchen3', 'Kitchen 3 screen')
    expect((await call(k3, 'POST', `/kots/${order.kots[0].id}/resend`)).status).toBe(403)
    rec.stop()
  })

  it('P1-KDS-06 heartbeat -> ONLINE; 30 s without one -> STATION_OFFLINE; the next one -> STATION_ONLINE', async () => {
    const cashier = await login('cashier1', 'Cashier counter')
    const k2 = await login('kitchen2', 'Kitchen 2 screen')
    const before = (await call(cashier, 'GET', '/kitchen/stations/status')).body
    expect(before.map((s: { connection: string }) => s.connection)).toEqual(['UNKNOWN', 'UNKNOWN', 'UNKNOWN'])

    const hb = await call(k2, 'POST', '/kitchen/heartbeat')
    expect(hb.body).toMatchObject({ stationId: station(2).id, intervalSeconds: 10, offlineAfterSeconds: 30 })
    expect((await call(cashier, 'GET', '/kitchen/stations/status')).body[1].connection).toBe('ONLINE')
    // A POS terminal does not send heartbeats.
    expect((await call(cashier, 'POST', '/kitchen/heartbeat')).status).toBe(403)

    const rec = listen([ALERTS_TOPIC])
    const last = Date.parse(db.heartbeats[station(2).id]!.lastAt)
    checkStations(last + 29_000)
    expect(rec.names()).toEqual([])
    checkStations(last + 31_000)
    expect(rec.names()).toEqual(['STATION_OFFLINE'])
    expect((await call(cashier, 'GET', '/kitchen/stations/status')).body[1].connection).toBe('OFFLINE')
    await call(k2, 'POST', '/kitchen/heartbeat')
    expect(rec.names()).toEqual(['STATION_OFFLINE', 'STATION_ONLINE'])
    rec.stop()
  })
})

describe('mock counter items and takeaway token (CR-1, CR-3)', { timeout: 20_000 }, () => {
  it('CR-3 counter lines make no KOT; a dine-in order of counter items only is served on send', async () => {
    const cashier = await login('cashier1', 'Cashier counter')
    const water = db.items.find((i) => i.code === 'BV10')!
    expect(water.counterItem).toBe(true)
    let o = (
      await call(cashier, 'POST', '/orders', {
        orderType: 'DINE_IN',
        dineIn: { tableId: freeTable().id, guests: 1 },
      })
    ).body
    o = (
      await call(cashier, 'POST', `/orders/${o.id}/lines`, {
        menuItemId: water.id,
        qty: 2,
        version: o.version,
      })
    ).body
    expect(o.lines[0].counterItem).toBe(true)
    expect(o.lines[0].kitchenStationId).toBeUndefined()
    const sent = (await call(cashier, 'POST', `/orders/${o.id}/send`, { version: o.version })).body
    expect(sent.kots).toHaveLength(0)
    expect(sent.lines[0].status).toBe('SENT')
    expect(sent.status).toBe('SERVED')

    // Mixed: only the kitchen line gets a KOT.
    let m = (
      await call(cashier, 'POST', '/orders', {
        orderType: 'DINE_IN',
        dineIn: { tableId: freeTable().id, guests: 1 },
      })
    ).body
    m = (
      await call(cashier, 'POST', `/orders/${m.id}/lines`, {
        menuItemId: water.id,
        qty: 1,
        version: m.version,
      })
    ).body
    m = (
      await call(cashier, 'POST', `/orders/${m.id}/lines`, {
        menuItemId: item(1).id,
        qty: 1,
        version: m.version,
      })
    ).body
    const mixed = (await call(cashier, 'POST', `/orders/${m.id}/send`, { version: m.version })).body
    expect(mixed.kots).toHaveLength(1)
    expect(mixed.kots[0].lines.map((l: { name: string }) => l.name)).toEqual([item(1).name])
    expect(mixed.status).toBe('SENT_TO_KITCHEN')
  })

  it('CR-1 takeaway orders get the next token of the day from the server', async () => {
    const cashier = await login('cashier1', 'Cashier counter')
    const a = (await call(cashier, 'POST', '/orders', { orderType: 'TAKEAWAY', takeaway: {} })).body
    const b = (
      await call(cashier, 'POST', '/orders', { orderType: 'TAKEAWAY', takeaway: { takeawayName: 'Ajith' } })
    ).body
    expect(Number(b.takeaway.tokenNo)).toBe(Number(a.takeaway.tokenNo) + 1)
    expect(b.takeaway.takeawayName).toBe('Ajith')
  })
})

describe('mock print queue', { timeout: 20_000 }, () => {
  it('P1-BILL-05 a test receipt is queued, printed by the pretend agent, or fails with PRINT_FAILED and can be retried', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    const owner = await login('owner1', 'Cashier counter')
    const t = db.terminals.find((x) => x.name === 'Cashier counter')!
    const q = await call(owner, 'POST', `/terminals/${t.id}/test-print`)
    expect(q.status).toBe(201)
    expect(q.body).toMatchObject({ type: 'TEST', status: 'QUEUED', attempts: 0 })
    expect(q.body.document).toBeUndefined()
    await vi.advanceTimersByTimeAsync(2000)
    expect((await call(owner, 'GET', `/print-jobs?terminalId=${t.id}`)).body[0].status).toBe('PRINTED')

    db.printerFails[t.id] = true
    const rec = listen([ALERTS_TOPIC])
    const j = (await call(owner, 'POST', `/terminals/${t.id}/test-print`)).body
    await vi.advanceTimersByTimeAsync(2000)
    const failed = (await call(owner, 'GET', '/print-jobs?status=FAILED')).body
    expect(failed.map((x: { id: string }) => x.id)).toEqual([j.id])
    expect(rec.names()).toEqual(['PRINT_FAILED'])
    expect((await call(owner, 'GET', `/print-jobs/${j.id}`)).body.status).toBe('FAILED')
    const retried = await call(owner, 'POST', `/print-jobs/${j.id}/retry`)
    expect(retried.body.status).toBe('QUEUED')
    expect((await call(owner, 'POST', `/print-jobs/${j.id}/retry`)).status).toBe(409)
    // A kitchen screen has no receipt printer.
    const kds = db.terminals.find((x) => x.type === 'KITCHEN')!
    expect((await call(owner, 'POST', `/terminals/${kds.id}/test-print`)).status).toBe(422)
    rec.stop()
    vi.useRealTimers()
  })
})

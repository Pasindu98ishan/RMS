/**
 * The mock order backend (contract 0.4.0): state machine -> allowedActions, takeaway send 409, held
 * orders, table status, idempotent create. Keeps the UI honest until the real backend lands.
 */
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest'
import { setupServer } from 'msw/node'
import { handlers } from '../handlers'
import { db, resetDb } from '../db'
import { MOCK_PASSWORD } from '../seed'
import { allowedActions } from '../orderEngine'

const server = setupServer(...handlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterAll(() => server.close())
beforeEach(() => resetDb())

const BASE = `${location.origin}/api/v1`

interface Session {
  token: string
  terminalId: string
}

async function login(username: string): Promise<Session> {
  const t = db.terminals.find((x) => x.name === 'Cashier counter')!
  const res = await fetch(`${BASE}/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Terminal-Id': t.id },
    body: JSON.stringify({ username, password: MOCK_PASSWORD, deviceToken: t.deviceToken }),
  })
  const body = await res.json()
  return { token: body.accessToken, terminalId: t.id }
}

async function call(
  s: Session,
  method: string,
  path: string,
  body?: unknown,
  extra: Record<string, string> = {},
) {
  const res = await fetch(`${BASE}${path}`, {
    method,
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${s.token}`,
      'X-Terminal-Id': s.terminalId,
      ...extra,
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  })
  return { status: res.status, body: res.status === 204 ? null : await res.json() }
}

const key = () => ({ 'Idempotency-Key': crypto.randomUUID() })
const freeTable = () =>
  db.tables.find((t) => !db.orders.some((o) => o.dineIn?.tableId === t.id && o.status !== 'CLOSED'))!
const item = (code: string) => db.items.find((i) => i.code === code)!

describe('mock orders', () => {
  it('P1-ORD-01 a new dine-in order is OPEN with the actions the state machine allows', async () => {
    const s = await login('cashier1')
    const r = await call(
      s,
      'POST',
      '/orders',
      { orderType: 'DINE_IN', dineIn: { tableId: freeTable().id, guests: 2 } },
      key(),
    )
    expect(r.status).toBe(201)
    expect(r.body.status).toBe('OPEN')
    expect(r.body.allowedActions).toEqual(expect.arrayContaining(['ADD_LINE', 'CHANGE_PRICE_LIST']))
    expect(r.body.allowedActions).not.toContain('SEND_TO_KITCHEN') // nothing pending yet
    expect(r.body.allowedActions).not.toContain('HOLD') // no lines yet
  })

  it('P1-ORD-03 adding a line recalculates the totals on the server and unlocks send and hold', async () => {
    const s = await login('cashier1')
    const o = (
      await call(
        s,
        'POST',
        '/orders',
        { orderType: 'DINE_IN', dineIn: { tableId: freeTable().id, guests: 2 } },
        key(),
      )
    ).body
    const r = await call(s, 'POST', `/orders/${o.id}/lines`, {
      menuItemId: item('SE01').id,
      qty: 2,
      version: o.version,
    })
    expect(r.status).toBe(200)
    expect(r.body.subtotal).toBe('240.00')
    expect(r.body.serviceCharge).toBe('24.00')
    expect(r.body.total).toBe('264.00')
    expect(r.body.allowedActions).toEqual(expect.arrayContaining(['SEND_TO_KITCHEN', 'HOLD']))
  })

  it('P1-ORD-04 required modifier groups are enforced with the group name', async () => {
    const s = await login('cashier1')
    const o = (
      await call(
        s,
        'POST',
        '/orders',
        { orderType: 'DINE_IN', dineIn: { tableId: freeTable().id, guests: 1 } },
        key(),
      )
    ).body
    const r = await call(s, 'POST', `/orders/${o.id}/lines`, {
      menuItemId: item('RC01').id,
      qty: 1,
      version: o.version,
    })
    expect(r.status).toBe(422)
    expect(JSON.stringify(r.body)).toContain('Spice level')
  })

  it('P1-ORD-07 sending a takeaway order is refused with 409 (sent after payment, M1.4)', async () => {
    const s = await login('cashier1')
    const o = (
      await call(s, 'POST', '/orders', { orderType: 'TAKEAWAY', takeaway: { takeawayName: 'Ajith' } }, key())
    ).body
    const added = (
      await call(s, 'POST', `/orders/${o.id}/lines`, {
        menuItemId: item('SE01').id,
        qty: 1,
        version: o.version,
      })
    ).body
    expect(added.allowedActions).not.toContain('SEND_TO_KITCHEN')
    const r = await call(s, 'POST', `/orders/${o.id}/send`, { version: added.version }, key())
    expect(r.status).toBe(409)
    expect(r.body.detail).toBe('Takeaway orders are sent to the kitchen only after payment.')
  })

  it('P1-ORD-02 hold leaves only RECALL; recall restores editing; held orders are listed with held=true', async () => {
    const s = await login('cashier1')
    const o = (await call(s, 'POST', '/orders', { orderType: 'TAKEAWAY', takeaway: {} }, key())).body
    expect(o.takeaway.tokenNo).toMatch(/^\d+$/) // CR-1: the server gives the token
    const a = (
      await call(s, 'POST', `/orders/${o.id}/lines`, {
        menuItemId: item('SE01').id,
        qty: 1,
        version: o.version,
      })
    ).body
    const held = await call(s, 'POST', `/orders/${o.id}/hold`, { version: a.version })
    expect(held.body.held).toBe(true)
    expect(held.body.allowedActions).toEqual(['RECALL'])
    const list = await call(s, 'GET', '/orders?held=true')
    expect(list.body.items.map((x: { id: string }) => x.id)).toContain(o.id)
    const back = await call(s, 'POST', `/orders/${o.id}/recall`, { version: held.body.version })
    expect(back.body.held).toBe(false)
    expect(back.body.allowedActions).toContain('ADD_LINE')
  })

  it('P1-ORD-09 send creates a KOT per station, marks lines SENT, and the table shows OCCUPIED', async () => {
    const s = await login('cashier1')
    const table = freeTable()
    const o = (
      await call(
        s,
        'POST',
        '/orders',
        { orderType: 'DINE_IN', dineIn: { tableId: table.id, guests: 2 } },
        key(),
      )
    ).body
    let v = o.version
    for (const code of ['SE01', 'BV06']) {
      const r = (
        await call(s, 'POST', `/orders/${o.id}/lines`, { menuItemId: item(code).id, qty: 1, version: v })
      ).body
      v = r.version
    }
    const sent = await call(s, 'POST', `/orders/${o.id}/send`, { version: v }, key())
    expect(sent.status).toBe(200)
    expect(sent.body.status).toBe('SENT_TO_KITCHEN')
    expect(sent.body.lines.every((l: { status: string }) => l.status === 'SENT')).toBe(true)
    expect(sent.body.kots.length).toBe(2)
    expect(sent.body.allowedActions).toContain('MARK_SERVED')
    const st = await call(s, 'GET', '/tables/status')
    expect(st.body.find((x: { tableId: string }) => x.tableId === table.id).status).toBe('OCCUPIED')
  })

  it('P1-ORD-06 creating twice with the same Idempotency-Key returns the same order; another body is 422', async () => {
    const s = await login('cashier1')
    const k = key()
    const body = { orderType: 'TAKEAWAY', takeaway: { takeawayName: 'Once' } }
    const a = await call(s, 'POST', '/orders', body, k)
    const b = await call(s, 'POST', '/orders', body, k)
    expect(b.body.id).toBe(a.body.id)
    const c = await call(
      s,
      'POST',
      '/orders',
      { orderType: 'TAKEAWAY', takeaway: { takeawayName: 'Other' } },
      k,
    )
    expect(c.status).toBe(422)
    expect(c.body.code).toBe('IDEMPOTENCY_MISMATCH')
  })

  it('P1-ORD-02 non-dine-in orders need ORDER_CREATE_NON_DINE_IN (403 for a role without it)', async () => {
    const s = await login('cashier1')
    const role = db.roles.find((r) => r.key === 'CASHIER')!
    role.permissionCodes = role.permissionCodes.filter((c) => c !== 'ORDER_CREATE_NON_DINE_IN')
    const s2 = await login('cashier1')
    const r = await call(
      s2,
      'POST',
      '/orders',
      { orderType: 'TAKEAWAY', takeaway: { takeawayName: 'x' } },
      key(),
    )
    expect(r.status).toBe(403)
    expect(s.token).toBeTruthy()
  })

  it('P1-ORD-08 a price list change after send needs a manager approval', async () => {
    const s = await login('cashier1')
    const seeded = db.orders.find((o) => o.orderNo === 1)!
    const cur = (await call(s, 'GET', `/orders/${seeded.id}`)).body
    const noApproval = await call(s, 'POST', `/orders/${seeded.id}/price-list`, {
      priceList: 'FOREIGN',
      version: cur.version,
    })
    expect(noApproval.status).toBe(403)
    const ok = await call(s, 'POST', `/orders/${seeded.id}/price-list`, {
      priceList: 'FOREIGN',
      version: cur.version,
      approval: { approverUsername: 'manager1', pin: db.users.find((u) => u.username === 'manager1')!.pin },
    })
    expect(ok.status).toBe(200)
    expect(ok.body.priceList).toBe('FOREIGN')
  })

  it('P1-CRD-01 a credit order needs an ACTIVE customer (409 CUSTOMER_BLOCKED)', async () => {
    const s = await login('cashier1')
    const blocked = db.customers.find((c) => c.creditStatus === 'BLOCKED')!
    const r = await call(
      s,
      'POST',
      '/orders',
      {
        orderType: 'CREDIT',
        serviceMode: 'DINE_IN',
        customerId: blocked.id,
        dineIn: { tableId: freeTable().id, guests: 1 },
      },
      key(),
    )
    expect(r.status).toBe(409)
    expect(r.body.code).toBe('CUSTOMER_BLOCKED')
  })

  it('P1-DEL the allowedActions follow the delivery stages', () => {
    const d = db.orders.find((o) => o.orderType === 'DELIVERY')!
    const perms = ['ORDER_CREATE', 'ORDER_VIEW', 'DELIVERY_MANAGE']
    expect(allowedActions(d, perms)).toContain('ASSIGN_RIDER')
    expect(allowedActions(d, perms)).not.toContain('MARK_PICKED_UP')
    expect(allowedActions(d, ['ORDER_CREATE', 'ORDER_VIEW'])).not.toContain('ASSIGN_RIDER')
    d.status = 'READY'
    d.delivery!.rider = { id: 'r', name: 'R', phone: '0771234501' }
    expect(allowedActions(d, perms)).toContain('MARK_PICKED_UP')
    d.status = 'PICKED_UP'
    expect(allowedActions(d, perms)).toContain('MARK_DELIVERED')
  })
})

describe('mock customers and riders', () => {
  it('P1-DEL-01 finds a customer by phone, quick-creates one, and refuses a duplicate phone', async () => {
    const s = await login('cashier1')
    const found = await call(s, 'GET', '/customers?phone=0771111111')
    expect(found.body.items).toHaveLength(1)
    const made = await call(s, 'POST', '/customers', {
      name: 'New Person',
      phone: '0779999999',
      address: '1 Road',
    })
    expect(made.status).toBe(201)
    expect(made.body.creditStatus).toBe('ACTIVE')
    const dup = await call(s, 'POST', '/customers', {
      name: 'Other',
      phone: '077 999 9999',
      address: '2 Road',
    })
    expect(dup.status).toBe(409)
    expect(dup.body.code).toBe('CUSTOMER_PHONE_TAKEN')
  })

  it('P1-CRD-01 blocking a customer is a full PUT with the current version', async () => {
    const s = await login('cashier1')
    const c = db.customers[0]!
    const r = await call(s, 'PUT', `/customers/${c.id}`, {
      name: c.name,
      phone: c.phone,
      address: c.address,
      creditStatus: 'BLOCKED',
      version: c.version,
    })
    expect(r.body.creditStatus).toBe('BLOCKED')
    const stale = await call(s, 'PUT', `/customers/${c.id}`, {
      name: c.name,
      phone: c.phone,
      address: c.address,
      creditStatus: 'ACTIVE',
      version: c.version,
    })
    expect(stale.status).toBe(409)
  })
})

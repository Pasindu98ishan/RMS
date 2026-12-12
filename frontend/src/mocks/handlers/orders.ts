/**
 * Mock order API (contract 0.4.0, m1.2-scope.md): realistic state machine, allowedActions, 409s,
 * held orders, table status, idempotent create / send / split, and ORDER_CHANGED /
 * TABLE_STATUS_CHANGED events (over a BroadcastChannel in mock mode).
 */
import type { FieldError } from '@/api/errors'
import type { Kot, Order, OrderLine, OrderLineModifier, OrderStatus, PriceList } from '@/api/types'
import { colomboDate } from '@/utils/time'
import { audit, db, newId, nextNumber, nowIso, persist } from '../db'
import { publishKot, publishOrderReady, publishOrders } from '../events'
import { syncOrder } from '../kitchenEngine'
import {
  http,
  latency,
  mustCaller,
  notFound,
  paginate,
  problem,
  validation,
  versionConflict,
  type Caller,
} from '../http'
import {
  allowedActions,
  isOpen,
  modeOf,
  openOrdersOnTable,
  orderOut,
  recalc,
  renumber,
  summaryOut,
  tableStatuses,
  type MockOrder,
} from '../orderEngine'

const MONEY_RE = /^\d{1,10}\.\d{2}$/

// ---------------------------------------------------------------- helpers
function permsOf(request: Request): string[] {
  const token = request.headers.get('Authorization')?.replace(/^Bearer\s+/i, '') ?? ''
  return db.accessTokens[token]?.permissions ?? []
}

const out = (o: MockOrder, request: Request): Order => orderOut(o, permsOf(request))

const illegal = (detail: string) =>
  problem(409, 'ILLEGAL_STATUS_TRANSITION', detail, undefined, 'Not allowed in this status')

function findOrder(id: string): MockOrder | undefined {
  return db.orders.find((o) => o.id === id)
}

/** Version check + action check against the state machine. Returns a Response to send on failure. */
function guard(
  o: MockOrder,
  version: number | undefined,
  action: Order['allowedActions'][number],
  request: Request,
  what: string,
) {
  if (version !== o.version) return versionConflict('order')
  if (!allowedActions(o, permsOf(request)).includes(action)) {
    const perms = permsOf(request)
    const needs: Record<string, string> = {
      MOVE_TABLE: 'ORDER_TABLE_OPS',
      MERGE: 'ORDER_TABLE_OPS',
      SPLIT: 'ORDER_TABLE_OPS',
      ASSIGN_RIDER: 'DELIVERY_MANAGE',
      MARK_PICKED_UP: 'DELIVERY_MANAGE',
      MARK_DELIVERED: 'DELIVERY_MANAGE',
    }
    const perm = needs[action] ?? 'ORDER_CREATE'
    if (!perms.includes(perm)) return problem(403, 'FORBIDDEN', 'You do not have permission to do this.')
    return illegal(
      `${what} is not possible while the order is ${o.held ? 'held' : o.status.toLowerCase().replace(/_/g, ' ')}.`,
    )
  }
  return null
}

function touch(o: MockOrder): void {
  recalc(o)
  o.version += 1
  o.updatedAt = nowIso()
}

const publish = publishOrders

function tableFree(tableId: string, exceptOrderId?: string): boolean {
  return openOrdersOnTable(db.orders, tableId).filter((o) => o.id !== exceptOrderId).length === 0
}

function serviceChargeRate(mode: 'DINE_IN' | 'TAKEAWAY' | 'DELIVERY'): string {
  return db.settings.serviceCharges.rules.find((r) => r.orderType === mode)?.rate ?? '0.00'
}

/** Idempotency: same key + same body -> the stored response; same key + other body -> 422. */
function replay(key: string | null, op: string, body: unknown): Response | null | 'mismatch' {
  if (!key) return null
  const rec = db.idempotency[key]
  if (!rec) return null
  if (rec.op !== op || rec.body !== JSON.stringify(body)) return 'mismatch'
  return Response.json(rec.response, { status: rec.status })
}

function remember(key: string | null, op: string, body: unknown, status: number, response: unknown): void {
  if (key) db.idempotency[key] = { op, body: JSON.stringify(body), status, response }
}

const idempotencyMismatch = () =>
  problem(422, 'IDEMPOTENCY_MISMATCH', 'This request key was already used for a different request.')

/** Price of a menu item on a price list, or null when it has none (FOREIGN without a foreign price). */
function priceOf(itemId: string, list: PriceList): string | null {
  const it = db.items.find((i) => i.id === itemId)
  if (!it) return null
  return list === 'FOREIGN' ? (it.foreignPrice ?? null) : it.localPrice
}

/** Validates the chosen options against the item's groups (required, min / max). */
function resolveModifiers(
  groupIds: string[],
  optionIds: string[],
): { mods: OrderLineModifier[]; errors: FieldError[] } {
  const errors: FieldError[] = []
  const mods: OrderLineModifier[] = []
  const groups = groupIds.map((id) => db.modifierGroups.find((g) => g.id === id)).filter((g) => g && g.active)
  const known = new Set(groups.flatMap((g) => g!.options.map((o) => o.id)))
  optionIds.forEach((id, i) => {
    if (!known.has(id))
      errors.push({ field: `modifierOptionIds[${i}]`, message: 'This option is not offered for this item' })
  })
  for (const g of groups) {
    const chosen = g!.options.filter((o) => optionIds.includes(o.id))
    if (g!.required && chosen.length < Math.max(1, g!.minSelect)) {
      errors.push({ field: 'modifierOptionIds', message: `Choose ${g!.name}` })
    } else if (chosen.length < g!.minSelect) {
      errors.push({ field: 'modifierOptionIds', message: `Choose at least ${g!.minSelect} for ${g!.name}` })
    }
    if (chosen.length > g!.maxSelect) {
      errors.push({ field: 'modifierOptionIds', message: `Choose at most ${g!.maxSelect} for ${g!.name}` })
    }
    chosen.forEach((o) => mods.push({ modifierOptionId: o.id, name: o.name, priceDelta: o.priceDelta }))
  }
  return { mods, errors }
}

function qtyError(qty: unknown): FieldError[] {
  return Number.isInteger(qty) && (qty as number) >= 1 && (qty as number) <= 999
    ? []
    : [{ field: 'qty', message: 'Quantity is a whole number from 1 to 999' }]
}

function noteError(note: unknown): FieldError[] {
  return note !== undefined && (typeof note !== 'string' || note.length > 200)
    ? [{ field: 'note', message: 'Kitchen note is up to 200 characters' }]
    : []
}

function customerRef(id: string) {
  const c = db.customers.find((x) => x.id === id)
  if (!c) return null
  return {
    id: c.id,
    name: c.name,
    phone: c.phone,
    address: c.address,
    ...(c.company ? { company: c.company } : {}),
  }
}

function areaOf(id: string) {
  return db.areas.find((a) => a.id === id && a.active)
}

function caller(request: Request): Caller {
  return mustCaller(request)
}

/** Actions whose body is just the order version (served, hold, recall, picked up, delivered). */
function simpleAction(
  path:
    | '/orders/{orderId}/served'
    | '/orders/{orderId}/hold'
    | '/orders/{orderId}/recall'
    | '/orders/{orderId}/picked-up'
    | '/orders/{orderId}/delivered',
  action: Order['allowedActions'][number],
  what: string,
  apply: (o: MockOrder) => void,
) {
  return http.post(path, async ({ params, request, response }) => {
    await latency()
    const o = findOrder(params.orderId)
    if (!o) return response.untyped(notFound('order'))
    const body = (await request.json()) as { version: number }
    const bad = guard(o, body.version, action, request, what)
    if (bad) return response.untyped(bad)
    apply(o)
    touch(o)
    persist()
    publish([o])
    return response(200).json(out(o, request))
  })
}

// ---------------------------------------------------------------- handlers
export const orderHandlers = [
  http.get('/tables/status', async ({ response }) => {
    await latency()
    return response(200).json(tableStatuses(db.tables, db.orders))
  }),

  http.get('/orders', async ({ query, response }) => {
    await latency()
    const statuses = query.getAll('status') as OrderStatus[]
    const type = query.get('orderType')
    const held = query.get('held')
    const tableId = query.get('tableId')
    const terminalId = query.get('terminalId')
    const kitchenReady = query.get('kitchenReady')
    let list = db.orders.slice()
    // Contract: with status, today's orders in those statuses; without, every live order of any day.
    if (statuses.length)
      list = list.filter((o) => statuses.includes(o.status) && o.businessDate === colomboDate())
    else list = list.filter(isOpen)
    if (type) list = list.filter((o) => o.orderType === type)
    if (held === 'true' || held === 'false') list = list.filter((o) => o.held === (held === 'true'))
    if (tableId) list = list.filter((o) => o.dineIn?.tableId === tableId)
    if (terminalId) list = list.filter((o) => o.terminal.id === terminalId)
    if (kitchenReady === 'true' || kitchenReady === 'false')
      list = list.filter((o) => o.kitchenReady === (kitchenReady === 'true'))
    list.sort((a, b) => b.createdAt.localeCompare(a.createdAt))
    const page = paginate(list.map(summaryOut), query.get('page'), query.get('size'))
    if (!page) return response.untyped(problem(400, 'MALFORMED_REQUEST', 'Bad page or size.'))
    return response(200).json(page)
  }),

  http.post('/orders', async ({ request, response }) => {
    await latency()
    const c = caller(request)
    const perms = permsOf(request)
    const body = await request.json()
    const key = request.headers.get('Idempotency-Key')
    const again = replay(key, 'create', body)
    if (again === 'mismatch') return response.untyped(idempotencyMismatch())
    if (again) return response.untyped(again)

    if (!c.terminal)
      return response.untyped(problem(403, 'TERMINAL_REQUIRED', 'Use a registered counter device for this.'))
    if (body.orderType !== 'DINE_IN' && !perms.includes('ORDER_CREATE_NON_DINE_IN')) {
      return response.untyped(problem(403, 'FORBIDDEN', 'You can create dine-in orders only.'))
    }
    const fe: FieldError[] = []
    if (body.orderType === 'CREDIT' && !body.serviceMode)
      fe.push({ field: 'serviceMode', message: 'Choose how the credit order is served' })
    if (body.orderType !== 'CREDIT' && body.serviceMode)
      fe.push({ field: 'serviceMode', message: 'Only credit orders have a service mode' })
    const mode = modeOf(body)
    const needsCustomer = body.orderType === 'DELIVERY' || body.orderType === 'CREDIT'
    const customer = body.customerId ? customerRef(body.customerId) : null
    if (needsCustomer && !customer) fe.push({ field: 'customerId', message: 'Choose the customer' })
    if (mode === 'DINE_IN') {
      if (!body.dineIn) fe.push({ field: 'dineIn', message: 'Choose the table and the number of guests' })
      else {
        if (!db.tables.some((t) => t.id === body.dineIn?.tableId && t.active))
          fe.push({ field: 'dineIn.tableId', message: 'Choose an active table' })
        if (!Number.isInteger(body.dineIn.guests) || body.dineIn.guests < 1 || body.dineIn.guests > 999) {
          fe.push({ field: 'dineIn.guests', message: 'Guests is a whole number from 1 to 999' })
        }
      }
    }
    // CR-1: the takeaway token comes from the server; the name is optional.
    if (mode === 'DELIVERY') {
      if (!body.delivery?.address?.trim())
        fe.push({ field: 'delivery.address', message: 'Enter the delivery address' })
      if (!body.delivery?.deliveryAreaId || !areaOf(body.delivery.deliveryAreaId)) {
        fe.push({ field: 'delivery.deliveryAreaId', message: 'Choose an active delivery area' })
      }
    }
    if (fe.length) return response.untyped(validation(fe))
    if (
      body.orderType === 'CREDIT' &&
      db.customers.find((x) => x.id === body.customerId)?.creditStatus === 'BLOCKED'
    ) {
      return response.untyped(problem(409, 'CUSTOMER_BLOCKED', 'This customer is blocked from credit.'))
    }
    if (mode === 'DINE_IN' && body.dineIn && !tableFree(body.dineIn.tableId)) {
      const t = db.tables.find((x) => x.id === body.dineIn?.tableId)
      return response.untyped(problem(409, 'TABLE_OCCUPIED', `Table ${t?.number} already has an open order.`))
    }
    const date = colomboDate()
    const now = nowIso()
    const table = body.dineIn ? db.tables.find((t) => t.id === body.dineIn?.tableId) : undefined
    const area = body.delivery ? areaOf(body.delivery.deliveryAreaId) : undefined
    const op = db.orderingPoints.find((p) => p.id === c.terminal?.orderingPointId)
    const o: MockOrder = {
      id: newId(),
      orderNo: nextNumber('ORDER', date),
      businessDate: date,
      orderType: body.orderType,
      ...(body.serviceMode ? { serviceMode: body.serviceMode } : {}),
      status: 'OPEN',
      priceList: body.priceList ?? 'LOCAL',
      held: false,
      kitchenReady: false,
      terminal: { id: c.terminal.id, name: c.terminal.name },
      ...(op ? { orderingPoint: { ...op } } : {}),
      ...(customer ? { customer } : {}),
      ...(table && body.dineIn
        ? {
            dineIn: {
              tableId: table.id,
              tableNumber: table.number,
              guests: body.dineIn.guests,
              ...(body.dineIn.waiterName?.trim() ? { waiterName: body.dineIn.waiterName.trim() } : {}),
            },
          }
        : {}),
      ...(mode === 'TAKEAWAY'
        ? {
            takeaway: {
              ...(body.takeaway?.takeawayName?.trim()
                ? { takeawayName: body.takeaway.takeawayName.trim() }
                : {}),
              tokenNo: String(nextNumber('TOKEN', date)),
            },
          }
        : {}),
      ...(area && body.delivery
        ? {
            delivery: {
              address: body.delivery.address.trim(),
              deliveryAreaId: area.id,
              deliveryAreaName: area.name,
              deliveryFee: area.fee,
            },
          }
        : {}),
      lines: [],
      kots: [],
      subtotal: '0.00',
      serviceChargeRate: serviceChargeRate(mode),
      serviceCharge: '0.00',
      discountTotal: '0.00',
      taxRate: '0.00',
      taxTotal: '0.00',
      total: '0.00',
      createdBy: { id: c.user.id, username: c.user.username, fullName: c.user.fullName },
      createdAt: now,
      updatedAt: now,
      version: 1,
    }
    recalc(o)
    db.orders.push(o)
    audit('CREATE', 'ORDER', {
      actor: c.user,
      terminal: c.terminal,
      entityId: o.id,
      after: { orderNo: o.orderNo, orderType: o.orderType },
    })
    const result = out(o, request)
    remember(key, 'create', body, 201, result)
    persist()
    publish([o])
    return response(201).json(result)
  }),

  http.get('/orders/{orderId}', async ({ params, request, response }) => {
    await latency()
    const o = findOrder(params.orderId)
    return o ? response(200).json(out(o, request)) : response.untyped(notFound('order'))
  }),

  http.put('/orders/{orderId}', async ({ params, request, response }) => {
    await latency()
    const c = caller(request)
    const o = findOrder(params.orderId)
    if (!o) return response.untyped(notFound('order'))
    const body = await request.json()
    const bad = guard(o, body.version, 'UPDATE_ORDER', request, 'Changing the order details')
    if (bad) return response.untyped(bad)
    const mode = modeOf(o)
    const fe: FieldError[] = []
    if (
      (o.orderType === 'DELIVERY' || o.orderType === 'CREDIT') &&
      !(body.customerId && customerRef(body.customerId))
    ) {
      fe.push({ field: 'customerId', message: 'Choose the customer' })
    }
    if (
      mode === 'DINE_IN' &&
      (!body.dineIn || !Number.isInteger(body.dineIn.guests) || body.dineIn.guests < 1)
    ) {
      fe.push({ field: 'dineIn.guests', message: 'Guests is a whole number from 1 to 999' })
    }
    if (
      mode === 'DELIVERY' &&
      (!body.delivery?.address?.trim() || !areaOf(body.delivery?.deliveryAreaId ?? ''))
    ) {
      fe.push({ field: 'delivery', message: 'Enter the address and choose an active area' })
    }
    if (fe.length) return response.untyped(validation(fe))
    if (body.customerId) {
      const cust = customerRef(body.customerId)
      if (cust) o.customer = cust
    } else delete o.customer
    if (o.dineIn && body.dineIn) {
      o.dineIn.guests = body.dineIn.guests
      if (body.dineIn.waiterName?.trim()) o.dineIn.waiterName = body.dineIn.waiterName.trim()
      else delete o.dineIn.waiterName
    }
    // The token is the server's (CR-1): only the name changes.
    if (modeOf(o) === 'TAKEAWAY') {
      o.takeaway = {
        ...(body.takeaway?.takeawayName?.trim() ? { takeawayName: body.takeaway.takeawayName.trim() } : {}),
        ...(o.takeaway?.tokenNo ? { tokenNo: o.takeaway.tokenNo } : {}),
      }
    } else delete o.takeaway
    if (body.delivery && o.delivery) {
      const area = areaOf(body.delivery.deliveryAreaId)!
      o.delivery = {
        ...o.delivery,
        address: body.delivery.address.trim(),
        deliveryAreaId: area.id,
        deliveryAreaName: area.name,
        deliveryFee: area.fee,
      }
    }
    touch(o)
    audit('UPDATE', 'ORDER', { actor: c.user, terminal: c.terminal, entityId: o.id })
    persist()
    publish([o])
    return response(200).json(out(o, request))
  }),

  http.post('/orders/{orderId}/lines', async ({ params, request, response }) => {
    await latency()
    const c = caller(request)
    const o = findOrder(params.orderId)
    if (!o) return response.untyped(notFound('order'))
    const body = await request.json()
    const bad = guard(o, body.version, 'ADD_LINE', request, 'Adding items')
    if (bad) return response.untyped(bad)
    const fe: FieldError[] = [...qtyError(body.qty), ...noteError(body.note)]
    if (Boolean(body.menuItemId) === Boolean(body.customItem))
      fe.push({ field: 'menuItemId', message: 'Send a menu item or a custom item' })
    let line: OrderLine | null = null
    if (body.customItem) {
      if (!permsOf(request).includes('ORDER_CUSTOM_ITEM'))
        return response.untyped(problem(403, 'FORBIDDEN', 'You may not add custom items.'))
      const ci = body.customItem
      if (!ci.description?.trim())
        fe.push({ field: 'customItem.description', message: 'Enter a description' })
      if (!MONEY_RE.test(ci.unitPrice ?? '') || ci.unitPrice === '0.00')
        fe.push({ field: 'customItem.unitPrice', message: 'Price must be more than 0' })
      // CR-3: a kitchen station, or counterItem - not both, not neither.
      const badStation = ci.counterItem
        ? Boolean(ci.kitchenStationId)
        : !db.stations.some((s) => s.id === ci.kitchenStationId && s.active)
      if (badStation)
        fe.push({
          field: 'customItem.kitchenStationId',
          message: ci.counterItem
            ? 'A counter item has no kitchen station'
            : 'Choose an active kitchen station',
        })
      if (!fe.length) {
        line = {
          id: newId(),
          lineNo: 0,
          custom: true,
          name: ci.description.trim(),
          counterItem: Boolean(ci.counterItem),
          ...(!ci.counterItem && ci.kitchenStationId ? { kitchenStationId: ci.kitchenStationId } : {}),
          qty: body.qty,
          unitPrice: ci.unitPrice,
          modifiers: [],
          modifiersTotal: '0.00',
          lineAmount: '0.00',
          status: 'PENDING',
          ...(body.note?.trim() ? { note: body.note.trim() } : {}),
        }
      }
    } else if (body.menuItemId) {
      const it = db.items.find((i) => i.id === body.menuItemId)
      const cat = it && db.categories.find((x) => x.id === it.categoryId)
      if (!it) return response.untyped(notFound('menu item'))
      if (!it.active || !it.available || !cat?.active) {
        return response.untyped(problem(409, 'ITEM_UNAVAILABLE', `${it.name} is not available right now.`))
      }
      const price = priceOf(it.id, o.priceList)
      if (!price) fe.push({ field: 'menuItemId', message: `${it.name} has no foreign price` })
      const { mods, errors } = resolveModifiers(it.groupIds, body.modifierOptionIds ?? [])
      fe.push(...errors)
      if (!fe.length && price) {
        line = {
          id: newId(),
          lineNo: 0,
          menuItemId: it.id,
          custom: false,
          name: it.name,
          counterItem: it.counterItem,
          ...(it.stationId ? { kitchenStationId: it.stationId } : {}),
          qty: body.qty,
          unitPrice: price,
          modifiers: mods,
          modifiersTotal: '0.00',
          lineAmount: '0.00',
          status: 'PENDING',
          ...(body.note?.trim() ? { note: body.note.trim() } : {}),
        }
      }
    }
    if (fe.length || !line) return response.untyped(validation(fe))
    o.lines.push(line)
    renumber(o.lines)
    touch(o)
    persist()
    publish([o])
    void c
    return response(200).json(out(o, request))
  }),

  http.put('/orders/{orderId}/lines/{lineId}', async ({ params, request, response }) => {
    await latency()
    const o = findOrder(params.orderId)
    if (!o) return response.untyped(notFound('order'))
    const body = await request.json()
    if (body.version !== o.version) return response.untyped(versionConflict('order'))
    const line = o.lines.find((l) => l.id === params.lineId)
    if (!line) return response.untyped(notFound('line'))
    if (line.status !== 'PENDING')
      return response.untyped(
        problem(409, 'LINE_NOT_EDITABLE', 'Only lines not yet sent to the kitchen can be changed.'),
      )
    const bad = guard(o, body.version, 'EDIT_LINES', request, 'Changing lines')
    if (bad) return response.untyped(bad)
    const fe: FieldError[] = [...qtyError(body.qty), ...noteError(body.note)]
    let mods: OrderLineModifier[] = []
    if (line.menuItemId) {
      const it = db.items.find((i) => i.id === line.menuItemId)
      const r = resolveModifiers(it?.groupIds ?? [], body.modifierOptionIds ?? [])
      mods = r.mods
      fe.push(...r.errors)
    }
    if (fe.length) return response.untyped(validation(fe))
    line.qty = body.qty
    line.modifiers = mods
    if (body.note?.trim()) line.note = body.note.trim()
    else delete line.note
    touch(o)
    persist()
    publish([o])
    return response(200).json(out(o, request))
  }),

  http.delete('/orders/{orderId}/lines/{lineId}', async ({ params, query, request, response }) => {
    await latency()
    const c = caller(request)
    const o = findOrder(params.orderId)
    if (!o) return response.untyped(notFound('order'))
    const version = Number(query.get('version'))
    if (version !== o.version) return response.untyped(versionConflict('order'))
    const line = o.lines.find((l) => l.id === params.lineId)
    if (!line) return response.untyped(notFound('line'))
    if (line.status !== 'PENDING')
      return response.untyped(
        problem(409, 'LINE_NOT_EDITABLE', 'Sent lines are cancelled with a manager PIN (from M1.4).'),
      )
    if (!allowedActions(o, permsOf(request)).includes('EDIT_LINES'))
      return response.untyped(illegal('Lines cannot be removed now.'))
    o.lines = o.lines.filter((l) => l.id !== line.id)
    renumber(o.lines)
    touch(o)
    audit('LINE_CANCELLED', 'ORDER', {
      actor: c.user,
      terminal: c.terminal,
      entityId: o.id,
      before: { line: line.name, qty: line.qty },
      reason: 'Removed before sending',
    })
    persist()
    publish([o])
    return response(200).json(out(o, request))
  }),

  http.post('/orders/{orderId}/price-list', async ({ params, request, response }) => {
    await latency()
    const c = caller(request)
    const o = findOrder(params.orderId)
    if (!o) return response.untyped(notFound('order'))
    const body = await request.json()
    const bad = guard(o, body.version, 'CHANGE_PRICE_LIST', request, 'Changing the price list')
    if (bad) return response.untyped(bad)
    if (body.priceList === o.priceList) return response(200).json(out(o, request))
    const sent = o.lines.some((l) => l.status === 'SENT')
    let approver = null
    if (sent) {
      if (!body.approval) {
        return response.untyped(
          problem(
            403,
            'APPROVAL_REQUIRED',
            'Lines were already sent: a manager or owner must approve with their PIN.',
          ),
        )
      }
      const u = db.users.find(
        (x) => x.username === body.approval?.approverUsername?.trim().toLowerCase() && x.active,
      )
      const ok =
        u &&
        u.pin === body.approval.pin &&
        db.roles.some(
          (r) =>
            u.roles.some((ur) => ur.id === r.id) &&
            r.permissionCodes.includes('ORDER_PRICE_LIST_CHANGE_SENT'),
        )
      if (!ok)
        return response.untyped(
          problem(
            403,
            'APPROVAL_INVALID',
            'Wrong approver or PIN, or this user may not approve a price list change.',
          ),
        )
      approver = u
    }
    const before = o.priceList
    const missing = o.lines.filter(
      (l) => l.status !== 'CANCELLED' && l.menuItemId && !priceOf(l.menuItemId, body.priceList),
    )
    if (missing.length) {
      return response.untyped(
        validation([
          {
            field: 'priceList',
            message: `${missing.map((l) => l.name).join(', ')} has no ${body.priceList.toLowerCase()} price`,
          },
        ]),
      )
    }
    o.priceList = body.priceList
    for (const l of o.lines) {
      if (l.status === 'CANCELLED' || !l.menuItemId) continue
      // Before send only un-sent lines change; after an approved change every non-cancelled line is re-priced.
      if (l.status === 'PENDING' || sent) l.unitPrice = priceOf(l.menuItemId, o.priceList) ?? l.unitPrice
    }
    touch(o)
    audit('UPDATE', 'ORDER', {
      actor: c.user,
      terminal: c.terminal,
      entityId: o.id,
      before: { priceList: before },
      after: { priceList: o.priceList },
      ...(approver
        ? { approver: { id: approver.id, username: approver.username, fullName: approver.fullName } }
        : {}),
      ...(body.reason ? { reason: body.reason } : {}),
    })
    persist()
    publish([o])
    return response(200).json(out(o, request))
  }),

  http.post('/orders/{orderId}/send', async ({ params, request, response }) => {
    await latency()
    const c = caller(request)
    const o = findOrder(params.orderId)
    if (!o) return response.untyped(notFound('order'))
    const body = await request.json()
    const key = request.headers.get('Idempotency-Key')
    const again = replay(key, `send:${o.id}`, body)
    if (again === 'mismatch') return response.untyped(idempotencyMismatch())
    if (again) return response.untyped(again)
    if (body.version !== o.version) return response.untyped(versionConflict('order'))
    if (modeOf(o) === 'TAKEAWAY') {
      return response.untyped(illegal('Takeaway orders are sent to the kitchen only after payment.'))
    }
    if (o.held) return response.untyped(illegal('Recall the order before sending it.'))
    const pending = o.lines.filter((l) => l.status === 'PENDING')
    if (!pending.length) return response.untyped(illegal('There is nothing new to send.'))
    const bad = guard(o, body.version, 'SEND_TO_KITCHEN', request, 'Sending')
    if (bad) return response.untyped(bad)
    const at = nowIso()
    const created: Kot[] = []
    const byStation = new Map<string, OrderLine[]>()
    // CR-3: counter lines make no KOT (they are handed over at the counter).
    for (const l of pending)
      if (!l.counterItem && l.kitchenStationId)
        byStation.set(l.kitchenStationId, [...(byStation.get(l.kitchenStationId) ?? []), l])
    for (const [stationId, ls] of byStation) {
      const kot: Kot = {
        id: newId(),
        kotNo: nextNumber('KOT', o.businessDate),
        kitchenStationId: stationId,
        kitchenStationName: db.stations.find((s) => s.id === stationId)?.name ?? '',
        status: 'NEW',
        sentAt: at,
        lines: ls.map((l) => ({
          orderLineId: l.id,
          name: l.name,
          qty: l.qty,
          modifierNames: l.modifiers.map((m) => m.name),
          cancelled: false,
          ...(l.note ? { note: l.note } : {}),
        })),
      }
      o.kots.push(kot)
      db.kotMeta[kot.id] = { version: 1 }
      created.push(kot)
    }
    pending.forEach((l) => (l.status = 'SENT'))
    // A dine-in order already SERVED goes back to the kitchen; a takeaway / delivery one being cooked stays PREPARING.
    if (o.status === 'OPEN' || o.status === 'SERVED') o.status = 'SENT_TO_KITCHEN'
    syncOrder(o)
    // CR-3: a dine-in order with nothing left for a kitchen is served on send.
    if (
      modeOf(o) === 'DINE_IN' &&
      !o.kots.some((k) => k.status !== 'CANCELLED' && k.status !== 'HANDED_OVER')
    )
      o.status = 'SERVED'
    touch(o)
    const result = out(o, request)
    remember(key, `send:${o.id}`, body, 200, result)
    void c
    persist()
    publish([o])
    created.forEach((k) => publishKot(o, k, 'KOT_CREATED'))
    return response(200).json(result)
  }),

  simpleAction('/orders/{orderId}/served', 'MARK_SERVED', 'Marking served', (o) => (o.status = 'SERVED')),
  simpleAction('/orders/{orderId}/hold', 'HOLD', 'Holding', (o) => (o.held = true)),
  simpleAction('/orders/{orderId}/recall', 'RECALL', 'Recalling', (o) => (o.held = false)),
  simpleAction(
    '/orders/{orderId}/picked-up',
    'MARK_PICKED_UP',
    'Marking picked up',
    (o) => (o.status = 'PICKED_UP'),
  ),
  simpleAction(
    '/orders/{orderId}/delivered',
    'MARK_DELIVERED',
    'Marking delivered',
    (o) => (o.status = 'DELIVERED'),
  ),

  http.post('/orders/{orderId}/move', async ({ params, request, response }) => {
    await latency()
    const c = caller(request)
    const o = findOrder(params.orderId)
    if (!o) return response.untyped(notFound('order'))
    const body = await request.json()
    const bad = guard(o, body.version, 'MOVE_TABLE', request, 'Moving the table')
    if (bad) return response.untyped(bad)
    const t = db.tables.find((x) => x.id === body.tableId && x.active)
    if (!t) return response.untyped(validation([{ field: 'tableId', message: 'Choose an active table' }]))
    if (!tableFree(t.id))
      return response.untyped(problem(409, 'TABLE_OCCUPIED', `Table ${t.number} already has an open order.`))
    const from = o.dineIn!.tableId
    const before = o.dineIn!.tableNumber
    o.dineIn = { ...o.dineIn!, tableId: t.id, tableNumber: t.number }
    touch(o)
    audit('UPDATE', 'ORDER', {
      actor: c.user,
      terminal: c.terminal,
      entityId: o.id,
      before: { table: before },
      after: { table: t.number },
    })
    persist()
    publish([o], [from])
    return response(200).json(out(o, request))
  }),

  http.post('/orders/{orderId}/merge', async ({ params, request, response }) => {
    await latency()
    const c = caller(request)
    const o = findOrder(params.orderId)
    if (!o) return response.untyped(notFound('order'))
    const body = await request.json()
    const bad = guard(o, body.version, 'MERGE', request, 'Merging')
    if (bad) return response.untyped(bad)
    const target = findOrder(body.targetOrderId)
    if (!target || target.id === o.id || !isOpen(target) || modeOf(target) !== 'DINE_IN') {
      return response.untyped(
        validation([{ field: 'targetOrderId', message: 'Choose another open dine-in order' }]),
      )
    }
    if (body.targetVersion !== target.version) return response.untyped(versionConflict('target order'))
    if (target.priceList !== o.priceList) {
      return response.untyped(
        problem(409, 'PRICE_LIST_MISMATCH', 'Both orders must use the same price list to merge.'),
      )
    }
    const moving = o.lines.filter((l) => l.status !== 'CANCELLED')
    target.lines.push(...moving)
    renumber(target.lines)
    o.lines = o.lines.filter((l) => l.status === 'CANCELLED')
    o.status = 'MERGED'
    o.mergedIntoOrderId = target.id
    touch(o)
    touch(target)
    audit('UPDATE', 'ORDER', {
      actor: c.user,
      terminal: c.terminal,
      entityId: o.id,
      before: { order: o.orderNo },
      after: { mergedInto: target.orderNo },
    })
    persist()
    publish([o, target])
    return response(200).json(out(target, request))
  }),

  http.post('/orders/{orderId}/split', async ({ params, request, response }) => {
    await latency()
    const c = caller(request)
    const o = findOrder(params.orderId)
    if (!o) return response.untyped(notFound('order'))
    const body = await request.json()
    const key = request.headers.get('Idempotency-Key')
    const again = replay(key, `split:${o.id}`, body)
    if (again === 'mismatch') return response.untyped(idempotencyMismatch())
    if (again) return response.untyped(again)
    const bad = guard(o, body.version, 'SPLIT', request, 'Splitting')
    if (bad) return response.untyped(bad)
    const live = o.lines.filter((l) => l.status !== 'CANCELLED')
    const chosen = live.filter((l) => body.lineIds.includes(l.id))
    const fe: FieldError[] = []
    if (!chosen.length || chosen.length !== body.lineIds.length)
      fe.push({ field: 'lineIds', message: 'Choose lines of this order to move' })
    if (chosen.length >= live.length)
      fe.push({ field: 'lineIds', message: 'At least one line must stay on this order' })
    if (!Number.isInteger(body.guests) || body.guests < 1)
      fe.push({ field: 'guests', message: 'Guests is a whole number from 1 to 999' })
    const t = db.tables.find((x) => x.id === body.tableId && x.active)
    if (!t) fe.push({ field: 'tableId', message: 'Choose a table' })
    if (fe.length || !t) return response.untyped(validation(fe))
    if (t.id !== o.dineIn?.tableId && !tableFree(t.id)) {
      return response.untyped(problem(409, 'TABLE_OCCUPIED', `Table ${t.number} already has an open order.`))
    }
    const now = nowIso()
    const created: MockOrder = {
      ...structuredClone(o),
      id: newId(),
      orderNo: nextNumber('ORDER', o.businessDate),
      orderType: o.orderType,
      status: chosen.some((l) => l.status === 'SENT')
        ? o.status === 'OPEN'
          ? 'SENT_TO_KITCHEN'
          : o.status
        : 'OPEN',
      held: false,
      dineIn: { tableId: t.id, tableNumber: t.number, guests: body.guests },
      lines: chosen,
      kots: [],
      createdBy: { id: c.user.id, username: c.user.username, fullName: c.user.fullName },
      createdAt: now,
      updatedAt: now,
      version: 0,
    }
    delete created.mergedIntoOrderId
    o.lines = o.lines.filter((l) => !body.lineIds.includes(l.id))
    renumber(o.lines)
    renumber(created.lines)
    touch(o)
    touch(created)
    db.orders.push(created)
    audit('UPDATE', 'ORDER', {
      actor: c.user,
      terminal: c.terminal,
      entityId: o.id,
      after: { splitTo: created.orderNo, lines: chosen.length },
    })
    const result = { source: out(o, request), created: out(created, request) }
    remember(key, `split:${o.id}`, body, 201, result)
    persist()
    publish([o, created])
    return response(201).json(result)
  }),

  http.post('/orders/{orderId}/rider', async ({ params, request, response }) => {
    await latency()
    const c = caller(request)
    const o = findOrder(params.orderId)
    if (!o) return response.untyped(notFound('order'))
    const body = await request.json()
    const bad = guard(o, body.version, 'ASSIGN_RIDER', request, 'Assigning a rider')
    if (bad) return response.untyped(bad)
    const rider = db.riders.find((r) => r.id === body.riderId && r.active)
    if (!rider) return response.untyped(validation([{ field: 'riderId', message: 'Choose an active rider' }]))
    o.delivery = { ...o.delivery!, rider: { id: rider.id, name: rider.name, phone: rider.phone } }
    // Assigned only once the food is ready (§3.7).
    if (o.status === 'READY') o.status = 'ASSIGNED'
    touch(o)
    audit('UPDATE', 'ORDER', {
      actor: c.user,
      terminal: c.terminal,
      entityId: o.id,
      after: { rider: rider.name },
    })
    persist()
    publish([o])
    return response(200).json(out(o, request))
  }),
]

/** Dev helper (rmsMock.markReady): every open KOT of the order becomes READY, as if each kitchen tapped Ready. */
export function mockMarkReady(orderId: string): boolean {
  const o = findOrder(orderId)
  if (!o) return false
  const open = o.kots.filter((k) => k.status === 'NEW' || k.status === 'PREPARING')
  if (!open.length) return false
  const at = nowIso()
  for (const k of open) {
    const meta = (db.kotMeta[k.id] ??= { version: 1 })
    meta.preparingAt ??= at
    meta.readyAt = at
    meta.version += 1
    k.status = 'READY'
  }
  const { becameReady } = syncOrder(o)
  touch(o)
  persist()
  publish([o])
  open.forEach((k) => publishKot(o, k, 'KOT_UPDATED'))
  if (becameReady) publishOrderReady(o)
  return true
}

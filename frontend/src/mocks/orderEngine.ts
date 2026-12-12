/**
 * Mock order engine (m1.2-scope.md §3-§4): state machine -> allowedActions, server-side totals,
 * table status, projections. The real backend is authoritative; this only lets the UI be built and
 * clicked through before it lands. Money is computed here in integer cents (the mock plays the server).
 */
import type {
  Order,
  OrderAction,
  OrderLine,
  OrderStatus,
  OrderSummary,
  OrderType,
  PermissionCode,
  ServiceMode,
  TableStatusEntry,
} from '@/api/types'

/** The stored order: everything but the per-caller allowedActions. */
export type MockOrder = Omit<Order, 'allowedActions'>

export const CLOSED_STATUSES: readonly OrderStatus[] = [
  'CLOSED',
  'MERGED',
  'VOID',
  'PAID',
  'SETTLED',
  'CHARGED_TO_ACCOUNT',
  'HANDED_OVER',
]

/** CREDIT follows its service mode (§3.8). */
export function modeOf(o: { orderType: OrderType; serviceMode?: ServiceMode }): ServiceMode {
  return o.orderType === 'CREDIT' ? (o.serviceMode ?? 'DINE_IN') : (o.orderType as ServiceMode)
}

export const isOpen = (o: { status: OrderStatus }) => !CLOSED_STATUSES.includes(o.status)

// ---------------------------------------------------------------- money (integer cents)
const cents = (m: string): bigint => BigInt(m.replace('.', ''))
export function money(c: bigint): string {
  const neg = c < 0n
  const s = (neg ? -c : c).toString().padStart(3, '0')
  return `${neg ? '-' : ''}${s.slice(0, -2)}.${s.slice(-2)}`
}

/** amount x rate% rounded half up to the cent ("10.00" = 10 %). */
export function percentOf(amount: string, rate: string): string {
  const basisPoints = cents(rate) // 10.00 % -> 1000
  return money((cents(amount) * basisPoints + 5000n) / 10000n)
}

export function lineAmount(qty: number, unitPrice: string, modifiersTotal: string): string {
  return money(BigInt(qty) * (cents(unitPrice) + cents(modifiersTotal)))
}

export function sum(values: string[]): string {
  return money(values.reduce((a, v) => a + cents(v), 0n))
}

/** Recomputes line amounts and order totals in place (the client never does this). */
export function recalc(o: MockOrder): void {
  for (const l of o.lines) {
    l.modifiersTotal = sum(l.modifiers.map((m) => m.priceDelta))
    l.lineAmount = lineAmount(l.qty, l.unitPrice, l.modifiersTotal)
  }
  o.subtotal = sum(o.lines.filter((l) => l.status !== 'CANCELLED').map((l) => l.lineAmount))
  o.serviceCharge = percentOf(o.subtotal, o.serviceChargeRate)
  o.discountTotal = '0.00'
  o.taxTotal = '0.00'
  o.total = sum([o.subtotal, o.serviceCharge, o.delivery?.deliveryFee ?? '0.00'])
}

// ---------------------------------------------------------------- state machine
const has = (perms: readonly string[], c: PermissionCode) => perms.includes(c)

/**
 * Actions allowed now (§4 table), filtered by the caller's permissions. Line removal additionally
 * needs LINE_CANCEL_BEFORE_KOT (checked by the handler).
 */
export function allowedActions(o: MockOrder, perms: readonly string[]): OrderAction[] {
  if (!isOpen(o)) return []
  const mode = modeOf(o)
  const out = new Set<OrderAction>()
  const pending = o.lines.some((l) => l.status === 'PENDING')
  const sent = o.lines.some((l) => l.status === 'SENT')
  const live = o.lines.filter((l) => l.status !== 'CANCELLED').length
  const create = has(perms, 'ORDER_CREATE')

  if (o.held) {
    if (create) out.add('RECALL')
    return [...out]
  }

  const editable =
    o.status === 'OPEN' || (mode === 'DINE_IN' && (o.status === 'SENT_TO_KITCHEN' || o.status === 'SERVED'))
  if (editable && create) {
    out.add('UPDATE_ORDER')
    out.add('ADD_LINE')
    if (pending) out.add('EDIT_LINES')
    out.add('CHANGE_PRICE_LIST')
    if (pending && mode !== 'TAKEAWAY') out.add('SEND_TO_KITCHEN')
    if (o.status === 'OPEN' && !sent && live > 0) out.add('HOLD')
  }
  if (mode === 'DINE_IN' && o.status === 'SENT_TO_KITCHEN' && create) out.add('MARK_SERVED')
  if (mode === 'DINE_IN' && editable && has(perms, 'ORDER_TABLE_OPS')) {
    out.add('MOVE_TABLE')
    out.add('MERGE')
    if (live >= 2) out.add('SPLIT')
  }
  if (mode === 'DELIVERY' && has(perms, 'DELIVERY_MANAGE')) {
    if (['SENT_TO_KITCHEN', 'PREPARING', 'READY', 'ASSIGNED'].includes(o.status)) out.add('ASSIGN_RIDER')
    if ((o.status === 'READY' || o.status === 'ASSIGNED') && o.delivery?.rider) out.add('MARK_PICKED_UP')
    if (o.status === 'PICKED_UP') out.add('MARK_DELIVERED')
  }
  if (mode === 'DELIVERY' && ['SENT_TO_KITCHEN', 'PREPARING', 'READY'].includes(o.status) && create) {
    out.add('UPDATE_ORDER')
  }
  return [...out]
}

export function orderOut(o: MockOrder, perms: readonly string[]): Order {
  return { ...structuredClone(o), allowedActions: allowedActions(o, perms) }
}

export function summaryOut(o: MockOrder): OrderSummary {
  const s: OrderSummary = {
    id: o.id,
    orderNo: o.orderNo,
    orderType: o.orderType,
    status: o.status,
    priceList: o.priceList,
    held: o.held,
    kitchenReady: o.kitchenReady,
    terminal: o.terminal,
    lineCount: o.lines.filter((l) => l.status !== 'CANCELLED').length,
    total: o.total,
    createdAt: o.createdAt,
    updatedAt: o.updatedAt,
  }
  if (o.serviceMode) s.serviceMode = o.serviceMode
  if (o.dineIn) {
    s.tableId = o.dineIn.tableId
    s.tableNumber = o.dineIn.tableNumber
  }
  if (o.customer) s.customerName = o.customer.name
  if (o.takeaway?.takeawayName) s.takeawayName = o.takeaway.takeawayName
  if (o.takeaway?.tokenNo) s.tokenNo = o.takeaway.tokenNo
  if (o.delivery?.rider) s.riderName = o.delivery.rider.name
  return s
}

/** Open dine-in orders on a table (more than one only after a split onto the same table). */
export function openOrdersOnTable(orders: MockOrder[], tableId: string): MockOrder[] {
  return orders
    .filter((o) => isOpen(o) && modeOf(o) === 'DINE_IN' && o.dineIn?.tableId === tableId)
    .sort((a, b) => a.createdAt.localeCompare(b.createdAt))
}

export function tableStatuses(
  tables: Array<{ id: string; number: string; active: boolean }>,
  orders: MockOrder[],
): TableStatusEntry[] {
  return tables
    .filter((t) => t.active)
    .map((t) => {
      const open = openOrdersOnTable(orders, t.id)
      return {
        tableId: t.id,
        tableNumber: t.number,
        status: open.length ? 'OCCUPIED' : 'FREE',
        orders: open.map((o) => ({
          orderId: o.id,
          orderNo: o.orderNo,
          status: o.status,
          guests: o.dineIn?.guests ?? 0,
          total: o.total,
        })),
      }
    })
}

export function renumber(lines: OrderLine[]): void {
  lines.forEach((l, i) => (l.lineNo = i + 1))
}

/** Filters, search and sort for the order lists on /pos (pure, unit-tested). */
import type { OrderStatus, OrderSummary, OrderType } from '@/api/types'

export type TypeFilter = 'ALL' | OrderType
export type SortDir = 'newest' | 'oldest'

export interface OrderFilterState {
  type: TypeFilter
  /** A STATUS_GROUPS key, or 'all'. */
  status: string
  query: string
  sort: SortDir
}

export const newFilterState = (): OrderFilterState => ({
  type: 'ALL',
  status: 'all',
  query: '',
  sort: 'newest',
})

export const TYPE_FILTERS: ReadonlyArray<{ key: TypeFilter; label: string }> = [
  { key: 'ALL', label: 'All' },
  { key: 'DINE_IN', label: 'Dine-in' },
  { key: 'TAKEAWAY', label: 'Takeaway' },
  { key: 'DELIVERY', label: 'Delivery' },
  { key: 'CREDIT', label: 'Credit' },
]

export interface StatusGroup {
  key: string
  label: string
  statuses: readonly OrderStatus[]
}

/** Status chips: a few plain-language groups instead of seventeen raw statuses. */
export const STATUS_GROUPS: readonly StatusGroup[] = [
  { key: 'open', label: 'Open', statuses: ['OPEN'] },
  { key: 'sent', label: 'Sent', statuses: ['SENT_TO_KITCHEN', 'PREPARING'] },
  { key: 'ready', label: 'Ready', statuses: ['READY'] },
  { key: 'served', label: 'Served', statuses: ['SERVED'] },
  { key: 'road', label: 'Delivery', statuses: ['ASSIGNED', 'PICKED_UP', 'DELIVERED'] },
  { key: 'billed', label: 'Billed', statuses: ['BILLED', 'BILL_PRINTED'] },
]

/** Statuses that mean the order has gone to the kitchen (the summary carries no KOT count). */
export const SENT_STATUSES: readonly OrderStatus[] = [
  'SENT_TO_KITCHEN',
  'PREPARING',
  'READY',
  'SERVED',
  'ASSIGNED',
  'PICKED_UP',
  'DELIVERED',
]

export const hasBeenSent = (o: Pick<OrderSummary, 'status'>) => SENT_STATUSES.includes(o.status)

/** Order number, table, customer / takeaway name, token or rider contains the text (a leading # is ignored). */
export function matchesQuery(o: OrderSummary, raw: string): boolean {
  const q = raw.trim().toLowerCase().replace(/^#/, '')
  if (!q) return true
  if (String(o.orderNo).startsWith(q)) return true
  return [o.tableNumber, o.customerName, o.takeawayName, o.tokenNo, o.riderName].some((v) =>
    v?.toLowerCase().includes(q),
  )
}

type Skip = 'type' | 'status'

/** Applies the search and the chips; `skip` leaves one chip group out (for its own counts). */
export function applyFilters(
  orders: readonly OrderSummary[],
  f: OrderFilterState,
  skip?: Skip,
): OrderSummary[] {
  const group = STATUS_GROUPS.find((g) => g.key === f.status)
  return orders.filter(
    (o) =>
      matchesQuery(o, f.query) &&
      (skip === 'type' || f.type === 'ALL' || o.orderType === f.type) &&
      (skip === 'status' || !group || group.statuses.includes(o.status)),
  )
}

export function sortOrders(orders: readonly OrderSummary[], dir: SortDir): OrderSummary[] {
  const sign = dir === 'newest' ? -1 : 1
  return [...orders].sort(
    (a, b) => sign * a.createdAt.localeCompare(b.createdAt) || sign * (a.orderNo - b.orderNo),
  )
}

export const isFiltered = (f: OrderFilterState) =>
  f.type !== 'ALL' || f.status !== 'all' || f.query.trim() !== ''

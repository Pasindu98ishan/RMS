import {
  ORDER_STATUS_LABEL,
  ORDER_TYPE_NAMES,
  type Order,
  type OrderStatus,
  type OrderSummary,
  type TableStatus,
} from '@/api/types'

/** Chip colour per order status (the label is always shown too: never colour alone). */
export function statusChipClass(status: OrderStatus): string {
  switch (status) {
    case 'OPEN':
      return 'chip-muted'
    case 'SENT_TO_KITCHEN':
    case 'PREPARING':
    case 'ASSIGNED':
      return 'chip-warn'
    case 'READY':
    case 'SERVED':
    case 'DELIVERED':
      return 'chip-ok'
    case 'PICKED_UP':
    case 'BILLED':
    case 'BILL_PRINTED':
      return 'chip-info'
    default:
      return 'chip-muted'
  }
}

export const statusLabel = (s: OrderStatus) => ORDER_STATUS_LABEL[s]

export const TABLE_STATUS_LABEL: Record<TableStatus, string> = {
  FREE: 'Free',
  OCCUPIED: 'Occupied',
  BILL_PRINTED: 'Bill printed',
}

type Titled = Pick<OrderSummary, 'orderNo' | 'orderType'> & {
  tableNumber?: string
  customerName?: string
  takeawayName?: string
  tokenNo?: string
}

/** "#12 Table 3", "#14 Takeaway - Token 14, Ajith", "#15 Delivery - Nimal Perera". */
export function summaryTitle(o: Titled): string {
  const who =
    o.orderType === 'DINE_IN'
      ? o.tableNumber
        ? `Table ${o.tableNumber}`
        : ''
      : [o.tokenNo ? `Token ${o.tokenNo}` : '', o.customerName ?? o.takeawayName].filter(Boolean).join(', ')
  return `#${o.orderNo} ${ORDER_TYPE_NAMES[o.orderType]}${who ? ` - ${who}` : ''}`
}

/** The same title from a full order. */
export function orderTitle(o: Order): string {
  return summaryTitle({
    orderNo: o.orderNo,
    orderType: o.orderType,
    ...(o.dineIn ? { tableNumber: o.dineIn.tableNumber } : {}),
    ...((o.customer?.name ?? o.takeaway?.takeawayName)
      ? { customerName: (o.customer?.name ?? o.takeaway?.takeawayName) as string }
      : {}),
    ...(o.takeaway?.tokenNo ? { tokenNo: o.takeaway.tokenNo } : {}),
  })
}

export function typeIcon(type: Order['orderType']): string {
  return {
    DINE_IN: 'pi pi-table',
    TAKEAWAY: 'pi pi-shopping-bag',
    DELIVERY: 'pi pi-car',
    CREDIT: 'pi pi-id-card',
  }[type]
}

/** The place or person an order is for: "Table 3", "Token 14, Ajith", "Nimal Perera". */
export function orderWho(o: Titled & { riderName?: string }): string {
  return (
    [
      o.tableNumber ? `Table ${o.tableNumber}` : '',
      o.tokenNo ? `Token ${o.tokenNo}` : '',
      o.customerName ?? o.takeawayName ?? '',
    ]
      .filter(Boolean)
      .join(', ') || 'No name'
  )
}

/** "Dine-in", "Credit (delivery)". */
export function orderTypeLabel(o: {
  orderType: OrderSummary['orderType']
  serviceMode?: OrderSummary['serviceMode']
}): string {
  const base = ORDER_TYPE_NAMES[o.orderType]
  return o.orderType === 'CREDIT' && o.serviceMode
    ? `${base} (${ORDER_TYPE_NAMES[o.serviceMode].toLowerCase()})`
    : base
}

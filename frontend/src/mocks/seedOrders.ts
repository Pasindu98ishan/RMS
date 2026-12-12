/** M1.2 sample data for the mocks: 3 riders, 5 customers (one BLOCKED), a few orders in progress. */
import type { Customer, Rider } from '@/api/types'
import { colomboDate } from '@/utils/time'
import { recalc, type MockOrder } from './orderEngine'
import { seedId } from './seed'
import type { MockArea, MockItem, MockTable } from './seedCatalog'

const SEED_TIME = '2026-11-01T02:30:00Z'

export function seedRiders(): Rider[] {
  return [
    ['Kamal Perera', '0771234501', true],
    ['Saman Silva', '0771234502', true],
    ['Ruwan Jayasinghe', '0771234503', false],
  ].map(([name, phone, active], i) => ({
    id: seedId(0x10, i + 1),
    name: name as string,
    phone: phone as string,
    active: active as boolean,
    version: 1,
    createdAt: SEED_TIME,
    updatedAt: SEED_TIME,
  }))
}

export function seedCustomers(): Customer[] {
  const c = (
    n: number,
    name: string,
    phone: string,
    address: string,
    extra: Partial<Customer> = {},
  ): Customer => ({
    id: seedId(0x11, n),
    name,
    phone,
    address,
    creditStatus: 'ACTIVE',
    version: 1,
    createdAt: SEED_TIME,
    updatedAt: SEED_TIME,
    ...extra,
  })
  return [
    c(1, 'Nimal Perera', '0771111111', '12 Beach Rd, Netolpitiya'),
    c(2, 'Kamala Silva', '0772222222', '5 Temple Rd, Tangalle', { company: 'Silva Traders' }),
    c(3, 'Blocked Credit Ltd', '0773333333', '1 Main St, Tangalle', {
      creditStatus: 'BLOCKED',
      notes: 'Unpaid since October',
    }),
    c(4, 'Dilan Fernando', '0774444444', '22 Lake View, Netolpitiya', { nic: '199012345678' }),
    c(5, 'Hotel Ocean Breeze', '0475555555', 'Beach Road, Netolpitiya', {
      company: 'Ocean Breeze (Pvt) Ltd',
    }),
  ]
}

interface SeedContext {
  items: MockItem[]
  tables: MockTable[]
  areas: MockArea[]
  customers: Customer[]
  terminal: { id: string; name: string }
  orderingPoint: { id: string; name: string }
  user: { id: string; username: string; fullName: string }
  serviceCharge: (mode: 'DINE_IN' | 'TAKEAWAY' | 'DELIVERY') => string
  now: Date
}

/** A few orders in progress so the floor plan and lists are not empty. Returns the next order / KOT numbers. */
export function seedOrders(ctx: SeedContext): {
  orders: MockOrder[]
  nextOrderNo: number
  nextKotNo: number
} {
  const date = colomboDate(ctx.now)
  const at = (minAgo: number) => new Date(ctx.now.getTime() - minAgo * 60_000).toISOString()
  const item = (code: string) => ctx.items.find((i) => i.code === code)!
  let orderNo = 0
  let kotNo = 0
  let lineSeq = 0
  const line = (code: string, qty: number, status: 'PENDING' | 'SENT') => {
    const it = item(code)
    return {
      id: seedId(0x13, ++lineSeq),
      lineNo: 0,
      menuItemId: it.id,
      custom: false,
      name: it.name,
      counterItem: it.counterItem,
      ...(it.stationId ? { kitchenStationId: it.stationId } : {}),
      qty,
      unitPrice: it.localPrice,
      modifiers: [],
      modifiersTotal: '0.00',
      lineAmount: '0.00',
      status,
    }
  }
  const base = (
    n: number,
    minAgo: number,
  ): Omit<MockOrder, 'orderType' | 'status' | 'lines' | 'kots' | 'serviceChargeRate'> => ({
    id: seedId(0x12, n),
    orderNo: ++orderNo,
    businessDate: date,
    priceList: 'LOCAL',
    held: false,
    kitchenReady: false,
    terminal: ctx.terminal,
    orderingPoint: ctx.orderingPoint,
    subtotal: '0.00',
    serviceCharge: '0.00',
    discountTotal: '0.00',
    taxRate: '0.00',
    taxTotal: '0.00',
    total: '0.00',
    createdBy: ctx.user,
    createdAt: at(minAgo),
    updatedAt: at(minAgo),
    version: 1,
  })
  const kotFor = (lines: ReturnType<typeof line>[], minAgo: number) => {
    const byStation = new Map<string, ReturnType<typeof line>[]>()
    for (const l of lines)
      if (l.kitchenStationId)
        byStation.set(l.kitchenStationId, [...(byStation.get(l.kitchenStationId) ?? []), l])
    return [...byStation.entries()].map(([stationId, ls]) => ({
      id: seedId(0x14, ++kotNo),
      kotNo,
      kitchenStationId: stationId,
      kitchenStationName: '',
      status: 'NEW' as const,
      sentAt: at(minAgo),
      lines: ls.map((l) => ({
        orderLineId: l.id,
        name: l.name,
        qty: l.qty,
        modifierNames: [],
        cancelled: false,
      })),
    }))
  }

  const t3 = ctx.tables.find((t) => t.number === '3')!
  const t7 = ctx.tables.find((t) => t.number === '7')!
  const dine1Lines = [line('RC01', 2, 'SENT'), line('BV02', 2, 'SENT'), line('DS01', 1, 'PENDING')]
  const dine1: MockOrder = {
    ...base(1, 42),
    orderType: 'DINE_IN',
    status: 'SENT_TO_KITCHEN',
    dineIn: { tableId: t3.id, tableNumber: t3.number, guests: 4, waiterName: 'Chaminda' },
    lines: dine1Lines,
    kots: kotFor(
      dine1Lines.filter((l) => l.status === 'SENT'),
      40,
    ),
    serviceChargeRate: ctx.serviceCharge('DINE_IN'),
  }
  const dine2Lines = [line('GR01', 1, 'SENT'), line('BV06', 2, 'SENT')]
  const dine2: MockOrder = {
    ...base(2, 25),
    orderType: 'DINE_IN',
    status: 'SERVED',
    dineIn: { tableId: t7.id, tableNumber: t7.number, guests: 2 },
    lines: dine2Lines,
    kots: kotFor(dine2Lines, 24).map((k) => ({ ...k, status: 'HANDED_OVER' as const })),
    serviceChargeRate: ctx.serviceCharge('DINE_IN'),
  }
  const held: MockOrder = {
    ...base(3, 12),
    orderType: 'TAKEAWAY',
    status: 'OPEN',
    held: true,
    takeaway: { takeawayName: 'Ajith', tokenNo: '14' },
    lines: [line('RC08', 1, 'PENDING'), line('BV01', 1, 'PENDING')].map((l) => ({
      ...l,
      id: seedId(0x13, ++lineSeq),
    })),
    kots: [],
    serviceChargeRate: ctx.serviceCharge('TAKEAWAY'),
  }
  const cust = ctx.customers[0]!
  const area = ctx.areas[0]!
  const delLines = [line('RC08', 2, 'SENT'), line('SE01', 4, 'SENT')]
  const delivery: MockOrder = {
    ...base(4, 18),
    orderType: 'DELIVERY',
    status: 'SENT_TO_KITCHEN',
    customer: { id: cust.id, name: cust.name, phone: cust.phone, address: cust.address },
    delivery: {
      address: cust.address,
      deliveryAreaId: area.id,
      deliveryAreaName: area.name,
      deliveryFee: area.fee,
    },
    lines: delLines,
    kots: kotFor(delLines, 17),
    serviceChargeRate: ctx.serviceCharge('DELIVERY'),
  }
  const orders = [dine1, dine2, held, delivery]
  for (const o of orders) {
    o.lines.forEach((l, i) => (l.lineNo = i + 1))
    recalc(o)
  }
  return { orders, nextOrderNo: orderNo + 1, nextKotNo: kotNo + 1 }
}

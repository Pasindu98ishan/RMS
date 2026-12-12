import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { ApiError } from '@/api/errors'
import type { Order, OrderAction } from '@/api/types'

vi.mock('@/api/orders', () => ({
  ordersApi: {
    get: vi.fn(),
    addLine: vi.fn(),
    updateLine: vi.fn(),
    removeLine: vi.fn(),
    send: vi.fn(),
    hold: vi.fn(),
    recall: vi.fn(),
    markServed: vi.fn(),
    markPickedUp: vi.fn(),
    markDelivered: vi.fn(),
    changePriceList: vi.fn(),
    update: vi.fn(),
    move: vi.fn(),
    merge: vi.fn(),
    split: vi.fn(),
    assignRider: vi.fn(),
  },
}))

const { ordersApi } = await import('@/api/orders')
const { useOrderStore } = await import('../order')
const api = vi.mocked(ordersApi)

function order(over: Partial<Order> = {}): Order {
  return {
    id: 'o1',
    orderNo: 1,
    businessDate: '2026-11-29',
    orderType: 'DINE_IN',
    status: 'OPEN',
    priceList: 'LOCAL',
    held: false,
    terminal: { id: 't1', name: 'Cashier counter' },
    lines: [],
    kots: [],
    subtotal: '0.00',
    serviceChargeRate: '10.00',
    serviceCharge: '0.00',
    discountTotal: '0.00',
    taxRate: '0.00',
    taxTotal: '0.00',
    total: '0.00',
    allowedActions: ['ADD_LINE'] as OrderAction[],
    createdBy: { id: 'u1', username: 'cashier1', fullName: 'Nimal' },
    createdAt: '2026-11-29T05:00:00Z',
    updatedAt: '2026-11-29T05:00:00Z',
    version: 1,
    ...over,
  } as Order
}

const problem = (status: number, code: string, detail = 'x') =>
  new ApiError({ status, code, title: code, detail } as never)

beforeEach(() => {
  setActivePinia(createPinia())
  Object.values(api).forEach((f) => f.mockReset())
})

async function loaded(o = order()) {
  api.get.mockResolvedValue(o)
  const store = useOrderStore()
  await store.load(o.id)
  return store
}

describe('order store', () => {
  it('P1-ORD-01 can() reflects the server allowedActions only', async () => {
    const store = await loaded(order({ allowedActions: ['ADD_LINE', 'SEND_TO_KITCHEN'] }))
    expect(store.can('SEND_TO_KITCHEN')).toBe(true)
    expect(store.can('HOLD')).toBe(false)
  })

  it('P1-ORD-03 adding an item sends the current version and keeps the returned order (server totals)', async () => {
    const store = await loaded()
    api.addLine.mockResolvedValue(order({ version: 2, total: '1045.00' }))
    expect(await store.addItem('item-1', 2, ['opt-1'], '  no onion ')).toBe(true)
    expect(api.addLine).toHaveBeenCalledWith('o1', {
      menuItemId: 'item-1',
      qty: 2,
      version: 1,
      modifierOptionIds: ['opt-1'],
      note: 'no onion',
    })
    expect(store.order?.total).toBe('1045.00')
    expect(store.order?.version).toBe(2)
  })

  it('one change at a time: a second tap while busy is ignored (no double submit)', async () => {
    const store = await loaded()
    let release!: (o: Order) => void
    api.send.mockReturnValue(new Promise<Order>((r) => (release = r)))
    const first = store.send()
    expect(store.busy).toBe('send')
    expect(await store.send()).toBe(false)
    release(order({ version: 2 }))
    expect(await first).toBe(true)
    expect(api.send).toHaveBeenCalledTimes(1)
    expect(store.busy).toBeNull()
  })

  it('P1-ORD-06 a network failure retries the send with the SAME idempotency key, a server answer drops it', async () => {
    const store = await loaded()
    api.send.mockRejectedValueOnce(problem(0, 'NETWORK_ERROR')).mockResolvedValueOnce(order({ version: 2 }))
    await store.send()
    expect(store.error?.code).toBe('NETWORK_ERROR')
    await store.send()
    const [k1, k2] = api.send.mock.calls.map((c) => c[2])
    expect(k1).toBeTruthy()
    expect(k2).toBe(k1)

    api.send.mockRejectedValueOnce(problem(409, 'ILLEGAL_STATUS_TRANSITION')).mockResolvedValueOnce(order())
    await store.send()
    await store.send()
    expect(api.send.mock.calls[3]![2]).not.toBe(api.send.mock.calls[2]![2])
  })

  it('P1-ORD-01 a stale version reloads the order and keeps the error for the screen', async () => {
    const store = await loaded()
    api.addLine.mockRejectedValue(problem(409, 'VERSION_CONFLICT'))
    api.get.mockResolvedValue(order({ version: 5, total: '99.00' }))
    expect(await store.addItem('item-1', 1, [])).toBe(false)
    expect(store.error?.isVersionConflict).toBe(true)
    expect(store.order?.version).toBe(5)
  })

  it('P1-ORD-07 a takeaway send refusal (409) is shown as the server wrote it', async () => {
    const store = await loaded(order({ orderType: 'TAKEAWAY' }))
    api.send.mockRejectedValue(
      problem(
        409,
        'ILLEGAL_STATUS_TRANSITION',
        'Takeaway orders are sent to the kitchen only after payment.',
      ),
    )
    expect(await store.send()).toBe(false)
    expect(store.error?.userMessage).toBe('Takeaway orders are sent to the kitchen only after payment.')
  })

  it('P1-ORD-08 changing the price list passes the approval inline', async () => {
    const store = await loaded()
    api.changePriceList.mockResolvedValue(order({ priceList: 'FOREIGN', version: 2 }))
    await store.changePriceList('FOREIGN', { approverUsername: 'manager1', pin: '1234' })
    expect(api.changePriceList).toHaveBeenCalledWith('o1', {
      priceList: 'FOREIGN',
      version: 1,
      approval: { approverUsername: 'manager1', pin: '1234' },
    })
  })

  it('P1-DIN-05 merge reads the target version and shows the target order afterwards', async () => {
    const store = await loaded()
    api.get.mockResolvedValueOnce(order({ id: 'o2', version: 7 }))
    api.merge.mockResolvedValue(order({ id: 'o2', version: 8 }))
    await store.merge('o2')
    expect(api.merge).toHaveBeenCalledWith('o1', 'o2', 1, 7)
    expect(store.order?.id).toBe('o2')
  })

  it('P1-DIN-05 split resolves the new order and keeps the source', async () => {
    const store = await loaded()
    api.split.mockResolvedValue({ source: order({ version: 2 }), created: order({ id: 'o3', orderNo: 3 }) })
    const created = await store.split(['l1'], 't9', 2)
    expect(created?.id).toBe('o3')
    expect(store.order?.id).toBe('o1')
    expect(api.split.mock.calls[0]![1]).toEqual({ lineIds: ['l1'], tableId: 't9', guests: 2, version: 1 })
  })

  it('P1-ORD-09 live events: reload for a newer version, skip the version we already hold', async () => {
    const store = await loaded(order({ version: 3 }))
    api.get.mockClear()
    expect(await store.onRemoteChange('o1', 3)).toBe(false)
    expect(await store.onRemoteChange('other', 9)).toBe(false)
    expect(api.get).not.toHaveBeenCalled()
    api.get.mockResolvedValue(order({ version: 4 }))
    expect(await store.onRemoteChange('o1', 4)).toBe(true)
    expect(store.order?.version).toBe(4)
  })

  it('+/- on a pending line keeps its modifiers and note (PUT replaces the line)', async () => {
    const store = await loaded()
    api.updateLine.mockResolvedValue(order({ version: 2 }))
    await store.changeQty(
      {
        id: 'l1',
        lineNo: 1,
        custom: false,
        counterItem: false,
        name: 'x',
        kitchenStationId: 'k',
        qty: 2,
        unitPrice: '1.00',
        modifiers: [{ modifierOptionId: 'm1', name: 'Hot', priceDelta: '0.00' }],
        modifiersTotal: '0.00',
        lineAmount: '2.00',
        note: 'well done',
        status: 'PENDING',
      },
      1,
    )
    expect(api.updateLine).toHaveBeenCalledWith('o1', 'l1', {
      qty: 3,
      version: 1,
      modifierOptionIds: ['m1'],
      note: 'well done',
    })
  })
})

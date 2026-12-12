import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import PrimeVue from 'primevue/config'
import type { OrderSummary } from '@/api/types'
import OrderList from '../OrderList.vue'
import { applyFilters, newFilterState, sortOrders } from '../orderFilters'

const plugins = [[PrimeVue, { unstyled: true }]] as never

function order(no: number, over: Partial<OrderSummary> = {}): OrderSummary {
  return {
    id: `o${no}`,
    orderNo: no,
    orderType: 'DINE_IN',
    status: 'OPEN',
    priceList: 'LOCAL',
    held: false,
    terminal: { id: 't', name: 'c' },
    lineCount: 1,
    total: '100.00',
    createdAt: `2026-11-30T0${no}:00:00Z`,
    updatedAt: `2026-11-30T0${no}:00:00Z`,
    tableNumber: String(no),
    ...over,
  } as OrderSummary
}

const ORDERS = [
  order(1),
  order(2, { orderType: 'TAKEAWAY', tableNumber: undefined, takeawayName: 'Ajith', tokenNo: '7' }),
  order(3, {
    orderType: 'DELIVERY',
    tableNumber: undefined,
    customerName: 'Nimali',
    status: 'SENT_TO_KITCHEN',
  }),
  order(4, { status: 'SERVED' }),
]

describe('orders screen list: filters, search, sort', () => {
  it('P1-ORD-09 the type filter keeps only that type; a search matches order no, table and name', () => {
    expect(applyFilters(ORDERS, { ...newFilterState(), type: 'DELIVERY' }).map((o) => o.orderNo)).toEqual([3])
    expect(applyFilters(ORDERS, { ...newFilterState(), query: 'aji' }).map((o) => o.orderNo)).toEqual([2])
    expect(applyFilters(ORDERS, { ...newFilterState(), query: '#4' }).map((o) => o.orderNo)).toEqual([4])
    expect(applyFilters(ORDERS, { ...newFilterState(), status: 'served' }).map((o) => o.orderNo)).toEqual([4])
  })

  it('P1-ORD-09 newest first by default, oldest first on request', () => {
    expect(sortOrders(ORDERS, 'newest').map((o) => o.orderNo)).toEqual([4, 3, 2, 1])
    expect(sortOrders(ORDERS, 'oldest').map((o) => o.orderNo)).toEqual([1, 2, 3, 4])
  })

  function mountList(orders: OrderSummary[]) {
    return mount(OrderList, {
      props: {
        orders,
        kind: 'open',
        now: new Date('2026-11-30T10:00:00Z'),
        loaded: true,
        filters: newFilterState(),
        'onUpdate:filters': () => undefined,
      },
      global: { plugins },
    })
  }

  it('P1-ORD-09 lists every open order as a card, with type chips and a search box', () => {
    const w = mountList(ORDERS)
    for (const no of [1, 2, 3, 4])
      expect(w.find(`[data-testid="pos-order-row-${no}"]`).exists(), String(no)).toBe(true)
    expect(w.find('[data-testid="orders-search"]').exists()).toBe(true)
    expect(w.get('[data-testid="orders-filter-type-count-ALL"]').text()).toBe('4')
    expect(w.get('[data-testid="orders-filter-type-count-DELIVERY"]').text()).toBe('1')
  })

  it('P1-ORD-09 tapping a card asks to open that order', async () => {
    const w = mountList(ORDERS)
    await w.get('[data-testid="pos-order-row-3"]').trigger('click')
    expect(w.emitted('open')?.[0]).toEqual(['o3'])
  })

  it('P1-ORD-09 an empty list says there are no open orders', () => {
    const w = mountList([])
    expect(w.get('[data-testid="open-empty"]').text()).toContain('No open orders')
  })
})

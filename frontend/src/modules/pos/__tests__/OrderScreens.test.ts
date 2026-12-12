import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import PrimeVue from 'primevue/config'
import ToastService from 'primevue/toastservice'
import { createPinia, setActivePinia } from 'pinia'
import type { FloorLayout, Order, OrderAction, OrderSummary, TableStatusEntry } from '@/api/types'
import OrderActions from '../OrderActions.vue'
import OrderCart from '../OrderCart.vue'
import FloorPlan from '../FloorPlan.vue'

const ALL: OrderAction[] = [
  'UPDATE_ORDER',
  'ADD_LINE',
  'EDIT_LINES',
  'CHANGE_PRICE_LIST',
  'SEND_TO_KITCHEN',
  'MARK_SERVED',
  'HOLD',
  'RECALL',
  'MOVE_TABLE',
  'MERGE',
  'SPLIT',
  'ASSIGN_RIDER',
  'MARK_PICKED_UP',
  'MARK_DELIVERED',
]

const TESTID: Partial<Record<OrderAction, string>> = {
  SEND_TO_KITCHEN: 'order-action-SEND_TO_KITCHEN',
  UPDATE_ORDER: 'order-action-UPDATE_ORDER',
  MARK_SERVED: 'order-action-MARK_SERVED',
  HOLD: 'order-action-HOLD',
  RECALL: 'order-action-RECALL',
  MOVE_TABLE: 'order-action-MOVE_TABLE',
  MERGE: 'order-action-MERGE',
  SPLIT: 'order-action-SPLIT',
  ASSIGN_RIDER: 'order-action-ASSIGN_RIDER',
  MARK_PICKED_UP: 'order-action-MARK_PICKED_UP',
  MARK_DELIVERED: 'order-action-MARK_DELIVERED',
}

const plugins = [[PrimeVue, { unstyled: true }], ToastService] as never
const ids = (w: { findAll(s: string): Array<{ attributes(n: string): string | undefined }> }) =>
  w.findAll('[data-testid]').map((e) => e.attributes('data-testid') as string)

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OrderActions (driven only by allowedActions)', () => {
  const mountActions = (allowed: OrderAction[], customItem = false) =>
    mount(OrderActions, { props: { allowed, busy: false, customItem, pendingCount: 2 }, global: { plugins } })

  it('P1-ORD-01 shows a button only for the actions the server allows', () => {
    const w = mountActions(['ADD_LINE', 'SEND_TO_KITCHEN', 'HOLD'])
    expect(ids(w).filter((i) => i.startsWith('order-action-'))).toEqual([
      'order-action-SEND_TO_KITCHEN',
      'order-action-HOLD',
    ])
    expect(w.get('[data-testid="order-action-SEND_TO_KITCHEN"]').text()).toContain('(2)')
  })

  it.each(Object.entries(TESTID))('P1-ORD-01 %s has a button only when allowed', (action, testid) => {
    const on = mountActions([action as OrderAction])
    expect(on.find(`[data-testid="${testid}"]`).exists()).toBe(true)
    const off = mountActions(ALL.filter((a) => a !== action))
    expect(off.find(`[data-testid="${testid}"]`).exists()).toBe(false)
  })

  it('P1-ORD-02 a held order offers recall only', () => {
    const w = mountActions(['RECALL'])
    expect(ids(w).filter((i) => i.startsWith('order-action-'))).toEqual(['order-action-RECALL'])
  })

  it('P1-ORD-05 the custom item button needs ADD_LINE and ORDER_CUSTOM_ITEM', () => {
    const sel = '[data-testid="order-action-CUSTOM_ITEM"]'
    expect(mountActions(['ADD_LINE'], true).find(sel).exists()).toBe(true)
    expect(mountActions(['ADD_LINE'], false).find(sel).exists()).toBe(false)
    expect(mountActions(['RECALL'], true).find(sel).exists()).toBe(false)
  })

  it('no double submit: every button is disabled while an action runs; clicks emit the matching event', async () => {
    const w = mount(OrderActions, {
      props: { allowed: ['SEND_TO_KITCHEN', 'HOLD'], busy: true, customItem: false, pendingCount: 0 },
      global: { plugins },
    })
    expect(w.findAll('button').every((b) => b.attributes('disabled') !== undefined)).toBe(true)
    const idle = mountActions(['SEND_TO_KITCHEN'])
    await idle.get('[data-testid="order-action-SEND_TO_KITCHEN"]').trigger('click')
    expect(idle.emitted('send')).toHaveLength(1)
  })
})

function order(over: Partial<Order> = {}): Order {
  return {
    id: 'o1',
    orderNo: 7,
    orderType: 'DELIVERY',
    status: 'OPEN',
    priceList: 'LOCAL',
    held: false,
    lines: [
      {
        id: 'l1',
        lineNo: 1,
        custom: false,
        name: 'Chicken kottu',
        kitchenStationId: 'k',
        qty: 2,
        unitPrice: '1100.00',
        modifiers: [{ modifierOptionId: 'm', name: 'Hot', priceDelta: '0.00' }],
        modifiersTotal: '0.00',
        lineAmount: '2200.00',
        note: 'no egg',
        status: 'PENDING',
      },
      {
        id: 'l2',
        lineNo: 2,
        custom: false,
        name: 'Mango juice',
        kitchenStationId: 'k',
        qty: 1,
        unitPrice: '550.00',
        modifiers: [],
        modifiersTotal: '0.00',
        lineAmount: '550.00',
        status: 'SENT',
      },
    ],
    kots: [],
    subtotal: '2750.00',
    serviceChargeRate: '0.00',
    serviceCharge: '0.00',
    discountTotal: '0.00',
    taxRate: '0.00',
    taxTotal: '0.00',
    total: '3250.00',
    delivery: { address: 'a', deliveryAreaId: 'd', deliveryAreaName: 'Far', deliveryFee: '500.00' },
    allowedActions: [],
    version: 1,
    ...over,
  } as Order
}

describe('OrderCart (server amounts only)', () => {
  const cart = (o: Order, editable = true, canRemove = true) =>
    mount(OrderCart, { props: { order: o, editable, canRemove }, global: { plugins } })

  it('P1-ORD-03 shows the server totals as written (LKR, 2 decimals), including the delivery fee line', () => {
    const w = cart(order())
    expect(w.get('[data-testid="cart-subtotal"]').text()).toBe('LKR 2,750.00')
    expect(w.get('[data-testid="cart-delivery-fee"]').text()).toBe('LKR 500.00')
    expect(w.get('[data-testid="cart-total"]').text()).toBe('LKR 3,250.00')
    expect(w.find('[data-testid="cart-service-charge"]').exists()).toBe(false)
    expect(w.get('[data-testid="line-amount-1"]').text()).toBe('LKR 2,200.00')
  })

  it('P1-ORD-04 shows modifiers, note and line status; only pending lines can be changed', () => {
    const w = cart(order())
    expect(w.get('[data-testid="line-mods-1"]').text()).toBe('Hot')
    expect(w.get('[data-testid="line-note-1"]').text()).toContain('no egg')
    expect(w.get('[data-testid="cart-line-status-1"]').text()).toBe('Not sent')
    expect(w.get('[data-testid="cart-line-status-2"]').text()).toBe('Sent')
    expect(w.find('[data-testid="line-inc-1"]').exists()).toBe(true)
    expect(w.find('[data-testid="line-inc-2"]').exists()).toBe(false)
    expect(w.find('[data-testid="line-remove-2"]').exists()).toBe(false)
  })

  it('P1-ORD-04 no edit controls when the server does not allow EDIT_LINES; no remove without LINE_CANCEL_BEFORE_KOT', () => {
    expect(cart(order(), false).find('[data-testid="line-inc-1"]').exists()).toBe(false)
    const noRemove = cart(order(), true, false)
    expect(noRemove.find('[data-testid="line-inc-1"]').exists()).toBe(true)
    expect(noRemove.find('[data-testid="line-remove-1"]').exists()).toBe(false)
  })

  it('P1-ORD-04 +/- and remove emit the line', async () => {
    const w = cart(order())
    await w.get('[data-testid="line-inc-1"]').trigger('click')
    await w.get('[data-testid="line-remove-1"]').trigger('click')
    expect(w.emitted('inc')?.[0]?.[0]).toMatchObject({ id: 'l1' })
    expect(w.emitted('remove')?.[0]?.[0]).toMatchObject({ id: 'l1' })
  })
})

describe('FloorPlan (live status colours)', () => {
  const layout: FloorLayout = {
    width: 1000,
    height: 700,
    tables: [
      { id: 't1', number: '1', section: 'Main', seats: 4, x: 100, y: 100 },
      { id: 't2', number: '2', section: 'Main', seats: 2, x: 500, y: 350 },
      { id: 't3', number: '3', section: 'Main', seats: 2, x: 900, y: 600 },
    ],
  }
  const statuses: TableStatusEntry[] = [
    { tableId: 't1', tableNumber: '1', status: 'FREE', orders: [] },
    {
      tableId: 't2',
      tableNumber: '2',
      status: 'OCCUPIED',
      orders: [{ orderId: 'o1', orderNo: 5, status: 'SENT_TO_KITCHEN', guests: 2, total: '100.00' }],
    },
    { tableId: 't3', tableNumber: '3', status: 'BILL_PRINTED', orders: [] },
  ]

  it('P1-DIN-01 places tables by their position (percent of the grid) and labels each status in text', () => {
    const w = mount(FloorPlan, { props: { layout, statuses } })
    expect(w.get('[data-testid="pos-table-2"]').attributes('style')).toContain('left: 50%')
    expect(w.get('[data-testid="pos-table-2"]').attributes('style')).toContain('top: 50%')
    expect(w.get('[data-testid="pos-table-1"]').attributes('data-status')).toBe('FREE')
    expect(w.get('[data-testid="pos-table-status-1"]').text()).toBe('Free')
    expect(w.get('[data-testid="pos-table-status-2"]').text()).toBe('Occupied')
    expect(w.get('[data-testid="pos-table-3"]').attributes('data-status')).toBe('BILL_PRINTED')
    expect(w.get('[data-testid="pos-table-status-3"]').text()).toBe('Bill printed')
  })

  it('BUG-1-013 a 10-character table number keeps its full text, title and aria-label; the card cuts it with an ellipsis', () => {
    const long = {
      ...layout,
      tables: [{ id: 't9', number: 'Q03D3971AB', section: 'Main', seats: 4, x: 500, y: 350 }],
    }
    const w = mount(FloorPlan, {
      props: {
        layout: long,
        statuses: [{ tableId: 't9', tableNumber: 'Q03D3971AB', status: 'FREE', orders: [] }],
      },
    })
    const card = w.get('[data-testid="pos-table-Q03D3971AB"]')
    expect(card.attributes('title')).toBe('Table Q03D3971AB')
    expect(card.attributes('aria-label')).toContain('Q03D3971AB')
    expect(card.get('.num').text()).toBe('Q03D3971AB')
    expect(card.get('.num').classes()).toContain('long')
    expect(w.get('[data-testid="pos-table-status-Q03D3971AB"]').text()).toBe('Free')
  })

  it('P1-DIN-01 emits the tapped table', async () => {
    const w = mount(FloorPlan, { props: { layout, statuses } })
    await w.get('[data-testid="pos-table-2"]').trigger('click')
    expect(w.emitted('select')?.[0]).toEqual(['t2'])
  })
})

// ---------------------------------------------------------------- POS home

const perms = new Set<string>()
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ has: (c: string) => perms.has(c) }) }))

const layoutFn = vi.fn()
const statusFn = vi.fn()
const listFn = vi.fn()
vi.mock('@/api/floor', () => ({ floorApi: { layout: () => layoutFn() } }))
vi.mock('@/api/orders', () => ({
  ordersApi: { tableStatuses: () => statusFn(), list: (q: unknown) => listFn(q) },
}))
vi.mock('vue-router', async (orig) => ({
  ...(await orig<typeof import('vue-router')>()),
  useRouter: () => ({ push: vi.fn() }),
  RouterLink: { template: '<a><slot /></a>' },
}))

// The first mount of PosHomeView loads PrimeVue and the floor plan; under a full parallel run it can pass 5 s.
describe('POS home permissions and lists', { timeout: 20_000 }, () => {
  async function home(p: string[], heldCount = 1) {
    perms.clear()
    p.forEach((c) => perms.add(c))
    setActivePinia(createPinia())
    layoutFn.mockResolvedValue({ width: 1000, height: 700, tables: [] })
    statusFn.mockResolvedValue([])
    const heldOne = {
      id: 'h14',
      orderNo: 14,
      orderType: 'TAKEAWAY',
      status: 'OPEN',
      priceList: 'LOCAL',
      held: true,
      terminal: { id: 't', name: 'c' },
      lineCount: 2,
      total: '10.00',
      createdAt: 'x',
      updatedAt: 'x',
      takeawayName: 'Ajith',
      tokenNo: '14',
    } as OrderSummary
    const held = Array.from({ length: heldCount }, (_, i) => ({
      ...heldOne,
      id: `h${14 + i}`,
      orderNo: 14 + i,
    }))
    listFn.mockImplementation(async (q: { held?: boolean }) => ({
      items: q.held ? held : [],
      page: 0,
      size: 50,
      totalItems: q.held ? held.length : 0,
    }))
    const { default: PosHomeView } = await import('../PosHomeView.vue')
    const w = mount(PosHomeView, { attachTo: document.body, global: { plugins } })
    await flushPromises()
    return w
  }

  it('P1-ORD-02 hides takeaway / delivery / credit without ORDER_CREATE_NON_DINE_IN', async () => {
    const w = await home(['ORDER_VIEW', 'ORDER_CREATE'])
    expect(w.find('[data-testid="pos-new-dine-in"]').exists()).toBe(true)
    for (const id of ['pos-new-takeaway', 'pos-new-delivery', 'pos-new-credit'])
      expect(w.find(`[data-testid="${id}"]`).exists(), id).toBe(false)
  })

  it('P1-ORD-02 shows all new-order buttons with ORDER_CREATE_NON_DINE_IN; viewers without ORDER_CREATE get none', async () => {
    const all = await home(['ORDER_VIEW', 'ORDER_CREATE', 'ORDER_CREATE_NON_DINE_IN'])
    for (const id of ['pos-new-dine-in', 'pos-new-takeaway', 'pos-new-delivery', 'pos-new-credit'])
      expect(all.find(`[data-testid="${id}"]`).exists(), id).toBe(true)
    all.unmount()
    const viewer = await home(['ORDER_VIEW'])
    expect(viewer.find('[data-testid="pos-new-dine-in"]').exists()).toBe(false)
  })

  it('BUG-1-012 every one of 8 held orders is listed in its own held panel, apart from the open list', async () => {
    const w = await home(['ORDER_VIEW', 'ORDER_CREATE'], 8)
    expect(w.get('[data-testid="pos-held-orders"]').text()).toContain('(8)')
    await w.get('[data-testid="pos-held-orders"]').trigger('click')
    const panel = w.get('[data-testid="held-orders"]')
    for (let no = 14; no < 22; no++) {
      expect(panel.find(`[data-testid="pos-held-${no}"]`).exists(), String(no)).toBe(true)
    }
    const openPanel = w.get('[data-testid="open-orders"]')
    expect(panel.element.contains(openPanel.element)).toBe(false)
    expect(openPanel.element.contains(panel.element)).toBe(false)
  })

  it('the POS home has an Open orders button to the full orders screen and a short open-orders list', async () => {
    const w = await home(['ORDER_VIEW', 'ORDER_CREATE'])
    expect(w.find('[data-testid="pos-open-orders"]').exists()).toBe(true)
    expect(w.get('[data-testid="open-orders"]').text()).toContain('Open orders (0)')
    expect(w.find('[data-testid="orders-search"]').exists()).toBe(false)
  })

  it('P1-ORD-09 lists held orders of this terminal after the Held orders button is pressed', async () => {
    const w = await home(['ORDER_VIEW', 'ORDER_CREATE'])
    expect(w.find('[data-testid="pos-held-14"]').exists()).toBe(false)
    await w.get('[data-testid="pos-held-orders"]').trigger('click')
    expect(w.get('[data-testid="pos-held-14"]').text()).toContain('Takeaway')
    expect(listFn).toHaveBeenCalledWith(expect.objectContaining({ held: true }))
  })
})

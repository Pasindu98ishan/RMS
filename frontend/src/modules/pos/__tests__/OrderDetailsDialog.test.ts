import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import PrimeVue from 'primevue/config'
import ToastService from 'primevue/toastservice'
import type { Order } from '@/api/types'

vi.mock('@/api/settings', () => ({
  settingsApi: {
    deliveryAreaOptions: vi.fn(async () => [
      { id: 'a1', name: 'Near', fee: '200.00' },
      { id: 'a2', name: 'Far', fee: '500.00' },
    ]),
  },
}))
vi.mock('@/api/customers', () => ({
  customersApi: { find: vi.fn(async () => ({ items: [] })), create: vi.fn() },
}))

const { default: OrderDetailsDialog } = await import('../OrderDetailsDialog.vue')

const plugins = [[PrimeVue, { unstyled: true }], ToastService] as never
const q = <T extends HTMLElement = HTMLElement>(id: string) =>
  document.body.querySelector<T>(`[data-testid="${id}"]`)

afterEach(() => {
  document.body.innerHTML = ''
})

const base = {
  id: 'o1',
  orderNo: 5,
  status: 'OPEN',
  priceList: 'LOCAL',
  held: false,
  lines: [],
  kots: [],
  allowedActions: ['UPDATE_ORDER'],
  version: 1,
} as unknown as Order

const dineIn = {
  ...base,
  orderType: 'DINE_IN',
  dineIn: { tableId: 't1', tableNumber: '3', guests: 4, waiterName: 'Kamal' },
} as Order
const takeaway = {
  ...base,
  orderType: 'TAKEAWAY',
  takeaway: { takeawayName: 'Ajith', tokenNo: '14' },
} as Order
const delivery = {
  ...base,
  orderType: 'DELIVERY',
  customer: { id: 'c1', name: 'Nimal', phone: '0771111111', address: '12 Beach Rd' },
  delivery: { address: '12 Beach Rd', deliveryAreaId: 'a1', deliveryAreaName: 'Near', deliveryFee: '200.00' },
} as Order

async function open(order: Order) {
  const w = mount(OrderDetailsDialog, {
    attachTo: document.body,
    props: { visible: true, order },
    global: { plugins },
  })
  await flushPromises()
  return w
}

async function set(id: string, value: string, event = 'input') {
  const el = q<HTMLInputElement | HTMLSelectElement>(id)!
  el.value = value
  el.dispatchEvent(new Event(event, { bubbles: true }))
  el.dispatchEvent(new Event('change', { bubbles: true }))
  el.dispatchEvent(new Event('blur'))
  await flushPromises()
}

describe('OrderDetailsDialog (UPDATE_ORDER)', () => {
  it('P1-ORD-02 dine-in: starts from the current guests and waiter; the table is changed with Move', async () => {
    const w = await open(dineIn)
    expect(q<HTMLInputElement>('details-guests')!.value).toBe('4')
    expect(q<HTMLInputElement>('details-waiter')!.value).toBe('Kamal')
    expect(q('details-table')!.textContent).toContain('Use Move')
    await set('details-guests', '6')
    await set('details-waiter', '')
    q('details-save')!.click()
    await flushPromises()
    expect(w.emitted('confirm')?.[0]?.[0]).toEqual({ dineIn: { guests: 6 } })
  })

  it('CR-1 takeaway: shows the server token read-only; the name is optional and may be cleared', async () => {
    const w = await open(takeaway)
    expect(q('details-takeaway-token')?.textContent).toContain('Token 14')
    expect(q('details-takeaway-token')?.tagName).not.toBe('INPUT')
    await set('details-takeaway-name', '')
    q('details-save')!.click()
    await flushPromises()
    expect(w.emitted('confirm')?.[0]?.[0]).toEqual({ takeaway: {} })
  })

  it('P1-DEL-01 delivery: keeps the customer, changes address and area, shows the server fee', async () => {
    const w = await open(delivery)
    expect(q('details-customer')!.textContent).toContain('Nimal')
    await set('details-address', '5 Temple Rd')
    await set('details-area', 'a2', 'change')
    expect(q('details-fee')!.textContent).toContain('LKR 500.00')
    q('details-save')!.click()
    await flushPromises()
    expect(w.emitted('confirm')?.[0]?.[0]).toEqual({
      customerId: 'c1',
      delivery: { address: '5 Temple Rd', deliveryAreaId: 'a2' },
    })
  })

  it('P1-DEL-01 delivery: an empty address is refused before the request', async () => {
    const w = await open(delivery)
    await set('details-address', '')
    q('details-save')!.click()
    await flushPromises()
    expect(q('field-error-address')?.textContent).toContain('address')
    expect(w.emitted('confirm')).toBeUndefined()
  })

  it('shows the server error as written', async () => {
    const w = mount(OrderDetailsDialog, {
      attachTo: document.body,
      props: { visible: true, order: dineIn, error: 'Changing the order details is not allowed now.' },
      global: { plugins },
    })
    await flushPromises()
    expect(q('details-error')!.textContent).toBe('Changing the order details is not allowed now.')
    w.unmount()
  })
})

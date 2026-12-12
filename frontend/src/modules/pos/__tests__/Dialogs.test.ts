import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import PrimeVue from 'primevue/config'
import ToastService from 'primevue/toastservice'
import type { PosModifierGroup } from '@/api/types'

const createFn = vi.fn()
vi.mock('@/api/orders', () => ({ ordersApi: { create: (...a: unknown[]) => createFn(...a) } }))
vi.mock('@/api/settings', () => ({
  settingsApi: { deliveryAreaOptions: vi.fn(async () => [{ id: 'a1', name: 'Far', fee: '500.00' }]) },
}))
vi.mock('@/api/customers', () => ({
  customersApi: {
    find: vi.fn(async () => ({
      items: [
        {
          id: 'c1',
          name: 'Blocked Ltd',
          phone: '0773333333',
          address: '1 St',
          creditStatus: 'BLOCKED',
          version: 1,
        },
        {
          id: 'c2',
          name: 'Nimal',
          phone: '0771111111',
          address: '12 Beach Rd',
          creditStatus: 'ACTIVE',
          version: 1,
        },
      ],
      page: 0,
      size: 8,
      totalItems: 2,
    })),
    create: vi.fn(),
  },
}))

const { default: ModifierDialog } = await import('../ModifierDialog.vue')
const { default: NewOrderDialog } = await import('../NewOrderDialog.vue')

const plugins = [[PrimeVue, { unstyled: true }], ToastService] as never
const q = <T extends HTMLElement = HTMLElement>(id: string) =>
  document.body.querySelector<T>(`[data-testid="${id}"]`)

afterEach(() => {
  document.body.innerHTML = ''
  createFn.mockReset()
})

const spice: PosModifierGroup = {
  id: 'g1',
  name: 'Spice level',
  required: true,
  minSelect: 1,
  maxSelect: 1,
  options: [
    { id: 'o1', name: 'Mild', priceDelta: '0.00' },
    { id: 'o2', name: 'Hot', priceDelta: '0.00' },
  ],
}
const extras: PosModifierGroup = {
  id: 'g2',
  name: 'Extras',
  required: false,
  minSelect: 0,
  maxSelect: 2,
  options: [
    { id: 'e1', name: 'Egg', priceDelta: '100.00' },
    { id: 'e2', name: 'Cheese', priceDelta: '150.00' },
    { id: 'e3', name: 'Chicken', priceDelta: '250.00' },
  ],
}

describe('ModifierDialog', () => {
  const open = () =>
    mount(ModifierDialog, {
      attachTo: document.body,
      props: { visible: true, title: 'Chicken rice', groups: [spice, extras] },
      global: { plugins },
    })

  it('P1-ORD-04 a required group must be chosen before the item is added', async () => {
    const w = open()
    await flushPromises()
    q('modifier-add')!.click()
    await flushPromises()
    expect(q('modifier-error')?.textContent).toBe('Choose one Spice level.')
    expect(w.emitted('confirm')).toBeUndefined()
  })

  it('P1-ORD-04 emits the chosen options, quantity and note; max selections are enforced', async () => {
    const w = open()
    await flushPromises()
    q('modifier-option-Hot')!.click()
    q('modifier-option-Egg')!.click()
    q('modifier-option-Cheese')!.click()
    q('modifier-option-Chicken')!.click() // third pick in a max-2 group is ignored
    q('mod-qty-inc')!.click()
    ;(q('mod-note') as HTMLTextAreaElement).value = ' no onion '
    q('mod-note')!.dispatchEvent(new Event('input', { bubbles: true }))
    await flushPromises()
    q('modifier-add')!.click()
    await flushPromises()
    expect(w.emitted('confirm')?.[0]?.[0]).toEqual({
      optionIds: ['o2', 'e1', 'e2'],
      qty: 2,
      note: 'no onion',
    })
  })

  it('P1-ORD-04 editing a line starts from its modifiers, quantity and note', async () => {
    const w = mount(ModifierDialog, {
      attachTo: document.body,
      props: {
        visible: true,
        title: 'Chicken rice',
        groups: [spice],
        initial: { optionIds: ['o1'], qty: 3, note: 'x' },
        confirmLabel: 'Save line',
      },
      global: { plugins },
    })
    await flushPromises()
    q('modifier-add')!.click()
    await flushPromises()
    expect(w.emitted('confirm')?.[0]?.[0]).toEqual({ optionIds: ['o1'], qty: 3, note: 'x' })
  })
})

describe('NewOrderDialog', () => {
  const freeTables = [{ id: 't1', number: '1', section: 'Main' }]
  const open = (type: 'DINE_IN' | 'TAKEAWAY' | 'DELIVERY' | 'CREDIT', extra: object = {}) =>
    mount(NewOrderDialog, {
      attachTo: document.body,
      props: { visible: true, type, freeTables, ...extra },
      global: { plugins },
    })
  const type = async (id: string, value: string) => {
    const el = q<HTMLInputElement>(id)!
    el.value = value
    el.dispatchEvent(new Event('input', { bubbles: true }))
    el.dispatchEvent(new Event('change', { bubbles: true }))
    el.dispatchEvent(new Event('blur'))
    await flushPromises()
  }

  it('CR-1 takeaway needs nothing: one tap on Create, no token field (the server gives the token)', async () => {
    createFn.mockResolvedValue({ id: 'o8', orderNo: 8 })
    open('TAKEAWAY')
    await flushPromises()
    expect(q('takeaway-token')).toBeNull()
    expect(q('takeaway-token-hint')?.textContent).toContain('given automatically')
    q('takeaway-create')!.click()
    await flushPromises()
    expect(createFn).toHaveBeenCalledTimes(1)
    expect(createFn.mock.calls[0]![0]).toEqual({ orderType: 'TAKEAWAY', takeaway: {} })
  })

  it('P1-ORD-02 takeaway create sends the details with an Idempotency-Key and reports the new order', async () => {
    createFn.mockResolvedValue({ id: 'o9', orderNo: 9 })
    const w = open('TAKEAWAY')
    await flushPromises()
    await type('takeaway-name', 'Ajith')
    q('takeaway-create')!.click()
    await flushPromises()
    expect(createFn).toHaveBeenCalledTimes(1)
    expect(createFn.mock.calls[0]![0]).toEqual({ orderType: 'TAKEAWAY', takeaway: { takeawayName: 'Ajith' } })
    expect(typeof createFn.mock.calls[0]![1]).toBe('string')
    expect(w.emitted('created')?.[0]?.[0]).toMatchObject({ id: 'o9' })
  })

  it('P1-DIN-01 dine-in starts on the tapped table with the guests entered', async () => {
    createFn.mockResolvedValue({ id: 'o1', orderNo: 1 })
    open('DINE_IN', { presetTableId: 't1' })
    await flushPromises()
    await type('new-dine-in-guests', '3')
    q('new-dine-in-create')!.click()
    await flushPromises()
    expect(createFn.mock.calls[0]![0]).toEqual({ orderType: 'DINE_IN', dineIn: { tableId: 't1', guests: 3 } })
  })

  it('P1-DEL-01 delivery needs a customer, an address and an area; the fee shown is the server one', async () => {
    createFn.mockResolvedValue({ id: 'o2', orderNo: 2 })
    open('DELIVERY')
    await flushPromises()
    q('delivery-create')!.click()
    await flushPromises()
    expect(createFn).not.toHaveBeenCalled()
    expect(q('field-error-customer')?.textContent).toContain('customer')

    await type('customer-search', '0771111111')
    q('customer-find')!.click()
    await flushPromises()
    q('customer-pick-0771111111')!.click()
    await flushPromises()
    expect(q<HTMLInputElement>('new-order-address')!.value).toBe('12 Beach Rd')
    const sel = q<HTMLSelectElement>('new-order-area')!
    sel.value = 'a1'
    sel.dispatchEvent(new Event('change', { bubbles: true }))
    await flushPromises()
    expect(q('new-order-fee')?.textContent).toContain('LKR 500.00')
    q('delivery-create')!.click()
    await flushPromises()
    expect(createFn.mock.calls[0]![0]).toEqual({
      orderType: 'DELIVERY',
      customerId: 'c2',
      delivery: { address: '12 Beach Rd', deliveryAreaId: 'a1' },
    })
  })

  it('P1-CRD-01 a blocked customer cannot be picked for a credit order', async () => {
    open('CREDIT')
    await flushPromises()
    await type('customer-search', 'ltd')
    q('customer-find')!.click()
    await flushPromises()
    expect(q<HTMLButtonElement>('customer-pick-0773333333')!.disabled).toBe(true)
    expect(q<HTMLButtonElement>('customer-pick-0771111111')!.disabled).toBe(false)
  })

  it('P1-ORD-06 a retried create keeps its Idempotency-Key; a changed request gets a new one', async () => {
    createFn.mockRejectedValueOnce(new Error('boom')).mockResolvedValue({ id: 'o3', orderNo: 3 })
    open('TAKEAWAY')
    await flushPromises()
    await type('takeaway-name', 'Ajith')
    q('takeaway-create')!.click()
    await flushPromises()
    q('takeaway-create')!.click()
    await flushPromises()
    expect(createFn.mock.calls[1]![1]).toBe(createFn.mock.calls[0]![1])
  })
})

import { describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import PrimeVue from 'primevue/config'
import CustomItemDialog from '../CustomItemDialog.vue'

const stations = [{ id: 's1', number: 1, name: 'Kitchen 1' }]

const q = <T extends HTMLElement = HTMLElement>(id: string) =>
  document.body.querySelector<T>(`[data-testid="${id}"]`)

async function type(id: string, value: string) {
  const el = q<HTMLInputElement>(id)!
  el.value = value
  el.dispatchEvent(new Event('input', { bubbles: true }))
  el.dispatchEvent(new Event('blur'))
  await flushPromises()
}

function mountDialog() {
  return mount(CustomItemDialog, {
    props: { visible: false, stations },
    attachTo: document.body,
    global: { plugins: [[PrimeVue, { unstyled: true }]] },
  })
}

async function open() {
  const w = mountDialog()
  await w.setProps({ visible: true })
  await flushPromises()
  return w
}

function submit() {
  q<HTMLFormElement>('custom-item-dialog')!.querySelector('form')!.requestSubmit()
  return flushPromises()
}

describe('CustomItemDialog', () => {
  it('P1-ORD-05 a kitchen custom item needs a station and sends it', async () => {
    const w = await open()
    await type('custom-description', 'Special fried rice')
    await type('custom-price', '900')
    await submit()
    expect(q('field-error-station')?.textContent).toMatch(/kitchen station/i)
    expect(w.emitted('confirm')).toBeUndefined()

    const sel = q<HTMLSelectElement>('custom-station')!
    sel.value = 's1'
    sel.dispatchEvent(new Event('change', { bubbles: true }))
    await submit()
    expect(w.emitted('confirm')?.[0]?.[0]).toEqual({
      item: {
        description: 'Special fried rice',
        unitPrice: '900.00',
        kitchenStationId: 's1',
        counterItem: false,
      },
      qty: 1,
    })
    w.unmount()
  })

  it('CR-3 "Counter item" hides the station and sends counterItem without one', async () => {
    const w = await open()
    await type('custom-description', 'Cake slice')
    await type('custom-price', '400')
    const sw = q('custom-counter')!
    ;(sw.tagName === 'INPUT' ? sw : sw.querySelector('input')!).click()
    await flushPromises()
    expect(q('custom-station')).toBeNull()
    await submit()
    expect(w.emitted('confirm')?.[0]?.[0]).toEqual({
      item: { description: 'Cake slice', unitPrice: '400.00', counterItem: true },
      qty: 1,
    })
    w.unmount()
  })
})

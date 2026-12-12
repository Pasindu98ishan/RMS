import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { h, nextTick } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import TicketRail from '../TicketRail.vue'
import { useKdsStore } from '@/stores/kds'

/** jsdom has no layout: a 1252 px rail and 300 px cards with 14 px gaps (4 fit). */
const CARD = 300
const GAP = 14
const saved: Array<[string, PropertyDescriptor | undefined]> = []
function stub(prop: string, get: (this: HTMLElement) => number) {
  saved.push([prop, Object.getOwnPropertyDescriptor(HTMLElement.prototype, prop)])
  Object.defineProperty(HTMLElement.prototype, prop, { configurable: true, get })
}

function rail(n: number) {
  return mount(TicketRail, {
    props: { count: n, testid: 'kds-grid' },
    slots: { default: () => Array.from({ length: n }, (_, i) => h('article', { class: 'card', key: i })) },
  })
}

describe('TicketRail (CR-2 one row, scroll sideways)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    stub('clientWidth', function () {
      return this.classList.contains('rail') ? 1252 : 0
    })
    stub('offsetLeft', function () {
      return this.classList.contains('card')
        ? [...this.parentElement!.children].indexOf(this) * (CARD + GAP)
        : 0
    })
    stub('offsetWidth', function () {
      return this.classList.contains('card') ? CARD : 0
    })
  })
  afterEach(() => {
    for (const [prop, desc] of saved.reverse()) {
      if (desc) Object.defineProperty(HTMLElement.prototype, prop, desc)
      else delete (HTMLElement.prototype as unknown as Record<string, unknown>)[prop]
    }
    saved.length = 0
  })

  it('shows 4 across and reports the off-screen tickets to the header; scrolling updates the count', async () => {
    const kds = useKdsStore()
    const w = rail(6)
    await nextTick()
    expect(w.get('.rail').attributes('style')).toContain('--kds-cols: 4')
    expect(kds.moreTickets).toBe(2)
    // Nothing is drawn over the cards.
    expect(w.find('[data-testid="kds-more-tickets"]').exists()).toBe(false)
    const el = w.get('.rail').element as HTMLElement
    el.scrollLeft = CARD + GAP
    await w.get('.rail').trigger('scroll')
    expect(kds.moreTickets).toBe(1)
    el.scrollLeft = 2 * (CARD + GAP)
    await w.get('.rail').trigger('scroll')
    expect(kds.moreTickets).toBe(0)
  })

  it('the header chip scrolls to the next off-screen ticket; unmount clears the count', async () => {
    const kds = useKdsStore()
    const w = rail(6)
    await nextTick()
    const el = w.get('.rail').element as HTMLElement
    el.scrollTo = undefined as unknown as HTMLElement['scrollTo'] // jsdom: fall back to scrollLeft
    kds.showNextTickets()
    // Ticket 5 (right edge 1556) becomes the last one in view: 1556 - 1252.
    expect(el.scrollLeft).toBe(5 * CARD + 4 * GAP - 1252)
    expect(kds.moreTickets).toBe(1)
    w.unmount()
    expect(kds.moreTickets).toBe(0)
  })

  it('no count when all tickets fit', async () => {
    const kds = useKdsStore()
    const w = rail(3)
    await nextTick()
    expect(kds.moreTickets).toBe(0)
    expect(w.find('[data-testid="kds-grid"]').exists()).toBe(true)
  })
})

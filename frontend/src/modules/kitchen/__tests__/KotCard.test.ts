import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { nextTick } from 'vue'
import type { KitchenKot } from '@/api/types'
import KotCard from '../KotCard.vue'

const T0 = Date.parse('2026-11-30T06:00:00Z')
const LINE_H = 40

function kot(lines: number, over: Partial<KitchenKot> = {}): KitchenKot {
  return {
    id: 'k1',
    kotNo: 7,
    orderId: 'o1',
    orderNo: 12,
    orderType: 'TAKEAWAY',
    status: 'NEW',
    resent: false,
    kitchenStationId: 's1',
    kitchenStationName: 'Kitchen 1',
    targetPrepMinutes: 15,
    sentAt: new Date(T0 - 75_000).toISOString(),
    otherKitchens: false,
    lines: Array.from({ length: lines }, (_, i) => ({
      orderLineId: `l${i + 1}`,
      name: `Item ${i + 1}`,
      qty: 1,
      cancelled: false,
    })),
    version: 1,
    ...over,
  }
}

/**
 * jsdom has no layout: give each list item a 40 px row (from its position in the list) and the
 * scroll box a 200 px visible height, so the "N more items" logic can be checked.
 */
const saved: Array<[object, string, PropertyDescriptor | undefined]> = []
function stub(proto: object, prop: string, get: (this: HTMLElement) => number) {
  saved.push([proto, prop, Object.getOwnPropertyDescriptor(proto, prop)])
  Object.defineProperty(proto, prop, { configurable: true, get })
}

describe('KotCard (CR-2 fixed size, CR-1 token, CR-4 timer)', () => {
  beforeEach(() => {
    const index = (el: HTMLElement) => (el.tagName === 'LI' ? [...el.parentElement!.children].indexOf(el) : 0)
    stub(HTMLElement.prototype, 'offsetTop', function () {
      return index(this) * LINE_H
    })
    stub(HTMLElement.prototype, 'offsetHeight', function () {
      return this.tagName === 'LI' ? LINE_H : 0
    })
    stub(HTMLElement.prototype, 'clientHeight', function () {
      return this.classList.contains('scroll') ? 200 : 0
    })
  })
  afterEach(() => {
    for (const [proto, prop, desc] of saved.reverse()) {
      if (desc) Object.defineProperty(proto, prop, desc)
      else delete (proto as Record<string, unknown>)[prop]
    }
    saved.length = 0
  })

  it('CR-2 a long ticket shows "▼ N more items" for the rows below the visible part; scrolling updates it', async () => {
    const w = mount(KotCard, { props: { kot: kot(12), nowMs: T0, canOperate: true } })
    await nextTick()
    // 12 rows of 40 px in a 200 px box: rows 6..12 reach below 200 px.
    expect(w.get('[data-testid="kds-more-7"]').text()).toBe('▼ 7 more items')
    // The big button is still there (only the list scrolls).
    expect(w.find('[data-testid="kds-action-7"]').exists()).toBe(true)

    const box = w.get('.scroll').element as HTMLElement
    box.scrollTop = 240
    await w.get('.scroll').trigger('scroll')
    expect(w.get('[data-testid="kds-more-7"]').text()).toBe('▼ 1 more item')
    box.scrollTop = 280
    await w.get('.scroll').trigger('scroll')
    expect(w.find('[data-testid="kds-more-7"]').exists()).toBe(false)
  })

  it('CR-2 a short ticket has no label', async () => {
    const w = mount(KotCard, { props: { kot: kot(2), nowMs: T0, canOperate: true } })
    await nextTick()
    expect(w.find('[data-testid="kds-more-7"]').exists()).toBe(false)
  })

  it('CR-1 shows the takeaway token large; CR-4 timer reads mm:ss and an old ticket gets a day tag', async () => {
    const w = mount(KotCard, {
      props: {
        kot: kot(1, { tokenNo: '12', customerName: 'Ajith', sentAt: '2026-11-29T05:00:00Z' }),
        nowMs: T0,
      },
    })
    expect(w.get('.place').text()).toBe('Token 12')
    expect(w.get('[data-testid="kds-order-7"]').text()).toContain('Ajith')
    expect(w.get('[data-testid="kds-timer-7"]').text()).toBe('1 d')
    expect(w.get('[data-testid="kds-old-7"]').text()).toBe('Yesterday')

    await w.setProps({ kot: kot(1, { tokenNo: '12' }) })
    expect(w.get('[data-testid="kds-timer-7"]').text()).toBe('01:15')
    expect(w.find('[data-testid="kds-old-7"]').exists()).toBe(false)
  })
})

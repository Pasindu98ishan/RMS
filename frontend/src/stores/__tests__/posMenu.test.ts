import { describe, expect, it } from 'vitest'
import type { PosMenu } from '@/api/types'
import { filterMenuItems, indexMenu } from '../posMenu'

function menu(n: number): PosMenu {
  const items = Array.from({ length: n }, (_, i) => ({
    id: `i${i}`,
    code: `C${String(i).padStart(3, '0')}`,
    name: i % 7 === 0 ? `Chicken dish ${i}` : `Plain dish ${i}`,
    counterItem: false,
    stationId: 's1',
    localPrice: '100.00',
    available: true,
    modifierGroupIds: [],
  }))
  return {
    generatedAt: '2026-11-29T00:00:00Z',
    categories: [
      { id: 'c1', name: 'A', sortOrder: 1, items: items.slice(0, n / 2) },
      { id: 'c2', name: 'B', sortOrder: 2, items: items.slice(n / 2) },
    ],
    modifierGroups: [],
    kitchenStations: [],
  } as PosMenu
}

describe('POS menu search', () => {
  it('P1-ORD-03 finds by name words and by code, exact code first', () => {
    const idx = indexMenu(menu(40))
    expect(filterMenuItems(idx, 'chicken').length).toBe(6)
    expect(filterMenuItems(idx, 'chick 14').map((i) => i.code)).toEqual(['C014'])
    expect(filterMenuItems(idx, 'c007')[0]?.code).toBe('C007')
  })

  it('P1-ORD-03 with no search text shows the chosen category; typing searches every category', () => {
    const idx = indexMenu(menu(40))
    expect(filterMenuItems(idx, '', 'c2').length).toBe(20)
    expect(filterMenuItems(idx, 'plain', 'c2').length).toBeGreaterThan(20)
  })

  it('P1-ORD-03 results for 300 items come back well under 300 ms', () => {
    const idx = indexMenu(menu(300))
    const t0 = performance.now()
    for (let i = 0; i < 50; i++) filterMenuItems(idx, 'chicken dish 1')
    expect((performance.now() - t0) / 50).toBeLessThan(300)
  })
})

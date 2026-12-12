import { describe, expect, it } from 'vitest'
import { routes, router } from '../index'
import { decideNavigation } from '../guard'
import { canAccess } from '../access'
import type { PermissionCode } from '@/api/types'

/** M1.1 admin routes and the permission each needs (permissions matrix / m1.1-scope.md). */
const EXPECTED: Array<[path: string, permission: PermissionCode]> = [
  ['menu/items', 'MENU_MANAGE'],
  ['menu/categories', 'MENU_MANAGE'],
  ['menu/modifiers', 'MENU_MANAGE'],
  ['kitchens', 'MENU_MANAGE'],
  ['menu/availability', 'MENU_AVAILABILITY'],
  ['floor', 'FLOOR_MANAGE'],
  ['delivery-areas', 'SETTINGS_MANAGE'],
  ['reasons', 'SETTINGS_MANAGE'],
  ['import', 'DATA_IMPORT'],
]

const admin = routes.find((r) => r.path === '/admin')
const child = (path: string) => admin?.children?.find((c) => c.path === path)

describe('M1.1 route permissions', () => {
  it.each(EXPECTED)('P1-RBAC-03 /admin/%s needs %s', (path, permission) => {
    const meta = child(path)?.meta
    expect(meta?.anyOf).toEqual([permission])
    expect(canAccess(meta ?? {}, (c) => c === permission)).toBe(true)
    expect(canAccess(meta ?? {}, () => false)).toBe(false)
  })

  it('every M1.1 admin screen is in the side menu', () => {
    for (const [path] of EXPECTED) expect(child(path)?.meta?.nav?.label, path).toBeTruthy()
  })

  it('P1-MENU-06 a cashier holding only MENU_AVAILABILITY reaches the sold-out board on the POS, not the item editor', () => {
    const pos = routes.find((r) => r.path === '/pos')
    const board = pos?.children?.find((c) => c.path === 'availability')?.meta
    const has = (c: PermissionCode) => ['ORDER_VIEW', 'MENU_AVAILABILITY'].includes(c)
    expect(canAccess(board ?? {}, has)).toBe(true)
    expect(canAccess(child('menu/items')?.meta ?? {}, has)).toBe(false)
  })

  it('P1-RBAC-03 Q35: the real router resolves /admin/menu/availability to the admin shell AND the child, and a cashier is refused', () => {
    const to = router.resolve('/admin/menu/availability')
    expect(to.matched.map((m) => m.path)).toEqual(['/admin', '/admin/menu/availability'])
    const guard = (perms: PermissionCode[]) =>
      decideNavigation(to, {
        authenticated: true,
        sessionType: 'TERMINAL',
        terminalType: 'CASHIER_POS',
        has: (c) => perms.includes(c),
      })
    expect(guard(['ORDER_VIEW', 'MENU_AVAILABILITY'])).toMatchObject({ path: '/forbidden' })
    expect(guard(['FLOOR_MANAGE', 'MENU_AVAILABILITY'])).toBe(true)
    // The POS copy of the board stays open to the cashier.
    const pos = router.resolve('/pos/availability')
    expect(
      decideNavigation(pos, {
        authenticated: true,
        sessionType: 'TERMINAL',
        terminalType: 'CASHIER_POS',
        has: (c) => ['ORDER_VIEW', 'MENU_AVAILABILITY'].includes(c),
      }),
    ).toBe(true)
  })

  it('P1-AUTH-04 ADR-008: /pos and /kitchen are marked terminal-session only; /home and /terminal-required exist', () => {
    expect(routes.find((r) => r.path === '/pos')?.meta?.terminalSession).toBe(true)
    expect(routes.find((r) => r.path === '/kitchen')?.meta?.terminalSession).toBe(true)
    expect(routes.find((r) => r.path === '/admin')?.meta?.terminalSession).toBeFalsy()
    expect(router.resolve('/home').name).toBe('home')
    expect(router.resolve('/terminal-required').name).toBe('terminal-required')
    const toPos = router.resolve('/pos/availability')
    expect(
      decideNavigation(toPos, {
        authenticated: true,
        sessionType: 'PERSONAL',
        terminalType: null,
        has: () => true,
      }),
    ).toEqual({ path: '/terminal-required', query: { from: '/pos/availability' } })
  })
})

describe('M1.2 route permissions', () => {
  it('P1-DEL-01 /admin/riders needs RIDER_LIST_MANAGE and /admin/customers needs CUSTOMER_MANAGE, both in the side menu', () => {
    expect(child('riders')?.meta?.anyOf).toEqual(['RIDER_LIST_MANAGE'])
    expect(child('customers')?.meta?.anyOf).toEqual(['CUSTOMER_MANAGE'])
    expect(child('riders')?.meta?.nav?.label).toBeTruthy()
    expect(child('customers')?.meta?.nav?.label).toBeTruthy()
  })

  it('P1-ORD-01 the order screen and the delivery board open for ORDER_VIEW in a terminal session only', () => {
    const guard = (path: string, sessionType: 'TERMINAL' | 'PERSONAL', perms: PermissionCode[]) =>
      decideNavigation(router.resolve(path), {
        authenticated: true,
        sessionType,
        terminalType: 'CASHIER_POS',
        has: (c) => perms.includes(c),
      })
    for (const path of ['/pos/order/abc', '/pos/delivery', '/pos/orders']) {
      expect(
        router.resolve(path).matched.map((m) => m.path),
        path,
      ).toEqual(['/pos', expect.stringContaining('/pos/')])
      expect(guard(path, 'TERMINAL', ['ORDER_VIEW']), path).toBe(true)
      expect(guard(path, 'TERMINAL', []), path).toMatchObject({ path: '/forbidden' })
      expect(guard(path, 'PERSONAL', ['ORDER_VIEW']), path).toMatchObject({ path: '/terminal-required' })
    }
  })
})

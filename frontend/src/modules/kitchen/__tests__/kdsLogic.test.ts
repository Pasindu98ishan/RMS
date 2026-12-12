import { describe, expect, it } from 'vitest'
import {
  actionLabel,
  clockOffset,
  formatWait,
  isOverdue,
  itemsBelow,
  railColumns,
  ticketsBeyond,
  newIds,
  newlyCancelled,
  nextStatus,
  olderDayLabel,
  sortNewestHandedOver,
  sortOldestFirst,
  undoRemainingMs,
  waitingSeconds,
  type KotTimes,
} from '../kdsLogic'

const T0 = Date.parse('2026-11-30T06:00:00Z')
const kot = (over: Partial<KotTimes> = {}): KotTimes => ({
  id: 'k1',
  kotNo: 1,
  status: 'NEW',
  sentAt: new Date(T0).toISOString(),
  targetPrepMinutes: 15,
  ...over,
})

describe('KDS rules', () => {
  it('P1-KDS-02 steps forward only: Start -> Ready -> Handed over, nothing after', () => {
    expect(nextStatus('NEW')).toBe('PREPARING')
    expect(nextStatus('PREPARING')).toBe('READY')
    expect(nextStatus('READY')).toBe('HANDED_OVER')
    expect(nextStatus('HANDED_OVER')).toBeNull()
    expect(nextStatus('CANCELLED')).toBeNull()
    expect(['NEW', 'PREPARING', 'READY'].map((s) => actionLabel(s as KotTimes['status']))).toEqual([
      'Start',
      'Ready',
      'Handed over',
    ])
    expect(actionLabel('HANDED_OVER')).toBeNull()
  })

  it('P1-KDS-01 shows the oldest ticket first (sent time, then KOT number)', () => {
    const list = [
      kot({ id: 'c', kotNo: 9, sentAt: '2026-11-30T06:05:00Z' }),
      kot({ id: 'b', kotNo: 4, sentAt: '2026-11-30T06:00:00Z' }),
      kot({ id: 'a', kotNo: 3, sentAt: '2026-11-30T06:00:00Z' }),
    ]
    expect(sortOldestFirst(list).map((k) => k.id)).toEqual(['a', 'b', 'c'])
    expect(list.map((k) => k.id)).toEqual(['c', 'b', 'a']) // not mutated
  })

  it('P1-KDS-05 waiting time runs from sent, stops at ready, and is red past the station target', () => {
    expect(waitingSeconds(kot(), T0 + 75_000)).toBe(75)
    const ready = kot({ status: 'READY', readyAt: new Date(T0 + 600_000).toISOString() })
    expect(waitingSeconds(ready, T0 + 3600_000)).toBe(600)
    expect(isOverdue(kot(), T0 + 15 * 60_000)).toBe(false)
    expect(isOverdue(kot(), T0 + 15 * 60_000 + 1000)).toBe(true)
    expect(isOverdue(kot({ status: 'PREPARING' }), T0 + 16 * 60_000)).toBe(true)
    // A ready ticket is no longer "late".
    expect(isOverdue(kot({ status: 'READY' }), T0 + 60 * 60_000)).toBe(false)
    expect(waitingSeconds(kot(), T0 - 5000)).toBe(0)
  })

  it('CR-4 formats waiting time as mm:ss under an hour, "1 h 05 m" under a day, "3 d" beyond', () => {
    expect(formatWait(0)).toBe('00:00')
    expect(formatWait(75)).toBe('01:15')
    expect(formatWait(3599)).toBe('59:59')
    expect(formatWait(3600)).toBe('1 h 00 m')
    expect(formatWait(3725)).toBe('1 h 02 m')
    expect(formatWait(86_399)).toBe('23 h 59 m')
    expect(formatWait(86_400)).toBe('1 d')
    expect(formatWait(222 * 3600 + 49 * 60)).toBe('9 d')
  })

  it('CR-4 tags tickets from an earlier day: "Yesterday", or the date (Colombo days)', () => {
    // 2026-11-30 06:00 UTC = 11:30 in Colombo.
    expect(olderDayLabel('2026-11-30T01:00:00Z', T0)).toBeNull()
    // 18:00 UTC on the 29th is 23:30 on the 29th in Colombo.
    expect(olderDayLabel('2026-11-29T18:00:00Z', T0)).toBe('Yesterday')
    // 19:00 UTC on the 29th is already the 30th in Colombo.
    expect(olderDayLabel('2026-11-29T19:00:00Z', T0)).toBeNull()
    expect(olderDayLabel('2026-11-25T08:00:00Z', T0)).toBe('25 Nov')
    expect(olderDayLabel('nonsense', T0)).toBeNull()
  })

  it('CR-2 counts the items that reach below the visible part of the list', () => {
    expect(itemsBelow([40, 80, 120, 160], 100)).toBe(2)
    expect(itemsBelow([40, 80, 100.5], 100)).toBe(0)
    expect(itemsBelow([], 100)).toBe(0)
  })

  it('P1-KDS-02 undo is offered only inside the server window, never more than 10 s', () => {
    const until = new Date(T0 + 7000).toISOString()
    expect(undoRemainingMs(until, T0)).toBe(7000)
    expect(undoRemainingMs(until, T0 + 7000)).toBe(0)
    expect(undoRemainingMs(undefined, T0)).toBe(0)
    expect(undoRemainingMs(new Date(T0 + 60_000).toISOString(), T0)).toBe(10_000)
  })

  it('takes the server clock from a heartbeat (half the round trip added)', () => {
    // Local clock is 30 s behind; the call took 200 ms.
    const sent = T0
    const received = T0 + 200
    const server = new Date(T0 + 30_000 + 100).toISOString()
    expect(clockOffset(server, sent, received)).toBe(30_000)
    expect(clockOffset('nonsense', sent, received)).toBe(0)
  })

  it('P1-KDS-07 finds tickets that arrived since the last load', () => {
    expect(newIds(new Set(['a']), [{ id: 'a' }, { id: 'b' }])).toEqual(['b'])
  })

  it('P1-KDS-04 finds lines cancelled since the last load (not ones already cancelled or new)', () => {
    const before = [
      {
        id: 'k1',
        lines: [
          { orderLineId: 'l1', cancelled: false },
          { orderLineId: 'l2', cancelled: true },
        ],
      },
    ]
    const next = [
      {
        id: 'k1',
        kotNo: 7,
        lines: [
          { orderLineId: 'l1', name: 'Fried rice', cancelled: true },
          { orderLineId: 'l2', name: 'Soup', cancelled: true },
        ],
      },
      { id: 'k2', kotNo: 8, lines: [{ orderLineId: 'l9', name: 'Tea', cancelled: true }] },
    ]
    expect(newlyCancelled(before, next)).toEqual([{ kotNo: 7, name: 'Fried rice' }])
  })

  it('P1-KDS-02 orders the done list by handover, newest first', () => {
    const a = { id: 'a', sentAt: '2026-11-30T06:00:00Z', handedOverAt: '2026-11-30T06:20:00Z' }
    const b = { id: 'b', sentAt: '2026-11-30T06:01:00Z', handedOverAt: '2026-11-30T06:30:00Z' }
    expect(sortNewestHandedOver([a, b]).map((k) => k.id)).toEqual(['b', 'a'])
  })

  it('CR-2 one row of tickets: 4 across at 1280 px, fewer on narrow screens, never 0', () => {
    expect(railColumns(1252)).toBe(4)
    expect(railColumns(1000)).toBe(3)
    expect(railColumns(600)).toBe(2)
    expect(railColumns(200)).toBe(1)
    expect(railColumns(1600)).toBe(5)
  })

  it('CR-2 counts the tickets beyond the right edge of the rail', () => {
    expect(ticketsBeyond([300, 614, 928, 1242, 1556, 1870], 1252)).toBe(2)
    expect(ticketsBeyond([300, 614], 1252)).toBe(0)
  })
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import type { KitchenKot } from '@/api/types'
import { ApiError } from '@/api/errors'
import { kitchenTopic, POS_TOPIC } from '@/realtime/types'
import type { SoundKind } from '@/utils/sound'

const api = vi.hoisted(() => ({
  listKots: vi.fn(),
  step: vi.fn(),
  undo: vi.fn(),
  getKot: vi.fn(),
  heartbeat: vi.fn(),
}))
vi.mock('@/api/kitchen', () => ({ kitchenApi: api }))

const { useKdsStore } = await import('../kds')
const { setSoundPlayerFactory, useSoundStore } = await import('../sound')

const T0 = Date.parse('2026-11-30T06:00:00Z')
const iso = (ms: number) => new Date(ms).toISOString()

function kot(over: Partial<KitchenKot> = {}): KitchenKot {
  return {
    id: 'k1',
    kotNo: 1,
    orderId: 'o1',
    orderNo: 10,
    orderType: 'DINE_IN',
    status: 'NEW',
    resent: false,
    kitchenStationId: 's1',
    kitchenStationName: 'Kitchen 1',
    targetPrepMinutes: 15,
    sentAt: iso(T0),
    otherKitchens: false,
    lines: [{ orderLineId: 'l1', name: 'Fried rice', qty: 2, cancelled: false }],
    version: 1,
    ...over,
  }
}

describe('KDS store', () => {
  let played: SoundKind[]

  beforeEach(async () => {
    vi.useFakeTimers()
    vi.setSystemTime(T0)
    Object.values(api).forEach((f) => f.mockReset())
    played = []
    setSoundPlayerFactory(() => ({ running: true, unlock: async () => true, play: (k) => played.push(k) }))
    setActivePinia(createPinia())
    await useSoundStore().unlock()
  })
  afterEach(() => {
    useKdsStore().reset()
    setSoundPlayerFactory(null)
    vi.useRealTimers()
  })

  it('P1-KDS-01 lists open tickets oldest first; a new ticket on a later load plays the ticket sound', async () => {
    const s = useKdsStore()
    api.listKots.mockResolvedValueOnce([
      kot({ id: 'b', kotNo: 2, sentAt: iso(T0 + 60_000) }),
      kot({ id: 'a', kotNo: 1 }),
    ])
    await s.load()
    expect(s.board.map((k) => k.id)).toEqual(['a', 'b'])
    expect(played).toEqual([]) // first load: no ding for what was already there

    api.listKots.mockResolvedValueOnce([
      kot({ id: 'a' }),
      kot({ id: 'b', kotNo: 2 }),
      kot({ id: 'c', kotNo: 3 }),
    ])
    await s.load()
    expect(played).toEqual(['ticket'])
  })

  it('P1-KDS-04 raises an alert with a sound when a line is cancelled after the ticket arrived', async () => {
    const s = useKdsStore()
    api.listKots.mockResolvedValueOnce([kot()])
    await s.load()
    api.listKots.mockResolvedValueOnce([
      kot({ lines: [{ orderLineId: 'l1', name: 'Fried rice', qty: 2, cancelled: true }] }),
    ])
    await s.load()
    expect(s.cancelAlerts.map((a) => [a.kotNo, a.name])).toEqual([[1, 'Fried rice']])
    expect(played).toEqual(['alert'])
    s.dismissAlert(s.cancelAlerts[0]!.id)
    expect(s.cancelAlerts).toEqual([])
  })

  it('P1-KDS-02 a tap steps one ticket and the answer replaces it; a double tap does not send twice', async () => {
    const s = useKdsStore()
    api.listKots.mockResolvedValueOnce([kot()])
    await s.load()
    let resolve!: (k: KitchenKot) => void
    api.step.mockReturnValueOnce(new Promise((r) => (resolve = r)))
    const card = s.board[0]!
    const first = s.step(card)
    const second = s.step(card) // the same "Start" tapped twice: queued, then dropped as a repeat
    for (let i = 0; i < 5; i++) await Promise.resolve() // let the queued tap start
    expect(s.isBusy('k1')).toBe(true)
    resolve(kot({ status: 'PREPARING', undoUntil: iso(T0 + 10_000), version: 2 }))
    expect(await first).toBe(true)
    expect(await second).toBe(false)
    expect(api.step).toHaveBeenCalledTimes(1)
    expect(api.step).toHaveBeenCalledWith('k1', 'PREPARING')
    expect(s.board[0]!.status).toBe('PREPARING')
    expect(s.isBusy('k1')).toBe(false)
  })

  it('P1-KDS-02 a handed-over ticket stays (with undo) for its 10 s window, then leaves; undo brings it back', async () => {
    const s = useKdsStore()
    api.listKots.mockResolvedValueOnce([kot({ status: 'READY' })])
    await s.load()
    api.step.mockResolvedValueOnce(kot({ status: 'HANDED_OVER', undoUntil: iso(T0 + 10_000) }))
    await s.step(s.board[0]!)
    expect(s.kots).toEqual([])
    expect(s.board.map((k) => k.status)).toEqual(['HANDED_OVER'])

    vi.setSystemTime(T0 + 5000)
    s.prune()
    expect(s.board).toHaveLength(1)
    api.undo.mockResolvedValueOnce(kot({ status: 'READY' }))
    await s.undo(s.board[0]!)
    expect(s.board.map((k) => k.status)).toEqual(['READY'])

    api.step.mockResolvedValueOnce(kot({ status: 'HANDED_OVER', undoUntil: iso(T0 + 15_000) }))
    await s.step(s.board[0]!)
    vi.setSystemTime(T0 + 15_001)
    s.prune()
    expect(s.board).toEqual([])
  })

  it('P1-KDS-02 a refused undo (409 UNDO_EXPIRED) keeps the error and reloads the server state', async () => {
    const s = useKdsStore()
    api.listKots.mockResolvedValue([kot({ status: 'PREPARING' })])
    await s.load()
    api.undo.mockRejectedValueOnce(
      new ApiError({ status: 409, code: 'UNDO_EXPIRED', title: 'Conflict', detail: 'Too late to undo.' }),
    )
    expect(await s.undo(s.board[0]!)).toBe(false)
    expect(s.actionError?.code).toBe('UNDO_EXPIRED')
    expect(api.listKots).toHaveBeenCalledTimes(2)
  })

  it('P1-KDS-07 reloads after a reconnect and on kitchen events, not on other topics', async () => {
    const s = useKdsStore()
    api.listKots.mockResolvedValue([])
    s.onRealtime({ kind: 'reconnected' })
    await vi.advanceTimersByTimeAsync(250)
    expect(api.listKots).toHaveBeenCalledTimes(1)
    const ev = {
      event: 'KOT_CREATED',
      id: 'e1',
      at: iso(T0),
      data: { kotId: 'k', kotNo: 1, orderId: 'o', orderNo: 1, stationId: 's1', status: 'NEW', resent: false },
    } as const
    s.onRealtime({ kind: 'event', topic: kitchenTopic('s1'), event: ev })
    s.onRealtime({ kind: 'event', topic: kitchenTopic('s1'), event: { ...ev, id: 'e2' } })
    await vi.advanceTimersByTimeAsync(250)
    expect(api.listKots).toHaveBeenCalledTimes(2) // debounced into one reload
    s.onRealtime({ kind: 'event', topic: POS_TOPIC, event: ev })
    await vi.advanceTimersByTimeAsync(250)
    expect(api.listKots).toHaveBeenCalledTimes(2)
  })

  it('P1-KDS-06 sends a heartbeat now and every 10 s, takes the server clock, and reloads after a failed one', async () => {
    const s = useKdsStore()
    api.listKots.mockResolvedValue([])
    api.heartbeat.mockResolvedValue({
      stationId: 's1',
      serverTime: iso(T0 + 30_000),
      intervalSeconds: 10,
      offlineAfterSeconds: 30,
    })
    s.startHeartbeat()
    await vi.advanceTimersByTimeAsync(0)
    expect(api.heartbeat).toHaveBeenCalledTimes(1)
    expect(s.heartbeatOk).toBe(true)
    expect(Math.round(s.offsetMs / 1000)).toBe(30)

    api.heartbeat.mockRejectedValueOnce(new ApiError({ status: 0, code: 'NETWORK_ERROR', title: 'x' }))
    await vi.advanceTimersByTimeAsync(10_000)
    expect(api.heartbeat).toHaveBeenCalledTimes(2)
    expect(s.heartbeatOk).toBe(false)
    expect(api.listKots).not.toHaveBeenCalled()

    await vi.advanceTimersByTimeAsync(10_000)
    expect(s.heartbeatOk).toBe(true)
    expect(api.listKots).toHaveBeenCalledTimes(1) // back: tickets sent meanwhile appear

    s.stopHeartbeat()
    await vi.advanceTimersByTimeAsync(30_000)
    expect(api.heartbeat).toHaveBeenCalledTimes(3)
  })

  it('Q-M13-3 a cancelled ticket can be cleared from the screen', async () => {
    const s = useKdsStore()
    api.listKots.mockResolvedValueOnce([kot({ status: 'CANCELLED' })])
    await s.load()
    s.clearCancelled(s.board[0]!)
    expect(s.board).toEqual([])
  })

  describe('BUG-1-014 ordering of taps, answers and reloads', () => {
    /** A promise the test resolves when it wants. */
    function deferred<T>() {
      let resolve!: (v: T) => void
      const promise = new Promise<T>((r) => (resolve = r))
      return { promise, resolve }
    }

    it('P1-KDS-02 Start, Undo, Start, then a stale reload lands late: the card stays PREPARING and Ready sends READY', async () => {
      const s = useKdsStore()
      api.listKots.mockResolvedValueOnce([kot({ version: 1 })])
      await s.load()

      api.step.mockResolvedValueOnce(kot({ status: 'PREPARING', version: 2, undoUntil: iso(T0 + 10_000) }))
      await s.step(s.board[0]!)
      // The KOT_UPDATED events of these taps start a reload that is answered with an old list.
      const stale = deferred<KitchenKot[]>()
      api.listKots.mockReturnValueOnce(stale.promise)
      const reload = s.load()

      api.undo.mockResolvedValueOnce(kot({ status: 'NEW', version: 3 }))
      await s.undo(s.board[0]!)
      api.step.mockResolvedValueOnce(kot({ status: 'PREPARING', version: 4, undoUntil: iso(T0 + 10_000) }))
      await s.step(s.board[0]!)

      // The old list (version 3, NEW) arrives after the second Start, then the follow-up reload.
      api.listKots.mockResolvedValueOnce([kot({ status: 'PREPARING', version: 4 })])
      stale.resolve([kot({ status: 'NEW', version: 3 })])
      await reload
      expect(s.board[0]!.status).toBe('PREPARING')
      expect(s.board[0]!.version).toBe(4)

      api.step.mockResolvedValueOnce(kot({ status: 'READY', version: 5, undoUntil: iso(T0 + 10_000) }))
      expect(await s.step(s.board[0]!)).toBe(true)
      expect(api.step).toHaveBeenLastCalledWith('k1', 'READY')
      expect(s.board[0]!.status).toBe('READY')
    })

    it('keeps a newer copy on equal versions when the tap was answered after the reload started', async () => {
      const s = useKdsStore()
      api.listKots.mockResolvedValueOnce([kot({ version: 1 })])
      await s.load()
      const list = deferred<KitchenKot[]>()
      api.listKots.mockReturnValueOnce(list.promise)
      const reload = s.load()
      vi.setSystemTime(T0 + 50)
      api.step.mockResolvedValueOnce(kot({ status: 'PREPARING', version: 1 }))
      await s.step(s.board[0]!)
      api.listKots.mockResolvedValueOnce([kot({ status: 'PREPARING', version: 2 })])
      list.resolve([kot({ status: 'NEW', version: 1 })])
      await reload
      expect(s.board[0]!.status).toBe('PREPARING')
    })

    it('a reload never brings back a ticket handed over here in a newer version', async () => {
      const s = useKdsStore()
      api.listKots.mockResolvedValueOnce([kot({ status: 'READY', version: 3 })])
      await s.load()
      api.step.mockResolvedValueOnce(kot({ status: 'HANDED_OVER', version: 4, undoUntil: iso(T0 + 10_000) }))
      await s.step(s.board[0]!)
      api.listKots.mockResolvedValueOnce([kot({ status: 'READY', version: 3 })])
      await s.load()
      expect(s.kots).toEqual([])
      expect(s.board.map((k) => k.status)).toEqual(['HANDED_OVER'])
    })

    it('taps of one ticket are queued and each works from the newest copy (undo in flight, then a fast tap)', async () => {
      const s = useKdsStore()
      api.listKots.mockResolvedValueOnce([
        kot({ status: 'PREPARING', version: 2, undoUntil: iso(T0 + 10_000) }),
      ])
      await s.load()
      const card = s.board[0]!
      const undone = deferred<KitchenKot>()
      api.undo.mockReturnValueOnce(undone.promise)
      const u = s.undo(card)
      // "Ready" tapped on the PREPARING card while the undo is still on its way: it waits its turn and,
      // since the ticket is NEW by then, it is dropped instead of sending a step the cook never saw.
      const r = s.step(card)
      expect(api.step).not.toHaveBeenCalled()
      undone.resolve(kot({ status: 'NEW', version: 3 }))
      expect(await u).toBe(true)
      expect(await r).toBe(false)
      expect(api.step).not.toHaveBeenCalled()
      expect(s.board[0]!.status).toBe('NEW')

      // Fast Start then Ready: the second tap is sent after the first answer, from PREPARING.
      api.step
        .mockResolvedValueOnce(kot({ status: 'PREPARING', version: 4 }))
        .mockResolvedValueOnce(kot({ status: 'READY', version: 5 }))
      expect(await s.step(s.board[0]!)).toBe(true)
      expect(await s.step(s.board[0]!)).toBe(true)
      expect(api.step.mock.calls.map((c) => c[1])).toEqual(['PREPARING', 'READY'])
    })

    it('a tap the server answers without moving the ticket reloads that ticket and says so', async () => {
      const s = useKdsStore()
      api.listKots.mockResolvedValueOnce([kot({ status: 'PREPARING', version: 2 })])
      await s.load()
      // The server still had it NEW-then-PREPARING: asked for READY, it answered PREPARING (unchanged).
      api.step.mockResolvedValueOnce(kot({ status: 'PREPARING', version: 2 }))
      api.getKot.mockResolvedValueOnce(kot({ status: 'PREPARING', version: 2 }))
      expect(await s.step(s.board[0]!)).toBe(false)
      expect(api.getKot).toHaveBeenCalledWith('k1')
      expect(s.notice).toMatch(/already changed/)
    })

    it('a reload asked for while one is running runs once more afterwards', async () => {
      const s = useKdsStore()
      const first = deferred<KitchenKot[]>()
      api.listKots.mockReturnValueOnce(first.promise).mockResolvedValueOnce([kot({ version: 2 })])
      const a = s.load()
      const b = s.load()
      first.resolve([kot({ version: 1 })])
      await Promise.all([a, b])
      expect(api.listKots).toHaveBeenCalledTimes(2)
      expect(s.board[0]!.version).toBe(2)
    })
  })
})

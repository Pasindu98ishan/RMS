import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import type { OrderSummary, PermissionCode, PrintJob, StationStatus } from '@/api/types'
import { ALERTS_TOPIC, POS_TOPIC, type RealtimeMessage, type ServerEvent } from '@/realtime/types'
import type { SoundKind } from '@/utils/sound'

const kitchen = vi.hoisted(() => ({ stationStatuses: vi.fn() }))
const orders = vi.hoisted(() => ({ list: vi.fn() }))
const printing = vi.hoisted(() => ({ list: vi.fn(), retry: vi.fn() }))
vi.mock('@/api/kitchen', () => ({ kitchenApi: kitchen }))
vi.mock('@/api/orders', () => ({ ordersApi: orders }))
vi.mock('@/api/printing', () => ({ printingApi: printing }))

const { usePosAlertsStore, readyText } = await import('../posAlerts')
const { setSoundPlayerFactory, useSoundStore } = await import('../sound')
const { useAuthStore } = await import('../auth')
const { useTerminalStore } = await import('../terminal')

const station = (n: number, connection: StationStatus['connection']): StationStatus => ({
  stationId: `s${n}`,
  stationNumber: n,
  stationName: `Kitchen ${n}`,
  active: true,
  connection,
})
const ev = (topic: string, event: string, data: object, id = crypto.randomUUID()): RealtimeMessage => ({
  kind: 'event',
  topic,
  event: { event, id, at: '2026-11-30T06:00:00Z', data } as unknown as ServerEvent,
})
const job: PrintJob = {
  id: 'j1',
  terminalId: 't1',
  terminalName: 'Cashier',
  type: 'TEST',
  status: 'FAILED',
  attempts: 3,
  error: 'Out of paper',
  createdAt: '2026-11-30T06:00:00Z',
}

describe('POS alerts', () => {
  let played: SoundKind[]

  beforeEach(async () => {
    vi.useFakeTimers()
    Object.values({ ...kitchen, ...orders, ...printing }).forEach((f) => f.mockReset())
    kitchen.stationStatuses.mockResolvedValue([
      station(2, 'ONLINE'),
      station(1, 'UNKNOWN'),
      station(3, 'ONLINE'),
    ])
    orders.list.mockResolvedValue({ items: [], page: 0, size: 100, totalItems: 0 })
    printing.list.mockResolvedValue([])
    played = []
    setSoundPlayerFactory(() => ({ running: true, unlock: async () => true, play: (k) => played.push(k) }))
    setActivePinia(createPinia())
    await useSoundStore().unlock()
    const auth = useAuthStore()
    const perms = new Set<PermissionCode>(['ORDER_VIEW', 'BILL_REPRINT'])
    auth.permissions = perms
    useTerminalStore().adopt({
      terminalId: 't1',
      deviceToken: 'x',
      terminal: { id: 't1', name: 'Cashier', type: 'CASHIER_POS', active: true },
      registeredAt: '2026-11-30T00:00:00Z',
    })
  })
  afterEach(() => {
    usePosAlertsStore().reset()
    setSoundPlayerFactory(null)
    vi.useRealTimers()
  })

  it('P1-KDS-06 loads the station dots in number order', async () => {
    const s = usePosAlertsStore()
    await s.loadAll()
    expect(s.stations.map((x) => [x.stationNumber, x.connection])).toEqual([
      [1, 'UNKNOWN'],
      [2, 'ONLINE'],
      [3, 'ONLINE'],
    ])
    expect(printing.list).toHaveBeenCalledWith({ status: 'FAILED', terminalId: 't1', size: 20 })
    expect(orders.list).toHaveBeenCalledWith({ kitchenReady: true, size: 100 })
  })

  it('P1-KDS-06 STATION_OFFLINE turns the dot red and repeats an alert every 30 s until STATION_ONLINE', async () => {
    const s = usePosAlertsStore()
    await s.loadAll()
    s.onRealtime(
      ev(ALERTS_TOPIC, 'STATION_OFFLINE', { stationId: 's2', stationNumber: 2, stationName: 'Kitchen 2' }),
    )
    await vi.advanceTimersByTimeAsync(0)
    expect(s.offlineStations.map((x) => x.stationNumber)).toEqual([2])
    expect(played).toEqual(['alert'])
    await vi.advanceTimersByTimeAsync(60_000)
    expect(played).toEqual(['alert', 'alert', 'alert'])
    s.onRealtime(
      ev(ALERTS_TOPIC, 'STATION_ONLINE', { stationId: 's2', stationNumber: 2, stationName: 'Kitchen 2' }),
    )
    await vi.advanceTimersByTimeAsync(60_000)
    expect(s.offlineStations).toEqual([])
    expect(played).toHaveLength(3)
  })

  it('P1-KDS-03 ORDER_READY plays the ready sound, notifies with the order and reloads the Ready list', async () => {
    const s = usePosAlertsStore()
    const notices: string[] = []
    s.onOrderReady((n) => notices.push(n.text))
    const ready = { id: 'o1', orderNo: 12, kitchenReady: true } as OrderSummary
    orders.list.mockResolvedValue({ items: [ready], page: 0, size: 100, totalItems: 1 })
    s.onRealtime(
      ev(POS_TOPIC, 'ORDER_READY', { orderId: 'o1', orderNo: 12, orderType: 'DINE_IN', tableNumber: '5' }),
    )
    await vi.advanceTimersByTimeAsync(10)
    expect(played).toEqual(['ready'])
    expect(notices).toEqual(['#12 - Table 5'])
    expect(s.readyOrders).toEqual([ready])
  })

  it('reloads the Ready list (debounced) on order changes, and everything after a reconnect', async () => {
    const s = usePosAlertsStore()
    s.onRealtime(ev(POS_TOPIC, 'KOT_STATUS_CHANGED', {}))
    s.onRealtime(ev(POS_TOPIC, 'ORDER_CHANGED', {}))
    await vi.advanceTimersByTimeAsync(400)
    expect(orders.list).toHaveBeenCalledTimes(1)
    s.onRealtime({ kind: 'reconnected' })
    await vi.advanceTimersByTimeAsync(0)
    expect(kitchen.stationStatuses).toHaveBeenCalledTimes(1)
    expect(orders.list).toHaveBeenCalledTimes(2)
    expect(printing.list).toHaveBeenCalledTimes(1)
  })

  it('P1-BILL-05 PRINT_FAILED for this terminal alerts and lists the job; retry removes it; Later hides it', async () => {
    const s = usePosAlertsStore()
    printing.list.mockResolvedValue([job])
    s.onRealtime(
      ev(ALERTS_TOPIC, 'PRINT_FAILED', { jobId: 'j9', terminalId: 'other', terminalName: 'Reception' }),
    )
    await vi.advanceTimersByTimeAsync(0)
    expect(printing.list).not.toHaveBeenCalled()
    s.onRealtime(ev(ALERTS_TOPIC, 'PRINT_FAILED', { jobId: 'j1', terminalId: 't1', terminalName: 'Cashier' }))
    await vi.advanceTimersByTimeAsync(0)
    expect(played).toEqual(['alert'])
    expect(s.visibleFailedJobs.map((j) => j.id)).toEqual(['j1'])
    s.snooze(job)
    expect(s.visibleFailedJobs).toEqual([])
    printing.retry.mockResolvedValue({ ...job, status: 'QUEUED' })
    await s.retry(job)
    expect(printing.retry).toHaveBeenCalledWith('j1')
    expect(s.failedJobs).toEqual([])
  })

  it('describes a ready order by table, or by customer and token', () => {
    expect(readyText({ orderId: 'o', orderNo: 3, orderType: 'DINE_IN', tableNumber: '7' })).toBe(
      '#3 - Table 7',
    )
    expect(
      readyText({ orderId: 'o', orderNo: 4, orderType: 'TAKEAWAY', customerName: 'Ajith', tokenNo: '14' }),
    ).toBe('#4 - Ajith - Token 14')
    expect(readyText({ orderId: 'o', orderNo: 5, orderType: 'DELIVERY' })).toBe('#5')
  })
})

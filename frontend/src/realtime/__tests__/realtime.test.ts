import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import type { ConnectionState, PosEvent, RealtimeMessage, RealtimeTransport, ServerEvent } from '../types'
import { ALERTS_TOPIC, kitchenOrderId, kitchenTopic, orderChange, POS_TOPIC } from '../types'

interface FakeSub {
  topic: string
  cb: (m: { body: string }) => void
}
interface FakeClient {
  config: {
    brokerURL: string
    beforeConnect(c: unknown): Promise<void>
    onConnect(): void
    onStompError(): void
    onWebSocketClose(): void
  }
  connectHeaders: Record<string, string>
  subscriptions: FakeSub[]
}
const clients: FakeClient[] = []

vi.mock('@stomp/stompjs', () => ({
  Client: class {
    config: unknown
    subscriptions: FakeSub[] = []
    connectHeaders: Record<string, string> = {}
    constructor(config: unknown) {
      this.config = config
      clients.push(this as unknown as FakeClient)
    }
    activate() {}
    deactivate() {
      return Promise.resolve()
    }
    subscribe(topic: string, cb: (m: { body: string }) => void) {
      this.subscriptions.push({ topic, cb })
      return { unsubscribe() {} }
    }
  },
}))

const { createStompTransport } = await import('../stompTransport')
const { setRealtimeTransportFactory, useRealtimeStore } = await import('@/stores/realtime')

const changed = (id: string, orderId = 'o1', version = 2): PosEvent =>
  ({
    event: 'ORDER_CHANGED',
    id,
    at: '2026-11-29T05:00:00Z',
    data: { orderId, orderNo: 1, status: 'OPEN', orderType: 'DINE_IN', held: false, version },
  }) as PosEvent

describe('STOMP transport', () => {
  beforeEach(() => {
    clients.length = 0
  })

  it('P1-ORD-09 sends the Bearer token on every CONNECT (fresh token per attempt) and reports states', async () => {
    let token = 'tok-1'
    const states: ConnectionState[] = []
    const t = createStompTransport({ getToken: () => token, brokerURL: 'ws://x/ws' })
    t.start({ topics: [POS_TOPIC], onMessage: () => {}, onState: (s) => states.push(s) })
    const c = clients[0]!
    await c.config.beforeConnect(c)
    expect(c.connectHeaders).toEqual({ Authorization: 'Bearer tok-1' })
    token = 'tok-2'
    await c.config.beforeConnect(c)
    expect(c.connectHeaders).toEqual({ Authorization: 'Bearer tok-2' })
    c.config.onConnect()
    c.config.onWebSocketClose()
    expect(states).toEqual(['connecting', 'connecting', 'connected', 'disconnected'])
    expect(c.config.brokerURL).toBe('ws://x/ws')
  })

  it('P1-KDS-06 subscribes to every topic it is given, forwards messages with their topic, ignores malformed ones, and asks for a token refresh on a STOMP error', () => {
    const got: Array<[string, string]> = []
    const refresh = vi.fn()
    const t = createStompTransport({ getToken: () => 't', onAuthError: refresh })
    t.start({
      topics: [POS_TOPIC, ALERTS_TOPIC],
      onMessage: (topic, e) => got.push([topic, e.id]),
      onState: () => {},
    })
    const c = clients[0]!
    c.config.onConnect()
    expect(c.subscriptions.map((s) => s.topic)).toEqual([POS_TOPIC, ALERTS_TOPIC])
    c.subscriptions[0]!.cb({ body: JSON.stringify(changed('e1')) })
    c.subscriptions[1]!.cb({ body: JSON.stringify({ ...changed('e2'), event: 'STATION_OFFLINE' }) })
    c.subscriptions[0]!.cb({ body: '{not json' })
    expect(got).toEqual([
      [POS_TOPIC, 'e1'],
      [ALERTS_TOPIC, 'e2'],
    ])
    c.config.onStompError()
    expect(refresh).toHaveBeenCalled()
  })
})

describe('realtime store', () => {
  let handlers: {
    topics: readonly string[]
    onMessage(topic: string, e: ServerEvent): void
    onState(s: ConnectionState): void
  }
  const transport: RealtimeTransport = {
    start: (h) => {
      handlers = h
    },
    stop: vi.fn(),
  }

  beforeEach(() => {
    setActivePinia(createPinia())
    setRealtimeTransportFactory(() => transport)
  })
  afterEach(() => setRealtimeTransportFactory(null))

  it('P1-ORD-09 delivers events once (duplicates by id dropped) and "reconnected" after a drop', () => {
    const rt = useRealtimeStore()
    const seen: RealtimeMessage[] = []
    rt.subscribe((m) => seen.push(m))
    rt.start()
    handlers.onState('connected')
    handlers.onMessage(POS_TOPIC, changed('e1'))
    handlers.onMessage(POS_TOPIC, changed('e1'))
    handlers.onMessage(POS_TOPIC, changed('e2'))
    handlers.onState('disconnected')
    handlers.onState('connected')
    expect(seen.map((m) => (m.kind === 'event' ? m.event.id : m.kind))).toEqual(['e1', 'e2', 'reconnected'])
    expect(rt.state).toBe('connected')
    expect(handlers.topics).toEqual([POS_TOPIC, ALERTS_TOPIC])
  })

  it('P1-KOT-03 a kitchen screen starts on its own station topic', () => {
    const rt = useRealtimeStore()
    rt.start([kitchenTopic('s1')])
    expect(handlers.topics).toEqual(['/topic/kitchen.s1'])
  })

  it('does not emit "reconnected" for the first connection; stop() resets', () => {
    const rt = useRealtimeStore()
    const seen: RealtimeMessage[] = []
    rt.subscribe((m) => seen.push(m))
    rt.start()
    handlers.onState('connected')
    expect(seen).toEqual([])
    rt.stop()
    expect(rt.state).toBe('idle')
    expect(transport.stop).toHaveBeenCalled()
  })

  it('orderChange reads the order id and version from an ORDER_CHANGED event only', () => {
    expect(orderChange({ kind: 'event', topic: POS_TOPIC, event: changed('e1', 'o9', 4) })).toEqual({
      orderId: 'o9',
      version: 4,
    })
    expect(orderChange({ kind: 'reconnected' })).toBeNull()
    expect(
      orderChange({
        kind: 'event',
        topic: POS_TOPIC,
        event: {
          event: 'TABLE_STATUS_CHANGED',
          id: 'x',
          at: 'x',
          data: { tableId: 't', status: 'FREE' },
        } as PosEvent,
      }),
    ).toBeNull()
  })

  it('kitchenOrderId reads the order of KOT_STATUS_CHANGED and ORDER_READY only', () => {
    const kot = {
      event: 'KOT_STATUS_CHANGED',
      id: 'k',
      at: 'x',
      data: {
        kotId: 'k1',
        kotNo: 1,
        orderId: 'o5',
        orderNo: 5,
        stationId: 's',
        status: 'READY',
        resent: false,
      },
    } as PosEvent
    expect(kitchenOrderId({ kind: 'event', topic: POS_TOPIC, event: kot })).toBe('o5')
    expect(kitchenOrderId({ kind: 'event', topic: POS_TOPIC, event: changed('e1') })).toBeNull()
    expect(kitchenOrderId({ kind: 'reconnected' })).toBeNull()
  })
})

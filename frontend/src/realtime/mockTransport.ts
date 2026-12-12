import type { ConnectionState, RealtimeTransport, ServerEvent } from './types'
import { POS_TOPIC } from './types'

/**
 * Mock mode: events published by the MSW handlers travel over a BroadcastChannel, so a second
 * browser tab (a KDS next to a POS) sees them too (the mock has no WebSocket server).
 */
export const MOCK_CHANNEL = 'rms-mock-pos-orders'

interface Envelope {
  topic: string
  event: ServerEvent
}
type Listener = (m: Envelope) => void
const localListeners = new Set<Listener>()

/** Called by the mock handlers. */
export function publishMockEvent(event: ServerEvent, topic: string = POS_TOPIC): void {
  const m: Envelope = { topic, event }
  localListeners.forEach((l) => l(m))
  try {
    const bc = new BroadcastChannel(MOCK_CHANNEL)
    bc.postMessage(m)
    bc.close()
  } catch {
    /* no BroadcastChannel: same tab only */
  }
}

export function createMockTransport(): RealtimeTransport {
  let bc: BroadcastChannel | null = null
  let listener: Listener | null = null
  return {
    start({
      topics,
      onMessage,
      onState,
    }: {
      topics: readonly string[]
      onMessage: (topic: string, e: ServerEvent) => void
      onState: (s: ConnectionState) => void
    }) {
      listener = (m) => {
        if (m && topics.includes(m.topic)) onMessage(m.topic, m.event)
      }
      localListeners.add(listener)
      try {
        bc = new BroadcastChannel(MOCK_CHANNEL)
        bc.onmessage = (e) => listener?.(e.data as Envelope)
      } catch {
        bc = null
      }
      onState('connected')
    },
    stop() {
      if (listener) localListeners.delete(listener)
      listener = null
      bc?.close()
      bc = null
    },
  }
}

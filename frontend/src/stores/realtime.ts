import { defineStore } from 'pinia'
import { ref } from 'vue'
import { useAuthStore } from './auth'
import { createStompTransport } from '@/realtime/stompTransport'
import { createMockTransport } from '@/realtime/mockTransport'
import type { ConnectionState, RealtimeMessage, RealtimeTransport, ServerEvent } from '@/realtime/types'
import { POS_TOPICS } from '@/realtime/types'

type Listener = (m: RealtimeMessage) => void
type TransportFactory = () => RealtimeTransport

let factory: TransportFactory | null = null

/** Tests inject a fake transport. */
export function setRealtimeTransportFactory(f: TransportFactory | null): void {
  factory = f
}

/**
 * One live connection per screen area (POS: pos.orders + pos.alerts; KDS: its kitchen topic).
 * Listeners get every server event (duplicates dropped by message id) and a "reconnected" message
 * after a dropped connection comes back, so each screen reloads what it shows over REST (events are
 * hints only).
 */
export const useRealtimeStore = defineStore('realtime', () => {
  const state = ref<ConnectionState>('idle')
  const listeners = new Set<Listener>()
  const seen: string[] = []
  let transport: RealtimeTransport | null = null
  let wasConnected = false

  function emit(m: RealtimeMessage) {
    listeners.forEach((l) => l(m))
  }

  function onMessage(topic: string, event: ServerEvent) {
    if (event.id && seen.includes(event.id)) return
    if (event.id) {
      seen.push(event.id)
      if (seen.length > 300) seen.shift()
    }
    emit({ kind: 'event', topic, event })
  }

  function onState(s: ConnectionState) {
    const before = state.value
    state.value = s
    if (s === 'connected') {
      if (wasConnected && before !== 'connected') emit({ kind: 'reconnected' })
      wasConnected = true
    }
  }

  function makeTransport(): RealtimeTransport {
    if (factory) return factory()
    if (__RMS_USE_MOCKS__) return createMockTransport()
    const auth = useAuthStore()
    return createStompTransport({
      getToken: () => auth.accessToken,
      onAuthError: () => auth.refresh(),
    })
  }

  function start(topics: readonly string[] = POS_TOPICS) {
    if (transport) return
    transport = makeTransport()
    transport.start({ topics, onMessage, onState })
  }

  function stop() {
    transport?.stop()
    transport = null
    wasConnected = false
    state.value = 'idle'
  }

  /** Returns an unsubscribe function. */
  function subscribe(l: Listener): () => void {
    listeners.add(l)
    return () => listeners.delete(l)
  }

  return { state, start, stop, subscribe }
})

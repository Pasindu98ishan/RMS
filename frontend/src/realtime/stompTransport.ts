import { Client, type IMessage } from '@stomp/stompjs'
import type { RealtimeTransport, ServerEvent } from './types'

export interface StompOptions {
  /** ws(s)://host/ws by default (Vite / nginx proxy /ws to the backend). */
  brokerURL?: string
  /** Current access token, read at every (re)connect. */
  getToken(): string | null | undefined
  /** Called when the broker refuses the connection (e.g. expired token): refresh, then the client retries. */
  onAuthError?(): Promise<unknown> | void
  reconnectDelayMs?: number
}

export function defaultBrokerUrl(): string {
  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  return `${proto}://${location.host}/ws`
}

/**
 * STOMP over WebSocket (contract x-websocket-events): Bearer token on CONNECT, automatic reconnect,
 * a subscription to each topic the screen needs (POS: pos.orders + pos.alerts; KDS: kitchen.{id}).
 */
export function createStompTransport(opts: StompOptions): RealtimeTransport {
  let client: Client | null = null

  return {
    start({ topics, onMessage, onState }) {
      client = new Client({
        brokerURL: opts.brokerURL ?? defaultBrokerUrl(),
        reconnectDelay: opts.reconnectDelayMs ?? 3000,
        heartbeatIncoming: 10_000,
        heartbeatOutgoing: 10_000,
        // A fresh token on every attempt (access tokens live 15 minutes).
        beforeConnect: async (c: Client) => {
          const token = opts.getToken()
          c.connectHeaders = token ? { Authorization: `Bearer ${token}` } : {}
          onState('connecting')
        },
        onConnect: () => {
          onState('connected')
          for (const topic of topics) {
            client?.subscribe(topic, (msg: IMessage) => {
              try {
                onMessage(topic, JSON.parse(msg.body) as ServerEvent)
              } catch {
                /* malformed message: ignore, the next reload fixes the view */
              }
            })
          }
        },
        onStompError: () => {
          void opts.onAuthError?.()
        },
        onWebSocketClose: () => onState('disconnected'),
      })
      client.activate()
    },
    stop() {
      void client?.deactivate()
      client = null
    },
  }
}

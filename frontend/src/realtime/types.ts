import type {
  KitchenEvent,
  KotStatusChangedEvent,
  OrderChangedEvent,
  OrderReadyEvent,
  PrintFailedEvent,
  StationAlertEvent,
  TableStatusChangedEvent,
} from '@/api/types'

/** Messages on /topic/pos.orders (contract x-websocket-events). Hints only: clients reload over REST. */
export type PosEvent = OrderChangedEvent | TableStatusChangedEvent | OrderReadyEvent | KotStatusChangedEvent
/** Messages on /topic/pos.alerts (M1.3). */
export type PosAlertEvent = StationAlertEvent | PrintFailedEvent
/** Any message the web app subscribes to (kitchen events arrive on /topic/kitchen.{stationId}). */
export type ServerEvent = PosEvent | PosAlertEvent | KitchenEvent

/** What listeners receive: a server event with its topic, or "reconnected" (reload everything you show). */
export type RealtimeMessage = { kind: 'event'; topic: string; event: ServerEvent } | { kind: 'reconnected' }

export type ConnectionState = 'idle' | 'connecting' | 'connected' | 'disconnected'

export interface RealtimeTransport {
  start(handlers: {
    topics: readonly string[]
    onMessage: (topic: string, event: ServerEvent) => void
    onState: (state: ConnectionState) => void
  }): void
  stop(): void
}

export const POS_TOPIC = '/topic/pos.orders'
export const ALERTS_TOPIC = '/topic/pos.alerts'
export const POS_TOPICS = [POS_TOPIC, ALERTS_TOPIC] as const
export const kitchenTopic = (stationId: string) => `/topic/kitchen.${stationId}`

/** The order a message is about, when it is an ORDER_CHANGED event (payload shape from the contract). */
export function orderChange(m: RealtimeMessage): { orderId: string; version: number } | null {
  if (m.kind !== 'event' || m.event.event !== 'ORDER_CHANGED') return null
  const d = m.event.data
  return 'orderId' in d && 'version' in d ? { orderId: d.orderId, version: d.version } : null
}

/** The order a KOT_STATUS_CHANGED / ORDER_READY message is about (the order screen reloads it). */
export function kitchenOrderId(m: RealtimeMessage): string | null {
  if (m.kind !== 'event') return null
  if (m.event.event !== 'KOT_STATUS_CHANGED' && m.event.event !== 'ORDER_READY') return null
  const d = m.event.data
  return 'orderId' in d && typeof d.orderId === 'string' ? d.orderId : null
}

/** STOMP events the mock "server" publishes (over the BroadcastChannel mock transport). */
import type { Kot } from '@/api/types'
import { publishMockEvent } from '@/realtime/mockTransport'
import { ALERTS_TOPIC, kitchenTopic, POS_TOPIC } from '@/realtime/types'
import { db, newId, nowIso } from './db'
import { openOrdersOnTable, type MockOrder } from './orderEngine'

/** ORDER_CHANGED for each order and TABLE_STATUS_CHANGED for the tables they touch. */
export function publishOrders(orders: MockOrder[], extraTables: string[] = []): void {
  const at = nowIso()
  const tables = new Set(extraTables)
  for (const o of orders) {
    publishMockEvent({
      event: 'ORDER_CHANGED',
      id: newId(),
      at,
      data: {
        orderId: o.id,
        orderNo: o.orderNo,
        status: o.status,
        orderType: o.orderType,
        held: o.held,
        version: o.version,
        ...(o.dineIn ? { tableId: o.dineIn.tableId } : {}),
      },
    })
    if (o.dineIn) tables.add(o.dineIn.tableId)
  }
  for (const tableId of tables) {
    const status = openOrdersOnTable(db.orders, tableId).length ? 'OCCUPIED' : 'FREE'
    publishMockEvent({
      event: 'TABLE_STATUS_CHANGED',
      id: newId(),
      at,
      data: { tableId, status, ...(orders[0] ? { orderId: orders[0].id } : {}) },
    })
  }
}

/** KOT_CREATED / KOT_UPDATED / KOT_LINE_CANCELLED on the station topic; KOT_STATUS_CHANGED for the POS. */
export function publishKot(
  o: MockOrder,
  k: Kot,
  event: 'KOT_CREATED' | 'KOT_UPDATED' | 'KOT_LINE_CANCELLED',
): void {
  const data = {
    kotId: k.id,
    kotNo: k.kotNo,
    orderId: o.id,
    orderNo: o.orderNo,
    stationId: k.kitchenStationId,
    status: k.status,
    resent: Boolean(k.resent),
  }
  const at = nowIso()
  publishMockEvent({ event, id: newId(), at, data }, kitchenTopic(k.kitchenStationId))
  if (event === 'KOT_UPDATED')
    publishMockEvent({ event: 'KOT_STATUS_CHANGED', id: newId(), at, data }, POS_TOPIC)
}

export function publishOrderReady(o: MockOrder): void {
  const customerName = o.customer?.name ?? o.takeaway?.takeawayName
  publishMockEvent(
    {
      event: 'ORDER_READY',
      id: newId(),
      at: nowIso(),
      data: {
        orderId: o.id,
        orderNo: o.orderNo,
        orderType: o.orderType,
        ...(o.dineIn ? { tableNumber: o.dineIn.tableNumber } : {}),
        ...(customerName ? { customerName } : {}),
        ...(o.takeaway?.tokenNo ? { tokenNo: o.takeaway.tokenNo } : {}),
      },
    },
    POS_TOPIC,
  )
}

/**
 * STATION_OFFLINE / STATION_ONLINE. The id is derived from the station and the heartbeat time, so two
 * mock tabs that both notice the same change publish one event (the clients drop the duplicate).
 */
export function publishStation(
  event: 'STATION_OFFLINE' | 'STATION_ONLINE',
  station: { id: string; number: number; name: string },
  lastAt: string,
): void {
  publishMockEvent(
    {
      event,
      id: `${event}:${station.id}:${lastAt}`,
      at: nowIso(),
      data: {
        stationId: station.id,
        stationNumber: station.number,
        stationName: station.name,
        lastHeartbeatAt: lastAt,
      },
    },
    ALERTS_TOPIC,
  )
}

export function publishPrintFailed(job: {
  id: string
  terminalId: string
  terminalName: string
  error?: string
}) {
  publishMockEvent(
    {
      event: 'PRINT_FAILED',
      id: newId(),
      at: nowIso(),
      data: {
        jobId: job.id,
        terminalId: job.terminalId,
        terminalName: job.terminalName,
        ...(job.error ? { error: job.error } : {}),
      },
    },
    ALERTS_TOPIC,
  )
}

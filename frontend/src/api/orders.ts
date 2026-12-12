import { api, data, newIdempotencyKey } from './client'
import type {
  AddOrderLineRequest,
  ChangePriceListRequest,
  CreateOrderRequest,
  ListOrdersQuery,
  Order,
  OrderSummaryPage,
  SplitOrderRequest,
  SplitOrderResult,
  TableStatusEntry,
  UpdateOrderLineRequest,
  UpdateOrderRequest,
} from './types'

const id = (orderId: string) => ({ path: { orderId } })
const v = (version: number) => ({ version })

/**
 * Order operations (M1.2). All need a terminal session (x-terminal: REQUIRED). Create, send and
 * split take an Idempotency-Key: pass the same key when retrying the same user action.
 */
export const ordersApi = {
  list(query: ListOrdersQuery) {
    return data<OrderSummaryPage>(api.GET('/orders', { params: { query } }))
  },
  get(orderId: string) {
    return data<Order>(api.GET('/orders/{orderId}', { params: id(orderId) }))
  },
  create(body: CreateOrderRequest, idempotencyKey: string = newIdempotencyKey()) {
    return data<Order>(
      api.POST('/orders', { params: { header: { 'Idempotency-Key': idempotencyKey } }, body }),
    )
  },
  update(orderId: string, body: UpdateOrderRequest) {
    return data<Order>(api.PUT('/orders/{orderId}', { params: id(orderId), body }))
  },
  addLine(orderId: string, body: AddOrderLineRequest) {
    return data<Order>(api.POST('/orders/{orderId}/lines', { params: id(orderId), body }))
  },
  updateLine(orderId: string, lineId: string, body: UpdateOrderLineRequest) {
    return data<Order>(
      api.PUT('/orders/{orderId}/lines/{lineId}', { params: { path: { orderId, lineId } }, body }),
    )
  },
  removeLine(orderId: string, lineId: string, version: number) {
    return data<Order>(
      api.DELETE('/orders/{orderId}/lines/{lineId}', {
        params: { path: { orderId, lineId }, query: { version } },
      }),
    )
  },
  changePriceList(orderId: string, body: ChangePriceListRequest) {
    return data<Order>(api.POST('/orders/{orderId}/price-list', { params: id(orderId), body }))
  },
  send(orderId: string, version: number, idempotencyKey: string = newIdempotencyKey()) {
    return data<Order>(
      api.POST('/orders/{orderId}/send', {
        params: { ...id(orderId), header: { 'Idempotency-Key': idempotencyKey } },
        body: v(version),
      }),
    )
  },
  markServed(orderId: string, version: number) {
    return data<Order>(api.POST('/orders/{orderId}/served', { params: id(orderId), body: v(version) }))
  },
  hold(orderId: string, version: number) {
    return data<Order>(api.POST('/orders/{orderId}/hold', { params: id(orderId), body: v(version) }))
  },
  recall(orderId: string, version: number) {
    return data<Order>(api.POST('/orders/{orderId}/recall', { params: id(orderId), body: v(version) }))
  },
  move(orderId: string, tableId: string, version: number) {
    return data<Order>(
      api.POST('/orders/{orderId}/move', { params: id(orderId), body: { tableId, version } }),
    )
  },
  merge(orderId: string, targetOrderId: string, version: number, targetVersion: number) {
    return data<Order>(
      api.POST('/orders/{orderId}/merge', {
        params: id(orderId),
        body: { targetOrderId, version, targetVersion },
      }),
    )
  },
  split(orderId: string, body: SplitOrderRequest, idempotencyKey: string = newIdempotencyKey()) {
    return data<SplitOrderResult>(
      api.POST('/orders/{orderId}/split', {
        params: { ...id(orderId), header: { 'Idempotency-Key': idempotencyKey } },
        body,
      }),
    )
  },
  assignRider(orderId: string, riderId: string, version: number) {
    return data<Order>(
      api.POST('/orders/{orderId}/rider', { params: id(orderId), body: { riderId, version } }),
    )
  },
  markPickedUp(orderId: string, version: number) {
    return data<Order>(api.POST('/orders/{orderId}/picked-up', { params: id(orderId), body: v(version) }))
  },
  markDelivered(orderId: string, version: number) {
    return data<Order>(api.POST('/orders/{orderId}/delivered', { params: id(orderId), body: v(version) }))
  },
  tableStatuses() {
    return data<TableStatusEntry[]>(api.GET('/tables/status'))
  },
}

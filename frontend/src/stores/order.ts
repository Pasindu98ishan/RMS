import { defineStore } from 'pinia'
import { computed, ref, shallowRef } from 'vue'
import { newIdempotencyKey } from '@/api/client'
import { isApiError, type ApiError } from '@/api/errors'
import { ordersApi } from '@/api/orders'
import type {
  Approval,
  CustomItemInput,
  Order,
  OrderAction,
  OrderLine,
  PriceList,
  UpdateOrderRequest,
} from '@/api/types'

export type OrderOp =
  | 'addLine'
  | 'updateLine'
  | 'removeLine'
  | 'send'
  | 'hold'
  | 'recall'
  | 'served'
  | 'priceList'
  | 'move'
  | 'merge'
  | 'split'
  | 'rider'
  | 'pickedUp'
  | 'delivered'
  | 'update'

/**
 * The order on the order screen. Every change is one server call with the current version; the
 * response replaces the order (totals come from the server only). One call at a time, so a double
 * tap never sends twice. A stale version reloads the order and keeps the error for the screen.
 */
export const useOrderStore = defineStore('order', () => {
  const order = ref<Order | null>(null)
  const loading = ref(false)
  const busy = ref<OrderOp | null>(null)
  const error = shallowRef<ApiError | null>(null)
  /** Kept across retries of the same send (network failure), dropped once the server answered. */
  let sendKey: string | null = null
  let splitKey: string | null = null

  const allowed = computed(() => new Set<OrderAction>(order.value?.allowedActions ?? []))
  const pendingLines = computed(() => order.value?.lines.filter((l) => l.status === 'PENDING') ?? [])
  const hasSentLines = computed(() => Boolean(order.value?.lines.some((l) => l.status === 'SENT')))

  function can(action: OrderAction): boolean {
    return allowed.value.has(action)
  }

  async function load(orderId: string): Promise<void> {
    loading.value = true
    try {
      order.value = await ordersApi.get(orderId)
    } finally {
      loading.value = false
    }
  }

  function clear() {
    order.value = null
    error.value = null
    sendKey = null
    splitKey = null
  }

  /** Runs one change. Resolves true when it worked; the error stays in `error` otherwise. */
  async function run<T>(
    op: OrderOp,
    call: (o: Order) => Promise<T>,
    apply: (r: T) => void,
  ): Promise<boolean> {
    const o = order.value
    if (!o || busy.value) return false
    busy.value = op
    error.value = null
    try {
      apply(await call(o))
      return true
    } catch (e) {
      if (isApiError(e)) {
        error.value = e
        if (e.isVersionConflict) await load(o.id).catch(() => undefined)
      } else {
        throw e
      }
      return false
    } finally {
      busy.value = null
    }
  }

  const set = (o: Order) => {
    order.value = o
  }

  function addItem(menuItemId: string, qty: number, modifierOptionIds: string[], note?: string) {
    return run(
      'addLine',
      (o) =>
        ordersApi.addLine(o.id, {
          menuItemId,
          qty,
          version: o.version,
          ...(modifierOptionIds.length ? { modifierOptionIds } : {}),
          ...(note?.trim() ? { note: note.trim() } : {}),
        }),
      set,
    )
  }

  /** Custom item (P1-ORD-05): a kitchen station, or counterItem: true (CR-3). */
  function addCustom(item: CustomItemInput, qty: number, note?: string) {
    return run(
      'addLine',
      (o) =>
        ordersApi.addLine(o.id, {
          customItem: { ...item, description: item.description.trim() },
          qty,
          version: o.version,
          ...(note?.trim() ? { note: note.trim() } : {}),
        }),
      set,
    )
  }

  function updateLine(lineId: string, qty: number, modifierOptionIds: string[], note?: string) {
    return run(
      'updateLine',
      (o) =>
        ordersApi.updateLine(o.id, lineId, {
          qty,
          version: o.version,
          ...(modifierOptionIds.length ? { modifierOptionIds } : {}),
          ...(note?.trim() ? { note: note.trim() } : {}),
        }),
      set,
    )
  }

  /** +/- on a pending line keeps its modifiers and note (PUT is a full replacement). */
  function changeQty(line: OrderLine, delta: number) {
    const qty = line.qty + delta
    if (qty < 1 || qty > 999) return Promise.resolve(false)
    return updateLine(
      line.id,
      qty,
      line.modifiers.map((m) => m.modifierOptionId),
      line.note,
    )
  }

  function removeLine(lineId: string) {
    return run('removeLine', (o) => ordersApi.removeLine(o.id, lineId, o.version), set)
  }

  function send() {
    return run(
      'send',
      async (o) => {
        sendKey ??= newIdempotencyKey()
        try {
          const r = await ordersApi.send(o.id, o.version, sendKey)
          sendKey = null
          return r
        } catch (e) {
          // Keep the key only when the request may not have reached the server.
          if (!isApiError(e) || e.code !== 'NETWORK_ERROR') sendKey = null
          throw e
        }
      },
      set,
    )
  }

  const simple = (op: OrderOp, call: (id: string, version: number) => Promise<Order>) =>
    run(op, (o) => call(o.id, o.version), set)

  const hold = () => simple('hold', ordersApi.hold)
  const recall = () => simple('recall', ordersApi.recall)
  const markServed = () => simple('served', ordersApi.markServed)
  const markPickedUp = () => simple('pickedUp', ordersApi.markPickedUp)
  const markDelivered = () => simple('delivered', ordersApi.markDelivered)

  function changePriceList(priceList: PriceList, approval?: Approval, reason?: string) {
    return run(
      'priceList',
      (o) =>
        ordersApi.changePriceList(o.id, {
          priceList,
          version: o.version,
          ...(approval ? { approval } : {}),
          ...(reason?.trim() ? { reason: reason.trim() } : {}),
        }),
      set,
    )
  }

  function updateHeader(body: Omit<UpdateOrderRequest, 'version'>) {
    return run('update', (o) => ordersApi.update(o.id, { ...body, version: o.version }), set)
  }

  function move(tableId: string) {
    return run('move', (o) => ordersApi.move(o.id, tableId, o.version), set)
  }

  /** Merges this order into the target; the screen then shows the target order. */
  function merge(targetOrderId: string) {
    return run(
      'merge',
      async (o) => {
        const target = await ordersApi.get(targetOrderId)
        return ordersApi.merge(o.id, targetOrderId, o.version, target.version)
      },
      set,
    )
  }

  /** Splits lines to a new order. Resolves the new order (or null). */
  async function split(lineIds: string[], tableId: string, guests: number): Promise<Order | null> {
    let created: Order | null = null
    const ok = await run(
      'split',
      async (o) => {
        splitKey ??= newIdempotencyKey()
        try {
          const r = await ordersApi.split(o.id, { lineIds, tableId, guests, version: o.version }, splitKey)
          splitKey = null
          return r
        } catch (e) {
          if (!isApiError(e) || e.code !== 'NETWORK_ERROR') splitKey = null
          throw e
        }
      },
      (r) => {
        order.value = r.source
        created = r.created
      },
    )
    return ok ? created : null
  }

  function assignRider(riderId: string) {
    return run('rider', (o) => ordersApi.assignRider(o.id, riderId, o.version), set)
  }

  /** A live event said the order changed: reload unless we already hold that version or are mid-change. */
  async function onRemoteChange(orderId: string, version?: number): Promise<boolean> {
    const o = order.value
    if (!o || o.id !== orderId || busy.value) return false
    if (version !== undefined && version <= o.version) return false
    await load(orderId)
    return true
  }

  return {
    order,
    loading,
    busy,
    error,
    allowed,
    pendingLines,
    hasSentLines,
    can,
    load,
    clear,
    addItem,
    addCustom,
    updateLine,
    changeQty,
    removeLine,
    send,
    hold,
    recall,
    markServed,
    markPickedUp,
    markDelivered,
    changePriceList,
    updateHeader,
    move,
    merge,
    split,
    assignRider,
    onRemoteChange,
  }
})

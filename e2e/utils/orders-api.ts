/**
 * M1.2 order endpoints and helpers (contract 0.4.0: paths/orders.yaml, customers.yaml, riders.yaml).
 * Every order operation is `x-terminal: REQUIRED` (ADR-008, m1.2-scope §3.1): use a terminal-session client
 * (`apiAs('cashier')` = Cashier POS). createOrder, sendOrderToKitchen and splitOrder are `x-idempotent`: the helpers
 * send a fresh Idempotency-Key unless one is given.
 */
import { randomBytes, randomUUID } from 'node:crypto';
import { type APIResponse, expect } from '@playwright/test';
import type { ApiClient, Schemas } from './api-client';
import { json } from './admin-api';
import { createArea, createItem, createTable, type ItemOpts } from './menu-api';

export type Order = Schemas['Order'];
export type OrderType = Schemas['OrderType'];
export type OrderAction = Schemas['OrderAction'];

export const EPO = {
  orders: 'orders',
  order: (id: string) => `orders/${id}`,
  lines: (id: string) => `orders/${id}/lines`,
  line: (id: string, lineId: string) => `orders/${id}/lines/${lineId}`,
  priceList: (id: string) => `orders/${id}/price-list`,
  send: (id: string) => `orders/${id}/send`,
  served: (id: string) => `orders/${id}/served`,
  hold: (id: string) => `orders/${id}/hold`,
  recall: (id: string) => `orders/${id}/recall`,
  move: (id: string) => `orders/${id}/move`,
  merge: (id: string) => `orders/${id}/merge`,
  split: (id: string) => `orders/${id}/split`,
  rider: (id: string) => `orders/${id}/rider`,
  pickedUp: (id: string) => `orders/${id}/picked-up`,
  delivered: (id: string) => `orders/${id}/delivered`,
  tableStatus: 'tables/status',
  customers: 'customers',
  customer: (id: string) => `customers/${id}`,
  riders: 'riders',
  rider_: (id: string) => `riders/${id}`,
} as const;

/** A phone number unique enough for one run (digits only, 10 characters, starts with 07 like a Sri Lankan mobile). */
export function uniquePhone(): string {
  return `07${(parseInt(randomBytes(4).toString('hex'), 16) % 100_000_000).toString().padStart(8, '0')}`;
}

// ---------------------------------------------------------------- create

export function createOrderRaw(c: ApiClient, body: Record<string, unknown>, key: string = randomUUID()): Promise<APIResponse> {
  return c.post(EPO.orders, { body, idempotencyKey: key });
}

export async function createOrder(c: ApiClient, body: Record<string, unknown>): Promise<Order> {
  return json<Order>(await createOrderRaw(c, body), 201);
}

/** Dine-in order on a new FREE table (owner creates the table). */
export async function newDineIn(c: ApiClient, owner: ApiClient, over: { tableId?: string; guests?: number; waiterName?: string; priceList?: 'LOCAL' | 'FOREIGN' } = {}): Promise<Order> {
  const tableId = over.tableId ?? (await createTable(owner)).id;
  const dineIn: Record<string, unknown> = { tableId, guests: over.guests ?? 2 };
  if (over.waiterName) dineIn.waiterName = over.waiterName;
  return createOrder(c, { orderType: 'DINE_IN', dineIn, ...(over.priceList ? { priceList: over.priceList } : {}) });
}

/** Takeaway: the server assigns the token (CR-1, contract 0.6.0); the name is optional. */
export async function newTakeaway(c: ApiClient, over: { takeawayName?: string } = {}): Promise<Order> {
  return createOrder(c, over.takeawayName === undefined ? { orderType: 'TAKEAWAY' } : { orderType: 'TAKEAWAY', takeaway: { takeawayName: over.takeawayName } });
}

export async function createCustomer(c: ApiClient, over: Record<string, unknown> = {}): Promise<Schemas['Customer']> {
  return json<Schemas['Customer']>(
    await c.post(EPO.customers, { body: { name: `QA Customer ${randomBytes(2).toString('hex')}`, phone: uniquePhone(), address: '12 Temple Road, Netolpitiya', ...over } }),
    201,
  );
}

export async function createRider(c: ApiClient, over: Record<string, unknown> = {}): Promise<Schemas['Rider']> {
  return json<Schemas['Rider']>(await c.post(EPO.riders, { body: { name: `QA Rider ${randomBytes(2).toString('hex')}`, phone: uniquePhone(), ...over } }), 201);
}

/** Delivery order: new customer (through `c`), new area (through `owner`, fee 250.00 unless given). */
export async function newDelivery(c: ApiClient, owner: ApiClient, over: { fee?: string; customerId?: string; areaId?: string } = {}): Promise<Order> {
  const customerId = over.customerId ?? (await createCustomer(c)).id;
  const deliveryAreaId = over.areaId ?? (await createArea(owner, { fee: over.fee ?? '250.00' })).id;
  return createOrder(c, { orderType: 'DELIVERY', customerId, delivery: { address: '5 Lake Road, Netolpitiya', deliveryAreaId } });
}

export async function newCredit(
  c: ApiClient,
  owner: ApiClient,
  serviceMode: 'DINE_IN' | 'TAKEAWAY' | 'DELIVERY',
  over: { customerId?: string } = {},
): Promise<Order> {
  const customerId = over.customerId ?? (await createCustomer(c)).id;
  const body: Record<string, unknown> = { orderType: 'CREDIT', serviceMode, customerId };
  if (serviceMode === 'DINE_IN') body.dineIn = { tableId: (await createTable(owner)).id, guests: 2 };
  if (serviceMode === 'TAKEAWAY') body.takeaway = { takeawayName: 'Credit customer' }; // an empty object hits BUG-1-011
  if (serviceMode === 'DELIVERY') body.delivery = { address: '5 Lake Road, Netolpitiya', deliveryAreaId: (await createArea(owner)).id };
  return createOrder(c, body);
}

/** Creates an order of any type with its minimum required data. */
export async function newOrderOfType(c: ApiClient, owner: ApiClient, type: OrderType): Promise<Order> {
  switch (type) {
    case 'DINE_IN':
      return newDineIn(c, owner);
    case 'TAKEAWAY':
      return newTakeaway(c);
    case 'DELIVERY':
      return newDelivery(c, owner);
    case 'CREDIT':
      return newCredit(c, owner, 'DINE_IN');
  }
}

// ---------------------------------------------------------------- lines and actions

export function addLineRaw(c: ApiClient, o: Pick<Order, 'id' | 'version'>, line: Record<string, unknown>): Promise<APIResponse> {
  return c.post(EPO.lines(o.id), { body: { qty: 1, ...line, version: o.version } });
}

export async function addLine(c: ApiClient, o: Pick<Order, 'id' | 'version'>, line: Record<string, unknown>): Promise<Order> {
  return json<Order>(await addLineRaw(c, o, line));
}

/** Adds a new menu item (created by the owner, default station 1, local 500.00 / foreign 750.00). */
export async function addNewItem(c: ApiClient, owner: ApiClient, o: Pick<Order, 'id' | 'version'>, item: ItemOpts = {}, qty = 1): Promise<{ order: Order; item: Schemas['MenuItem'] }> {
  const it = await createItem(owner, item);
  return { order: await addLine(c, o, { menuItemId: it.id, qty }), item: it };
}

export function action(c: ApiClient, path: string, o: Pick<Order, 'version'>, extra: Record<string, unknown> = {}, key?: string): Promise<APIResponse> {
  return c.post(path, { body: { version: o.version, ...extra }, idempotencyKey: key });
}

export async function send(c: ApiClient, o: Pick<Order, 'id' | 'version'>, key: string = randomUUID()): Promise<Order> {
  return json<Order>(await action(c, EPO.send(o.id), o, {}, key));
}

export async function getOrder(c: ApiClient, id: string): Promise<Order> {
  return json<Order>(await c.get(EPO.order(id)));
}

/** Money string arithmetic in cents (never floats). */
export const cents = (m: string): number => {
  const [w, f = '0'] = m.split('.');
  const sign = w.startsWith('-') ? -1 : 1;
  return sign * (Math.abs(parseInt(w, 10)) * 100 + parseInt(f.padEnd(2, '0').slice(0, 2), 10));
};
export const money = (c: number): string => `${c < 0 ? '-' : ''}${Math.floor(Math.abs(c) / 100)}.${String(Math.abs(c) % 100).padStart(2, '0')}`;

/** Checks the order's totals with the M1.2 formula (§3.9): total = subtotal + serviceCharge − discount + tax + fee. */
export function expectTotalsConsistent(o: Order): void {
  const live = o.lines.filter((l) => l.status !== 'CANCELLED');
  for (const l of o.lines) {
    const mods = l.modifiers.reduce((s, m) => s + cents(m.priceDelta), 0);
    expect(cents(l.modifiersTotal), `modifiersTotal of line ${l.lineNo}`).toBe(mods);
    expect(cents(l.lineAmount), `lineAmount of line ${l.lineNo}`).toBe(l.qty * (cents(l.unitPrice) + mods));
  }
  const sub = live.reduce((s, l) => s + cents(l.lineAmount), 0);
  expect(cents(o.subtotal), 'subtotal = sum of non-cancelled lines').toBe(sub);
  const sc = Math.round((sub * cents(o.serviceChargeRate)) / 10000); // rate "10.00" = 1000 cents-of-percent
  expect(cents(o.serviceCharge), `serviceCharge = ${o.serviceChargeRate}% of subtotal`).toBe(sc);
  expect(o.discountTotal).toBe('0.00');
  expect(o.taxTotal).toBe('0.00');
  const fee = o.delivery ? cents(o.delivery.deliveryFee) : 0;
  expect(cents(o.total), 'total = subtotal + service charge + delivery fee').toBe(sub + sc + fee);
}

export const has = (o: Order, a: OrderAction): boolean => o.allowedActions.includes(a);

export { createTable };

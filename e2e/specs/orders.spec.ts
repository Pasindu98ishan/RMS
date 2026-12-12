/**
 * M1.2 order core (Annex A §4–§5, phase-1-requirements P1-ORD-01..10, P1-MENU-04, P1-CAN-01, P1-KOT-01 data part).
 * Contract 0.4.0 paths/orders.yaml; decisions in docs/requirements/m1.2-scope.md §3 (cited as §3.n).
 * Orders are created by the seeded cashier on the Cashier POS (terminal session). Menu data, tables and areas are
 * created by the owner per test, so tests are independent.
 * The state machines (every legal / illegal pair) are in orders-state.spec.ts; dine-in table operations in
 * orders-dine-in.spec.ts; takeaway / delivery / credit in orders-types.spec.ts; 50 concurrent creates in serial.spec.ts.
 */
import { randomUUID } from 'node:crypto';
import { test, expect } from '../fixtures/test';
import { userFor } from '../fixtures/seed';
import { type ApiClient, type Schemas, expectProblem } from '../utils/api-client';
import { auditSearch, createRole, createUser, json } from '../utils/admin-api';
import { EPM, createCategory, createGroup, createItem, expectFieldError, stationByNumber } from '../utils/menu-api';
import {
  EPO,
  type Order,
  action,
  addLine,
  addLineRaw,
  addNewItem,
  cents,
  createOrder,
  createOrderRaw,
  expectTotalsConsistent,
  getOrder,
  newDineIn,
  newOrderOfType,
  newTakeaway,
  send,
  uniquePhone,
} from '../utils/orders-api';
import { createTable } from '../utils/menu-api';

test.describe('P1-ORD-01 four order types', { tag: '@api' }, () => {
  for (const type of ['DINE_IN', 'TAKEAWAY', 'DELIVERY', 'CREDIT'] as const) {
    test(`P1-ORD-01-T01 [${type}] an order can be created; it starts OPEN with no lines and LOCAL prices`, async ({ apiAs, owner }) => {
      const o = await newOrderOfType(await apiAs('cashier'), owner, type);
      expect(o).toMatchObject({ orderType: type, status: 'OPEN', held: false, priceList: 'LOCAL', lines: [], kots: [] });
      expect(o.orderNo).toBeGreaterThanOrEqual(1);
      expect(o.total).toBe(type === 'DELIVERY' ? o.delivery!.deliveryFee : '0.00');
    });
  }

  test('P1-ORD-01-T02 a CREDIT order needs a serviceMode; serviceMode on another type is 422', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const customer = await json<Schemas['Customer']>(await c.post(EPO.customers, { body: { name: 'QA Credit', phone: uniquePhone(), address: 'x' } }), 201);
    await expectProblem(await createOrderRaw(c, { orderType: 'CREDIT', customerId: customer.id, takeaway: {} }), 422);
    await expectProblem(await createOrderRaw(c, { orderType: 'TAKEAWAY', serviceMode: 'TAKEAWAY', takeaway: { takeawayName: 'A' } }), 422);
    const t = await createTable(owner);
    const credit = await createOrder(c, { orderType: 'CREDIT', serviceMode: 'DINE_IN', customerId: customer.id, dineIn: { tableId: t.id, guests: 2 } });
    expect(credit).toMatchObject({ orderType: 'CREDIT', serviceMode: 'DINE_IN', customer: { id: customer.id } });
  });

  test('P1-ORD-01-T03 the type-specific object must match the type: another type\'s object is 422', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const t = await createTable(owner);
    await expectProblem(await createOrderRaw(c, { orderType: 'DINE_IN', dineIn: { tableId: t.id, guests: 2 }, takeaway: { takeawayName: 'x' } }), 422);
    await expectProblem(await createOrderRaw(c, { orderType: 'TAKEAWAY', dineIn: { tableId: t.id, guests: 2 } }), 422);
  });
});

test.describe('P1-ORD-02 either ordering point', { tag: '@api' }, () => {
  test('P1-ORD-02-T01 an order stores the terminal and its ordering point: Cashier POS -> Cashier, Reception POS -> Reception', async ({ apiAs, owner, terminal }) => {
    const atCashier = await newDineIn(await apiAs('cashier'), owner);
    expect(atCashier.terminal.id).toBe(terminal('CASHIER_POS').terminalId);
    expect(atCashier.orderingPoint?.name).toBe('Cashier');
    const atReception = await newDineIn(await apiAs('receptionist'), owner);
    expect(atReception.terminal.id).toBe(terminal('RECEPTION_POS').terminalId);
    expect(atReception.orderingPoint?.name).toBe('Reception');
  });

  for (const [type, point, role] of [['CASHIER_POS', 'Cashier', 'cashier'], ['RECEPTION_POS', 'Reception', 'receptionist']] as const) {
    test(`P1-FLOOR-02-T40 an order from a ${type} terminal registered WITHOUT an ordering point carries the default "${point}"`, async ({ api, owner, makeUser }) => {
      const { registerTerminalAs, uniqueName } = await import('../utils/admin-api');
      const { passwordFor, userFor } = await import('../fixtures/seed');
      const o = userFor('owner');
      const { identity, terminal } = await registerTerminalAs(api, { username: o.username, password: passwordFor(o) }, uniqueName(`QA bare ${type}`), type);
      expect(terminal.orderingPointId, 'registered without one').toBeUndefined();
      const u = await makeUser({ role });
      const { client } = await api.withTerminal(identity).loginAs(u.username, u.password);
      const order = await newDineIn(client, owner);
      expect(order.terminal.id).toBe(identity.terminalId);
      expect(order.orderingPoint?.name).toBe(point);
    });
  }

  test('P1-ORD-02-T02 an order made at Reception can be opened and edited at the Cashier', async ({ apiAs, owner }) => {
    const o = await newDineIn(await apiAs('receptionist'), owner);
    const cashier = await apiAs('cashier');
    const { order } = await addNewItem(cashier, owner, await getOrder(cashier, o.id));
    expect(order.lines).toHaveLength(1);
    expect(order.terminal.id).toBe(o.terminal.id); // the order keeps the terminal it was created at
  });
});

test.describe('P1-ORD-03 menu on the POS', { tag: '@api' }, () => {
  test('P1-ORD-03-T01 the POS menu lists active items by category with code, name and both prices, for a terminal session', async ({ apiAs, owner }) => {
    const cat = await createCategory(owner);
    const item = await createItem(owner, { categoryId: cat.id });
    const menu = await json<Schemas['PosMenu']>(await (await apiAs('cashier')).get(EPM.posMenu));
    const c = menu.categories.find((x) => x.id === cat.id);
    expect(c?.items.find((i) => i.id === item.id)).toMatchObject({ code: item.code, name: item.name, localPrice: '500.00' });
  });
});

test.describe('P1-ORD-04 lines: quantity, modifiers, kitchen note', { tag: '@api' }, () => {
  test('P1-ORD-04-T01 a line snapshots name, unit price and modifier deltas; lineAmount = qty x (price + modifiers)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const g = await createGroup(owner);
    const item = await createItem(owner, { modifierGroupIds: [g.id], localPrice: '450.00' });
    const beta = g.options.find((x) => x.name === 'Beta')!;
    const o = await addLine(c, await newDineIn(c, owner), { menuItemId: item.id, qty: 3, modifierOptionIds: [beta.id], note: 'Less spicy' });
    const l = o.lines[0];
    expect(l).toMatchObject({ lineNo: 1, custom: false, name: item.name, menuItemId: item.id, qty: 3, unitPrice: '450.00', modifiersTotal: '50.00', lineAmount: '1500.00', note: 'Less spicy', status: 'PENDING', kitchenStationId: item.stationId });
    expect(l.modifiers).toEqual([expect.objectContaining({ modifierOptionId: beta.id, name: 'Beta', priceDelta: '50.00' })]);
    expectTotalsConsistent(o);
    // snapshot: a later price change on the menu item does not touch the line
    const it = await json<Schemas['MenuItem']>(await owner.get(EPM.item(item.id)));
    await json(await owner.put(EPM.item(item.id), { body: { code: it.code, name: 'Renamed', categoryId: it.categoryId, stationId: it.stationId, localPrice: '999.00', foreignPrice: it.foreignPrice, active: true, modifierGroupIds: [g.id], version: it.version } }));
    expect((await getOrder(c, o.id)).lines[0]).toMatchObject({ name: item.name, unitPrice: '450.00', lineAmount: '1500.00' });
  });

  test('P1-ORD-04-T02 a required modifier group must be chosen: 422 naming the group', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const g = await createGroup(owner, { required: true, minSelect: 1, maxSelect: 1 });
    const item = await createItem(owner, { modifierGroupIds: [g.id] });
    const p = await expectProblem(await addLineRaw(c, await newDineIn(c, owner), { menuItemId: item.id, qty: 1 }), 422);
    expect(JSON.stringify(p)).toContain(g.name);
  });

  test('P1-ORD-04-T03 more options than maxSelect, or an option of a group the item does not have, is 422', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const g = await createGroup(owner, { maxSelect: 1 });
    const other = await createGroup(owner);
    const item = await createItem(owner, { modifierGroupIds: [g.id] });
    const o = await newDineIn(c, owner);
    const p = await expectProblem(await addLineRaw(c, o, { menuItemId: item.id, modifierOptionIds: g.options.map((x) => x.id) }), 422);
    expect(JSON.stringify(p)).toContain(g.name);
    await expectProblem(await addLineRaw(c, o, { menuItemId: item.id, modifierOptionIds: [other.options[0].id] }), 422);
  });

  for (const qty of [0, 1000, 1.5, -1]) {
    test(`P1-ORD-04-T04 quantity ${qty} is rejected with 422 (1-999 whole units)`, async ({ apiAs, owner }) => {
      const c = await apiAs('cashier');
      const item = await createItem(owner);
      await expectFieldError(await addLineRaw(await apiAs('cashier'), await newDineIn(c, owner), { menuItemId: item.id, qty }), 'qty');
    });
  }

  test('P1-ORD-04-T05 a PENDING line can be changed (qty, modifiers, note: full replacement); totals are recalculated', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const g = await createGroup(owner);
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner), { modifierGroupIds: [g.id] });
    const line = order.lines[0];
    const beta = g.options.find((x) => x.name === 'Beta')!;
    const changed = await json<Order>(await c.put(EPO.line(order.id, line.id), { body: { qty: 2, modifierOptionIds: [beta.id], note: 'No onion', version: order.version } }));
    expect(changed.lines[0]).toMatchObject({ qty: 2, modifiersTotal: '50.00', lineAmount: '1100.00', note: 'No onion' });
    expectTotalsConsistent(changed);
    const cleared = await json<Order>(await c.put(EPO.line(order.id, line.id), { body: { qty: 1, version: changed.version } }));
    expect(cleared.lines[0].modifiers).toEqual([]);
    expect(cleared.lines[0].note).toBeUndefined();
  });

  test('P1-ORD-04-T06 a SENT line cannot be changed: 409 LINE_NOT_EDITABLE', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner));
    const sent = await send(c, order);
    await expectProblem(await c.put(EPO.line(sent.id, sent.lines[0].id), { body: { qty: 2, version: sent.version } }), 409, 'LINE_NOT_EDITABLE');
  });

  test('P1-ORD-04-T07 modifiers and the note reach the KOT line (shown on the KDS in M1.3)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const g = await createGroup(owner);
    const item = await createItem(owner, { modifierGroupIds: [g.id] });
    const o = await addLine(c, await newDineIn(c, owner), { menuItemId: item.id, qty: 2, modifierOptionIds: [g.options[1].id], note: 'Extra hot' });
    const sent = await send(c, o);
    expect(sent.kots[0].lines[0]).toMatchObject({ orderLineId: o.lines[0].id, name: item.name, qty: 2, note: 'Extra hot', cancelled: false });
    expect(sent.kots[0].lines[0].modifierNames).toEqual(['Beta']);
  });

  test('P1-ORD-04-T08 a stale order version is 409 VERSION_CONFLICT (§3.15)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner);
    const o = await newDineIn(c, owner);
    await addLine(c, o, { menuItemId: item.id });
    await expectProblem(await addLineRaw(c, o, { menuItemId: item.id }), 409, 'VERSION_CONFLICT');
  });
});

test.describe('P1-ORD-05 custom item', { tag: '@api' }, () => {
  test('P1-ORD-05-T01 a custom item with description, price and station is added as a custom line', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const st = await stationByNumber(owner, 2);
    const o = await addLine(c, await newDineIn(c, owner), { customItem: { description: 'Birthday cake cutting', unitPrice: '350.00', kitchenStationId: st.id }, qty: 1 });
    expect(o.lines[0]).toMatchObject({ custom: true, name: 'Birthday cake cutting', unitPrice: '350.00', kitchenStationId: st.id, lineAmount: '350.00' });
    expect(o.lines[0].menuItemId).toBeUndefined();
  });

  for (const [label, custom, field] of [
    ['empty description', { description: '', unitPrice: '100.00' }, 'description'],
    ['price 0.00', { description: 'x', unitPrice: '0.00' }, 'unitPrice'],
    ['negative price', { description: 'x', unitPrice: '-5.00' }, 'unitPrice'],
    ['no station', { description: 'x', unitPrice: '100.00', kitchenStationId: null }, 'kitchenStationId'],
  ] as const) {
    test(`P1-ORD-05-T02 custom item with ${label} is rejected with 422`, async ({ apiAs, owner }) => {
      const c = await apiAs('cashier');
      const st = await stationByNumber(owner, 1);
      const body: Record<string, unknown> = { kitchenStationId: st.id, ...custom };
      if (body.kitchenStationId === null) delete body.kitchenStationId;
      await expectFieldError(await addLineRaw(c, await newDineIn(c, owner), { customItem: body }), field);
    });
  }

  test('P1-ORD-05-T03 menuItemId and customItem together, or neither, is 422', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const st = await stationByNumber(owner, 1);
    const item = await createItem(owner);
    const o = await newDineIn(c, owner);
    await expectProblem(await addLineRaw(c, o, { menuItemId: item.id, customItem: { description: 'x', unitPrice: '1.00', kitchenStationId: st.id } }), 422);
    await expectProblem(await addLineRaw(c, o, {}), 422);
  });

  test('P1-ORD-05-T04 a custom item needs ORDER_CUSTOM_ITEM (403 without it); menu items still work', async ({ owner, api, terminal }) => {
    const role = await createRole(owner, ['ORDER_CREATE', 'ORDER_VIEW']);
    const u = await createUser(owner, { roleIds: [role.id] });
    const { client } = await api.withTerminal(terminal('CASHIER_POS')).loginAs(u.username, u.password);
    const st = await stationByNumber(owner, 1);
    const o = await newDineIn(client, owner);
    await expectProblem(await addLineRaw(client, o, { customItem: { description: 'x', unitPrice: '100.00', kitchenStationId: st.id } }), 403);
    expect((await addNewItem(client, owner, o)).order.lines).toHaveLength(1);
  });
});

test.describe('P1-ORD-06 order numbers', { tag: '@api' }, () => {
  test('P1-ORD-06-T01 orders get increasing numbers within the business day, shared by all types and terminals', async ({ apiAs, owner }) => {
    const a = await newDineIn(await apiAs('cashier'), owner);
    const b = await newTakeaway(await apiAs('cashier'));
    const r = await newDineIn(await apiAs('receptionist'), owner);
    expect(b.orderNo).toBeGreaterThan(a.orderNo);
    expect(r.orderNo).toBeGreaterThan(b.orderNo);
    expect(new Set([a.businessDate, b.businessDate, r.businessDate]).size).toBe(1);
  });

  test('P1-ORD-06-T02 the order number appears on its KOTs (via the order) and KOT numbers increase per send', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner));
    const first = await send(c, order);
    const { order: more } = await addNewItem(c, owner, first);
    const second = await send(c, more);
    expect(second.kots).toHaveLength(2);
    expect(second.kots[1].kotNo).toBeGreaterThan(second.kots[0].kotNo);
  });
});

test.describe('P1-ORD-07 hold and recall', { tag: '@api' }, () => {
  test('P1-ORD-07-T01 an OPEN order with no sent lines can be held; it is listed among the terminal\'s held orders', async ({ apiAs, owner, terminal }) => {
    const c = await apiAs('cashier');
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner));
    const held = await json<Order>(await action(c, EPO.hold(order.id), order));
    expect(held.held).toBe(true);
    expect(held.allowedActions).toEqual(['RECALL']);
    const list = await json<Schemas['OrderSummaryPage']>(await c.get(EPO.orders, { query: { held: true, terminalId: terminal('CASHIER_POS').terminalId, size: 200 } }));
    expect(list.items.find((x) => x.id === order.id)).toMatchObject({ held: true, lineCount: 1 });
    expect(list.items.every((x) => x.held && x.terminal.id === terminal('CASHIER_POS').terminalId)).toBe(true);
  });

  test('P1-ORD-07-T02 a held order refuses every action but recall with 409 ORDER_HELD', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner);
    const o = await addLine(c, await newDineIn(c, owner), { menuItemId: item.id });
    const h = await json<Order>(await action(c, EPO.hold(o.id), o));
    await expectProblem(await addLineRaw(c, h, { menuItemId: item.id }), 409, 'ORDER_HELD');
    await expectProblem(await action(c, EPO.send(h.id), h, {}, randomUUID()), 409, 'ORDER_HELD');
    await expectProblem(await action(c, EPO.hold(h.id), h), 409, 'ORDER_HELD');
    await expectProblem(await c.put(EPO.order(h.id), { body: { dineIn: { guests: 3 }, version: h.version } }), 409, 'ORDER_HELD');
    await expectProblem(await c.delete(EPO.line(h.id, h.lines[0].id), { query: { version: h.version } }), 409, 'ORDER_HELD');
  });

  test('P1-ORD-07-T03 any terminal with ORDER_VIEW can recall (Reception recalls a Cashier order); then it can be sent', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner));
    const held = await json<Order>(await action(c, EPO.hold(order.id), order));
    const reception = await apiAs('receptionist');
    const recalled = await json<Order>(await action(reception, EPO.recall(held.id), held));
    expect(recalled.held).toBe(false);
    expect((await send(reception, recalled)).status).toBe('SENT_TO_KITCHEN');
  });

  test('P1-ORD-07-T04 an order with sent lines cannot be held; recall of an order that is not held is 409', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner));
    await expectProblem(await action(c, EPO.recall(order.id), order), 409);
    const sent = await send(c, order);
    await expectProblem(await action(c, EPO.hold(sent.id), sent), 409);
  });

  test('P1-ORD-07-T05 held orders older than the business day appear in day-end checks', async () => {
    test.fixme(true, 'Day-end is M1.5');
  });
});

test.describe('P1-ORD-10 idempotent create and send', { tag: '@api' }, () => {
  test('P1-ORD-10-T01 the same Idempotency-Key and body twice creates one order (the original response is returned)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const t = await createTable(owner);
    const body = { orderType: 'DINE_IN', dineIn: { tableId: t.id, guests: 2 } };
    const key = randomUUID();
    const a = await json<Order>(await createOrderRaw(c, body, key), 201);
    const b = await json<Order>(await createOrderRaw(c, body, key), 201);
    expect(b.id).toBe(a.id);
    expect(b.orderNo).toBe(a.orderNo);
    const onTable = await json<Schemas['OrderSummaryPage']>(await c.get(EPO.orders, { query: { tableId: t.id } }));
    expect(onTable.items).toHaveLength(1);
  });

  test('P1-ORD-10-T02 the same key with a different body is 422 IDEMPOTENCY_MISMATCH', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const t = await createTable(owner);
    const key = randomUUID();
    await json(await createOrderRaw(c, { orderType: 'DINE_IN', dineIn: { tableId: t.id, guests: 2 } }, key), 201);
    await expectProblem(await createOrderRaw(c, { orderType: 'DINE_IN', dineIn: { tableId: t.id, guests: 5 } }, key), 422, 'IDEMPOTENCY_MISMATCH');
  });

  test('P1-ORD-10-T03 createOrder without an Idempotency-Key is 400 (Q46)', async ({ apiAs }) => {
    const res = await (await apiAs('cashier')).post(EPO.orders, { body: { orderType: 'TAKEAWAY', takeaway: { takeawayName: 'No key' } } });
    expect(res.status(), await res.text()).toBe(400);
  });

  test('P1-ORD-10-T04 a double-clicked send (same key) makes one set of KOTs', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner));
    const key = randomUUID();
    const [r1, r2] = await Promise.all([action(c, EPO.send(order.id), order, {}, key), action(c, EPO.send(order.id), order, {}, key)]);
    expect([r1.status(), r2.status()].sort()).toEqual([200, 200]);
    const after = await getOrder(c, order.id);
    expect(after.kots).toHaveLength(1);
  });

  test('P1-ORD-10-T05 ten parallel creates with the same key give one order', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const key = randomUUID();
    const body = { orderType: 'TAKEAWAY', takeaway: { takeawayName: `Dup ${key.slice(0, 6)}` } };
    const res = await Promise.all(Array.from({ length: 10 }, () => createOrderRaw(c, body, key)));
    // Q45: a request with the same key while the first is still running waits and returns the original 201
    expect(res.map((r) => r.status()), 'all ten answer 201').toEqual(Array(10).fill(201));
    const ids = new Set(await Promise.all(res.map(async (r) => ((await r.json()) as Order).id)));
    expect(ids.size).toBe(1);
  });
});

test.describe('P1-MENU-04 price lists on an order', { tag: '@api' }, () => {
  test('P1-MENU-04-T10 a FOREIGN order prices lines from the foreign price', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner, { localPrice: '500.00', foreignPrice: '800.00' });
    const o = await addLine(c, await newDineIn(c, owner, { priceList: 'FOREIGN' }), { menuItemId: item.id, qty: 2 });
    expect(o.priceList).toBe('FOREIGN');
    expect(o.lines[0]).toMatchObject({ unitPrice: '800.00', lineAmount: '1600.00' });
  });

  test('P1-MENU-04-T11 an item without a foreign price cannot be added to a FOREIGN order: 422', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner, { foreignPrice: null });
    await expectProblem(await addLineRaw(c, await newDineIn(c, owner, { priceList: 'FOREIGN' }), { menuItemId: item.id }), 422);
  });

  test('P1-MENU-04-T12 before any line is sent, changing the price list is free and re-prices every line', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const a = await createItem(owner, { localPrice: '500.00', foreignPrice: '800.00' });
    const b = await createItem(owner, { localPrice: '100.00', foreignPrice: '150.00' });
    let o = await addLine(c, await newDineIn(c, owner), { menuItemId: a.id });
    o = await addLine(c, o, { menuItemId: b.id, qty: 2 });
    const f = await json<Order>(await c.post(EPO.priceList(o.id), { body: { priceList: 'FOREIGN', version: o.version } }));
    expect(f.lines.map((l) => l.unitPrice)).toEqual(['800.00', '150.00']);
    expect(f.subtotal).toBe('1100.00');
    expectTotalsConsistent(f);
  });

  test('P1-MENU-04-T13 switching to FOREIGN when a line has no foreign price is 422 and changes nothing', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner), { foreignPrice: null });
    await expectProblem(await c.post(EPO.priceList(order.id), { body: { priceList: 'FOREIGN', version: order.version } }), 422);
    expect((await getOrder(c, order.id)).priceList).toBe('LOCAL');
  });

  test('P1-MENU-04-T14 after a line is sent, a change without approval is 403 APPROVAL_REQUIRED', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner));
    const sent = await send(c, order);
    await expectProblem(await c.post(EPO.priceList(sent.id), { body: { priceList: 'FOREIGN', version: sent.version } }), 403, 'APPROVAL_REQUIRED');
  });

  test('P1-MENU-04-T15 after send, a cashier PIN (no ORDER_PRICE_LIST_CHANGE_SENT) is 403 APPROVAL_INVALID; a manager PIN re-prices every line and is audited with the approver', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner), { localPrice: '500.00', foreignPrice: '800.00' });
    const sent = await send(c, order);
    const { order: withPending } = await addNewItem(c, owner, sent, { localPrice: '100.00', foreignPrice: '120.00' });
    const cashier = userFor('cashier');
    await expectProblem(
      await c.post(EPO.priceList(sent.id), { body: { priceList: 'FOREIGN', version: withPending.version, approval: { approverUsername: cashier.username, pin: cashier.pin } } }),
      403,
      'APPROVAL_INVALID',
    );
    const m = userFor('manager');
    const f = await json<Order>(await c.post(EPO.priceList(sent.id), { body: { priceList: 'FOREIGN', reason: 'Guest is a tourist', version: withPending.version, approval: { approverUsername: m.username, pin: m.pin } } }));
    expect(f.lines.map((l) => [l.status, l.unitPrice])).toEqual([['SENT', '800.00'], ['PENDING', '120.00']]);
    const rows = (await auditSearch(owner, { entityId: sent.id, size: 50 })).items;
    const row = rows.find((r) => JSON.stringify(r).includes('FOREIGN'));
    expect(row, JSON.stringify(rows.map((r) => r.action))).toBeDefined();
    expect(row!.approver?.username).toBe(m.username);
    expect(row!.terminal?.id).toBeDefined();
  });
});

test.describe('P1-MENU-06 / P1-ORD-04 unavailable items', { tag: '@api' }, () => {
  test('P1-MENU-06-T40 a sold-out item cannot be added: 409 ITEM_UNAVAILABLE', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner);
    await json(await c.put(EPM.availability(item.id), { body: { available: false } }));
    await expectProblem(await addLineRaw(c, await newDineIn(c, owner), { menuItemId: item.id }), 409, 'ITEM_UNAVAILABLE');
  });

  test('P1-MENU-02-T40 an inactive item, or an item of an inactive category, cannot be added: 409 ITEM_UNAVAILABLE', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const inactive = await createItem(owner, { active: false });
    const cat = await createCategory(owner, { active: false });
    const inInactiveCat = await createItem(owner, { categoryId: cat.id });
    const o = await newDineIn(c, owner);
    await expectProblem(await addLineRaw(c, o, { menuItemId: inactive.id }), 409, 'ITEM_UNAVAILABLE');
    await expectProblem(await addLineRaw(c, o, { menuItemId: inInactiveCat.id }), 409, 'ITEM_UNAVAILABLE');
  });
});

test.describe('P1-CAN-01 cancelling a line before it is sent', { tag: '@api' }, () => {
  test('P1-CAN-01-T01 a PENDING line is removed without approval: it stays as CANCELLED, totals exclude it, LINE_CANCELLED is audited', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const a = await createItem(owner, { localPrice: '300.00' });
    const b = await createItem(owner, { localPrice: '200.00' });
    let o = await addLine(c, await newDineIn(c, owner), { menuItemId: a.id });
    o = await addLine(c, o, { menuItemId: b.id });
    const after = await json<Order>(await c.delete(EPO.line(o.id, o.lines[1].id), { query: { version: o.version } }));
    expect(after.lines.map((l) => l.status)).toEqual(['PENDING', 'CANCELLED']);
    expect(after.subtotal).toBe('300.00');
    expectTotalsConsistent(after);
    const rows = (await auditSearch(owner, { action: 'LINE_CANCELLED', size: 50 })).items;
    const row = rows.find((r) => JSON.stringify(r).includes(o.lines[1].id) || r.entityId === o.id);
    expect(row, 'LINE_CANCELLED audit row').toBeDefined();
    expect(row!.user?.username).toBe(userFor('cashier').username);
    expect(row!.approver).toBeUndefined();
  });

  test('P1-CAN-01-T02 a SENT line cannot be removed here: 409 LINE_NOT_EDITABLE (after-KOT cancel is M1.4)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner));
    const sent = await send(c, order);
    await expectProblem(await c.delete(EPO.line(sent.id, sent.lines[0].id), { query: { version: sent.version } }), 409, 'LINE_NOT_EDITABLE');
  });

  test('P1-CAN-01-T03 a cancelled line is not sent to the kitchen', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const a = await createItem(owner);
    const b = await createItem(owner);
    let o = await addLine(c, await newDineIn(c, owner), { menuItemId: a.id });
    o = await addLine(c, o, { menuItemId: b.id });
    o = await json<Order>(await c.delete(EPO.line(o.id, o.lines[1].id), { query: { version: o.version } }));
    const sent = await send(c, o);
    expect(sent.kots.flatMap((k) => k.lines.map((l) => l.orderLineId))).toEqual([o.lines[0].id]);
  });
});

test.describe('P1-KOT-01 one KOT per station (data part; the KDS screen is M1.3)', { tag: '@api' }, () => {
  test('P1-KOT-01-T01 an order with items for 3 stations makes 3 KOTs on send; each station gets only its items', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const st = await Promise.all([1, 2, 3].map((n) => stationByNumber(owner, n as 1 | 2 | 3)));
    const items = await Promise.all(st.map((s) => createItem(owner, { stationId: s.id })));
    let o = await newDineIn(c, owner);
    for (const it of items) o = await addLine(c, o, { menuItemId: it.id });
    o = await addLine(c, o, { menuItemId: items[0].id, qty: 2 });
    const sent = await send(c, o);
    expect(sent.status).toBe('SENT_TO_KITCHEN');
    expect(sent.kots).toHaveLength(3);
    for (const s of st) {
      const k = sent.kots.find((x) => x.kitchenStationId === s.id)!;
      expect(k, s.name).toBeDefined();
      expect(k.status).toBe('NEW');
      const lineIds = k.lines.map((l) => l.orderLineId).sort();
      expect(lineIds).toEqual(sent.lines.filter((l) => l.kitchenStationId === s.id).map((l) => l.id).sort());
    }
    expect(new Set(sent.kots.map((k) => k.kotNo)).size).toBe(3);
    expect(sent.lines.every((l) => l.status === 'SENT')).toBe(true);
  });

  test('P1-KOT-01-T02 a custom item goes to the station chosen for it', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const st3 = await stationByNumber(owner, 3);
    const o = await addLine(c, await newDineIn(c, owner), { customItem: { description: 'Special', unitPrice: '100.00', kitchenStationId: st3.id } });
    const sent = await send(c, o);
    expect(sent.kots.map((k) => k.kitchenStationId)).toEqual([st3.id]);
  });

  test('P1-KOT-01-T03 sending with no pending lines is 409 and makes no KOT', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const o = await newDineIn(c, owner);
    await expectProblem(await action(c, EPO.send(o.id), o, {}, randomUUID()), 409);
    expect((await getOrder(c, o.id)).kots).toEqual([]);
  });
});

test.describe('P1-ORD totals (§3.9) and audit of header changes', { tag: '@api' }, () => {
  test('P1-ORD-04-T09 dine-in totals: subtotal + 10.00% service charge (seeded rate, copied at create); discount and tax 0.00', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { order } = await addNewItem(c, owner, await newDineIn(c, owner), { localPrice: '1000.00' });
    expect(order).toMatchObject({ subtotal: '1000.00', serviceChargeRate: '10.00', serviceCharge: '100.00', discountTotal: '0.00', taxTotal: '0.00', total: '1100.00' });
    expect(cents(order.total)).toBe(110000);
  });

  test('P1-DIN-01-T10 changing guests / waiter is a full replacement of the header and is audited with before/after', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const o = await newDineIn(c, owner, { guests: 2, waiterName: 'Kamal' });
    const u = await json<Order>(await c.put(EPO.order(o.id), { body: { dineIn: { guests: 4 }, version: o.version } }));
    expect(u.dineIn).toMatchObject({ guests: 4 });
    expect(u.dineIn?.waiterName).toBeUndefined(); // left out = cleared (full replacement)
    const rows = (await auditSearch(owner, { entityId: o.id, action: 'UPDATE', size: 20 })).items;
    expect(rows.length).toBeGreaterThan(0);
    expect(JSON.stringify(rows[0].before)).toContain('2');
    expect(JSON.stringify(rows[0].after)).toContain('4');
  });
});

test.describe('P1-AUTH-04 / P1-RBAC orders need a terminal session and the right permission', { tag: '@api' }, () => {
  test('P1-AUTH-04-T70 the owner in a personal session gets 403 TERMINAL_REQUIRED on create, list and table status (all 19 order operations: permission matrix)', async ({ apiPersonal }) => {
    const o = await apiPersonal('owner');
    await expectProblem(await createOrderRaw(o, { orderType: 'TAKEAWAY', takeaway: { takeawayName: 'x' } }), 403, 'TERMINAL_REQUIRED');
    await expectProblem(await o.get(EPO.orders), 403, 'TERMINAL_REQUIRED');
    await expectProblem(await o.get(EPO.tableStatus), 403, 'TERMINAL_REQUIRED');
  });

  test('P1-AUTH-04-T71 customer and rider lists work in a personal session (not x-terminal)', async ({ apiPersonal }) => {
    const o = await apiPersonal('owner');
    expect((await o.get(EPO.customers)).status()).toBe(200);
    expect((await o.get(EPO.riders)).status()).toBe(200);
  });

  for (const type of ['TAKEAWAY', 'DELIVERY', 'CREDIT'] as const) {
    test(`P1-RBAC-01-T40 Reception may create DINE_IN only: ${type} is 403 (ORDER_CREATE_NON_DINE_IN, Q-M12-1)`, async ({ apiAs, owner }) => {
      const r = await apiAs('receptionist');
      const cashier = await apiAs('cashier');
      const body = { ...(await bodyFor(type, cashier, owner)) };
      await expectProblem(await createOrderRaw(r, body), 403);
      expect((await createOrderRaw(cashier, body)).status()).toBe(201);
    });
  }

  test('P1-RBAC-01-T41 Reception creates a DINE_IN order', async ({ apiAs, owner }) => {
    expect((await newDineIn(await apiAs('receptionist'), owner)).status).toBe('OPEN');
  });
});

async function bodyFor(type: 'TAKEAWAY' | 'DELIVERY' | 'CREDIT', c: ApiClient, owner: ApiClient): Promise<Record<string, unknown>> {
  if (type === 'TAKEAWAY') return { orderType: 'TAKEAWAY', takeaway: { takeawayName: 'Reception test' } };
  const customer = await json<Schemas['Customer']>(await c.post(EPO.customers, { body: { name: 'QA R', phone: uniquePhone(), address: 'x' } }), 201);
  const area = await json<Schemas['DeliveryArea']>(await owner.post(EPM.areas, { body: { name: `QA Area ${randomUUID().slice(0, 6)}`, fee: '100.00' } }), 201);
  if (type === 'DELIVERY') return { orderType: 'DELIVERY', customerId: customer.id, delivery: { address: 'x', deliveryAreaId: area.id } };
  return { orderType: 'CREDIT', serviceMode: 'TAKEAWAY', customerId: customer.id, takeaway: { takeawayName: 'Credit customer' } };
}


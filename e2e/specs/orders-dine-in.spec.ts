/**
 * M1.2 dine-in (P1-DIN-01..05): table and guests, send / send more, live table status, move / merge / split.
 * Contract 0.4.0; decisions m1.2-scope §3.5 (mark served), §3.12 (table rules). Sum of totals before = after for
 * merge / split; KOT history stays with the order it was sent from; table ops are audit-logged (P1-AUD-01).
 */
import { randomUUID } from 'node:crypto';
import { test, expect } from '../fixtures/test';
import { type Schemas, expectProblem } from '../utils/api-client';
import { auditSearch, json } from '../utils/admin-api';
import { createItem, createTable, expectFieldError } from '../utils/menu-api';
import { EPO, type Order, action, addLine, cents, createOrderRaw, expectTotalsConsistent, getOrder, newDineIn, send } from '../utils/orders-api';
import { StompClient } from '../utils/stomp';

const tableStatus = async (c: import('../utils/api-client').ApiClient, tableId: string) =>
  (await json<Schemas['TableStatusEntry'][]>(await c.get(EPO.tableStatus))).find((t) => t.tableId === tableId);

test.describe('P1-DIN-01 table and guests', { tag: '@api' }, () => {
  test('P1-DIN-01-T01 a dine-in order stores table, guests and the optional waiter', async ({ apiAs, owner }) => {
    const t = await createTable(owner);
    const o = await newDineIn(await apiAs('cashier'), owner, { tableId: t.id, guests: 4, waiterName: 'Kamal' });
    expect(o.dineIn).toMatchObject({ tableId: t.id, tableNumber: t.number, guests: 4, waiterName: 'Kamal' });
    const noWaiter = await newDineIn(await apiAs('cashier'), owner);
    expect(noWaiter.dineIn?.waiterName).toBeUndefined();
  });

  for (const [label, dineIn, field] of [
    ['no table', { guests: 2 }, 'tableId'],
    ['no guests', { tableId: 'T' }, 'guests'],
    ['0 guests', { tableId: 'T', guests: 0 }, 'guests'],
  ] as const) {
    test(`P1-DIN-01-T02 a dine-in order with ${label} is rejected with 422`, async ({ apiAs, owner }) => {
      const t = await createTable(owner);
      const body = { ...dineIn, ...('tableId' in dineIn ? { tableId: t.id } : {}) };
      await expectFieldError(await createOrderRaw(await apiAs('cashier'), { orderType: 'DINE_IN', dineIn: body }), field);
    });
  }

  test('P1-DIN-01-T03 a dine-in order without the dineIn object is 422', async ({ apiAs }) => {
    await expectProblem(await createOrderRaw(await apiAs('cashier'), { orderType: 'DINE_IN' }), 422);
  });

  test('P1-DIN-01-T04 a second order on an OCCUPIED table is 409 TABLE_OCCUPIED (one open order per table, §3.12)', async ({ apiAs, owner }) => {
    const t = await createTable(owner);
    await newDineIn(await apiAs('cashier'), owner, { tableId: t.id });
    await expectProblem(await createOrderRaw(await apiAs('receptionist'), { orderType: 'DINE_IN', dineIn: { tableId: t.id, guests: 2 } }), 409, 'TABLE_OCCUPIED');
  });

  test('P1-DIN-01-T05 two terminals racing for the same free table: exactly one order is created', async ({ apiAs, owner }) => {
    const t = await createTable(owner);
    const [a, b] = await Promise.all([apiAs('cashier'), apiAs('receptionist')]);
    const res = await Promise.all([a, b, a, b].map((c) => createOrderRaw(c, { orderType: 'DINE_IN', dineIn: { tableId: t.id, guests: 2 } })));
    expect(res.map((r) => r.status()).sort()).toEqual([201, 409, 409, 409]);
  });

  test('P1-DIN-01-T06 an inactive or unknown table is 422 with a field error on tableId (Q48)', async ({ apiAs, owner }) => {
    const t = await createTable(owner, { active: false });
    await expectFieldError(await createOrderRaw(await apiAs('cashier'), { orderType: 'DINE_IN', dineIn: { tableId: t.id, guests: 2 } }), 'tableId');
    await expectFieldError(await createOrderRaw(await apiAs('cashier'), { orderType: 'DINE_IN', dineIn: { tableId: randomUUID(), guests: 2 } }), 'tableId');
  });
});

test.describe('P1-DIN-02 / P1-DIN-03 send and send more', { tag: '@api' }, () => {
  test('P1-DIN-02-T01 send makes KOTs for all pending lines and moves the order to SENT_TO_KITCHEN', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const [a, b] = [await createItem(owner), await createItem(owner)];
    let o = await addLine(c, await newDineIn(c, owner), { menuItemId: a.id });
    o = await addLine(c, o, { menuItemId: b.id, qty: 2 });
    const s = await send(c, o);
    expect(s.status).toBe('SENT_TO_KITCHEN');
    expect(s.lines.map((l) => l.status)).toEqual(['SENT', 'SENT']);
    expect(s.kots.flatMap((k) => k.lines).map((l) => l.orderLineId).sort()).toEqual(o.lines.map((l) => l.id).sort());
  });

  test('P1-DIN-03-T01 each later send makes a NEW KOT with only the new lines; earlier KOTs are unchanged', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner);
    const first = await send(c, await addLine(c, await newDineIn(c, owner), { menuItemId: item.id }));
    const second = await send(c, await addLine(c, first, { menuItemId: item.id, qty: 3 }));
    expect(second.kots).toHaveLength(2);
    expect(second.kots[0]).toEqual(first.kots[0]);
    expect(second.kots[1].lines).toEqual([expect.objectContaining({ orderLineId: second.lines[1].id, qty: 3 })]);
  });

  test('P1-DIN-03-T02 a SERVED order takes more items: adding + sending moves it back to SENT_TO_KITCHEN (§3.5)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner);
    const s = await send(c, await addLine(c, await newDineIn(c, owner), { menuItemId: item.id }));
    const served = await json<Order>(await action(c, EPO.served(s.id), s));
    expect(served.status).toBe('SERVED');
    const more = await addLine(c, served, { menuItemId: item.id });
    expect(more.status).toBe('SERVED');
    expect((await send(c, more)).status).toBe('SENT_TO_KITCHEN');
  });

  test('P1-DIN-03-T03 adding after BILL_PRINTED returns the order to SERVED and supersedes the bill', async () => {
    test.fixme(true, 'Bills are M1.4');
  });
});

test.describe('P1-DIN-04 live table status', { tag: '@api' }, () => {
  test('P1-DIN-04-T01 GET /tables/status: FREE without an order, OCCUPIED with one (listing its open order)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const t = await createTable(owner);
    expect(await tableStatus(c, t.id)).toMatchObject({ tableId: t.id, tableNumber: t.number, status: 'FREE', orders: [] });
    const o = await newDineIn(c, owner, { tableId: t.id, guests: 3 });
    expect(await tableStatus(await apiAs('receptionist'), t.id)).toMatchObject({ status: 'OCCUPIED', orders: [expect.objectContaining({ orderId: o.id, orderNo: o.orderNo, guests: 3 })] });
  });

  test('P1-DIN-04-T02 TABLE_STATUS_CHANGED and ORDER_CHANGED reach another POS on /topic/pos.orders within 3 s', async ({ apiAs, owner }) => {
    const reception = await apiAs('receptionist');
    const ws = await StompClient.connect(reception.token!, reception.terminal?.terminalId);
    try {
      ws.subscribe('/topic/pos.orders');
      await new Promise((r) => setTimeout(r, 300));
      const t = await createTable(owner);
      const o = await newDineIn(await apiAs('cashier'), owner, { tableId: t.id });
      const tableEv = await ws.waitFor((e) => e.event === 'TABLE_STATUS_CHANGED' && e.data.tableId === t.id, 3_000);
      expect(tableEv.data).toMatchObject({ tableId: t.id, status: 'OCCUPIED', orderId: o.id });
      const orderEv = await ws.waitFor((e) => e.event === 'ORDER_CHANGED' && e.data.orderId === o.id, 3_000);
      expect(orderEv.data).toMatchObject({ orderId: o.id, orderNo: o.orderNo, status: 'OPEN', orderType: 'DINE_IN', tableId: t.id });
      expect(tableEv.id).toEqual(expect.any(String));
    } finally {
      ws.close();
    }
  });

  test('P1-DIN-04-T03 a kitchen user SUBSCRIBE to /topic/pos.orders is refused with an ERROR frame and nothing is delivered (ORDER_VIEW, Q50)', async ({ apiAs, owner }) => {
    const k = await apiAs('kitchen');
    const ws = await StompClient.connect(k.token!, k.terminal?.terminalId);
    try {
      ws.subscribe('/topic/pos.orders');
      await ws.waitForError(3_000);
      expect(ws.error).toBeTruthy();
      await newDineIn(await apiAs('cashier'), owner);
      expect(ws.messages.filter((m) => m.envelope.event === 'ORDER_CHANGED')).toEqual([]);
    } finally {
      ws.close();
    }
  });

  test('P1-DIN-04-T06 a cashier SUBSCRIBE to /topic/pos.orders is accepted (no ERROR frame)', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const ws = await StompClient.connect(c.token!, c.terminal?.terminalId);
    try {
      ws.subscribe('/topic/pos.orders');
      await new Promise((r) => setTimeout(r, 500));
      expect(ws.error).toBeNull();
    } finally {
      ws.close();
    }
  });

  test('P1-DIN-04-T04 the table becomes FREE again when its order is merged away or moved', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const [t1, t2, t3] = [await createTable(owner), await createTable(owner), await createTable(owner)];
    const a = await newDineIn(c, owner, { tableId: t1.id });
    const b = await newDineIn(c, owner, { tableId: t2.id });
    await json(await action(c, EPO.merge(a.id), a, { targetOrderId: b.id, targetVersion: b.version }));
    expect((await tableStatus(c, t1.id))?.status).toBe('FREE');
    const b2 = await getOrder(c, b.id);
    await json(await action(c, EPO.move(b2.id), b2, { tableId: t3.id }));
    expect((await tableStatus(c, t2.id))?.status).toBe('FREE');
    expect((await tableStatus(c, t3.id))?.status).toBe('OCCUPIED');
  });

  test('P1-DIN-04-T05 BILL_PRINTED table colour', async () => {
    test.fixme(true, 'Bills are M1.4');
  });
});

test.describe('P1-DIN-05 move, merge, split', { tag: '@api' }, () => {
  test('P1-DIN-05-T01 move to a FREE table: lines, totals and KOTs unchanged; audited with before/after', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner);
    const t2 = await createTable(owner);
    const s = await send(c, await addLine(c, await newDineIn(c, owner), { menuItemId: item.id }));
    const moved = await json<Order>(await action(c, EPO.move(s.id), s, { tableId: t2.id }));
    expect(moved.dineIn?.tableId).toBe(t2.id);
    expect(moved.total).toBe(s.total);
    expect(moved.kots).toEqual(s.kots);
    expect(moved.orderNo).toBe(s.orderNo);
    const rows = (await auditSearch(owner, { entityId: s.id, size: 50 })).items;
    const row = rows.find((r) => JSON.stringify(r.after ?? {}).includes(t2.id) || JSON.stringify(r.after ?? {}).includes(t2.number));
    expect(row, JSON.stringify(rows.map((r) => r.action))).toBeDefined();
    expect(row!.before).toBeDefined();
  });

  test('P1-DIN-05-T02 move to an OCCUPIED table is 409 TABLE_OCCUPIED', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const a = await newDineIn(c, owner);
    const b = await newDineIn(c, owner);
    await expectProblem(await action(c, EPO.move(a.id), a, { tableId: b.dineIn!.tableId }), 409, 'TABLE_OCCUPIED');
  });

  test('P1-DIN-05-T03 merge: every line moves to the target, totals add up, the source is MERGED with mergedIntoOrderId and keeps its KOTs', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const [x, y] = [await createItem(owner, { localPrice: '300.00' }), await createItem(owner, { localPrice: '450.00' })];
    const src = await send(c, await addLine(c, await addLine(c, await newDineIn(c, owner), { menuItemId: x.id }), { menuItemId: y.id, qty: 2 }));
    const srcPending = await addLine(c, src, { menuItemId: x.id });
    const tgt = await send(c, await addLine(c, await newDineIn(c, owner), { menuItemId: y.id }));
    const before = cents(srcPending.subtotal) + cents(tgt.subtotal);
    const merged = await json<Order>(await action(c, EPO.merge(src.id), srcPending, { targetOrderId: tgt.id, targetVersion: tgt.version }));
    expect(merged.id).toBe(tgt.id);
    expect(cents(merged.subtotal)).toBe(before);
    expect(merged.lines.filter((l) => l.status !== 'CANCELLED')).toHaveLength(4);
    expect(merged.lines.filter((l) => l.status === 'PENDING')).toHaveLength(1); // the source's unsent line stays unsent
    expectTotalsConsistent(merged);
    expect(merged.kots).toEqual(tgt.kots); // KOTs are not moved
    const after = await getOrder(c, src.id);
    expect(after).toMatchObject({ status: 'MERGED', mergedIntoOrderId: tgt.id });
    expect(after.kots).toEqual(src.kots);
    const rows = (await auditSearch(owner, { entityId: src.id, size: 50 })).items.concat((await auditSearch(owner, { entityId: tgt.id, size: 50 })).items);
    expect(rows.some((r) => JSON.stringify(r).includes('MERGED')), JSON.stringify(rows.map((r) => r.action))).toBe(true);
  });

  test('P1-DIN-05-T04 merge with a different price list is 409 PRICE_LIST_MISMATCH', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const a = await newDineIn(c, owner);
    const b = await newDineIn(c, owner, { priceList: 'FOREIGN' });
    await expectProblem(await action(c, EPO.merge(a.id), a, { targetOrderId: b.id, targetVersion: b.version }), 409, 'PRICE_LIST_MISMATCH');
  });

  test('P1-DIN-05-T11 merging CREDIT orders of different customers is 409 ILLEGAL_STATUS_TRANSITION; of the same customer it works (Q49)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { newCredit } = await import('../utils/orders-api');
    const a = await newCredit(c, owner, 'DINE_IN');
    const other = await newCredit(c, owner, 'DINE_IN');
    await expectProblem(await action(c, EPO.merge(a.id), a, { targetOrderId: other.id, targetVersion: other.version }), 409, 'ILLEGAL_STATUS_TRANSITION');
    const same = await newCredit(c, owner, 'DINE_IN', { customerId: a.customer!.id });
    const merged = await json<Order>(await action(c, EPO.merge(a.id), a, { targetOrderId: same.id, targetVersion: same.version }));
    expect(merged.id).toBe(same.id);
  });

  test('P1-DIN-05-T05 merge into itself, into a takeaway, or with a stale target version is refused (409)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const a = await newDineIn(c, owner);
    const b = await newDineIn(c, owner);
    await expectFieldError(await action(c, EPO.merge(a.id), a, { targetOrderId: a.id, targetVersion: a.version }), 'targetOrderId'); // 422: "Choose another order to merge into"
    const tk = await json<Order>(await createOrderRaw(c, { orderType: 'TAKEAWAY', takeaway: { takeawayName: 'x' } }), 201);
    await expectProblem(await action(c, EPO.merge(a.id), a, { targetOrderId: tk.id, targetVersion: tk.version }), 409);
    await expectProblem(await action(c, EPO.merge(a.id), a, { targetOrderId: b.id, targetVersion: b.version + 5 }), 409, 'VERSION_CONFLICT');
  });

  test('P1-DIN-05-T06 split onto the SAME table: a second open order on it; sum of totals is unchanged; KOT history stays with the source', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const [x, y] = [await createItem(owner, { localPrice: '300.00' }), await createItem(owner, { localPrice: '450.00' })];
    const s = await send(c, await addLine(c, await addLine(c, await newDineIn(c, owner), { menuItemId: x.id }), { menuItemId: y.id }));
    const withPending = await addLine(c, s, { menuItemId: x.id });
    const move = [withPending.lines[1].id, withPending.lines[2].id]; // one SENT and one PENDING line (Q-M12-5)
    const r = await json<Schemas['SplitOrderResult']>(
      await c.post(EPO.split(s.id), { body: { lineIds: move, tableId: s.dineIn!.tableId, guests: 1, version: withPending.version }, idempotencyKey: randomUUID() }),
      201,
    );
    expect(cents(r.source.subtotal) + cents(r.created.subtotal)).toBe(cents(withPending.subtotal));
    expect(cents(r.source.total) + cents(r.created.total)).toBe(cents(withPending.total));
    expectTotalsConsistent(r.source);
    expectTotalsConsistent(r.created);
    expect(r.created).toMatchObject({ orderType: 'DINE_IN', dineIn: expect.objectContaining({ tableId: s.dineIn!.tableId, guests: 1 }) });
    expect(r.created.lines.map((l) => l.status).sort()).toEqual(['PENDING', 'SENT']);
    expect(r.created.kots).toEqual([]);
    expect(r.source.kots).toEqual(s.kots);
    const st = await tableStatus(c, s.dineIn!.tableId);
    expect(st?.orders.map((o) => o.orderId).sort()).toEqual([s.id, r.created.id].sort());
    const rows = (await auditSearch(owner, { entityId: s.id, size: 50 })).items;
    expect(rows.length, 'split audited on the source order').toBeGreaterThan(0);
  });

  test('P1-DIN-05-T07 split onto another FREE table works; onto an OCCUPIED table is 409 TABLE_OCCUPIED', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner);
    const o = await addLine(c, await addLine(c, await newDineIn(c, owner), { menuItemId: item.id }), { menuItemId: item.id });
    const busy = await newDineIn(c, owner);
    await expectProblem(
      await c.post(EPO.split(o.id), { body: { lineIds: [o.lines[1].id], tableId: busy.dineIn!.tableId, guests: 1, version: o.version }, idempotencyKey: randomUUID() }),
      409,
      'TABLE_OCCUPIED',
    );
    const free = await createTable(owner);
    const r = await json<Schemas['SplitOrderResult']>(await c.post(EPO.split(o.id), { body: { lineIds: [o.lines[1].id], tableId: free.id, guests: 2, version: o.version }, idempotencyKey: randomUUID() }), 201);
    expect(r.created.dineIn?.tableId).toBe(free.id);
  });

  test('P1-DIN-05-T08 a split must leave at least one line on the source; unknown or cancelled lines are refused', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner);
    let o = await addLine(c, await addLine(c, await newDineIn(c, owner), { menuItemId: item.id }), { menuItemId: item.id });
    const all = o.lines.map((l) => l.id);
    const r1 = await c.post(EPO.split(o.id), { body: { lineIds: all, tableId: o.dineIn!.tableId, guests: 1, version: o.version }, idempotencyKey: randomUUID() });
    expect([409, 422], await r1.text()).toContain(r1.status());
    o = await json<Order>(await c.delete(EPO.line(o.id, o.lines[1].id), { query: { version: o.version } }));
    const r2 = await c.post(EPO.split(o.id), { body: { lineIds: [o.lines[1].id], tableId: o.dineIn!.tableId, guests: 1, version: o.version }, idempotencyKey: randomUUID() });
    expect([409, 422], await r2.text()).toContain(r2.status());
    const r3 = await c.post(EPO.split(o.id), { body: { lineIds: [randomUUID()], tableId: o.dineIn!.tableId, guests: 1, version: o.version }, idempotencyKey: randomUUID() });
    expect([404, 409, 422], await r3.text()).toContain(r3.status());
  });

  test('P1-DIN-05-T09 split with the same Idempotency-Key twice creates one new order', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner);
    const o = await addLine(c, await addLine(c, await newDineIn(c, owner), { menuItemId: item.id }), { menuItemId: item.id });
    const key = randomUUID();
    const body = { lineIds: [o.lines[1].id], tableId: o.dineIn!.tableId, guests: 1, version: o.version };
    const a = await json<Schemas['SplitOrderResult']>(await c.post(EPO.split(o.id), { body, idempotencyKey: key }), 201);
    const b = await json<Schemas['SplitOrderResult']>(await c.post(EPO.split(o.id), { body, idempotencyKey: key }), 201);
    expect(b.created.id).toBe(a.created.id);
    expect((await tableStatus(c, o.dineIn!.tableId))?.orders).toHaveLength(2);
  });

  test('P1-DIN-05-T10 table operations need ORDER_TABLE_OPS: kitchen gets 403 (permission matrix covers every role)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const o = await newDineIn(c, owner);
    const k = await apiAs('kitchen');
    await expectProblem(await action(k, EPO.move(o.id), o, { tableId: (await createTable(owner)).id }), 403);
  });
});


/**
 * M1.3 kitchen API (Annex A §6, phase-1-requirements P1-KOT-01..03, P1-KDS-01..08, P1-ORD-09 kitchen-driven statuses).
 * Contract 0.5.0 paths/kitchen.yaml; decisions docs/requirements/m1.3-scope.md §3 (cited as §3.n).
 * Orders are sent by the seeded cashier on the Cashier POS; kitchen screens are the seeded kitchen1..3 users on the
 * KITCHEN_1..3 terminals (one station each). Time-window rules that need the server clock (heartbeat offline, undo
 * expiry with the test clock) are in serial.spec.ts.
 */
import { test, expect } from '../fixtures/test';
import { type Schemas, expectProblem } from '../utils/api-client';
import { auditSearch, json } from '../utils/admin-api';
import { createItem, stationByNumber } from '../utils/menu-api';
import { EPO, type Order, action, addLine, createRider, getOrder, newDelivery, newDineIn, send } from '../utils/orders-api';
import { EPK, type KitchenKot, getKot, kitchenClient, openKots, sentOrderAt, step, stepAll } from '../utils/kitchen-api';
import { StompClient } from '../utils/stomp';

test.describe('P1-KOT-01 / P1-KOT-02 ticket content', { tag: '@api' }, () => {
  test('P1-KOT-01-T10 three stations: each kitchen screen lists only its own KOT with only its own items', async ({ apiAs, owner, api, terminal }) => {
    const { order, kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1, 2, 3]);
    for (const n of [1, 2, 3] as const) {
      const k = await kitchenClient(api, terminal, n);
      const mine = (await openKots(k)).filter((x) => x.orderId === order.id);
      expect(mine.map((x) => x.id), `station ${n}`).toEqual([kotByStation.get(n)!.id]);
      expect(mine[0].lines).toHaveLength(1);
      expect(mine[0].lines[0].note).toBe(`note ${n}`);
    }
  });

  test('P1-KOT-02-T10 a KOT carries KOT no, order no, type, table, ordering point, time, items with qty, modifiers and notes', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const { order, kotByStation } = await sentOrderAt(c, owner, [1]);
    const k = await getKot(await kitchenClient(api, terminal, 1), kotByStation.get(1)!.id);
    expect(k).toMatchObject({
      kotNo: kotByStation.get(1)!.kotNo,
      orderId: order.id,
      orderNo: order.orderNo,
      orderType: 'DINE_IN',
      status: 'NEW',
      resent: false,
      tableNumber: order.dineIn!.tableNumber,
      orderingPointName: 'Cashier',
      otherKitchens: false,
    });
    expect(Date.parse(k.sentAt)).toBeGreaterThan(Date.now() - 5 * 60_000);
    expect(k.lines[0]).toMatchObject({ qty: 1, note: 'note 1', cancelled: false });
    expect(k.targetPrepMinutes).toBeGreaterThanOrEqual(1);
  });

  test('P1-KOT-02-T11 "other kitchens have the rest" is computed when read: true once the order has a KOT at another station, with the station names', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const { order, kotByStation } = await sentOrderAt(c, owner, [1]);
    const k1 = await kitchenClient(api, terminal, 1);
    expect((await getKot(k1, kotByStation.get(1)!.id)).otherKitchens).toBe(false);
    const st2 = await stationByNumber(owner, 2);
    const more = await addLine(c, await getOrder(c, order.id), { menuItemId: (await createItem(owner, { stationId: st2.id })).id });
    await send(c, more);
    const again = await getKot(k1, kotByStation.get(1)!.id);
    expect(again.otherKitchens).toBe(true);
    expect(again.otherKitchenNames).toContain(st2.name);
  });

  test('P1-KOT-02-T12 a takeaway / delivery KOT carries the customer name (delivery: customer record)', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const { order, kotByStation } = await sentOrderAt(c, owner, [1], (cc, o) => newDelivery(cc, o));
    const k = await getKot(await kitchenClient(api, terminal, 1), kotByStation.get(1)!.id);
    expect(k).toMatchObject({ orderType: 'DELIVERY', customerName: order.customer!.name });
  });
});

test.describe('P1-KOT-03 / P1-KDS-01 push to the station screen', { tag: '@api' }, () => {
  test('P1-KOT-03-T10 KOT_CREATED reaches /topic/kitchen.{station} within 3 s of send; the other stations get nothing', async ({ apiAs, owner, api, terminal }) => {
    const st1 = await stationByNumber(owner, 1);
    const st2 = await stationByNumber(owner, 2);
    const k1 = await kitchenClient(api, terminal, 1);
    const k2 = await kitchenClient(api, terminal, 2);
    const ws1 = await StompClient.connect(k1.token!, k1.terminal?.terminalId);
    const ws2 = await StompClient.connect(k2.token!, k2.terminal?.terminalId);
    try {
      ws1.subscribe(`/topic/kitchen.${st1.id}`);
      ws2.subscribe(`/topic/kitchen.${st2.id}`);
      await new Promise((r) => setTimeout(r, 300));
      const t0 = Date.now();
      const { order } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
      const ev = await ws1.waitFor((e) => e.event === 'KOT_CREATED' && e.data.orderId === order.id, 3_000);
      expect(Date.now() - t0).toBeLessThan(3_000 + 1_500); // includes the order setup calls; the event itself must arrive within 3 s
      expect(ev.data).toMatchObject({ orderId: order.id, orderNo: order.orderNo, stationId: st1.id, status: 'NEW', resent: false });
      await new Promise((r) => setTimeout(r, 500));
      expect(ws2.messages.filter((m) => m.envelope.data.orderId === order.id)).toEqual([]);
    } finally {
      ws1.close();
      ws2.close();
    }
  });

  test('P1-KDS-01-T10 open KOTs are listed oldest first; HANDED_OVER leaves the list; status narrows it', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const a = await sentOrderAt(c, owner, [1]);
    const b = await sentOrderAt(c, owner, [1]);
    const k1 = await kitchenClient(api, terminal, 1);
    const list = await openKots(k1);
    const ia = list.findIndex((x) => x.id === a.kotByStation.get(1)!.id);
    const ib = list.findIndex((x) => x.id === b.kotByStation.get(1)!.id);
    expect(ia).toBeGreaterThanOrEqual(0);
    expect(ib).toBeGreaterThan(ia);
    for (let i = 1; i < list.length; i++) expect(Date.parse(list[i].sentAt)).toBeGreaterThanOrEqual(Date.parse(list[i - 1].sentAt));
    await stepAll(k1, a.kotByStation.get(1)!.id, ['PREPARING']);
    const preparing = await json<KitchenKot[]>(await k1.get(EPK.kots, { query: { status: 'PREPARING' } }));
    expect(preparing.every((x) => x.status === 'PREPARING')).toBe(true);
    expect(preparing.map((x) => x.id)).toContain(a.kotByStation.get(1)!.id);
    await stepAll(k1, a.kotByStation.get(1)!.id, ['READY', 'HANDED_OVER']);
    expect((await openKots(k1)).map((x) => x.id)).not.toContain(a.kotByStation.get(1)!.id);
  });

  test('P1-KDS-07-T10 tickets sent while a screen was away are in the list it reloads (REST is the truth)', async ({ apiAs, owner, api, terminal }) => {
    const { kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [2]);
    const k2 = await kitchenClient(api, terminal, 2); // a fresh session = a screen that reconnects
    expect((await openKots(k2)).map((x) => x.id)).toContain(kotByStation.get(2)!.id);
  });
});

test.describe('P1-KDS-02 tap to move a ticket, undo', { tag: '@api' }, () => {
  test('P1-KDS-02-T10 NEW -> PREPARING -> READY -> HANDED_OVER one step per tap, each step timed', async ({ apiAs, owner, api, terminal }) => {
    const { kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
    const k1 = await kitchenClient(api, terminal, 1);
    const id = kotByStation.get(1)!.id;
    const p = await json<KitchenKot>(await step(k1, id, 'PREPARING'));
    expect(p).toMatchObject({ status: 'PREPARING', preparingAt: expect.any(String) });
    const r = await json<KitchenKot>(await step(k1, id, 'READY'));
    expect(r).toMatchObject({ status: 'READY', readyAt: expect.any(String) });
    const h = await json<KitchenKot>(await step(k1, id, 'HANDED_OVER'));
    expect(h).toMatchObject({ status: 'HANDED_OVER', handedOverAt: expect.any(String) });
  });

  test('P1-KDS-02-T11 a jump (NEW -> READY, NEW -> HANDED_OVER) is 409 ILLEGAL_STATUS_TRANSITION; HANDED_OVER is final', async ({ apiAs, owner, api, terminal }) => {
    const { kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
    const k1 = await kitchenClient(api, terminal, 1);
    const id = kotByStation.get(1)!.id;
    await expectProblem(await step(k1, id, 'READY'), 409, 'ILLEGAL_STATUS_TRANSITION');
    await expectProblem(await step(k1, id, 'HANDED_OVER'), 409, 'ILLEGAL_STATUS_TRANSITION');
    await stepAll(k1, id, ['PREPARING', 'READY', 'HANDED_OVER']);
    await expectProblem(await step(k1, id, 'PREPARING'), 409, 'ILLEGAL_STATUS_TRANSITION');
  });

  test('P1-KDS-02-T12 a double tap (the status the KOT already has) returns it unchanged with 200', async ({ apiAs, owner, api, terminal }) => {
    const { kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
    const k1 = await kitchenClient(api, terminal, 1);
    const id = kotByStation.get(1)!.id;
    const a = await json<KitchenKot>(await step(k1, id, 'PREPARING'));
    const b = await json<KitchenKot>(await step(k1, id, 'PREPARING'));
    expect(b).toMatchObject({ status: 'PREPARING', version: a.version, preparingAt: a.preparingAt });
  });

  test('P1-KDS-02-T13 undo within 10 s puts the KOT back one step (undoUntil shown while possible); a NEW KOT has nothing to undo', async ({ apiAs, owner, api, terminal }) => {
    const { kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
    const k1 = await kitchenClient(api, terminal, 1);
    const id = kotByStation.get(1)!.id;
    await expectProblem(await k1.post(EPK.kotUndo(id)), 409, 'ILLEGAL_STATUS_TRANSITION');
    const p = await json<KitchenKot>(await step(k1, id, 'PREPARING'));
    expect(Date.parse(p.undoUntil!) - Date.parse(p.preparingAt!)).toBeLessThanOrEqual(10_500);
    const back = await json<KitchenKot>(await k1.post(EPK.kotUndo(id)));
    expect(back.status).toBe('NEW');
  });

  test('P1-KDS-02-T14 undo after 10 s is 409 UNDO_EXPIRED (real time)', async ({ apiAs, owner, api, terminal }) => {
    test.setTimeout(60_000);
    const { kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
    const k1 = await kitchenClient(api, terminal, 1);
    const id = kotByStation.get(1)!.id;
    await step(k1, id, 'PREPARING');
    await new Promise((r) => setTimeout(r, 11_000));
    await expectProblem(await k1.post(EPK.kotUndo(id)), 409, 'UNDO_EXPIRED');
    expect((await getKot(k1, id)).undoUntil).toBeUndefined();
  });

  test('P1-KDS-02-T15 handed-over KOTs of the last 2 hours are listed newest first (read only)', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const a = await sentOrderAt(c, owner, [3]);
    const b = await sentOrderAt(c, owner, [3]);
    const k3 = await kitchenClient(api, terminal, 3);
    await stepAll(k3, a.kotByStation.get(3)!.id, ['PREPARING', 'READY', 'HANDED_OVER']);
    await stepAll(k3, b.kotByStation.get(3)!.id, ['PREPARING', 'READY', 'HANDED_OVER']);
    const done = await json<KitchenKot[]>(await k3.get(EPK.doneKots));
    const ids = done.map((x) => x.id);
    expect(ids.indexOf(b.kotByStation.get(3)!.id)).toBeLessThan(ids.indexOf(a.kotByStation.get(3)!.id));
    expect(done.every((x) => x.status === 'HANDED_OVER')).toBe(true);
  });
});

test.describe('P1-KDS-03 / P1-ORD-09 order status from the kitchen', { tag: '@api' }, () => {
  test('P1-KDS-03-T10 ORDER_READY fires only after the LAST station is READY, once; kitchenReady follows', async ({ apiAs, owner, api, terminal }) => {
    const cashier = await apiAs('cashier');
    const ws = await StompClient.connect(cashier.token!, cashier.terminal?.terminalId);
    try {
      ws.subscribe('/topic/pos.orders');
      await new Promise((r) => setTimeout(r, 300));
      const { order, kotByStation } = await sentOrderAt(cashier, owner, [1, 2]);
      const k1 = await kitchenClient(api, terminal, 1);
      const k2 = await kitchenClient(api, terminal, 2);
      await stepAll(k1, kotByStation.get(1)!.id, ['PREPARING', 'READY']);
      await stepAll(k2, kotByStation.get(2)!.id, ['PREPARING']);
      await new Promise((r) => setTimeout(r, 1_000));
      expect(ws.messages.filter((m) => m.envelope.event === 'ORDER_READY' && m.envelope.data.orderId === order.id), 'not before the last station').toEqual([]);
      expect((await getOrder(cashier, order.id)).kitchenReady).toBe(false);
      await stepAll(k2, kotByStation.get(2)!.id, ['READY']);
      const ev = await ws.waitFor((e) => e.event === 'ORDER_READY' && e.data.orderId === order.id, 3_000);
      expect(ev.data).toMatchObject({ orderId: order.id, orderNo: order.orderNo, orderType: 'DINE_IN', tableNumber: order.dineIn!.tableNumber });
      expect((await getOrder(cashier, order.id)).kitchenReady).toBe(true);
      await new Promise((r) => setTimeout(r, 800));
      expect(ws.messages.filter((m) => m.envelope.event === 'ORDER_READY' && m.envelope.data.orderId === order.id)).toHaveLength(1);
      expect(ws.messages.some((m) => m.envelope.event === 'KOT_STATUS_CHANGED' && m.envelope.data.orderId === order.id)).toBe(true);
    } finally {
      ws.close();
    }
  });

  test('P1-KDS-03-T11 listOrders kitchenReady=true lists the ready order (the POS "Ready" list), not the others', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const ready = await sentOrderAt(c, owner, [1]);
    const cooking = await sentOrderAt(c, owner, [1]);
    const k1 = await kitchenClient(api, terminal, 1);
    await stepAll(k1, ready.kotByStation.get(1)!.id, ['PREPARING', 'READY']);
    await stepAll(k1, cooking.kotByStation.get(1)!.id, ['PREPARING']);
    const page = await json<Schemas['OrderSummaryPage']>(await c.get(EPO.orders, { query: { kitchenReady: true, size: 200 } }));
    const ids = page.items.map((x) => x.id);
    expect(ids).toContain(ready.order.id);
    expect(ids).not.toContain(cooking.order.id);
    expect(page.items.every((x) => x.kitchenReady)).toBe(true);
  });

  test('P1-ORD-09-T10 dine-in: stays SENT_TO_KITCHEN while cooking; all KOTs HANDED_OVER -> SERVED automatically', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const { order, kotByStation } = await sentOrderAt(c, owner, [1, 2]);
    const k1 = await kitchenClient(api, terminal, 1);
    const k2 = await kitchenClient(api, terminal, 2);
    await stepAll(k1, kotByStation.get(1)!.id, ['PREPARING', 'READY', 'HANDED_OVER']);
    await stepAll(k2, kotByStation.get(2)!.id, ['PREPARING', 'READY']);
    expect((await getOrder(c, order.id)).status).toBe('SENT_TO_KITCHEN');
    await stepAll(k2, kotByStation.get(2)!.id, ['HANDED_OVER']);
    expect((await getOrder(c, order.id)).status).toBe('SERVED');
  });

  test('P1-ORD-09-T11 delivery: first KOT PREPARING -> order PREPARING; all READY -> READY; rider -> ASSIGNED -> PICKED_UP -> DELIVERED (un-deferred from M1.2)', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const { order, kotByStation } = await sentOrderAt(c, owner, [1, 2], (cc, o) => newDelivery(cc, o));
    const k1 = await kitchenClient(api, terminal, 1);
    const k2 = await kitchenClient(api, terminal, 2);
    await stepAll(k1, kotByStation.get(1)!.id, ['PREPARING']);
    expect((await getOrder(c, order.id)).status).toBe('PREPARING');
    await stepAll(k1, kotByStation.get(1)!.id, ['READY']);
    expect((await getOrder(c, order.id)).status).toBe('PREPARING');
    await stepAll(k2, kotByStation.get(2)!.id, ['PREPARING', 'READY']);
    let o = await getOrder(c, order.id);
    expect(o.status).toBe('READY');
    o = await json<Order>(await action(c, EPO.rider(o.id), o, { riderId: (await createRider(owner)).id }));
    expect(o.status).toBe('ASSIGNED');
    o = await json<Order>(await action(c, EPO.pickedUp(o.id), o));
    expect(o.status).toBe('PICKED_UP');
    o = await json<Order>(await action(c, EPO.delivered(o.id), o));
    expect(o.status).toBe('DELIVERED');
  });

  test('P1-ORD-09-T12 a rider chosen while cooking: the order becomes ASSIGNED when the food is READY (§3.7)', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const { order, kotByStation } = await sentOrderAt(c, owner, [1], (cc, o) => newDelivery(cc, o));
    await json(await action(c, EPO.rider(order.id), await getOrder(c, order.id), { riderId: (await createRider(owner)).id }));
    await stepAll(await kitchenClient(api, terminal, 1), kotByStation.get(1)!.id, ['PREPARING', 'READY']);
    expect((await getOrder(c, order.id)).status).toBe('ASSIGNED');
  });

  test('P1-ORD-09-T13 undo of the step that made the order READY puts the order back (no longer kitchenReady)', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const { order, kotByStation } = await sentOrderAt(c, owner, [1], (cc, o) => newDelivery(cc, o));
    const k1 = await kitchenClient(api, terminal, 1);
    await stepAll(k1, kotByStation.get(1)!.id, ['PREPARING', 'READY']);
    expect((await getOrder(c, order.id)).status).toBe('READY');
    await json(await k1.post(EPK.kotUndo(kotByStation.get(1)!.id)));
    const o = await getOrder(c, order.id);
    expect(o.status).toBe('PREPARING');
    expect(o.kitchenReady).toBe(false);
  });

  test('P1-ORD-09-T14 a cancelled KOT does not hold an order back from READY', async () => {
    test.fixme(true, 'Cancelling a sent line is M1.4 (P1-CAN-02/03); no API produces a cancelled KOT line yet');
  });

  test('P1-TKW-02-T10 takeaway PREPARING / READY mapping', async () => {
    test.fixme(true, 'A takeaway reaches the kitchen only after payment (M1.4)');
  });
});

test.describe('P1-KDS-04 resend and cancelled lines', { tag: '@api' }, () => {
  test('P1-KDS-04-T10 resend makes a copy KOT (resent, new KOT no, NEW, same lines) on the same station; line statuses unchanged; audited', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const { order, kotByStation } = await sentOrderAt(c, owner, [2]);
    const orig = kotByStation.get(2)!;
    const copy = await json<KitchenKot>(await c.post(EPK.kotResend(orig.id)), 201);
    expect(copy).toMatchObject({ resent: true, status: 'NEW', kitchenStationId: orig.kitchenStationId, orderId: order.id });
    expect(copy.kotNo).not.toBe(orig.kotNo);
    expect(copy.lines.map((l) => l.orderLineId)).toEqual(orig.lines.map((l) => l.orderLineId));
    expect((await getOrder(c, order.id)).lines.map((l) => l.status)).toEqual(order.lines.map((l) => l.status));
    expect((await openKots(await kitchenClient(api, terminal, 2))).find((x) => x.id === copy.id)?.resent).toBe(true);
    const rows = (await auditSearch(owner, { entityId: copy.id, size: 20 })).items; // audited on the new KOT
    expect(rows.find((r) => r.entityType === 'KOT')).toMatchObject({ action: 'CREATE', reason: expect.stringMatching(/resent/i), after: expect.objectContaining({ resentFromKotNo: orig.kotNo }) });
  });

  test('P1-KDS-04-T11 resend of a KOT of a MERGED order is 409 ILLEGAL_STATUS_TRANSITION; a kitchen user cannot resend (ORDER_CREATE)', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const { order, kotByStation } = await sentOrderAt(c, owner, [1]);
    await expectProblem(await (await kitchenClient(api, terminal, 1)).post(EPK.kotResend(kotByStation.get(1)!.id)), 403);
    const target = await newDineIn(c, owner);
    await json(await action(c, EPO.merge(order.id), await getOrder(c, order.id), { targetOrderId: target.id, targetVersion: target.version }));
    await expectProblem(await c.post(EPK.kotResend(kotByStation.get(1)!.id)), 409, 'ILLEGAL_STATUS_TRANSITION');
  });

  test('P1-KDS-04-T12 a cancelled line is shown struck through (cancelled=true) and KOT_LINE_CANCELLED is sent', async () => {
    test.fixme(true, 'Lines are cancelled after send only from M1.4 (P1-CAN-02/03)');
  });
});

test.describe('P1-KDS-05 / P1-KDS-08 waiting and preparation time', { tag: '@api' }, () => {
  test('P1-KDS-05-T10 each KOT carries its station\'s target preparation time (the screen highlights older tickets)', async ({ apiAs, owner, api, terminal }) => {
    const { kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
    const st = await stationByNumber(owner, 1);
    const k = await getKot(await kitchenClient(api, terminal, 1), kotByStation.get(1)!.id);
    expect(k.targetPrepMinutes).toBe(st.targetPrepMinutes);
  });

  test('P1-KDS-08-T10 prepSeconds = readyAt - sentAt once READY; absent before', async ({ apiAs, owner, api, terminal }) => {
    const { kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
    const k1 = await kitchenClient(api, terminal, 1);
    const p = await json<KitchenKot>(await step(k1, kotByStation.get(1)!.id, 'PREPARING'));
    expect(p.prepSeconds).toBeUndefined();
    const r = await json<KitchenKot>(await step(k1, kotByStation.get(1)!.id, 'READY'));
    const exact = (Date.parse(r.readyAt!) - Date.parse(r.sentAt)) / 1000;
    expect(r.prepSeconds).toBeGreaterThanOrEqual(Math.floor(exact)); // whole seconds, rounding not specified
    expect(r.prepSeconds).toBeLessThanOrEqual(Math.ceil(exact));
  });
});

test.describe('P1-KDS station isolation (§3.2) and roles', { tag: '@api' }, () => {
  test('P1-KDS-01-T11 Kitchen 1 cannot read, list or step a Kitchen 2 ticket (403)', async ({ apiAs, owner, api, terminal }) => {
    const { kotByStation, stationIds } = await sentOrderAt(await apiAs('cashier'), owner, [2]);
    const k1 = await kitchenClient(api, terminal, 1);
    await expectProblem(await k1.get(EPK.kots, { query: { stationId: stationIds.get(2)! } }), 403);
    await expectProblem(await k1.get(EPK.doneKots, { query: { stationId: stationIds.get(2)! } }), 403);
    await expectProblem(await k1.get(EPK.kot(kotByStation.get(2)!.id)), 403);
    await expectProblem(await step(k1, kotByStation.get(2)!.id, 'PREPARING'), 403);
    expect((await getKot(await kitchenClient(api, terminal, 2), kotByStation.get(2)!.id)).status).toBe('NEW');
  });

  test('P1-KDS-01-T12 Kitchen 1 SUBSCRIBE to /topic/kitchen.{station 2} is refused with an ERROR frame', async ({ api, terminal, owner }) => {
    const st2 = await stationByNumber(owner, 2);
    const k1 = await kitchenClient(api, terminal, 1);
    const ws = await StompClient.connect(k1.token!, k1.terminal?.terminalId);
    try {
      ws.subscribe(`/topic/kitchen.${st2.id}`);
      await ws.waitForError(3_000);
    } finally {
      ws.close();
    }
  });

  test('P1-KDS-01-T13 the cashier (KDS_VIEW_ALL, read only) can list any station and subscribe to it, but cannot step a KOT (403)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const { kotByStation, stationIds } = await sentOrderAt(c, owner, [3]);
    expect((await openKots(c, stationIds.get(3)!)).map((x) => x.id)).toContain(kotByStation.get(3)!.id);
    await expectProblem(await step(c, kotByStation.get(3)!.id, 'PREPARING'), 403);
    const ws = await StompClient.connect(c.token!, c.terminal?.terminalId);
    try {
      ws.subscribe(`/topic/kitchen.${stationIds.get(3)!}`);
      await new Promise((r) => setTimeout(r, 500));
      expect(ws.error).toBeNull();
    } finally {
      ws.close();
    }
  });

  test('P1-KDS-01-T14 Reception (no KDS permission) cannot list or step KOTs (403)', async ({ apiAs, owner }) => {
    const r = await apiAs('receptionist');
    const { kotByStation, stationIds } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
    await expectProblem(await r.get(EPK.kots, { query: { stationId: stationIds.get(1)! } }), 403);
    await expectProblem(await step(r, kotByStation.get(1)!.id, 'PREPARING'), 403);
  });

  test('P1-KDS-01-T15 the manager / owner on a POS or admin terminal reads every station but cannot step or undo (403): stepping needs the Kitchen terminal of that station (Q53)', async ({ apiAs, owner, api, terminal }) => {
    const { kotByStation, stationIds } = await sentOrderAt(await apiAs('cashier'), owner, [2]);
    const id = kotByStation.get(2)!.id;
    for (const c of [await apiAs('manager'), owner]) {
      expect((await openKots(c, stationIds.get(2)!)).map((x) => x.id)).toContain(id);
      await expectProblem(await step(c, id, 'PREPARING'), 403);
    }
    await stepAll(await kitchenClient(api, terminal, 2), id, ['PREPARING']);
    await expectProblem(await (await apiAs('manager')).post(EPK.kotUndo(id)), 403);
  });

  test('P1-KDS-01-T16 listKots without stationId: own station on a Kitchen terminal; every station for a POS user with KDS_VIEW_ALL (Q54)', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const one = await sentOrderAt(c, owner, [1]);
    const two = await sentOrderAt(c, owner, [2]);
    const k1 = (await openKots(await kitchenClient(api, terminal, 1))).map((x) => x.id);
    expect(k1).toContain(one.kotByStation.get(1)!.id);
    expect(k1).not.toContain(two.kotByStation.get(2)!.id);
    const all = (await openKots(c)).map((x) => x.id);
    expect(all).toEqual(expect.arrayContaining([one.kotByStation.get(1)!.id, two.kotByStation.get(2)!.id]));
  });
});

test.describe('P1-KDS-06 heartbeat and station status (no clock needed)', { tag: '@api' }, () => {
  test('P1-KDS-06-T10 a heartbeat from a kitchen screen names its station and the 10 s / 30 s timings; the station is ONLINE', async ({ apiAs, api, terminal, owner }) => {
    const st1 = await stationByNumber(owner, 1);
    const hb = await json<Schemas['KitchenHeartbeat']>(await (await kitchenClient(api, terminal, 1)).post(EPK.heartbeat));
    expect(hb).toMatchObject({ stationId: st1.id, intervalSeconds: 10, offlineAfterSeconds: 30 });
    const statuses = await json<Schemas['StationStatus'][]>(await (await apiAs('cashier')).get(EPK.stationStatus));
    expect(statuses.find((s) => s.stationId === st1.id)).toMatchObject({ stationNumber: 1, connection: 'ONLINE', active: true });
    expect(statuses.map((s) => s.stationNumber)).toEqual([...statuses.map((s) => s.stationNumber)].sort((a, b) => a - b));
  });

  test('P1-KDS-06-T11 a heartbeat from a non-kitchen terminal is 403 (station comes from the terminal)', async ({ apiAs }) => {
    await expectProblem(await (await apiAs('manager')).post(EPK.heartbeat), 403);
  });
});


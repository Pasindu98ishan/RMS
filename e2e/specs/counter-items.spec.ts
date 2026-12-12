/**
 * CR-3 counter items (m1.3-scope §9, client decision #11, contract 0.6.0): an item with \`counterItem: true\` has no
 * kitchen station, makes no KOT, never holds back "Order ready"; the cashier hands it over. P1-MENU-07 now reads
 * "every KITCHEN item maps to exactly one station". Dine-in orders with only counter items are SERVED on send.
 */
import { test, expect } from '../fixtures/test';
import { type Schemas, expectProblem } from '../utils/api-client';
import { json } from '../utils/admin-api';
import { EPM, createCategory, createItem, expectFieldError, stationByNumber } from '../utils/menu-api';
import { EPO, type Order, action, addLine, addLineRaw, createRider, getOrder, newDelivery, newDineIn, send } from '../utils/orders-api';
import { kitchenClient, stepAll } from '../utils/kitchen-api';
import { StompClient } from '../utils/stomp';

test.describe('P1-MENU-07 counter items in the menu', { tag: '@api' }, () => {
  test('P1-MENU-07-T30 a counter item is saved without a station; a kitchen item still needs exactly one', async ({ owner }) => {
    const item = await createItem(owner, { counterItem: true });
    expect(item.counterItem).toBe(true);
    expect(item.stationId).toBeUndefined();
    const cat = await createCategory(owner);
    await expectFieldError(await owner.post(EPM.items, { body: { code: `QAK${Date.now() % 1e6}`, name: 'No station', categoryId: cat.id, localPrice: '100.00' } }), 'stationId');
    expect((await createItem(owner)).counterItem).toBe(false);
  });

  test('P1-MENU-07-T31 a counter item with a station is 422 on stationId', async ({ owner }) => {
    const cat = await createCategory(owner);
    const st = await stationByNumber(owner, 1);
    await expectFieldError(await owner.post(EPM.items, { body: { code: `QAC${Date.now() % 1e6}`, name: 'Water', categoryId: cat.id, localPrice: '100.00', counterItem: true, stationId: st.id } }), 'stationId');
  });

  test('P1-MENU-07-T34 a kitchen item can become a counter item and back (full replacement)', async ({ owner }) => {
    const item = await createItem(owner);
    const body = { code: item.code, name: item.name, categoryId: item.categoryId, localPrice: item.localPrice, foreignPrice: item.foreignPrice, active: true, modifierGroupIds: [], version: item.version };
    const counter = await json<Schemas['MenuItem']>(await owner.put(EPM.item(item.id), { body: { ...body, counterItem: true } }));
    expect(counter).toMatchObject({ counterItem: true });
    expect(counter.stationId).toBeUndefined();
    const st = await stationByNumber(owner, 2);
    const back = await json<Schemas['MenuItem']>(await owner.put(EPM.item(item.id), { body: { ...body, version: counter.version, stationId: st.id } }));
    expect(back).toMatchObject({ counterItem: false, stationId: st.id });
  });

  test('P1-MENU-07-T35 the POS menu marks counter items (counterItem, no station)', async ({ owner, apiAs }) => {
    const item = await createItem(owner, { counterItem: true });
    const menu = await json<Schemas['PosMenu']>(await (await apiAs('cashier')).get(EPM.posMenu));
    const m = menu.categories.flatMap((c) => c.items).find((i) => i.id === item.id);
    expect(m).toMatchObject({ counterItem: true });
    expect(m?.stationId).toBeUndefined();
  });
});

test.describe('P1-KOT-01 / P1-KDS-03 / P1-ORD-09 counter lines on orders', { tag: '@api' }, () => {
  test('P1-KOT-01-T30 send with kitchen and counter lines: a KOT only for the kitchen line; the counter line is SENT with no station and no KOT', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const kitchen = await createItem(owner);
    const water = await createItem(owner, { counterItem: true });
    let o = await addLine(c, await newDineIn(c, owner), { menuItemId: kitchen.id });
    o = await addLine(c, o, { menuItemId: water.id, qty: 2 });
    expect(o.lines[1]).toMatchObject({ counterItem: true, status: 'PENDING' });
    expect(o.lines[1].kitchenStationId).toBeUndefined();
    const s = await send(c, o);
    expect(s.status).toBe('SENT_TO_KITCHEN');
    expect(s.lines.map((l) => l.status)).toEqual(['SENT', 'SENT']);
    expect(s.kots).toHaveLength(1);
    expect(s.kots[0].lines.map((l) => l.orderLineId)).toEqual([s.lines[0].id]);
  });

  test('P1-KDS-03-T30 counter lines do not hold back ORDER_READY or kitchenReady', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    const ws = await StompClient.connect(c.token!, c.terminal?.terminalId);
    try {
      ws.subscribe('/topic/pos.orders');
      await new Promise((r) => setTimeout(r, 300));
      let o = await addLine(c, await newDineIn(c, owner), { menuItemId: (await createItem(owner)).id });
      o = await addLine(c, o, { menuItemId: (await createItem(owner, { counterItem: true })).id });
      const s = await send(c, o);
      await stepAll(await kitchenClient(api, terminal, 1), s.kots[0].id, ['PREPARING', 'READY']);
      await ws.waitFor((e) => e.event === 'ORDER_READY' && e.data.orderId === o.id, 3_000);
      expect((await getOrder(c, o.id)).kitchenReady).toBe(true);
    } finally {
      ws.close();
    }
  });

  test('P1-ORD-09-T30 a dine-in order with only counter items is SERVED on send: no KOT, no ORDER_READY', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const ws = await StompClient.connect(c.token!, c.terminal?.terminalId);
    try {
      ws.subscribe('/topic/pos.orders');
      await new Promise((r) => setTimeout(r, 300));
      const o = await addLine(c, await newDineIn(c, owner), { menuItemId: (await createItem(owner, { counterItem: true })).id });
      const s = await send(c, o);
      expect(s).toMatchObject({ status: 'SERVED', kots: [], kitchenReady: false });
      expect(s.lines[0].status).toBe('SENT');
      await new Promise((r) => setTimeout(r, 800));
      expect(ws.messages.filter((m) => m.envelope.event === 'ORDER_READY' && m.envelope.data.orderId === o.id)).toEqual([]);
    } finally {
      ws.close();
    }
  });

  test('P1-ORD-09-T31 a delivery order with only counter items is READY on send, ASSIGNED when a rider is already set', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const water = await createItem(owner, { counterItem: true });
    const a = await send(c, await addLine(c, await newDelivery(c, owner), { menuItemId: water.id }));
    expect(a).toMatchObject({ status: 'READY', kots: [], kitchenReady: true });
    let b = await addLine(c, await newDelivery(c, owner), { menuItemId: water.id });
    const r = await createRider(owner);
    const assigned = await action(c, EPO.rider(b.id), b, { riderId: r.id });
    if (assigned.status() === 200) {
      b = await json<Order>(assigned);
      expect((await send(c, b)).status).toBe('ASSIGNED');
    } else {
      expect(assigned.status(), 'rider before send: 409 is acceptable (assign from SENT_TO_KITCHEN on)').toBe(409);
    }
  });

  test('P1-ORD-09-T32 sending only counter lines to an order that already has KOTs leaves its status as it is', async ({ apiAs, owner, api, terminal }) => {
    const c = await apiAs('cashier');
    let o = await send(c, await addLine(c, await newDineIn(c, owner), { menuItemId: (await createItem(owner)).id }));
    await stepAll(await kitchenClient(api, terminal, 1), o.kots[0].id, ['PREPARING']);
    o = await addLine(c, await getOrder(c, o.id), { menuItemId: (await createItem(owner, { counterItem: true })).id });
    const s = await send(c, o);
    expect(s.status).toBe('SENT_TO_KITCHEN');
    expect(s.kots).toHaveLength(1);
  });

  test('P1-ORD-05-T30 a custom item can be a counter item; a station on a counter custom item, or neither, is 422 on customItem.kitchenStationId', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const st = await stationByNumber(owner, 1);
    const o = await newDineIn(c, owner);
    const ok = await addLine(c, o, { customItem: { description: 'Extra water jug', unitPrice: '50.00', counterItem: true } });
    expect(ok.lines[0]).toMatchObject({ custom: true, counterItem: true });
    await expectFieldError(await addLineRaw(c, ok, { customItem: { description: 'x', unitPrice: '10.00', counterItem: true, kitchenStationId: st.id } }), 'kitchenStationId');
    await expectFieldError(await addLineRaw(c, ok, { customItem: { description: 'x', unitPrice: '10.00' } }), 'kitchenStationId');
    void expectProblem;
  });
});

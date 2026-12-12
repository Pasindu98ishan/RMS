/**
 * M1.2 takeaway, delivery and credit orders (P1-TKW-01/02, P1-DEL-01/03, P1-CRD-01). Contract 0.4.0;
 * decisions m1.2-scope §3.6 (takeaway send after payment), §3.7 (delivery dispatch), §3.8 (credit service mode).
 * Customer and rider records are in customers-riders.spec.ts.
 */
import { randomUUID } from 'node:crypto';
import { test, expect } from '../fixtures/test';
import { type Schemas, expectProblem } from '../utils/api-client';
import { auditSearch, json } from '../utils/admin-api';
import { EPM, createArea, createItem, createTable, expectFieldError } from '../utils/menu-api';
import {
  EPO,
  type Order,
  action,
  addLine,
  createCustomer,
  createOrder,
  createOrderRaw,
  createRider,
  expectTotalsConsistent,
  getOrder,
  newCredit,
  newDelivery,
  newTakeaway,
  send,
} from '../utils/orders-api';

test.describe('P1-TKW-01 takeaway: automatic token per business day (CR-1, client decision #10, contract 0.6.0)', { tag: '@api' }, () => {
  const tokenNum = (o: Order) => Number(o.takeaway?.tokenNo);

  test('P1-TKW-01-T30 a takeaway needs no name: the server assigns a token; the next takeaway gets the next number', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const a = await newTakeaway(c);
    const b = await newTakeaway(c, { takeawayName: 'Sunil' });
    expect(a.takeaway?.tokenNo).toMatch(/^[1-9]\d*$/);
    expect(b.takeaway).toMatchObject({ takeawayName: 'Sunil', tokenNo: expect.stringMatching(/^[1-9]\d*$/) });
    expect(tokenNum(b)).toBeGreaterThan(tokenNum(a));
    expect(a.takeaway?.takeawayName).toBeUndefined();
  });

  test('P1-TKW-01-T31 a takeaway with an empty takeaway object or none at all is created (no longer 422)', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    expect((await createOrder(c, { orderType: 'TAKEAWAY', takeaway: {} })).takeaway?.tokenNo).toBeTruthy();
    expect((await createOrder(c, { orderType: 'TAKEAWAY' })).takeaway?.tokenNo).toBeTruthy();
  });

  test('P1-TKW-01-T33 a typed tokenNo is ignored: the server token is kept (one source of truth)', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const o = await createOrder(c, { orderType: 'TAKEAWAY', takeaway: { tokenNo: 'TYPED-99' } });
    expect(o.takeaway?.tokenNo).toMatch(/^[1-9]\d*$/);
    const u = await json<Order>(await c.put(EPO.order(o.id), { body: { takeaway: { takeawayName: 'Later name', tokenNo: 'X' }, version: o.version } }));
    expect(u.takeaway).toMatchObject({ takeawayName: 'Later name', tokenNo: o.takeaway!.tokenNo });
  });

  test('P1-TKW-01-T34 the token shows on the open-orders summary', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const o = await newTakeaway(c);
    const page = await json<Schemas['OrderSummaryPage']>(await c.get(EPO.orders, { query: { size: 200 } }));
    expect(page.items.find((x) => x.id === o.id)?.tokenNo).toBe(o.takeaway!.tokenNo);
  });

  test('P1-TKW-01-T38 the token shows on the KOT ("Token n")', async () => {
    test.fixme(true, 'A takeaway (also a credit takeaway) reaches the kitchen only after payment (M1.4); the KOT payload is unit-tested by backend-dev');
  });

  test('P1-TKW-01-T39 updating a takeaway without the name clears it; the token stays', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const o = await newTakeaway(c, { takeawayName: 'Kamala' });
    const u = await json<Order>(await c.put(EPO.order(o.id), { body: { takeaway: {}, version: o.version } }));
    expect(u.takeaway?.takeawayName).toBeUndefined();
    expect(u.takeaway?.tokenNo).toBe(o.takeaway!.tokenNo);
  });

  test('P1-TKW-01-T35 the same Idempotency-Key twice gives the same token (no token used twice, none skipped)', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const key = randomUUID();
    const a = await json<Order>(await createOrderRaw(c, { orderType: 'TAKEAWAY' }, key), 201);
    const b = await json<Order>(await createOrderRaw(c, { orderType: 'TAKEAWAY' }, key), 201);
    expect(b.takeaway?.tokenNo).toBe(a.takeaway?.tokenNo);
    const next = await newTakeaway(c);
    // other workers may take tokens in between, so only the order is checked here; gap-free is P1-TKW-01-T37 (serial)
    expect(tokenNum(next)).toBeGreaterThan(tokenNum(a));
  });

  test('P1-TKW-01-T36 a CREDIT order served TAKEAWAY gets a token; dine-in and delivery orders have none', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    expect((await newCredit(c, owner, 'TAKEAWAY')).takeaway?.tokenNo).toMatch(/^[1-9]\d*$/);
    expect((await createOrder(c, { orderType: 'DINE_IN', dineIn: { tableId: (await createTable(owner)).id, guests: 2 } })).takeaway).toBeUndefined();
    expect((await newDelivery(c, owner)).takeaway).toBeUndefined();
  });

  test('P1-TKW-01-T05 takeaway totals use the TAKEAWAY service-charge rule (seeded 0.00)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner, { localPrice: '400.00' });
    const o = await addLine(c, await newTakeaway(c), { menuItemId: item.id, qty: 2 });
    expect(o).toMatchObject({ serviceChargeRate: '0.00', serviceCharge: '0.00', subtotal: '800.00', total: '800.00' });
  });

  test('P1-TKW-01-T04 the phone is optional: a known customer may be linked to a takeaway', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const cust = await createCustomer(c);
    const o = await createOrder(c, { orderType: 'TAKEAWAY', customerId: cust.id, takeaway: { takeawayName: cust.name } });
    expect(o.customer?.id).toBe(cust.id);
  });
});

test.describe('P1-TKW-02 takeaway is paid before preparation', { tag: '@api' }, () => {
  test('P1-TKW-02-T02 SEND_TO_KITCHEN is never offered on an unpaid takeaway; payment and the automatic send are M1.4', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const o = await addLine(c, await newTakeaway(c), { menuItemId: (await createItem(owner)).id });
    expect(o.allowedActions).not.toContain('SEND_TO_KITCHEN');
  });

  test('P1-TKW-02-T03 pay then send automatically (BILLED -> SENT_TO_KITCHEN)', async () => {
    test.fixme(true, 'Payment is M1.4');
  });
});

test.describe('P1-DEL-01 delivery: name, phone, address, area', { tag: '@api' }, () => {
  test('P1-DEL-01-T01 a delivery order links the customer, stores the address and copies the fee from the area', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const cust = await createCustomer(c, { name: 'Nimali Silva' });
    const area = await createArea(owner, { fee: '350.00' });
    const o = await createOrder(c, { orderType: 'DELIVERY', customerId: cust.id, delivery: { address: '9 Hill Street', deliveryAreaId: area.id } });
    expect(o.customer).toMatchObject({ id: cust.id, name: 'Nimali Silva', phone: cust.phone });
    expect(o.delivery).toMatchObject({ address: '9 Hill Street', deliveryAreaId: area.id, deliveryAreaName: area.name, deliveryFee: '350.00' });
    expect(o.total).toBe('350.00');
    const withItem = await addLine(c, o, { menuItemId: (await createItem(owner, { localPrice: '500.00' })).id });
    expect(withItem.total).toBe('850.00');
    expectTotalsConsistent(withItem);
  });

  for (const [label, mutate, field] of [
    ['no customer', (b: Record<string, unknown>) => delete b.customerId, 'customerId'],
    ['no address', (b: Record<string, unknown>) => delete (b.delivery as Record<string, unknown>).address, 'address'],
    ['no area', (b: Record<string, unknown>) => delete (b.delivery as Record<string, unknown>).deliveryAreaId, 'deliveryAreaId'],
  ] as const) {
    test(`P1-DEL-01-T02 a delivery with ${label} is 422`, async ({ apiAs, owner }) => {
      const c = await apiAs('cashier');
      const body: Record<string, unknown> = { orderType: 'DELIVERY', customerId: (await createCustomer(c)).id, delivery: { address: 'x', deliveryAreaId: (await createArea(owner)).id } };
      mutate(body);
      await expectFieldError(await createOrderRaw(c, body), field);
    });
  }

  test('P1-DEL-01-T03 an inactive delivery area is refused (4xx)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const area = await createArea(owner, { active: false });
    await expectFieldError(await createOrderRaw(c, { orderType: 'DELIVERY', customerId: (await createCustomer(c)).id, delivery: { address: 'x', deliveryAreaId: area.id } }), 'deliveryAreaId'); // Q48
    await expectFieldError(await createOrderRaw(c, { orderType: 'DELIVERY', customerId: (await createCustomer(c)).id, delivery: { address: 'x', deliveryAreaId: randomUUID() } }), 'deliveryAreaId');
  });

  test('P1-DEL-01-T04 changing the area on the order re-copies the fee; a later fee change on the area does not touch the order', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const o = await newDelivery(c, owner, { fee: '200.00' });
    const other = await createArea(owner, { fee: '400.00' });
    const u = await json<Order>(await c.put(EPO.order(o.id), { body: { customerId: o.customer!.id, delivery: { address: o.delivery!.address, deliveryAreaId: other.id }, version: o.version } }));
    expect(u.delivery).toMatchObject({ deliveryAreaId: other.id, deliveryFee: '400.00' });
    const a = await json<Schemas['DeliveryArea']>(await owner.get(EPM.area(other.id)));
    await json(await owner.put(EPM.area(other.id), { body: { name: a.name, fee: '999.00', active: true, version: a.version } }));
    expect((await getOrder(c, o.id)).delivery?.deliveryFee).toBe('400.00');
  });

  test('P1-DEL-01-T05 delivery uses the DELIVERY service-charge rule (seeded 0.00)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const o = await addLine(c, await newDelivery(c, owner), { menuItemId: (await createItem(owner)).id });
    expect(o.serviceChargeRate).toBe('0.00');
  });
});

test.describe('P1-DEL-03 assign rider, picked up, delivered', { tag: '@api' }, () => {
  test('P1-DEL-03-T01 a rider can be assigned while the food cooks (SENT_TO_KITCHEN); status stays until READY (§3.7); reassigning replaces the rider', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const s = await send(c, await addLine(c, await newDelivery(c, owner), { menuItemId: (await createItem(owner)).id }));
    const [r1, r2] = [await createRider(owner), await createRider(owner)];
    const a = await json<Order>(await action(c, EPO.rider(s.id), s, { riderId: r1.id }));
    expect(a.status).toBe('SENT_TO_KITCHEN');
    expect(a.delivery?.rider).toMatchObject({ id: r1.id, name: r1.name, phone: r1.phone });
    const b = await json<Order>(await action(c, EPO.rider(a.id), a, { riderId: r2.id }));
    expect(b.delivery?.rider?.id).toBe(r2.id);
    const rows = (await auditSearch(owner, { entityId: s.id, size: 50 })).items;
    expect(rows.some((r) => JSON.stringify(r).includes(r2.id)), 'rider assignment audited').toBe(true);
  });

  test('P1-DEL-03-T02 an inactive rider cannot be assigned', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const s = await send(c, await addLine(c, await newDelivery(c, owner), { menuItemId: (await createItem(owner)).id }));
    const r = await createRider(owner, { active: false });
    const res = await action(c, EPO.rider(s.id), s, { riderId: r.id });
    expect([409, 422], await res.text()).toContain(res.status());
  });

  test('P1-DEL-03-T03 picked up before the food is READY is 409, even with a rider', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const s = await send(c, await addLine(c, await newDelivery(c, owner), { menuItemId: (await createItem(owner)).id }));
    const a = await json<Order>(await action(c, EPO.rider(s.id), s, { riderId: (await createRider(owner)).id }));
    await expectProblem(await action(c, EPO.pickedUp(a.id), a), 409, 'ILLEGAL_STATUS_TRANSITION');
    await expectProblem(await action(c, EPO.delivered(a.id), a), 409, 'ILLEGAL_STATUS_TRANSITION');
  });

  test('P1-DEL-03-T04 READY -> ASSIGNED -> PICKED_UP -> DELIVERED, each audited', async () => {
    test.fixme(true, 'READY comes from the KDS (M1.3); the M1.2 backend sets it only in its own repository tests');
  });

  test('P1-DEL-03-T05 dispatch actions need DELIVERY_MANAGE: Reception gets 403', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const s = await send(c, await addLine(c, await newDelivery(c, owner), { menuItemId: (await createItem(owner)).id }));
    await expectProblem(await action(await apiAs('receptionist'), EPO.rider(s.id), s, { riderId: (await createRider(owner)).id }), 403);
  });
});

test.describe('P1-CRD-01 credit orders', { tag: '@api' }, () => {
  for (const mode of ['DINE_IN', 'TAKEAWAY', 'DELIVERY'] as const) {
    test(`P1-CRD-01-T10 a CREDIT order served ${mode} needs an ACTIVE customer and follows that mode's rules`, async ({ apiAs, owner }) => {
      const c = await apiAs('cashier');
      const o = await newCredit(c, owner, mode);
      expect(o).toMatchObject({ orderType: 'CREDIT', serviceMode: mode, status: 'OPEN' });
      expect(o.customer?.id).toBeDefined();
      if (mode === 'DINE_IN') expect(o.dineIn?.tableId).toBeDefined();
      if (mode === 'DELIVERY') expect(o.delivery?.deliveryFee).toBeDefined();
    });
  }

  test('P1-CRD-01-T11 a CREDIT order without a customer is 422', async ({ apiAs }) => {
    await expectFieldError(await createOrderRaw(await apiAs('cashier'), { orderType: 'CREDIT', serviceMode: 'TAKEAWAY', takeaway: { takeawayName: 'Credit customer' } }), 'customerId');
  });

  test('P1-CRD-01-T12 a BLOCKED customer cannot take credit: 409 CUSTOMER_BLOCKED; a delivery for the same customer is still allowed', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const blocked = await createCustomer(c, { creditStatus: 'BLOCKED' });
    await expectProblem(await createOrderRaw(c, { orderType: 'CREDIT', serviceMode: 'TAKEAWAY', customerId: blocked.id, takeaway: { takeawayName: 'Credit customer' } }), 409, 'CUSTOMER_BLOCKED');
    const d = await newDelivery(c, owner, { customerId: blocked.id });
    expect(d.orderType).toBe('DELIVERY');
  });

  test('P1-CRD-01-T13 switching an open CREDIT order to a BLOCKED customer is 409 CUSTOMER_BLOCKED', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const o = await newCredit(c, owner, 'TAKEAWAY');
    const blocked = await createCustomer(c, { creditStatus: 'BLOCKED' });
    await expectProblem(await c.put(EPO.order(o.id), { body: { customerId: blocked.id, takeaway: { takeawayName: 'Credit customer' }, version: o.version } }), 409, 'CUSTOMER_BLOCKED');
  });

  test('P1-CRD-01-T15 a CREDIT order served TAKEAWAY needs no name or token: the customer is known (contract: optional)', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const cust = await createCustomer(c);
    const o = await createOrder(c, { orderType: 'CREDIT', serviceMode: 'TAKEAWAY', customerId: cust.id, takeaway: {} });
    expect(o).toMatchObject({ orderType: 'CREDIT', serviceMode: 'TAKEAWAY', customer: { id: cust.id } });
  });

  test('P1-CRD-01-T14 a CREDIT order served DINE_IN needs a FREE table like a dine-in order', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const t = await createTable(owner);
    const cust = await createCustomer(c);
    await createOrder(c, { orderType: 'DINE_IN', dineIn: { tableId: t.id, guests: 2 } });
    await expectProblem(await createOrderRaw(c, { orderType: 'CREDIT', serviceMode: 'DINE_IN', customerId: cust.id, dineIn: { tableId: t.id, guests: 2 } }, randomUUID()), 409, 'TABLE_OCCUPIED');
  });

  test('P1-CRD-02-T01 a credit order ends CHARGED_TO_ACCOUNT and appears in the credit sales report', async () => {
    test.fixme(true, 'Charge to account is M1.4; the report is M1.5');
  });
});

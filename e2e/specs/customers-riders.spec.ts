/**
 * M1.2 customers (P1-ORD-08 lookup by phone, P1-CRD-01 record) and riders (P1-DEL-02). Contract 0.4.0
 * paths/customers.yaml, riders.yaml: PUT = full replacement; not x-terminal (the admin lists work in a personal
 * session). Permissions: CUSTOMER_MANAGE (owner, manager, cashier, reception), riders list ORDER_VIEW, riders edit
 * RIDER_LIST_MANAGE (owner, manager).
 */
import { test, expect } from '../fixtures/test';
import { type Schemas, expectProblem } from '../utils/api-client';
import { auditSearch, json } from '../utils/admin-api';
import { expectFieldError } from '../utils/menu-api';
import { EPO, createCustomer, createRider, uniquePhone } from '../utils/orders-api';

test.describe('P1-ORD-08 customer lookup by phone', { tag: '@api' }, () => {
  test('P1-ORD-08-T01 lookup by phone returns the customer with name and address (pre-fill)', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const cust = await createCustomer(c, { name: 'Kumari Perera', address: '3 Station Road' });
    const page = await json<Schemas['CustomerPage']>(await c.get(EPO.customers, { query: { phone: cust.phone } }));
    expect(page.items).toEqual([expect.objectContaining({ id: cust.id, name: 'Kumari Perera', address: '3 Station Road', phone: cust.phone })]);
  });

  test('P1-ORD-08-T02 spaces and dashes in the phone are ignored when storing and looking up', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const digits = uniquePhone();
    const typed = `${digits.slice(0, 3)}-${digits.slice(3, 6)} ${digits.slice(6)}`;
    const cust = await createCustomer(c, { phone: typed });
    expect(cust.phone).toBe(digits);
    const page = await json<Schemas['CustomerPage']>(await c.get(EPO.customers, { query: { phone: typed } }));
    expect(page.items.map((x) => x.id)).toEqual([cust.id]);
  });

  test('P1-ORD-08-T03 an unknown phone finds nothing; quick-create with that phone works', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const phone = uniquePhone();
    expect((await json<Schemas['CustomerPage']>(await c.get(EPO.customers, { query: { phone } }))).items).toEqual([]);
    expect((await createCustomer(c, { phone })).phone).toBe(phone);
  });

  test('P1-ORD-08-T04 a phone already in use is 409 CUSTOMER_PHONE_TAKEN (also after normalising)', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const cust = await createCustomer(c);
    await expectProblem(await c.post(EPO.customers, { body: { name: 'Other', phone: cust.phone, address: 'x' } }), 409, 'CUSTOMER_PHONE_TAKEN');
    await expectProblem(await c.post(EPO.customers, { body: { name: 'Other', phone: `${cust.phone.slice(0, 3)} ${cust.phone.slice(3)}`, address: 'x' } }), 409, 'CUSTOMER_PHONE_TAKEN');
  });

  test('P1-ORD-08-T05 search by name with q', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const tag = `Zq${Date.now().toString(36)}`;
    const cust = await createCustomer(c, { name: `Ruwani ${tag}` });
    const page = await json<Schemas['CustomerPage']>(await c.get(EPO.customers, { query: { q: tag } }));
    expect(page.items.map((x) => x.id)).toContain(cust.id);
  });
});

test.describe('P1-CRD-01 customer record', { tag: '@api' }, () => {
  test('P1-CRD-01-T01 name, phone, address are stored with optional company, NIC, notes; creditStatus defaults to ACTIVE', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const cust = await createCustomer(c, { company: 'Lanka Tours', nic: '199012345678', notes: 'Regular' });
    expect(cust).toMatchObject({ company: 'Lanka Tours', nic: '199012345678', notes: 'Regular', creditStatus: 'ACTIVE', version: expect.any(Number) });
    expect(await json<Schemas['Customer']>(await c.get(EPO.customer(cust.id)))).toMatchObject({ id: cust.id, company: 'Lanka Tours' });
  });

  for (const field of ['name', 'phone', 'address'] as const) {
    test(`P1-CRD-01-T02 a customer without ${field} is 422`, async ({ apiAs }) => {
      const body: Record<string, unknown> = { name: 'QA', phone: uniquePhone(), address: 'x' };
      delete body[field];
      await expectFieldError(await (await apiAs('cashier')).post(EPO.customers, { body }), field);
    });
  }

  test('P1-CRD-01-T03 PUT is a full replacement: optional fields left out are cleared; the owner can block a customer (audited)', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const cust = await createCustomer(c, { company: 'X Ltd', notes: 'n' });
    const u = await json<Schemas['Customer']>(
      await owner.put(EPO.customer(cust.id), { body: { name: cust.name, phone: cust.phone, address: cust.address, creditStatus: 'BLOCKED', version: cust.version } }),
    );
    expect(u.creditStatus).toBe('BLOCKED');
    expect(u.company).toBeUndefined();
    expect(u.notes).toBeUndefined();
    const rows = (await auditSearch(owner, { entityId: cust.id, size: 20 })).items;
    expect(rows.some((r) => JSON.stringify(r.after ?? {}).includes('BLOCKED'))).toBe(true);
  });

  test('P1-CRD-01-T04 a stale version is 409 VERSION_CONFLICT; changing to another customer\'s phone is 409 CUSTOMER_PHONE_TAKEN', async ({ apiAs }) => {
    const c = await apiAs('cashier');
    const [a, b] = [await createCustomer(c), await createCustomer(c)];
    await expectProblem(await c.put(EPO.customer(a.id), { body: { name: a.name, phone: a.phone, address: a.address, creditStatus: 'ACTIVE', version: a.version + 3 } }), 409, 'VERSION_CONFLICT');
    await expectProblem(await c.put(EPO.customer(a.id), { body: { name: a.name, phone: b.phone, address: a.address, creditStatus: 'ACTIVE', version: a.version } }), 409, 'CUSTOMER_PHONE_TAKEN');
  });

  test('P1-CRD-01-T05 kitchen, rider, inventory and HR cannot read customers (403)', async ({ apiAs }) => {
    for (const role of ['kitchen', 'rider', 'inventory', 'hr'] as const) {
      expect((await (await apiAs(role)).get(EPO.customers)).status(), role).toBe(403);
    }
  });
});

test.describe('P1-DEL-02 rider list', { tag: '@api' }, () => {
  test('P1-DEL-02-T01 owner and manager create riders (name, phone, active by default); cashier can list but not create', async ({ owner, apiAs }) => {
    const r = await createRider(owner, { name: 'Ruwan' });
    expect(r).toMatchObject({ name: 'Ruwan', active: true });
    const m = await createRider(await apiAs('manager'));
    expect(m.active).toBe(true);
    const cashier = await apiAs('cashier');
    const list = await json<Schemas['Rider'][]>(await cashier.get(EPO.riders));
    expect(list.map((x) => x.id)).toEqual(expect.arrayContaining([r.id, m.id]));
    await expectProblem(await cashier.post(EPO.riders, { body: { name: 'x', phone: uniquePhone() } }), 403);
  });

  test('P1-DEL-02-T02 active=true lists only active riders (the picker); a deactivated rider stays in the full list', async ({ owner }) => {
    const r = await createRider(owner);
    const off = await json<Schemas['Rider']>(await owner.put(EPO.rider_(r.id), { body: { name: r.name, phone: r.phone, active: false, version: r.version } }));
    expect(off.active).toBe(false);
    expect((await json<Schemas['Rider'][]>(await owner.get(EPO.riders, { query: { active: true } }))).map((x) => x.id)).not.toContain(r.id);
    expect((await json<Schemas['Rider'][]>(await owner.get(EPO.riders))).map((x) => x.id)).toContain(r.id);
  });

  test('P1-DEL-02-T03 a phone already used by an ACTIVE rider is 409 RIDER_PHONE_TAKEN; an inactive rider\'s phone can be reused', async ({ owner }) => {
    const r = await createRider(owner);
    await expectProblem(await owner.post(EPO.riders, { body: { name: 'Dup', phone: r.phone } }), 409, 'RIDER_PHONE_TAKEN');
    await json(await owner.put(EPO.rider_(r.id), { body: { name: r.name, phone: r.phone, active: false, version: r.version } }));
    expect((await createRider(owner, { phone: r.phone })).phone).toBe(r.phone);
  });

  test('P1-DEL-02-T04 name and phone are required (422); phone shorter than 7 is 422', async ({ owner }) => {
    await expectFieldError(await owner.post(EPO.riders, { body: { phone: uniquePhone() } }), 'name');
    await expectFieldError(await owner.post(EPO.riders, { body: { name: 'x' } }), 'phone');
    await expectFieldError(await owner.post(EPO.riders, { body: { name: 'x', phone: '12345' } }), 'phone');
  });
});

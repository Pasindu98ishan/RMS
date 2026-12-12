/**
 * M1.2 POS happy paths on the real frontend (screens.md "POS", m1.2-scope §7): dine-in with modifiers and send,
 * takeaway, delivery dispatch, hold / recall, live table colours on a second POS, role differences.
 * Written BEFORE the frontend existed, from screens.md: the test ids are the PROPOSED ones in pages/testids.ts
 * (TID.pos) and are adjusted when frontend-dev reports the real ones (test-plan Q44). Data is created through the
 * API; the UI is used for what is being tested. Money is always read from the server (the client never calculates).
 */
import type { Page } from '@playwright/test';
import { test, expect } from '../fixtures/test';
import { TID } from '../pages/testids';
import { seedBrowserStorage } from '../fixtures/ui';
import { type TerminalRecord, passwordFor, userFor } from '../fixtures/seed';
import { createArea, createCategory, createGroup, createItem, createTable } from '../utils/menu-api';
import type { Schemas } from '../utils/api-client';
import { json } from '../utils/admin-api';
import { EPO, addLine, createCustomer, createOrder, createRider, getOrder, newDelivery, newDineIn, send, uniquePhone } from '../utils/orders-api';

const P = TID.pos;

/** The order id from /pos/order/:id. */
const orderIdOf = (page: Page): string => new URL(page.url()).pathname.split('/').pop()!;

/** Opens a menu item from the grid: search by its code (works whatever category is shown). */
async function pickItem(page: Page, code: string): Promise<void> {
  await page.getByTestId(P.order.menuSearch).fill(code);
  await page.getByTestId(P.order.item(code)).click();
}

test.describe('P1-DIN-01 / P1-ORD-04 dine-in on the POS (UI)', () => {
  test('P1-DIN-01-T20 the cashier opens a free table, enters the guests, adds an item with a required modifier and a note, and sends it: one KOT, line SENT', async ({ uiAs, owner }) => {
    const table = await createTable(owner, { x: 120, y: 120 });
    const g = await createGroup(owner, { required: true, minSelect: 1, maxSelect: 1 });
    const cat = await createCategory(owner);
    const item = await createItem(owner, { categoryId: cat.id, modifierGroupIds: [g.id], localPrice: '600.00' });
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos');
    await expect(page.getByTestId(P.table(table.number))).toHaveAttribute('data-status', 'FREE');
    await page.getByTestId(P.table(table.number)).dispatchEvent('click');
    await page.getByTestId(P.dineInGuests).fill('3');
    await page.getByTestId(P.dineInCreate).click();
    await expect(page).toHaveURL(/\/pos\/order\/[0-9a-f-]{36}$/);
    const id = orderIdOf(page);
    await expect(page.getByTestId(P.order.status)).toContainText(/open/i);

    await pickItem(page, item.code);
    // the required group blocks "Add" until an option is chosen
    await expect(page.getByTestId(P.modifier.dialog)).toBeVisible();
    await page.getByTestId(P.modifier.add).click();
    await expect(page.getByTestId(P.modifier.error)).toContainText(g.name);
    await page.getByTestId(P.modifier.option('Beta')).click();
    await page.getByTestId(P.modifier.add).click();
    await expect(page.getByTestId(P.order.line(1))).toContainText(item.name);
    await expect(page.getByTestId(P.order.lineStatus(1))).toHaveText(/^not sent$/i);

    // totals are the server's: 600.00 + 50.00 modifier = 650.00, service charge 10 % = 65.00, total 715.00
    await expect(page.getByTestId(P.order.subtotal)).toContainText('650.00');
    await expect(page.getByTestId(P.order.serviceCharge)).toContainText('65.00');
    await expect(page.getByTestId(P.order.total)).toContainText('715.00');

    await page.getByTestId(P.order.action('SEND_TO_KITCHEN')).click();
    await expect(page.getByTestId(P.order.lineStatus(1))).toHaveText(/^sent$/i);
    await expect(page.getByTestId(P.order.status)).toContainText(/sent/i);
    await expect(page.getByTestId(P.order.action('SEND_TO_KITCHEN'))).toHaveCount(0); // nothing left to send

    const o = await getOrder(owner, id);
    expect(o).toMatchObject({ status: 'SENT_TO_KITCHEN', total: '715.00', dineIn: { guests: 3, tableId: table.id } });
    expect(o.kots).toHaveLength(1);
    expect(o.lines[0].modifiers.map((m) => m.name)).toEqual(['Beta']);
  });

  test('P1-DIN-03-T20 adding items to a sent order and sending again makes a second KOT with the new lines only', async ({ uiAs, owner, apiAs }) => {
    const cashier = await apiAs('cashier');
    const item = await createItem(owner);
    const o = await send(cashier, await addLine(cashier, await newDineIn(cashier, owner), { menuItemId: item.id }));
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto(`/pos/order/${o.id}`);
    await pickItem(page, item.code);
    await expect(page.getByTestId(P.order.line(2))).toBeVisible();
    await page.getByTestId(P.order.action('SEND_TO_KITCHEN')).click();
    await expect(page.getByTestId(P.order.lineStatus(2))).toHaveText(/^sent$/i);
    const after = await getOrder(owner, o.id);
    expect(after.kots).toHaveLength(2);
    expect(after.kots[1].lines.map((l) => l.orderLineId)).toEqual([after.lines[1].id]);
  });

  test('P1-ORD-09-T20 the order screen shows only the actions in allowedActions: an empty open order has no Send; a sent one has Mark served but not Hold', async ({ uiAs, owner, apiAs }) => {
    const cashier = await apiAs('cashier');
    const item = await createItem(owner);
    const empty = await newDineIn(cashier, owner);
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto(`/pos/order/${empty.id}`);
    await expect(page.getByTestId(P.order.screen)).toBeVisible();
    await expect(page.getByTestId(P.order.action('SEND_TO_KITCHEN'))).toHaveCount(0);
    await expect(page.getByTestId(P.order.action('HOLD'))).toBeVisible();
    const sent = await send(cashier, await addLine(cashier, await newDineIn(cashier, owner), { menuItemId: item.id }));
    await page.goto(`/pos/order/${sent.id}`);
    await expect(page.getByTestId(P.order.action('MARK_SERVED'))).toBeVisible();
    await expect(page.getByTestId(P.order.action('HOLD'))).toHaveCount(0);
    await page.getByTestId(P.order.action('MARK_SERVED')).click();
    await expect(page.getByTestId(P.order.status)).toContainText(/served/i);
    expect((await getOrder(owner, sent.id)).status).toBe('SERVED');
  });
});

test.describe('P1-DIN-04 live table colours (UI, two POS screens)', () => {
  test('P1-DIN-04-T20 a table turns occupied on the Reception POS without reload when the Cashier opens an order on it', async ({ uiAs, owner, browser, seedState }) => {
    const table = await createTable(owner, { x: 300, y: 200 });
    const cashierPage = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    // second browser context = the Reception POS
    const ctx = await browser.newContext({ viewport: { width: 1366, height: 768 } });
    try {
      const rec = seedState!.terminals.RECEPTION_POS as TerminalRecord;
      const u = userFor('receptionist');
      const { ApiClient } = await import('../utils/api-client');
      const api = await ApiClient.create(rec);
      const { session } = await api.loginAs(u.username, passwordFor(u));
      await seedBrowserStorage(ctx, { terminal: rec, session });
      const reception = await ctx.newPage();
      await reception.goto('/pos');
      await expect(reception.getByTestId(P.table(table.number))).toHaveAttribute('data-status', 'FREE');
      await cashierPage.goto('/pos');
      await cashierPage.getByTestId(P.table(table.number)).dispatchEvent('click');
      await cashierPage.getByTestId(P.dineInGuests).fill('2');
      await cashierPage.getByTestId(P.dineInCreate).click();
      await expect(cashierPage).toHaveURL(/\/pos\/order\//);
      await expect(reception.getByTestId(P.table(table.number))).toHaveAttribute('data-status', 'OCCUPIED', { timeout: 5_000 });
      await api.ctx.dispose();
    } finally {
      await ctx.close();
    }
  });
});

test.describe('P1-TKW-01 takeaway on the POS (UI)', () => {
  test('P1-TKW-01-T20 New takeaway needs no name or token: the order is created with the next token, shown on the order screen; Send is not offered before payment (CR-1)', async ({ uiAs, owner }) => {
    const item = await createItem(owner);
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos');
    await page.getByTestId(P.newTakeaway).click();
    await page.getByTestId(P.takeawayCreate).click();
    await expect(page).toHaveURL(/\/pos\/order\/[0-9a-f-]{36}$/);
    const id = orderIdOf(page);
    const o = await getOrder(owner, id);
    expect(o).toMatchObject({ orderType: 'TAKEAWAY', status: 'OPEN', takeaway: { tokenNo: expect.stringMatching(/^[1-9]\d*$/) } });
    await expect(page.getByTestId(P.order.token)).toContainText(o.takeaway!.tokenNo!);
    await pickItem(page, item.code);
    await expect(page.getByTestId(P.order.line(1))).toBeVisible();
    await expect(page.getByTestId(P.order.action('SEND_TO_KITCHEN'))).toHaveCount(0);
  });

  test('P1-ORD-07-T20 hold an order, find it in the held list on /pos, recall it and carry on', async ({ uiAs, owner, apiAs }) => {
    const cashier = await apiAs('cashier');
    const item = await createItem(owner);
    const mine = await createOrder(cashier, { orderType: 'TAKEAWAY', takeaway: { takeawayName: 'Hold test' } });
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto(`/pos/order/${mine.id}`);
    await pickItem(page, item.code);
    await page.getByTestId(P.order.action('HOLD')).click();
    await page.goto('/pos');
    await page.getByTestId('pos-held-orders').click(); // the held list is behind the "Held orders (n)" toggle
    await expect(page.getByTestId('held-orders')).toBeVisible();
    await expect(page.getByTestId(P.heldOrder(mine.orderNo))).toBeVisible();
    await page.getByTestId(P.heldOrder(mine.orderNo)).click();
    await page.getByTestId(P.order.action('RECALL')).click();
    await expect(page.getByTestId(P.order.action('HOLD'))).toBeVisible();
    expect((await getOrder(owner, mine.id)).held).toBe(false);
  });
});

test.describe('P1-ORD-07 open orders full screen /pos/orders (UI)', () => {
  /** Unique-token takeaway orders and a delivery order made by the cashier terminal. */
  async function seedOrders(apiAs: (r: 'cashier') => Promise<import('../utils/api-client').ApiClient>, owner: import('../utils/api-client').ApiClient) {
    const cashier = await apiAs('cashier');
    const tag = Math.random().toString(36).slice(2, 7).toUpperCase();
    const take = await createOrder(cashier, { orderType: 'TAKEAWAY', takeaway: { takeawayName: `S${tag}` } });
    const other = await createOrder(cashier, { orderType: 'TAKEAWAY', takeaway: { takeawayName: `X${tag}` } });
    const delivery = await newDelivery(cashier, owner);
    return { cashier, tag, take, other, delivery };
  }

  test('P1-ORD-07-T30 the Open orders button on /pos opens the full screen with every open order; Back returns to the floor', async ({ uiAs, owner, apiAs }) => {
    const { take } = await seedOrders(apiAs, owner);
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos');
    await page.getByTestId('pos-open-orders').click();
    await expect(page).toHaveURL(/\/pos\/orders$/);
    await expect(page.getByTestId('pos-orders-screen')).toBeVisible();
    await expect(page.getByTestId('pos-orders-title')).toContainText(/open orders \(\d+\)/i);
    await expect(page.getByTestId(`pos-order-row-${take.orderNo}`)).toBeVisible();
    await page.getByTestId('pos-orders-back').click();
    await expect(page).toHaveURL(/\/pos$/);
    await expect(page.getByTestId(P.floor)).toBeVisible();
  });

  test('P1-ORD-07-T31 search by customer name and the type chips narrow the list; the chip shows its count', async ({ uiAs, owner, apiAs }) => {
    const { tag, take, other, delivery } = await seedOrders(apiAs, owner);
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos/orders');
    await expect(page.getByTestId(`pos-order-row-${take.orderNo}`)).toBeVisible();
    await page.getByTestId('orders-search').fill(`S${tag}`);
    await expect(page.getByTestId(`pos-order-row-${take.orderNo}`)).toBeVisible();
    await expect(page.getByTestId(`pos-order-row-${other.orderNo}`)).toHaveCount(0);
    await page.getByTestId('orders-search').fill('');
    await page.getByTestId('orders-filter-type-DELIVERY').click();
    await expect(page.getByTestId(`pos-order-row-${delivery.orderNo}`)).toBeVisible();
    await expect(page.getByTestId(`pos-order-row-${take.orderNo}`)).toHaveCount(0);
    await expect(page.getByTestId('orders-filter-type-count-DELIVERY')).toHaveText(/^[1-9]\d*$/);
    await page.getByTestId('orders-filter-type-ALL').click();
    await page.getByTestId('orders-search').fill(`nomatch-${tag}`);
    await expect(page.getByTestId('orders-no-match')).toBeVisible();
  });

  test('P1-ORD-07-T32 tapping an order card opens that order', async ({ uiAs, owner, apiAs }) => {
    const { take } = await seedOrders(apiAs, owner);
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos/orders');
    await page.getByTestId(`pos-order-row-${take.orderNo}`).click();
    await expect(page).toHaveURL(new RegExp(`/pos/order/${take.id}$`));
    await expect(page.getByTestId(P.order.no)).toHaveText(`#${take.orderNo}`);
  });

  test('P1-ORD-07-T33 the status chip filters: an OPEN order shows under Open and a sent dine-in order under Sent', async ({ uiAs, owner, apiAs }) => {
    const cashier = await apiAs('cashier');
    const item = await createItem(owner);
    const sent = await send(cashier, await addLine(cashier, await newDineIn(cashier, owner), { menuItemId: item.id }));
    const open = await createOrder(cashier, { orderType: 'TAKEAWAY' });
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos/orders');
    await page.getByTestId('orders-filter-status-sent').click();
    await expect(page.getByTestId(`pos-order-row-${sent.orderNo}`)).toBeVisible();
    await expect(page.getByTestId(`pos-order-row-${open.orderNo}`)).toHaveCount(0);
    await page.getByTestId('orders-filter-status-open').click();
    await expect(page.getByTestId(`pos-order-row-${open.orderNo}`)).toBeVisible();
    await expect(page.getByTestId(`pos-order-row-${sent.orderNo}`)).toHaveCount(0);
  });

  test('P1-ORD-07-T34 /pos/orders needs a terminal session: the owner in a personal session sees "Use a registered counter device"', async ({ uiAs, context, page, api }) => {
    const o = userFor('owner');
    const { json: j } = await import('../utils/admin-api');
    const session = await j<import('../utils/api-client').AuthSession>(await api.loginPersonal(o.username, passwordFor(o)));
    await seedBrowserStorage(context, { session });
    await page.goto('/pos/orders');
    await expect(page.getByTestId('terminal-required-page')).toBeVisible();
    void uiAs;
  });

  test('P1-ORD-07-T35 Reception (ORDER_VIEW, terminal session) can open /pos/orders', async ({ uiAs }) => {
    const page = await uiAs('receptionist', { terminal: 'RECEPTION_POS' });
    await page.goto('/pos/orders');
    await expect(page.getByTestId('pos-orders-screen')).toBeVisible();
  });
});

test.describe('P1-DIN-04 floor plan labels (UI)', () => {
  test('P1-DIN-04-T21 a 10-character table number fits inside its table card on the floor plan (BUG-1-013)', async ({ uiAs, owner }) => {
    const unique = `WIDE${Math.random().toString(36).slice(2, 8).toUpperCase()}`.slice(0, 10); // 10 characters, the contract maximum
    const table = await createTable(owner, { number: unique, x: 900, y: 650 });
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos');
    const card = page.getByTestId(P.table(table.number));
    await expect(card).toBeVisible();
    // the label stays inside the card (a long number is cut with an ellipsis) and the full number stays available to assistive tech
    const fits = await card.evaluate((el) => {
      const box = el.getBoundingClientRect();
      const label = el.querySelector('.num') as HTMLElement | null;
      if (!label) return { ok: false, why: 'no .num label' };
      const l = label.getBoundingClientRect();
      return { ok: l.left >= box.left - 1 && l.right <= box.right + 1, label: l.width, card: box.width };
    });
    expect(fits, JSON.stringify(fits)).toMatchObject({ ok: true });
    await expect(card).toHaveAttribute('aria-label', new RegExp(table.number));
  });
});

test.describe('P1-ORD-07 held orders list layout (UI)', () => {
  test('P1-ORD-07-T21 every row of the held-orders list on /pos can be clicked (the open-orders list does not cover it)', async ({ uiAs, owner, apiAs }) => {
    const cashier = await apiAs('cashier');
    const item = await createItem(owner);
    for (let i = 0; i < 3; i++) {
      const o = await addLine(cashier, await createOrder(cashier, { orderType: 'TAKEAWAY' }), { menuItemId: item.id });
      await json(await cashier.post(EPO.hold(o.id), { body: { version: o.version } }));
    }
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos');
    await expect(page.getByTestId('pos-held-orders')).toContainText(/\([1-9]\d*\)/, { timeout: 15_000 }); // the list has loaded
    await page.getByTestId('pos-held-orders').click();
    const rows = page.locator('[data-testid^="pos-held-"]:not([data-testid="pos-held-orders"])');
    await expect.poll(() => rows.count(), { timeout: 15_000 }).toBeGreaterThanOrEqual(3);
    const n = await rows.count();
    for (let i = 0; i < n; i++) await rows.nth(i).click({ trial: true, timeout: 3_000 });
  });
});

test.describe('CR-1 / CR-3 token and counter items on the POS (UI)', () => {
  test('P1-TKW-01-T41 the takeaway token shows in the open-orders list', async ({ uiAs, apiAs }) => {
    const o = await createOrder(await apiAs('cashier'), { orderType: 'TAKEAWAY' });
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos/orders');
    await expect(page.getByTestId(P.openOrderToken(o.orderNo))).toContainText(o.takeaway!.tokenNo!);
  });

  test('P1-MENU-07-T36 a counter item in the cart is marked "from counter"; after Send it makes no ticket', async ({ uiAs, owner, apiAs }) => {
    const cashier = await apiAs('cashier');
    const water = await createItem(owner, { counterItem: true });
    const kitchen = await createItem(owner);
    const o = await newDineIn(cashier, owner);
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto(`/pos/order/${o.id}`);
    await pickItem(page, kitchen.code);
    await expect(page.getByTestId(P.order.line(1))).toBeVisible();
    await pickItem(page, water.code);
    await expect(page.getByTestId(P.order.lineCounter(2))).toBeVisible();
    await page.getByTestId(P.order.action('SEND_TO_KITCHEN')).click();
    await expect(page.getByTestId(P.order.lineStatus(2))).toHaveText(/^sent$/i);
    const after = await getOrder(owner, o.id);
    expect(after.kots).toHaveLength(1);
    expect(after.kots[0].lines.map((l) => l.orderLineId)).toEqual([after.lines[0].id]);
  });
});

test.describe('P1-DEL-01 / P1-DEL-03 delivery on the POS (UI)', () => {
  test('P1-DEL-03-T20 on the delivery board the cashier assigns a rider to a sent delivery order; the fee is on the order', async ({ uiAs, owner, apiAs }) => {
    const cashier = await apiAs('cashier');
    const item = await createItem(owner);
    const rider = await createRider(owner);
    const o = await send(cashier, await addLine(cashier, await newDelivery(cashier, owner, { fee: '250.00' }), { menuItemId: item.id }));
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos/delivery');
    await expect(page.getByTestId(P.delivery.board)).toBeVisible();
    await expect(page.getByTestId(P.delivery.card(o.orderNo))).toBeVisible();
    await page.getByTestId(P.delivery.assign(o.orderNo)).click();
    await page.getByTestId(P.delivery.rider(rider.name)).click();
    await page.getByTestId(P.delivery.confirm).click();
    await expect.poll(async () => (await getOrder(owner, o.id)).delivery?.rider?.id).toBe(rider.id);
    expect((await getOrder(owner, o.id)).status).toBe('SENT_TO_KITCHEN'); // ASSIGNED only at READY (§3.7)
  });

  test('P1-DEL-01-T20 New delivery: customer lookup by phone pre-fills the address; the area shows its fee; the order is created with customer, address, area and fee', async ({ uiAs, owner, apiAs }) => {
    const cashier = await apiAs('cashier');
    const cust = await createCustomer(cashier, { name: 'Lookup Customer', address: '77 Garden Lane' });
    const area = await createArea(owner, { fee: '300.00' });
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos');
    await page.getByTestId(P.newDelivery).click();
    await page.getByTestId('customer-search').fill(cust.phone);
    await page.getByTestId('customer-find').click();
    await expect(page.getByTestId('customer-results')).toBeVisible();
    await page.getByTestId(`customer-pick-${cust.phone}`).click();
    await expect(page.getByTestId('customer-chosen-name')).toHaveText('Lookup Customer');
    await expect(page.getByTestId('new-order-address')).toHaveValue('77 Garden Lane'); // pre-filled, may differ
    await page.getByTestId('new-order-area').selectOption({ label: area.name });
    await expect(page.getByTestId('new-order-fee')).toContainText('300.00');
    await page.getByTestId('delivery-create').click();
    await expect(page).toHaveURL(/\/pos\/order\/[0-9a-f-]{36}$/);
    const o = await getOrder(owner, orderIdOf(page));
    expect(o).toMatchObject({ orderType: 'DELIVERY', customer: { id: cust.id }, delivery: { address: '77 Garden Lane', deliveryAreaId: area.id, deliveryFee: '300.00' } });
  });

  test('P1-ORD-08-T20 an unknown phone offers quick-create; the new customer is used for the order', async ({ uiAs, owner, apiAs }) => {
    const cashier = await apiAs('cashier');
    const area = await createArea(owner, { fee: '150.00' });
    const phone = uniquePhone();
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos');
    await page.getByTestId(P.newDelivery).click();
    await page.getByTestId('customer-search').fill(phone);
    await page.getByTestId('customer-find').click();
    await page.getByTestId('customer-new').click();
    await page.getByTestId('customer-new-name').fill('Quick Customer');
    await page.getByTestId('customer-new-address').fill('1 Quick Street');
    await page.getByTestId('customer-new-save').click();
    await expect(page.getByTestId('customer-chosen-name')).toHaveText('Quick Customer');
    await page.getByTestId('new-order-area').selectOption({ label: area.name });
    await page.getByTestId('delivery-create').click();
    await expect(page).toHaveURL(/\/pos\/order\//);
    const found = await json<Schemas['CustomerPage']>(await cashier.get(EPO.customers, { query: { phone } }));
    expect(found.items[0]).toMatchObject({ name: 'Quick Customer', address: '1 Quick Street' });
    expect((await getOrder(owner, orderIdOf(page))).customer?.id).toBe(found.items[0].id);
  });
});

test.describe('P1-RBAC-01 POS buttons by role (UI)', () => {
  test('P1-RBAC-01-T20 Reception sees the table plan but not New takeaway / delivery / credit (ORDER_CREATE_NON_DINE_IN)', async ({ uiAs }) => {
    const page = await uiAs('receptionist', { terminal: 'RECEPTION_POS' });
    await page.goto('/pos');
    await expect(page.getByTestId(P.floor)).toBeVisible();
    for (const id of [P.newTakeaway, P.newDelivery, P.newCredit]) await expect(page.getByTestId(id), id).toHaveCount(0);
  });

  test('P1-RBAC-01-T21 the cashier sees all three New buttons', async ({ uiAs }) => {
    const page = await uiAs('cashier', { terminal: 'CASHIER_POS' });
    await page.goto('/pos');
    for (const id of [P.newTakeaway, P.newDelivery, P.newCredit]) await expect(page.getByTestId(id), id).toBeVisible();
  });
});


/**
 * M1.3 kitchen screen and POS alerts on the real frontend (m1.3-scope §5): KOT on the KDS within 3 s of Send
 * (two browser contexts), the one-button steps and undo, RESENT and "other kitchens" labels, the POS "Order ready"
 * toast and Ready list, the kitchen status dots, the receipt-not-printed banner, the admin test print.
 * Test ids: the frontend's real ids (TID.kds / TID.posAlerts, reported 2026-12-03). The browser needs one tap before
 * sound: a sound prompt overlay is dismissed with pos-sound-enable / kds-sound-enable when it shows.
 * The 30 s offline banner is in serial.spec.ts (needs the machine quiet).
 */
import type { Browser, BrowserContext, Page } from '@playwright/test';
import { test, expect } from '../fixtures/test';
import { TID } from '../pages/testids';
import { seedBrowserStorage } from '../fixtures/ui';
import { type SeedState, type TerminalRecord, passwordFor } from '../fixtures/seed';
import { ApiClient } from '../utils/api-client';
import { json } from '../utils/admin-api';
import { createItem, stationByNumber } from '../utils/menu-api';
import { addLine, getOrder, newDineIn } from '../utils/orders-api';
import { EPK, KDS_GRID, type PrintJob, ack, agentClient, kitchenClient, kitchenUser, sentOrderAt, stepAll, testPrint } from '../utils/kitchen-api';

const K = TID.kds;
const A = TID.posAlerts;

/** Dismisses the "tap to enable sound" overlay if it is showing (it blocks taps until dismissed). */
async function enableSound(page: Page, testId: string): Promise<void> {
  const b = page.getByTestId(testId);
  if (await b.isVisible().catch(() => false)) await b.click();
}

/** Opens a kitchen screen of station n in its own browser context (device registered as KITCHEN_n, kitchen user logged in). */
async function openKds(browser: Browser, seedState: SeedState, n: 1 | 2 | 3): Promise<{ ctx: BrowserContext; page: Page }> {
  const rec = seedState.terminals[`KITCHEN_${n}` as const] as TerminalRecord;
  const ctx = await browser.newContext({ viewport: { width: 1280, height: 800 }, hasTouch: true });
  const api = await ApiClient.create(rec);
  const u = kitchenUser(n);
  const { session } = await api.loginAs(u.username, passwordFor(u));
  await api.ctx.dispose();
  await seedBrowserStorage(ctx, { terminal: rec, session });
  const page = await ctx.newPage();
  await page.goto('/kitchen');
  await enableSound(page, K.soundEnable);
  await expect(page.getByTestId(K.board)).toBeVisible();
  return { ctx, page };
}

async function openPos(uiAs: (role: 'cashier', o: { terminal: 'CASHIER_POS' }) => Promise<Page>, path: string): Promise<Page> {
  const pos = await uiAs('cashier', { terminal: 'CASHIER_POS' });
  await pos.goto(path);
  await enableSound(pos, A.soundEnable);
  return pos;
}

test.describe('P1-KOT-03 / P1-KDS-01 kitchen screen (UI)', () => {
  test('P1-KOT-03-T20 the cashier presses Send on the POS and the ticket is on the Kitchen 1 screen within 3 s', async ({ browser, seedState, uiAs, owner, apiAs }) => {
    const cashier = await apiAs('cashier');
    const st1 = await stationByNumber(owner, 1);
    const item = await createItem(owner, { stationId: st1.id });
    const o = await addLine(cashier, await newDineIn(cashier, owner), { menuItemId: item.id, note: 'No chilli' });
    const kds = await openKds(browser, seedState!, 1);
    try {
      const pos = await openPos(uiAs, `/pos/order/${o.id}`);
      await pos.getByTestId(TID.pos.order.action('SEND_TO_KITCHEN')).click();
      const t0 = Date.now();
      await expect.poll(async () => (await getOrder(cashier, o.id)).kots.length, { timeout: 5_000 }).toBe(1);
      const kotNo = (await getOrder(cashier, o.id)).kots[0].kotNo;
      await expect(kds.page.getByTestId(K.kot(kotNo))).toBeVisible({ timeout: 3_000 });
      test.info().annotations.push({ type: 'kot-on-screen-ms', description: String(Date.now() - t0) });
      await expect(kds.page.getByTestId(K.line(kotNo, 1))).toContainText(item.name);
      await expect(kds.page.getByTestId(K.line(kotNo, 1))).toContainText('No chilli');
      await expect(kds.page.getByTestId(K.order(kotNo))).toContainText(String(o.orderNo));
      await expect(kds.page.getByTestId(K.point(kotNo))).toContainText('Cashier');
    } finally {
      await kds.ctx.close();
    }
  });

  test('P1-KDS-02-T20 one button moves the ticket Start -> Ready -> Handed over; a handed-over card stays for its undo window, then shows on Done', async ({ browser, seedState, apiAs, owner, api, terminal }) => {
    const { kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
    const kotNo = kotByStation.get(1)!.kotNo;
    const kds = await openKds(browser, seedState!, 1);
    try {
      const card = kds.page.getByTestId(K.kot(kotNo));
      await expect(card).toHaveAttribute('data-status', 'NEW');
      await kds.page.getByTestId(K.action(kotNo)).click();
      await expect(card).toHaveAttribute('data-status', 'PREPARING');
      await kds.page.getByTestId(K.action(kotNo)).click();
      await expect(card).toHaveAttribute('data-status', 'READY');
      await kds.page.getByTestId(K.action(kotNo)).click();
      await expect(card).toHaveAttribute('data-status', 'HANDED_OVER'); // greyed for its 10 s undo window
      await expect(card).toHaveCount(0, { timeout: 15_000 }); // then it leaves the board
      const k1 = await kitchenClient(api, terminal, 1);
      expect((await json<{ status: string }>(await k1.get(EPK.kot(kotByStation.get(1)!.id)))).status).toBe('HANDED_OVER');
      await kds.page.getByTestId(K.navDone).click();
      await expect(kds.page.getByTestId(K.done)).toBeVisible();
      await expect(kds.page.getByTestId(K.done).locator(`[data-kot-id="${kotByStation.get(1)!.id}"]`)).toBeVisible();
    } finally {
      await kds.ctx.close();
    }
  });

  test('P1-KDS-02-T22 Undo right after a tap puts the ticket back; the next tap moves it on again (one tap per step)', async ({ browser, seedState, apiAs, owner }) => {
    const { kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
    const kotNo = kotByStation.get(1)!.kotNo;
    const kds = await openKds(browser, seedState!, 1);
    try {
      // KOT numbers restart each day: select the card by its id (data-kot-id), the buttons inside it by test id
      const card = kds.page.locator(`[data-kot-id="${kotByStation.get(1)!.id}"]`);
      await card.getByTestId(K.action(kotNo)).click();
      await expect(card).toHaveAttribute('data-status', 'PREPARING');
      await card.getByTestId(K.undo(kotNo)).click();
      await expect(card).toHaveAttribute('data-status', 'NEW');
      await card.getByTestId(K.action(kotNo)).click();
      await expect(card).toHaveAttribute('data-status', 'PREPARING');
      await card.getByTestId(K.action(kotNo)).click();
      await expect(card).toHaveAttribute('data-status', 'READY', { timeout: 10_000 });
    } finally {
      await kds.ctx.close();
    }
  });

  test('P1-KDS-04-T20 a ticket resent from the POS order screen (with confirm) shows on the kitchen screen labelled RESENT', async ({ browser, seedState, apiAs, owner, uiAs }) => {
    const cashier = await apiAs('cashier');
    const { order, kotByStation } = await sentOrderAt(cashier, owner, [2]);
    const kds = await openKds(browser, seedState!, 2);
    try {
      const pos = await openPos(uiAs, `/pos/order/${order.id}`);
      await expect(pos.getByTestId(A.orderKot(kotByStation.get(2)!.kotNo))).toBeVisible();
      await pos.getByTestId(A.kotResend(kotByStation.get(2)!.kotNo)).click();
      await pos.getByTestId(A.confirmAccept).click();
      await expect.poll(async () => (await getOrder(cashier, order.id)).kots.length).toBe(2);
      const copy = (await getOrder(cashier, order.id)).kots[1];
      await expect(pos.getByTestId(A.orderKotResent(copy.kotNo))).toBeVisible();
      await expect(kds.page.getByTestId(K.resent(copy.kotNo))).toBeVisible({ timeout: 5_000 });
    } finally {
      await kds.ctx.close();
    }
  });

  test('P1-KOT-02-T20 the card shows "other kitchens have the rest" when the order also has a ticket at another station', async ({ browser, seedState, apiAs, owner }) => {
    const { kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1, 3]);
    const kds = await openKds(browser, seedState!, 1);
    try {
      await expect(kds.page.getByTestId(K.others(kotByStation.get(1)!.kotNo))).toBeVisible();
    } finally {
      await kds.ctx.close();
    }
  });

});

test.describe('P1-KDS-01 CR-2 fixed-size tickets (UI)', () => {
  test('P1-KDS-01-T30 every ticket card has the same size; a long ticket scrolls inside its card with "N more items"; its header and big button stay visible', async ({ browser, seedState, apiAs, owner }) => {
    const cashier = await apiAs('cashier');
    const st1 = await stationByNumber(owner, 1);
    const short = await sentOrderAt(cashier, owner, [1]);
    // a long ticket: 12 different items for station 1
    let o = await newDineIn(cashier, owner);
    for (let i = 0; i < 12; i++) o = await addLine(cashier, o, { menuItemId: (await createItem(owner, { stationId: st1.id })).id, note: `long note ${i}` });
    const { send } = await import('../utils/orders-api');
    const long = await send(cashier, o);
    const longKot = long.kots[0];
    const kds = await openKds(browser, seedState!, 1);
    try {
      const a = kds.page.locator(`[data-kot-id="${short.kotByStation.get(1)!.id}"]`);
      const b = kds.page.locator(`[data-kot-id="${longKot.id}"]`);
      await expect(a).toBeVisible();
      await expect(b).toBeVisible();
      const [ba, bb] = [await a.boundingBox(), await b.boundingBox()];
      expect(Math.abs(ba!.width - bb!.width), 'same width').toBeLessThanOrEqual(1);
      expect(Math.abs(ba!.height - bb!.height), 'same height').toBeLessThanOrEqual(1);
      await expect(b.getByTestId(K.more(longKot.kotNo))).toBeVisible();
      await expect(b.getByTestId(K.more(longKot.kotNo))).toContainText(/\d+ more item/i);
      await b.scrollIntoViewIfNeeded(); // the board itself scrolls when there are more tickets than cells
      await expect(b.getByTestId(K.action(longKot.kotNo))).toBeInViewport();
      await expect(b.getByTestId(K.status(longKot.kotNo))).toBeInViewport();
      await expect(a.getByTestId(K.more(short.kotByStation.get(1)!.kotNo))).toHaveCount(0);
    } finally {
      await kds.ctx.close();
    }
  });

  test(`P1-KDS-01-T31 the screen shows ${KDS_GRID.rows} row(s) of ${KDS_GRID.cols} tickets at ${KDS_GRID.width} x ${KDS_GRID.height}`, async ({ browser, seedState, apiAs, owner }) => {
    const cashier = await apiAs('cashier');
    const sent = [];
    for (let i = 0; i < KDS_GRID.cols * KDS_GRID.rows; i++) sent.push(await sentOrderAt(cashier, owner, [2]));
    const kds = await openKds(browser, seedState!, 2);
    try {
      const boxes = [];
      for (const s of sent) {
        const card = kds.page.locator(`[data-kot-id="${s.kotByStation.get(2)!.id}"]`);
        await expect(card).toBeVisible();
        boxes.push(await card.boundingBox());
      }
      // the newest 8 of a possibly longer list: check that each card is 1/4 of the width (4 per row) and 2 rows fit in 800 px
      const w = boxes[0]!.width;
      expect(w * KDS_GRID.cols).toBeLessThanOrEqual(KDS_GRID.width);
      expect(w * (KDS_GRID.cols + 1)).toBeGreaterThan(KDS_GRID.width);
      expect(boxes[0]!.height * KDS_GRID.rows).toBeLessThanOrEqual(KDS_GRID.height);
      if (KDS_GRID.rows === 1) {
        // one row of full-height cards: all on the same line; more tickets than columns scroll sideways
        expect(new Set(boxes.map((x) => Math.round(x!.y))).size, 'one row').toBe(1);
        expect(boxes[0]!.height, 'taller tickets').toBeGreaterThan(KDS_GRID.height / 2);
      }
    } finally {
      await kds.ctx.close();
    }
  });
});

test.describe('P1-KDS-01 more tickets than fit (UI)', () => {
  test('P1-KDS-01-T32 with more open tickets than columns the header shows "N more tickets"; the row scrolls sideways to them', async ({ browser, seedState, apiAs, owner }) => {
    const cashier = await apiAs('cashier');
    const sent = [];
    for (let i = 0; i < KDS_GRID.cols * KDS_GRID.rows + 2; i++) sent.push(await sentOrderAt(cashier, owner, [3]));
    const kds = await openKds(browser, seedState!, 3);
    try {
      const more = kds.page.getByTestId(K.moreTickets);
      await expect(more).toBeVisible();
      await expect(more).toContainText(/[1-9]\d* more ticket/i);
      const last = kds.page.locator(`[data-kot-id="${sent[sent.length - 1].kotByStation.get(3)!.id}"]`);
      await last.scrollIntoViewIfNeeded();
      await expect(last).toBeInViewport();
    } finally {
      await kds.ctx.close();
    }
  });
});

test.describe('P1-KDS-03 POS "Order ready" (UI)', () => {
  test('P1-KDS-03-T20 when the last station marks the order READY the POS shows the "Order ready" toast and the order in the Ready list; not before', async ({ uiAs, apiAs, owner, api, terminal }) => {
    const { order, kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1, 2]);
    const pos = await openPos(uiAs, '/pos');
    await stepAll(await kitchenClient(api, terminal, 1), kotByStation.get(1)!.id, ['PREPARING', 'READY']);
    await pos.waitForTimeout(1_500);
    await expect(pos.getByTestId(TID.toast).filter({ hasText: 'Order ready' }).filter({ hasText: `#${order.orderNo} ` })).toHaveCount(0);
    await stepAll(await kitchenClient(api, terminal, 2), kotByStation.get(2)!.id, ['PREPARING', 'READY']);
    // the toast reads "Order ready" with "#<orderNo> - Table <n>" under it
    await expect(pos.getByTestId(TID.toast).filter({ hasText: 'Order ready' }).filter({ hasText: `#${order.orderNo} - Table ${order.dineIn!.tableNumber}` })).toBeVisible({ timeout: 5_000 });
    await expect(pos.getByTestId(A.readyButton)).toContainText(/Ready \(\d+\)/);
    await pos.getByTestId(A.readyButton).click();
    await expect(pos.getByTestId(A.readyDialog)).toBeVisible();
    await expect(pos.getByTestId(A.readyOrder(order.orderNo))).toBeVisible();
  });

  test('P1-KDS-03-T21 the order screen shows the kitchen-ready mark and the KOT statuses', async ({ uiAs, apiAs, owner, api, terminal }) => {
    const { order, kotByStation } = await sentOrderAt(await apiAs('cashier'), owner, [1]);
    await stepAll(await kitchenClient(api, terminal, 1), kotByStation.get(1)!.id, ['PREPARING', 'READY']);
    const pos = await openPos(uiAs, `/pos/order/${order.id}`);
    await expect(pos.getByTestId(A.orderKitchenReady)).toBeVisible();
    await expect(pos.getByTestId(A.orderKot(kotByStation.get(1)!.kotNo))).toHaveAttribute('data-status', 'READY');
  });

  test('P1-KDS-06-T21 the POS header shows a status per kitchen; a station that just sent a heartbeat is ONLINE', async ({ uiAs, api, terminal }) => {
    await json(await (await kitchenClient(api, terminal, 2)).post(EPK.heartbeat));
    const pos = await openPos(uiAs, '/pos');
    for (const n of [1, 2, 3]) await expect(pos.getByTestId(A.kitchenStatus(n))).toBeVisible();
    await expect(pos.getByTestId(A.kitchenStatus(2))).toHaveAttribute('data-state', 'ONLINE');
  });
});

test.describe('P1-BILL-05 receipt not printed (UI)', () => {
  test('P1-BILL-05-T20 a FAILED receipt shows the "Receipt not printed" banner on its POS; Retry queues it again', async ({ uiAs, owner, api, seedState }) => {
    const rec = seedState!.terminals.CASHIER_POS as TerminalRecord;
    const pos = await openPos(uiAs, '/pos');
    const job = await testPrint(owner, rec.terminalId);
    await json(await ack(agentClient(api, rec), job.id, 'FAILED', 'Paper out'));
    await expect(pos.getByTestId(A.printFailed)).toBeVisible({ timeout: 5_000 });
    await expect(pos.getByTestId(A.printFailed)).toContainText(/not printed/i);
    await pos.getByTestId(A.printRetry).click();
    await expect
      .poll(async () => (await json<PrintJob[]>(await owner.get(EPK.printJobs, { query: { terminalId: rec.terminalId } }))).find((j) => j.id === job.id)?.status)
      .toMatch(/QUEUED|SENT/);
  });

  test('P1-BILL-05-T21 Admin -> Terminals: "Print test receipt" on a Cashier POS queues a TEST job and shows its status', async ({ uiAs, owner, seedState }) => {
    const rec = seedState!.terminals.CASHIER_POS as TerminalRecord;
    const page = await uiAs('owner');
    await page.goto('/admin/terminals');
    const newest = async () => (await json<PrintJob[]>(await owner.get(EPK.printJobs, { query: { terminalId: rec.terminalId, size: 1 } })))[0];
    const before = (await newest())?.id;
    await page.getByTestId(A.terminalTestPrint(rec.name)).click();
    await expect.poll(async () => (await newest())?.id).not.toBe(before);
    expect((await newest()).type).toBe('TEST');
    await expect(page.getByTestId(A.terminalPrintStatus(rec.name))).toBeVisible();
  });
});

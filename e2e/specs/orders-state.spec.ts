/**
 * P1-ORD-09 state machines (m1.2-scope §4): for every type and every state reachable in M1.2, every action is tried
 * on a fresh order in that state. Legal -> 2xx and the action is in `allowedActions`; illegal -> 409 with a
 * plain-English `detail` and the action is NOT in `allowedActions` (the UI hides it).
 *
 * States reachable through the API in M1.2: dine-in OPEN (empty / with a pending line), SENT_TO_KITCHEN, SERVED,
 * MERGED; takeaway OPEN; delivery OPEN, SENT_TO_KITCHEN (rider assigned or not); credit = its service mode.
 * READY / ASSIGNED / PICKED_UP / DELIVERED need the kitchen (M1.3) to move KOTs to READY: those rows are fixme.
 * A held order is covered in orders.spec.ts (P1-ORD-07-T02: everything but recall is 409 ORDER_HELD).
 */
import { randomUUID } from 'node:crypto';
import type { APIResponse } from '@playwright/test';
import { test, expect } from '../fixtures/test';
import { type ApiClient, expectProblem } from '../utils/api-client';
import { json } from '../utils/admin-api';
import { createItem, createTable } from '../utils/menu-api';
import {
  EPO,
  type Order,
  type OrderAction,
  action,
  addLine,
  createRider,
  getOrder,
  newCredit,
  newDelivery,
  newDineIn,
  newTakeaway,
  send,
} from '../utils/orders-api';

type Probe =
  | 'ADD_LINE'
  | 'UPDATE_ORDER'
  | 'SEND_TO_KITCHEN'
  | 'MARK_SERVED'
  | 'HOLD'
  | 'RECALL'
  | 'MOVE_TABLE'
  | 'MERGE'
  | 'SPLIT'
  | 'ASSIGN_RIDER'
  | 'MARK_PICKED_UP'
  | 'MARK_DELIVERED';

const PROBES: Probe[] = ['ADD_LINE', 'UPDATE_ORDER', 'SEND_TO_KITCHEN', 'MARK_SERVED', 'HOLD', 'RECALL', 'MOVE_TABLE', 'MERGE', 'SPLIT', 'ASSIGN_RIDER', 'MARK_PICKED_UP', 'MARK_DELIVERED'];

interface Ctx {
  c: ApiClient;
  owner: ApiClient;
  itemId: string;
}

/** Tries one action on the order with a body that is valid apart from the state (so a refusal is about the state). */
async function attempt(ctx: Ctx, o: Order, p: Probe): Promise<APIResponse> {
  const { c, owner } = ctx;
  switch (p) {
    case 'ADD_LINE':
      return c.post(EPO.lines(o.id), { body: { menuItemId: ctx.itemId, qty: 1, version: o.version } });
    case 'UPDATE_ORDER': {
      const body: Record<string, unknown> = { version: o.version };
      if (o.dineIn) body.dineIn = { guests: o.dineIn.guests + 1 };
      if (o.takeaway || o.orderType === 'TAKEAWAY') body.takeaway = { takeawayName: 'Renamed' };
      if (o.delivery) body.delivery = { address: 'New address 1', deliveryAreaId: o.delivery.deliveryAreaId };
      if (o.customer) body.customerId = o.customer.id;
      return c.put(EPO.order(o.id), { body });
    }
    case 'SEND_TO_KITCHEN':
      return action(c, EPO.send(o.id), o, {}, randomUUID());
    case 'MARK_SERVED':
      return action(c, EPO.served(o.id), o);
    case 'HOLD':
      return action(c, EPO.hold(o.id), o);
    case 'RECALL':
      return action(c, EPO.recall(o.id), o);
    case 'MOVE_TABLE':
      return action(c, EPO.move(o.id), o, { tableId: (await createTable(owner)).id });
    case 'MERGE': {
      // a CREDIT order merges only into a CREDIT order of the same customer (contract mergeOrders)
      const target = o.orderType === 'CREDIT' ? await newCredit(c, owner, 'DINE_IN', { customerId: o.customer!.id }) : await newDineIn(c, owner);
      return action(c, EPO.merge(o.id), o, { targetOrderId: target.id, targetVersion: target.version });
    }
    case 'SPLIT': {
      const live = o.lines.filter((l) => l.status !== 'CANCELLED');
      const lineIds = live.length > 1 ? [live[live.length - 1].id] : live.map((l) => l.id);
      return c.post(EPO.split(o.id), { body: { lineIds: lineIds.length ? lineIds : [randomUUID()], tableId: (await createTable(owner)).id, guests: 1, version: o.version }, idempotencyKey: randomUUID() });
    }
    case 'ASSIGN_RIDER':
      return action(c, EPO.rider(o.id), o, { riderId: (await createRider(owner)).id }); // riders: RIDER_LIST_MANAGE (owner)
    case 'MARK_PICKED_UP':
      return action(c, EPO.pickedUp(o.id), o);
    case 'MARK_DELIVERED':
      return action(c, EPO.delivered(o.id), o);
  }
}

interface StateCase {
  name: string;
  /** Builds a fresh order in this state. */
  build: (ctx: Ctx) => Promise<Order>;
  status: Order['status'];
  legal: Probe[];
  /** Legal in the state machine but refused for another documented reason: expected status and code. */
  other?: Partial<Record<Probe, { status: number; code?: string }>>;
}

const withLine = async (ctx: Ctx, o: Order) => addLine(ctx.c, o, { menuItemId: ctx.itemId });
const twoLines = async (ctx: Ctx, o: Order) => withLine(ctx, await withLine(ctx, o));

// Notes on "other": an empty order cannot be sent (no pending lines) or split (nothing to move); the generic
// expectation for those is 409 (send) / 409 or 422 (split), checked loosely below.
const CASES: Record<string, StateCase[]> = {
  DINE_IN: [
    { name: 'OPEN, no lines', status: 'OPEN', build: async (x) => newDineIn(x.c, x.owner), legal: ['ADD_LINE', 'UPDATE_ORDER', 'HOLD', 'MOVE_TABLE', 'MERGE'], other: { SPLIT: { status: 422 } } },
    { name: 'OPEN, two pending lines', status: 'OPEN', build: async (x) => twoLines(x, await newDineIn(x.c, x.owner)), legal: ['ADD_LINE', 'UPDATE_ORDER', 'SEND_TO_KITCHEN', 'HOLD', 'MOVE_TABLE', 'MERGE', 'SPLIT'] },
    { name: 'SENT_TO_KITCHEN', status: 'SENT_TO_KITCHEN', build: async (x) => send(x.c, await twoLines(x, await newDineIn(x.c, x.owner))), legal: ['ADD_LINE', 'UPDATE_ORDER', 'MARK_SERVED', 'MOVE_TABLE', 'MERGE', 'SPLIT'] },
    {
      name: 'SENT_TO_KITCHEN with a new pending line',
      status: 'SENT_TO_KITCHEN',
      build: async (x) => withLine(x, await send(x.c, await twoLines(x, await newDineIn(x.c, x.owner)))),
      legal: ['ADD_LINE', 'UPDATE_ORDER', 'SEND_TO_KITCHEN', 'MARK_SERVED', 'MOVE_TABLE', 'MERGE', 'SPLIT'],
    },
    {
      name: 'SERVED',
      status: 'SERVED',
      build: async (x) => {
        const s = await send(x.c, await twoLines(x, await newDineIn(x.c, x.owner)));
        return json<Order>(await action(x.c, EPO.served(s.id), s));
      },
      legal: ['ADD_LINE', 'UPDATE_ORDER', 'MOVE_TABLE', 'MERGE', 'SPLIT'],
    },
    {
      name: 'MERGED',
      status: 'MERGED',
      build: async (x) => {
        const src = await withLine(x, await newDineIn(x.c, x.owner));
        const target = await newDineIn(x.c, x.owner);
        await json(await action(x.c, EPO.merge(src.id), src, { targetOrderId: target.id, targetVersion: target.version }));
        return getOrder(x.c, src.id);
      },
      legal: [],
    },
  ],
  TAKEAWAY: [
    { name: 'OPEN, no lines', status: 'OPEN', build: async (x) => newTakeaway(x.c), legal: ['ADD_LINE', 'UPDATE_ORDER', 'HOLD'] },
    // §3.6: takeaway send is refused before payment (409 ILLEGAL_STATUS_TRANSITION) even with lines
    { name: 'OPEN, two pending lines', status: 'OPEN', build: async (x) => twoLines(x, await newTakeaway(x.c)), legal: ['ADD_LINE', 'UPDATE_ORDER', 'HOLD'] },
  ],
  DELIVERY: [
    { name: 'OPEN, no lines', status: 'OPEN', build: async (x) => newDelivery(x.c, x.owner), legal: ['ADD_LINE', 'UPDATE_ORDER', 'HOLD'] },
    { name: 'OPEN, two pending lines', status: 'OPEN', build: async (x) => twoLines(x, await newDelivery(x.c, x.owner)), legal: ['ADD_LINE', 'UPDATE_ORDER', 'SEND_TO_KITCHEN', 'HOLD'] },
    // §3.7: rider can be chosen while the food cooks; picked up needs READY
    { name: 'SENT_TO_KITCHEN', status: 'SENT_TO_KITCHEN', build: async (x) => send(x.c, await twoLines(x, await newDelivery(x.c, x.owner))), legal: ['ADD_LINE', 'UPDATE_ORDER', 'ASSIGN_RIDER'] },
    {
      name: 'SENT_TO_KITCHEN with a rider',
      status: 'SENT_TO_KITCHEN',
      build: async (x) => {
        const s = await send(x.c, await twoLines(x, await newDelivery(x.c, x.owner)));
        return json<Order>(await action(x.c, EPO.rider(s.id), s, { riderId: (await createRider(x.owner)).id }));
      },
      legal: ['ADD_LINE', 'UPDATE_ORDER', 'ASSIGN_RIDER'],
    },
  ],
  CREDIT: [
    { name: 'DINE_IN mode, OPEN with lines', status: 'OPEN', build: async (x) => twoLines(x, await newCredit(x.c, x.owner, 'DINE_IN')), legal: ['ADD_LINE', 'UPDATE_ORDER', 'SEND_TO_KITCHEN', 'HOLD', 'MOVE_TABLE', 'MERGE', 'SPLIT'] },
    { name: 'TAKEAWAY mode, OPEN with lines', status: 'OPEN', build: async (x) => twoLines(x, await newCredit(x.c, x.owner, 'TAKEAWAY')), legal: ['ADD_LINE', 'UPDATE_ORDER', 'HOLD'] },
    { name: 'DELIVERY mode, SENT_TO_KITCHEN', status: 'SENT_TO_KITCHEN', build: async (x) => send(x.c, await twoLines(x, await newCredit(x.c, x.owner, 'DELIVERY'))), legal: ['ADD_LINE', 'UPDATE_ORDER', 'ASSIGN_RIDER'] },
  ],
};

for (const [type, states] of Object.entries(CASES)) {
  test.describe(`P1-ORD-09 state machine: ${type}`, { tag: '@api' }, () => {
    for (const st of states) {
      test(`P1-ORD-09-T01 [${type} ${st.name}] allowedActions lists exactly the legal actions`, async ({ apiAs, owner }) => {
        const ctx: Ctx = { c: await apiAs('cashier'), owner, itemId: (await createItem(owner)).id };
        const o = await st.build(ctx);
        expect(o.status).toBe(st.status);
        const shown = new Set<OrderAction>(o.allowedActions);
        for (const p of PROBES) expect(shown.has(p as OrderAction), `${p} in allowedActions`).toBe(st.legal.includes(p));
      });

      for (const p of PROBES) {
        const legal = st.legal.includes(p);
        const other = st.other?.[p];
        test(`P1-ORD-09-T02 [${type} ${st.name}] ${p} -> ${legal ? '2xx' : other ? String(other.status) : '409'}`, async ({ apiAs, owner }) => {
          const ctx: Ctx = { c: await apiAs('cashier'), owner, itemId: (await createItem(owner)).id };
          const o = await st.build(ctx);
          const res = await attempt(ctx, o, p);
          const text = await res.text();
          if (legal) {
            expect(res.status(), text).toBeLessThan(300);
          } else if (other) {
            expect([other.status, 409], text).toContain(res.status());
          } else {
            const problem = await expectProblem(res, 409);
            expect(['ILLEGAL_STATUS_TRANSITION', 'ORDER_HELD', 'LINE_NOT_EDITABLE'], text).toContain(problem.code);
            if (st.status === 'MERGED') expect(problem.code, 'Q47: any action on a MERGED order').toBe('ILLEGAL_STATUS_TRANSITION');
            expect(problem.detail ?? '', 'plain-English detail').toMatch(/[a-z]{3,}/i);
          }
        });
      }
    }
  });
}

test.describe('P1-ORD-09 states that need the kitchen (M1.3)', () => {
  for (const s of ['DELIVERY READY -> ASSIGNED on assign rider', 'DELIVERY ASSIGNED -> PICKED_UP', 'DELIVERY PICKED_UP -> DELIVERED', 'DINE_IN SERVED automatically when every KOT is HANDED_OVER']) {
    test(`P1-ORD-09-T03 ${s}`, async () => {
      test.fixme(true, 'READY is set by the KDS (M1.3); not reachable through the M1.2 API');
    });
  }
});

test.describe('P1-ORD-09 takeaway send message', { tag: '@api' }, () => {
  test('P1-TKW-02-T01 sending a takeaway before payment is 409 ILLEGAL_STATUS_TRANSITION saying it is sent after payment', async ({ apiAs, owner }) => {
    const c = await apiAs('cashier');
    const item = await createItem(owner);
    const o = await addLine(c, await newTakeaway(c), { menuItemId: item.id });
    const p = await expectProblem(await action(c, EPO.send(o.id), o, {}, randomUUID()), 409, 'ILLEGAL_STATUS_TRANSITION');
    expect(p.detail ?? '').toMatch(/payment|paid/i);
    expect((await getOrder(c, o.id)).kots).toEqual([]);
  });
});

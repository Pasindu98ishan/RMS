/**
 * M1.3 kitchen and printing endpoints and helpers (contract 0.5.0: paths/kitchen.yaml, paths/printing.yaml, ADR-009).
 * Kitchen operations need a terminal session; a Kitchen user works on the KITCHEN terminal of its station
 * (kitchen1 / KITCHEN_1 = station 1, kitchen2 / KITCHEN_2 = station 2, kitchen3 / KITCHEN_3 = station 3).
 * The print agent has no user: it sends X-Terminal-Id + X-Device-Token (agentClient below).
 */
import { randomUUID } from 'node:crypto';
import type { APIResponse } from '@playwright/test';
import { SEED, passwordFor, type SeedUser, type TerminalKey } from '../fixtures/seed';
import { ApiClient, type Schemas, type TerminalIdentity } from './api-client';
import { json } from './admin-api';
import { createItem, stationByNumber } from './menu-api';
import { type Order, addLine, newDineIn, send } from './orders-api';

export type KitchenKot = Schemas['KitchenKot'];
export type PrintJob = Schemas['PrintJob'];

export const EPK = {
  kots: 'kots',
  doneKots: 'kots/done',
  kot: (id: string) => `kots/${id}`,
  kotStatus: (id: string) => `kots/${id}/status`,
  kotUndo: (id: string) => `kots/${id}/undo`,
  kotResend: (id: string) => `kots/${id}/resend`,
  heartbeat: 'kitchen/heartbeat',
  stationStatus: 'kitchen/stations/status',
  testPrint: (terminalId: string) => `terminals/${terminalId}/test-print`,
  printJobs: 'print-jobs',
  printJob: (id: string) => `print-jobs/${id}`,
  printRetry: (id: string) => `print-jobs/${id}/retry`,
  printAck: (id: string) => `print-jobs/${id}/ack`,
  agentJobs: 'print-agent/jobs',
} as const;

/**
 * Operations that also need a KITCHEN terminal bound to the KOT's station (m1.3-scope §3, Q53): a user holding
 * KDS_OPERATE on a POS or admin terminal gets 403. The permission matrix calls these from the KITCHEN_1 terminal for
 * the roles allowed to use them (owner, manager, kitchen); the station rules are tested in kitchen.spec.ts.
 */
export const KITCHEN_TERMINAL_OPS: ReadonlySet<string> = new Set(['updateKotStatus', 'undoKotStatus', 'kitchenHeartbeat']);

/** CR-2 kitchen-screen grid at 1280 x 800 (m1.3-scope §9). Change it here if the owner picks another layout. */
export const KDS_GRID = { cols: 4, rows: 1, width: 1280, height: 800 } as const; // owner 2026-12-12: one row of taller tickets, extra tickets scroll sideways

export const KITCHEN_TERMINAL: Record<1 | 2 | 3, TerminalKey> = { 1: 'KITCHEN_1', 2: 'KITCHEN_2', 3: 'KITCHEN_3' };

/** The seeded kitchen user of station n (kitchen1..3). */
export function kitchenUser(n: 1 | 2 | 3): SeedUser {
  const u = SEED.users.find((x) => x.username === `kitchen${n}`);
  if (!u) throw new Error(`seed user kitchen${n} missing`);
  return u;
}

/** Logs the station's kitchen user in on its KITCHEN terminal. */
export async function kitchenClient(api: ApiClient, terminal: (k: TerminalKey) => TerminalIdentity, n: 1 | 2 | 3): Promise<ApiClient> {
  const u = kitchenUser(n);
  return (await api.withTerminal(terminal(KITCHEN_TERMINAL[n])).loginAs(u.username, passwordFor(u))).client;
}

export function step(c: ApiClient, kotId: string, status: 'PREPARING' | 'READY' | 'HANDED_OVER'): Promise<APIResponse> {
  return c.post(EPK.kotStatus(kotId), { body: { status } });
}

/** Steps a KOT through the listed statuses, failing on any non-200. */
export async function stepAll(c: ApiClient, kotId: string, to: Array<'PREPARING' | 'READY' | 'HANDED_OVER'>): Promise<KitchenKot> {
  let k: KitchenKot | undefined;
  for (const s of to) k = await json<KitchenKot>(await step(c, kotId, s));
  return k!;
}

export async function getKot(c: ApiClient, id: string): Promise<KitchenKot> {
  return json<KitchenKot>(await c.get(EPK.kot(id)));
}

export async function openKots(c: ApiClient, stationId?: string): Promise<KitchenKot[]> {
  return json<KitchenKot[]>(await c.get(EPK.kots, { query: stationId ? { stationId } : {} }));
}

/**
 * A sent dine-in order (cashier) with one item per listed station (default station 1).
 * Returns the order and its KOTs keyed by station number.
 */
export async function sentOrderAt(
  cashier: ApiClient,
  owner: ApiClient,
  stations: Array<1 | 2 | 3> = [1],
  sender: (c: ApiClient, owner: ApiClient) => Promise<Order> = (c, o) => newDineIn(c, o),
): Promise<{ order: Order; kotByStation: Map<number, Order['kots'][number]>; stationIds: Map<number, string> }> {
  let o = await sender(cashier, owner);
  const stationIds = new Map<number, string>();
  for (const n of stations) {
    const st = await stationByNumber(owner, n);
    stationIds.set(n, st.id);
    const item = await createItem(owner, { stationId: st.id });
    o = await addLine(cashier, o, { menuItemId: item.id, qty: 1, note: `note ${n}` });
  }
  const sent = await send(cashier, o);
  const kotByStation = new Map<number, Order['kots'][number]>();
  for (const [n, id] of stationIds) {
    const k = sent.kots.find((x) => x.kitchenStationId === id);
    if (k) kotByStation.set(n, k);
  }
  return { order: sent, kotByStation, stationIds };
}

/** The print agent of a terminal: no token, X-Terminal-Id + X-Device-Token on every call (ADR-009 §2). */
export function agentClient(api: ApiClient, identity: TerminalIdentity, token: string = identity.deviceToken): ApiClient {
  const c = api.withToken(undefined).withTerminal(undefined);
  return new Proxy(c, {
    get(target, prop, recv) {
      if (prop === 'call') {
        return (method: string, path: string, opts: Parameters<ApiClient['call']>[2] = {}) =>
          target.call(method, path, { ...opts, headers: { 'X-Terminal-Id': identity.terminalId, 'X-Device-Token': token, ...(opts.headers ?? {}) } });
      }
      if (prop === 'get' || prop === 'post') {
        const m = prop === 'get' ? 'GET' : 'POST';
        return (path: string, opts: Parameters<ApiClient['call']>[2] = {}) =>
          target.call(m, path, { ...opts, headers: { 'X-Terminal-Id': identity.terminalId, 'X-Device-Token': token, ...(opts.headers ?? {}) } });
      }
      return Reflect.get(target, prop, recv);
    },
  });
}

export function ack(agent: ApiClient, jobId: string, status: 'PRINTED' | 'FAILED', error?: string): Promise<APIResponse> {
  return agent.post(EPK.printAck(jobId), { body: error === undefined ? { status } : { status, error } });
}

export async function testPrint(owner: ApiClient, terminalId: string): Promise<PrintJob> {
  return json<PrintJob>(await owner.post(EPK.testPrint(terminalId)), 201);
}

export const uniqueTag = (): string => randomUUID().slice(0, 6);

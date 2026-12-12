/**
 * M1.3 print queue and print agent (P1-BILL-05 platform part, P1-BILL-07 layout, ADR-003, ADR-009).
 * Contract 0.5.0 paths/printing.yaml. Every test registers its own Cashier POS terminal, so its print queue is private:
 * the "agent" is a client that sends that terminal's X-Terminal-Id + X-Device-Token (utils/kitchen-api agentClient).
 * The 60 s stuck-job rule (needs the server clock) is in serial.spec.ts.
 */
import { test, expect } from '../fixtures/test';
import { passwordFor, userFor } from '../fixtures/seed';
import { type ApiClient, type TerminalIdentity, expectProblem } from '../utils/api-client';
import { EP } from '../utils/endpoints';
import { auditSearch, json, registerTerminalAs, uniqueName } from '../utils/admin-api';
import { EPK, type PrintJob, ack, agentClient, testPrint } from '../utils/kitchen-api';
import { StompClient } from '../utils/stomp';

const ownerCreds = () => ({ username: userFor('owner').username, password: passwordFor(userFor('owner')) });

/** A fresh Cashier POS terminal (own device token, own queue). */
async function freshPos(api: ApiClient, type: 'CASHIER_POS' | 'RECEPTION_POS' = 'CASHIER_POS'): Promise<{ identity: TerminalIdentity; id: string; name: string }> {
  const { identity, terminal } = await registerTerminalAs(api, ownerCreds(), uniqueName(`QA print ${type}`), type);
  return { identity, id: terminal.id, name: terminal.name };
}

test.describe('P1-BILL-05 test receipt and the receipt document (P1-BILL-07 layout)', { tag: '@api' }, () => {
  test('P1-BILL-05-T10 a test print for a Cashier POS queues a TEST job with a 48-column document, a cut and a drawer kick; audited', async ({ api, owner }) => {
    const pos = await freshPos(api);
    const job = await testPrint(owner, pos.id);
    expect(job).toMatchObject({ terminalId: pos.id, terminalName: pos.name, type: 'TEST', attempts: expect.any(Number) });
    expect(['QUEUED', 'SENT']).toContain(job.status);
    const agentView = (await json<PrintJob[]>(await agentClient(api, pos.identity).get(EPK.agentJobs))).find((j) => j.id === job.id);
    const doc = agentView?.document ?? job.document;
    expect(doc?.width).toBe(48);
    const types = (doc?.elements ?? []).map((e) => e.type);
    expect(types).toContain('CUT');
    expect(types).toContain('DRAWER_KICK');
    for (const e of doc?.elements ?? []) {
      if (e.type === 'TEXT' && e.text && !e.large) expect(e.text.length, e.text).toBeLessThanOrEqual(48);
      if (e.type === 'COLUMNS') expect(`${e.left ?? ''} ${e.right ?? ''}`.length, JSON.stringify(e)).toBeLessThanOrEqual(48);
    }
    const rows = (await auditSearch(owner, { entityId: pos.id, size: 20 })).items.concat((await auditSearch(owner, { entityId: job.id, size: 20 })).items);
    expect(rows.length, 'test print audited').toBeGreaterThan(0);
  });

  test('P1-BILL-07-T10 the test receipt says TEST RECEIPT and shows the restaurant name, the terminal name and the date / time (Q55)', async ({ api, owner }) => {
    const pos = await freshPos(api);
    const job = await testPrint(owner, pos.id);
    const doc = (await json<PrintJob[]>(await agentClient(api, pos.identity).get(EPK.agentJobs))).find((j) => j.id === job.id)?.document;
    const text = (doc?.elements ?? []).map((e) => [e.text, e.left, e.right].filter(Boolean).join(' ')).join(String.fromCharCode(10));
    const restaurant = await json<{ name: string }>(await owner.get(EP.settings.restaurant));
    expect(text).toContain('TEST RECEIPT');
    expect(text).toContain(restaurant.name);
    expect(text).toContain(pos.name);
    expect(text).toMatch(/\d{1,2}[-/.]\d{1,2}[-/.]\d{2,4}|\d{4}-\d{2}-\d{2}/); // a date
    expect(text).toMatch(/\d{1,2}:\d{2}/); // a time
    // the sample bill sits between the header and the cut / drawer kick at the end (backend note 2026-12-03)
    const types = (doc?.elements ?? []).map((e) => e.type);
    expect(types.lastIndexOf('CUT')).toBeGreaterThan(types.indexOf('COLUMNS'));
    expect(types.lastIndexOf('DRAWER_KICK')).toBeGreaterThan(types.indexOf('COLUMNS'));
  });

  test('P1-BILL-05-T11 a test print for an ADMIN or KITCHEN terminal is 422; for a deactivated terminal 409; a cashier cannot ask for one (TERMINAL_MANAGE)', async ({ api, owner, apiAs, terminal }) => {
    await expectProblem(await owner.post(EPK.testPrint(terminal('ADMIN').terminalId)), 422);
    await expectProblem(await owner.post(EPK.testPrint(terminal('KITCHEN_1').terminalId)), 422);
    const pos = await freshPos(api);
    await json(await owner.post(EP.deactivateTerminal(pos.id)));
    await expectProblem(await owner.post(EPK.testPrint(pos.id)), 409);
    await expectProblem(await (await apiAs('cashier')).post(EPK.testPrint(terminal('CASHIER_POS').terminalId)), 403);
  });
});

test.describe('P1-BILL-05 print agent identity (ADR-009 §2, §3, §5)', { tag: '@api' }, () => {
  test('P1-BILL-05-T20 the agent lists the QUEUED / SENT jobs of its own terminal only', async ({ api, owner }) => {
    const [a, b] = [await freshPos(api), await freshPos(api)];
    const ja = await testPrint(owner, a.id);
    const jb = await testPrint(owner, b.id);
    const seen = (await json<PrintJob[]>(await agentClient(api, a.identity).get(EPK.agentJobs))).map((j) => j.id);
    expect(seen).toContain(ja.id);
    expect(seen).not.toContain(jb.id);
  });

  test('P1-BILL-05-T21 a wrong device token, an unknown terminal or a deactivated terminal is 401 AGENT_UNAUTHORIZED (same answer)', async ({ api, owner }) => {
    const pos = await freshPos(api);
    await expectProblem(await agentClient(api, pos.identity, 'x'.repeat(43)).get(EPK.agentJobs), 401, 'AGENT_UNAUTHORIZED');
    await expectProblem(await agentClient(api, { terminalId: '00000000-0000-4000-8000-000000000000', deviceToken: pos.identity.deviceToken }).get(EPK.agentJobs), 401, 'AGENT_UNAUTHORIZED');
    expect((await agentClient(api, pos.identity).get(EPK.agentJobs)).status()).toBe(200);
    await json(await owner.post(EP.deactivateTerminal(pos.id)));
    await expectProblem(await agentClient(api, pos.identity).get(EPK.agentJobs), 401, 'AGENT_UNAUTHORIZED');
  });

  test('P1-BILL-05-T22 a user bearer token is not an agent: listAgentPrintJobs without the device headers is refused (400, required header missing)', async ({ owner }) => {
    await expectProblem(await owner.get(EPK.agentJobs), 400);
  });

  test('P1-BILL-05-T23 acknowledging another terminal\'s job is 403 and changes nothing', async ({ api, owner }) => {
    const [a, b] = [await freshPos(api), await freshPos(api)];
    const jb = await testPrint(owner, b.id);
    await expectProblem(await ack(agentClient(api, a.identity), jb.id, 'PRINTED'), 403);
    const still = (await json<PrintJob[]>(await agentClient(api, b.identity).get(EPK.agentJobs))).find((j) => j.id === jb.id);
    expect(['QUEUED', 'SENT']).toContain(still?.status);
  });
});

test.describe('P1-BILL-05 acknowledge, failure, retry (no duplicates)', { tag: '@api' }, () => {
  test('P1-BILL-05-T30 PRINTED leaves the agent queue; a repeated PRINTED is 200 and changes nothing; a PRINTED job never goes back to FAILED', async ({ api, owner }) => {
    const pos = await freshPos(api);
    const agent = agentClient(api, pos.identity);
    const job = await testPrint(owner, pos.id);
    const p1 = await json<PrintJob>(await ack(agent, job.id, 'PRINTED'));
    expect(p1).toMatchObject({ status: 'PRINTED', printedAt: expect.any(String) });
    const p2 = await json<PrintJob>(await ack(agent, job.id, 'PRINTED'));
    expect(p2).toMatchObject({ status: 'PRINTED', printedAt: p1.printedAt });
    const p3 = await json<PrintJob>(await ack(agent, job.id, 'FAILED', 'Paper out'));
    expect(p3.status).toBe('PRINTED');
    expect((await json<PrintJob[]>(await agent.get(EPK.agentJobs))).map((j) => j.id)).not.toContain(job.id);
  });

  test('P1-BILL-05-T31 FAILED needs an error text (422); a FAILED report raises PRINT_FAILED on /topic/pos.alerts and lists the job as FAILED for its POS', async ({ api, owner }) => {
    const pos = await freshPos(api);
    const agent = agentClient(api, pos.identity);
    const u = userFor('cashier');
    const { client: posUser } = await api.withTerminal(pos.identity).loginAs(u.username, passwordFor(u));
    const ws = await StompClient.connect(posUser.token!, pos.identity.terminalId);
    try {
      ws.subscribe('/topic/pos.alerts');
      await new Promise((r) => setTimeout(r, 300));
      const job = await testPrint(owner, pos.id);
      await expectProblem(await ack(agent, job.id, 'FAILED'), 422);
      const f = await json<PrintJob>(await ack(agent, job.id, 'FAILED', 'Printer cover open'));
      expect(f).toMatchObject({ status: 'FAILED', error: 'Printer cover open' });
      const ev = await ws.waitFor((e) => e.event === 'PRINT_FAILED' && e.data.jobId === job.id, 3_000);
      expect(ev.data).toMatchObject({ jobId: job.id, terminalId: pos.id, terminalName: pos.name });
      const failed = await json<PrintJob[]>(await posUser.get(EPK.printJobs, { query: { status: 'FAILED' } }));
      expect(failed.map((j) => j.id)).toContain(job.id);
      expect(failed.every((j) => j.terminalId === pos.id)).toBe(true);
    } finally {
      ws.close();
    }
  });

  test('P1-BILL-05-T32 retry puts a FAILED job back in the queue (QUEUED again, attempts kept); retry of a non-FAILED job is 409; audited', async ({ api, owner }) => {
    const pos = await freshPos(api);
    const agent = agentClient(api, pos.identity);
    const u = userFor('cashier');
    const { client: posUser } = await api.withTerminal(pos.identity).loginAs(u.username, passwordFor(u));
    const job = await testPrint(owner, pos.id);
    await expectProblem(await posUser.post(EPK.printRetry(job.id)), 409, 'ILLEGAL_STATUS_TRANSITION');
    await json(await ack(agent, job.id, 'FAILED', 'Paper out'));
    const r = await json<PrintJob>(await posUser.post(EPK.printRetry(job.id)));
    expect(['QUEUED', 'SENT']).toContain(r.status);
    expect((await json<PrintJob[]>(await agent.get(EPK.agentJobs))).map((j) => j.id)).toContain(job.id);
    const rows = (await auditSearch(owner, { entityId: job.id, size: 20 })).items;
    expect(rows.length, 'retry audited').toBeGreaterThan(0);
  });

  test('P1-BILL-05-T33 a POS sees only its own terminal\'s jobs; another terminal\'s list needs TERMINAL_MANAGE (403 for the cashier, 200 for the owner)', async ({ api, owner }) => {
    const [a, b] = [await freshPos(api), await freshPos(api)];
    await testPrint(owner, b.id);
    const u = userFor('cashier');
    const { client: atA } = await api.withTerminal(a.identity).loginAs(u.username, passwordFor(u));
    await expectProblem(await atA.get(EPK.printJobs, { query: { terminalId: b.id } }), 403);
    const all = await json<PrintJob[]>(await owner.get(EPK.printJobs, { query: { terminalId: b.id } }));
    expect(all.every((j) => j.terminalId === b.id)).toBe(true);
    expect(all.length).toBeGreaterThan(0);
    expect(all.every((j) => j.document === undefined)).toBe(true); // the POS list leaves the document out
  });

  test('P1-BILL-05-T34 a job retried by another terminal\'s cashier is 403 (own terminal only without TERMINAL_MANAGE)', async ({ api, owner }) => {
    const [a, b] = [await freshPos(api), await freshPos(api)];
    const job = await testPrint(owner, b.id);
    await json(await ack(agentClient(api, b.identity), job.id, 'FAILED', 'x'));
    const u = userFor('cashier');
    const { client: atA } = await api.withTerminal(a.identity).loginAs(u.username, passwordFor(u));
    await expectProblem(await atA.post(EPK.printRetry(job.id)), 403);
  });
});

test.describe('P1-BILL-05 getPrintJob (admin test print status)', { tag: '@api' }, () => {
  test('P1-BILL-05-T35 TERMINAL_MANAGE reads any job from any session, also a personal one (the admin test-print status); unknown id 404', async ({ api, owner, apiPersonal }) => {
    const pos = await freshPos(api);
    const job = await testPrint(owner, pos.id);
    const got = await json<PrintJob>(await owner.get(EPK.printJob(job.id)));
    expect(got).toMatchObject({ id: job.id, terminalId: pos.id, type: 'TEST' });
    const personal = await apiPersonal('owner');
    expect((await json<PrintJob>(await personal.get(EPK.printJob(job.id)))).id).toBe(job.id);
    await expectProblem(await owner.get(EPK.printJob('00000000-0000-4000-8000-000000000000')), 404);
  });

  test('P1-BILL-05-T36 BILL_REPRINT reads only the job of its own terminal: the cashier on that POS 200, on another POS 403; Kitchen 403', async ({ api, owner, apiAs }) => {
    const [a, b] = [await freshPos(api), await freshPos(api)];
    const job = await testPrint(owner, a.id);
    const u = userFor('cashier');
    const { client: atA } = await api.withTerminal(a.identity).loginAs(u.username, passwordFor(u));
    const { client: atB } = await api.withTerminal(b.identity).loginAs(u.username, passwordFor(u));
    expect((await json<PrintJob>(await atA.get(EPK.printJob(job.id)))).id).toBe(job.id);
    await expectProblem(await atB.get(EPK.printJob(job.id)), 403);
    await expectProblem(await (await apiAs('kitchen')).get(EPK.printJob(job.id)), 403);
  });
});

test.describe('P1-BILL-05 agent STOMP (ADR-009 §4)', { tag: '@api' }, () => {
  test('P1-BILL-05-T40 an agent CONNECTs with its device headers, subscribes to its own /topic/print.{terminal} and receives PRINT_JOB for a new job', async ({ api, owner }) => {
    const pos = await freshPos(api);
    const ws = await StompClient.connectWithHeaders({ 'X-Terminal-Id': pos.identity.terminalId, 'X-Device-Token': pos.identity.deviceToken });
    try {
      ws.subscribe(`/topic/print.${pos.id}`);
      await new Promise((r) => setTimeout(r, 300));
      const job = await testPrint(owner, pos.id);
      const ev = await ws.waitFor((e) => e.event === 'PRINT_JOB' && JSON.stringify(e.data).includes(job.id), 3_000);
      expect(JSON.stringify(ev.data)).toContain(job.id);
    } finally {
      ws.close();
    }
  });

  test('P1-BILL-05-T41 an agent subscribing to ANOTHER terminal\'s print topic gets an ERROR frame', async ({ api }) => {
    const [a, b] = [await freshPos(api), await freshPos(api)];
    const ws = await StompClient.connectWithHeaders({ 'X-Terminal-Id': a.identity.terminalId, 'X-Device-Token': a.identity.deviceToken });
    try {
      ws.subscribe(`/topic/print.${b.id}`);
      await ws.waitForError(3_000);
    } finally {
      ws.close();
    }
  });

  test('P1-BILL-05-T42 a user bearer token cannot subscribe to a print topic (ERROR frame); a wrong device token cannot CONNECT', async ({ api, apiAs }) => {
    const pos = await freshPos(api);
    const c = await apiAs('cashier');
    const ws = await StompClient.connect(c.token!, c.terminal?.terminalId);
    try {
      ws.subscribe(`/topic/print.${pos.id}`);
      await ws.waitForError(3_000);
    } finally {
      ws.close();
    }
    await expect(StompClient.connectWithHeaders({ 'X-Terminal-Id': pos.identity.terminalId, 'X-Device-Token': 'y'.repeat(43) }, 5_000)).rejects.toThrow();
  });
});

test.describe('P1-BILL-05 agent behaviour (print-agent/ project)', () => {
  test('P1-BILL-05-T50 ESC/POS bytes (80 mm, 48 columns, cut, drawer kick), one print per job id, no reprint after restart, reconnect', async () => {
    test.fixme(true, 'Covered by the print-agent unit tests (fake printer sink / dry-run file); real printer on site in M1.6 (Q-M13-1). QA reviews those results at the gate.');
  });
});

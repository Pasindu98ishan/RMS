/**
 * Mock print queue (contract 0.5.0, ADR-003 / ADR-009). A pretend agent moves each job QUEUED -> SENT ->
 * PRINTED about a second apart, or FAILED (with PRINT_FAILED) while rmsMock.printerFails(true) is set.
 * The agent's own operations (ack, queue) are mocked too, for completeness; the browser never calls them.
 */
import type { PrintJob, ReceiptDocument } from '@/api/types'
import { audit, db, newId, nowIso, persist } from '../db'
import { publishPrintFailed } from '../events'
import { http, latency, mustCaller, notFound, problem, validation } from '../http'

const PRINTER_TYPES = ['CASHIER_POS', 'RECEPTION_POS']
const STEP_MS = 900

function testReceipt(terminalName: string): ReceiptDocument {
  const at = new Date().toISOString().slice(0, 16).replace('T', ' ')
  return {
    version: 1,
    width: 48,
    elements: [
      { type: 'TEXT', text: 'SANTHULA HOTEL', align: 'CENTER', bold: true, large: true },
      { type: 'TEXT', text: 'Netolpitiya', align: 'CENTER' },
      { type: 'TEXT', text: '*** TEST RECEIPT ***', align: 'CENTER', bold: true },
      { type: 'RULE' },
      { type: 'COLUMNS', left: 'Terminal', right: terminalName },
      { type: 'COLUMNS', left: 'Time (UTC)', right: at },
      { type: 'RULE' },
      { type: 'COLUMNS', left: '2 x Chicken Fried Rice', right: '1,700.00' },
      { type: 'COLUMNS', left: '1 x Lime Juice', right: '350.00' },
      { type: 'RULE' },
      { type: 'COLUMNS', left: 'TOTAL', right: '2,050.00' },
      { type: 'FEED', lines: 2 },
      { type: 'TEXT', text: 'Thank you!', align: 'CENTER' },
      { type: 'CUT' },
      { type: 'DRAWER_KICK' },
    ],
  }
}

/** The job without its document (what the POS list returns). */
function listOut(j: PrintJob): PrintJob {
  // eslint-disable-next-line @typescript-eslint/no-unused-vars
  const { document, ...rest } = j
  return rest
}

/** The pretend agent: SENT after a moment, then PRINTED or FAILED. */
function simulateAgent(jobId: string): void {
  setTimeout(() => {
    const j = db.printJobs.find((x) => x.id === jobId)
    if (!j || j.status !== 'QUEUED') return
    j.status = 'SENT'
    j.sentAt = nowIso()
    j.attempts += 1
    persist()
    setTimeout(() => {
      const k = db.printJobs.find((x) => x.id === jobId)
      if (!k || k.status !== 'SENT') return
      if (db.printerFails[k.terminalId]) {
        k.status = 'FAILED'
        k.error = 'Printer offline or out of paper (mock)'
        persist()
        publishPrintFailed(k)
      } else {
        k.status = 'PRINTED'
        k.printedAt = nowIso()
        delete k.error
        persist()
      }
    }, STEP_MS)
  }, STEP_MS)
}

export const printingHandlers = [
  http.post('/terminals/{terminalId}/test-print', async ({ params, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const t = db.terminals.find((x) => x.id === params.terminalId)
    if (!t) return response.untyped(notFound('terminal'))
    if (!PRINTER_TYPES.includes(t.type))
      return response.untyped(
        validation([
          { field: 'terminalId', message: 'Only cashier and reception POS terminals have a receipt printer' },
        ]),
      )
    if (!t.active) return response.untyped(problem(409, 'TERMINAL_INACTIVE', 'This terminal is deactivated.'))
    const job: PrintJob = {
      id: newId(),
      terminalId: t.id,
      terminalName: t.name,
      type: 'TEST',
      status: 'QUEUED',
      attempts: 0,
      document: testReceipt(t.name),
      createdAt: nowIso(),
    }
    db.printJobs.unshift(job)
    db.printJobs = db.printJobs.slice(0, 200)
    audit('CREATE', 'PRINT_JOB', {
      actor: c.user,
      terminal: c.terminal,
      entityId: job.id,
      after: { type: 'TEST', terminal: t.name },
    })
    persist()
    simulateAgent(job.id)
    return response(201).json(listOut(job))
  }),

  http.get('/print-jobs', async ({ query, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const asked = query.get('terminalId')
    const own = c.terminal?.id
    const perms = db.accessTokens[request.headers.get('Authorization')?.slice(7) ?? '']?.permissions ?? []
    if (asked && asked !== own && !perms.includes('TERMINAL_MANAGE'))
      return response.untyped(problem(403, 'FORBIDDEN', 'You may see the print jobs of this terminal only.'))
    const terminalId = asked ?? own
    const status = query.get('status')
    const size = Math.min(200, Math.max(1, Number(query.get('size') ?? 50) || 50))
    const list = db.printJobs
      .filter((j) => j.terminalId === terminalId && (!status || j.status === status))
      .sort((a, b) => b.createdAt.localeCompare(a.createdAt))
      .slice(0, size)
      .map(listOut)
    return response(200).json(list)
  }),

  http.get('/print-jobs/{jobId}', async ({ params, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const j = db.printJobs.find((x) => x.id === params.jobId)
    if (!j) return response.untyped(notFound('print job'))
    const perms = db.accessTokens[request.headers.get('Authorization')?.slice(7) ?? '']?.permissions ?? []
    if (!perms.includes('TERMINAL_MANAGE') && j.terminalId !== c.terminal?.id)
      return response.untyped(problem(403, 'FORBIDDEN', 'This job belongs to another terminal.'))
    return response(200).json(listOut(j))
  }),

  http.post('/print-jobs/{jobId}/retry', async ({ params, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const j = db.printJobs.find((x) => x.id === params.jobId)
    if (!j) return response.untyped(notFound('print job'))
    const perms = db.accessTokens[request.headers.get('Authorization')?.slice(7) ?? '']?.permissions ?? []
    if (j.terminalId !== c.terminal?.id && !perms.includes('TERMINAL_MANAGE'))
      return response.untyped(problem(403, 'FORBIDDEN', 'This job belongs to another terminal.'))
    if (j.status !== 'FAILED')
      return response.untyped(problem(409, 'ILLEGAL_STATUS_TRANSITION', 'Only a failed job can be retried.'))
    j.status = 'QUEUED'
    delete j.error
    audit('UPDATE', 'PRINT_JOB', {
      actor: c.user,
      terminal: c.terminal,
      entityId: j.id,
      after: { retry: true },
    })
    persist()
    simulateAgent(j.id)
    return response(200).json(listOut(j))
  }),

  // ---- the print agent's calls (X-Terminal-Id + X-Device-Token); never used by the web app
  http.post('/print-jobs/{jobId}/ack', async ({ params, request, response }) => {
    const t = agentTerminal(request)
    if (!t) return response.untyped(problem(401, 'AGENT_UNAUTHORIZED', 'Unknown terminal or device token.'))
    const j = db.printJobs.find((x) => x.id === params.jobId)
    if (!j) return response.untyped(notFound('print job'))
    if (j.terminalId !== t.id)
      return response.untyped(problem(403, 'FORBIDDEN', 'This job belongs to another terminal.'))
    const body = await request.json()
    if (j.status !== 'PRINTED') {
      j.status = body.status
      if (body.status === 'FAILED') {
        j.error = body.error ?? 'Print failed'
        publishPrintFailed(j)
      } else j.printedAt = nowIso()
      persist()
    }
    return response(200).json(j)
  }),

  http.get('/print-agent/jobs', async ({ request, response }) => {
    const t = agentTerminal(request)
    if (!t) return response.untyped(problem(401, 'AGENT_UNAUTHORIZED', 'Unknown terminal or device token.'))
    return response(200).json(
      db.printJobs
        .filter((j) => j.terminalId === t.id && (j.status === 'QUEUED' || j.status === 'SENT'))
        .sort((a, b) => a.createdAt.localeCompare(b.createdAt)),
    )
  }),
]

function agentTerminal(request: Request) {
  const id = request.headers.get('X-Terminal-Id')
  const token = request.headers.get('X-Device-Token')
  return db.terminals.find((t) => t.id === id && t.deviceToken === token && t.active) ?? null
}

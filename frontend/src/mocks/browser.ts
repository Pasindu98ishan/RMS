import { getResponse } from 'msw'
import { setupWorker } from 'msw/browser'
import { handlers } from './handlers'
import { db, expireAccessTokens, persist, resetDb } from './db'
import { mockCancelLine, startKitchenScheduler } from './handlers/kitchen'
import { mockMarkReady } from './handlers/orders'
import { seedTerminals } from './seed'

export const worker = setupWorker(...handlers)

declare global {
  interface Window {
    /** Dev helpers for the mock backend (console). */
    rmsMock?: {
      reset(): void
      expireAccessTokens(): void
      /** Every open KOT of order N becomes READY, as if each kitchen tapped Ready (fires ORDER_READY). */
      markReady(orderNo: number): boolean
      /** Line N of order M is cancelled after it was sent: the KDS strikes it through with an alert. */
      cancelLine(orderNo: number, lineNo: number): boolean
      /** Refuse (true) or accept again (false) the heartbeats of kitchen N: try the POS offline banner. */
      pauseHeartbeat(stationNumber: number, paused?: boolean): boolean
      /** Make test prints fail (true) or print (false) on every POS terminal. */
      printerFails(fail?: boolean): void
      db: typeof db
    }
  }
}

export async function startMocks(): Promise<void> {
  try {
    await worker.start({
      onUnhandledRequest(request, print) {
        if (new URL(request.url).pathname.startsWith('/api/')) print.warning()
      },
      quiet: false,
    })
  } catch (e) {
    // Some embedded browsers refuse service workers; answer /api calls in-page with the same handlers.
    console.warn('[rms] MSW service worker unavailable, using in-page fetch mocks instead.', e)
    installFetchFallback()
  }
  window.rmsMock = {
    reset: resetDb,
    expireAccessTokens,
    markReady: (orderNo: number) => {
      const o = db.orders.find((x) => x.orderNo === orderNo && x.status !== 'MERGED')
      return o ? mockMarkReady(o.id) : false
    },
    cancelLine: mockCancelLine,
    pauseHeartbeat: (stationNumber: number, paused = true) => {
      const s = db.stations.find((x) => x.number === stationNumber)
      if (!s) return false
      db.heartbeatPaused[s.id] = paused
      persist()
      return true
    },
    printerFails: (fail = true) => {
      for (const t of db.terminals) db.printerFails[t.id] = fail
      persist()
    },
    db,
  }
  startKitchenScheduler()
  console.info('[rms] Mock API active (VITE_USE_MOCKS). rmsMock.reset() restores the seed data.')
}

function installFetchFallback(): void {
  const realFetch = window.fetch.bind(window)
  window.fetch = async (input: RequestInfo | URL, init?: RequestInit) => {
    const request = new Request(input, init)
    if (!new URL(request.url).pathname.startsWith('/api/')) return realFetch(input, init)
    const response = await getResponse(handlers, request)
    return response ?? new Response(null, { status: 404 })
  }
}

/** Seeded terminals the mock tools on /setup/terminal can adopt (device token included). */
export function seededTerminals() {
  const live = new Map(db.terminals.map((t) => [t.id, t]))
  return seedTerminals()
    .map((t) => live.get(t.id))
    .filter((t): t is NonNullable<typeof t> => Boolean(t && t.active))
}

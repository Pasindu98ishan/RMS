/**
 * Minimal STOMP 1.2 client over Node's built-in WebSocket (Node 22+), for the live-update tests (P1-DIN-04,
 * `/topic/pos.orders`). Contract: openapi.yaml `x-websocket-events` (endpoint /ws, CONNECT header
 * `Authorization: Bearer <accessToken>`, envelope {event, id, at, data}).
 * The URL defaults to `<origin of RMS_API_URL>/ws`; set RMS_WS_URL to override (e.g. a SockJS `/ws/websocket`).
 */
import { env } from './env';

export interface StompEnvelope<T = Record<string, unknown>> {
  event: string;
  id: string;
  at: string;
  data: T;
}

const NUL = String.fromCharCode(0);
const LF = String.fromCharCode(10);

export function wsUrl(): string {
  if (process.env.RMS_WS_URL) return process.env.RMS_WS_URL;
  const u = new URL(env.apiUrl);
  return `${u.protocol === 'https:' ? 'wss' : 'ws'}://${u.host}/ws`;
}

function frame(command: string, headers: Record<string, string>, body = ''): string {
  return `${command}${LF}${Object.entries(headers).map(([k, v]) => `${k}:${v}`).join(LF)}${LF}${LF}${body}${NUL}`;
}

function parse(raw: string): { command: string; headers: Record<string, string>; body: string } | null {
  const text = raw.replace(new RegExp(`${NUL}$`), '');
  if (!text.trim()) return null; // heart-beat
  const split = text.indexOf(`${LF}${LF}`);
  const head = (split < 0 ? text : text.slice(0, split)).split(LF).map((l) => l.replace(/\r$/, ''));
  const headers: Record<string, string> = {};
  for (const l of head.slice(1)) {
    const i = l.indexOf(':');
    if (i > 0) headers[l.slice(0, i)] = l.slice(i + 1);
  }
  return { command: head[0], headers, body: split < 0 ? '' : text.slice(split + 2) };
}

export class StompClient {
  private ws!: WebSocket;
  readonly messages: Array<{ destination: string; envelope: StompEnvelope }> = [];
  private waiters: Array<() => void> = [];
  error: string | null = null;

  static async connect(accessToken: string, terminalId?: string, timeoutMs = 10_000): Promise<StompClient> {
    const c = new StompClient();
    const headers: Record<string, string> = { Authorization: `Bearer ${accessToken}` };
    if (terminalId) headers['X-Terminal-Id'] = terminalId;
    await c.open(headers, timeoutMs);
    return c;
  }

  /** CONNECT with custom headers, e.g. the print agent's X-Terminal-Id + X-Device-Token (ADR-009 §4). */
  static async connectWithHeaders(headers: Record<string, string>, timeoutMs = 10_000): Promise<StompClient> {
    const c = new StompClient();
    await c.open(headers, timeoutMs);
    return c;
  }

  private open(extra: Record<string, string>, timeoutMs: number): Promise<void> {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`STOMP CONNECT to ${wsUrl()} timed out`)), timeoutMs);
      this.ws = new WebSocket(wsUrl(), ['v12.stomp']);
      this.ws.onopen = () => {
        this.ws.send(frame('CONNECT', { 'accept-version': '1.2', host: new URL(wsUrl()).host, 'heart-beat': '0,0', ...extra }));
      };
      this.ws.onerror = () => {
        clearTimeout(timer);
        reject(new Error(`WebSocket error on ${wsUrl()}`));
      };
      this.ws.onmessage = (ev) => {
        for (const part of String(ev.data).split(NUL)) {
          const f = parse(part);
          if (!f) continue;
          if (f.command === 'CONNECTED') {
            clearTimeout(timer);
            resolve();
          } else if (f.command === 'ERROR') {
            this.error = `${f.headers.message ?? ''} ${f.body}`.trim();
            clearTimeout(timer);
            reject(new Error(`STOMP ERROR: ${this.error}`));
          } else if (f.command === 'MESSAGE') {
            try {
              this.messages.push({ destination: f.headers.destination ?? '', envelope: JSON.parse(f.body) as StompEnvelope });
            } catch {
              /* not JSON: ignore */
            }
            this.waiters.splice(0).forEach((w) => w());
          }
        }
      };
    });
  }

  subscribe(destination: string, id = `sub-${this.messages.length}-${Date.now()}`): void {
    this.ws.send(frame('SUBSCRIBE', { id, destination, ack: 'auto' }));
  }

  /** Waits until a message matching `pred` has arrived (already received ones count). */
  async waitFor<T = Record<string, unknown>>(pred: (e: StompEnvelope) => boolean, timeoutMs = 5_000): Promise<StompEnvelope<T>> {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const hit = this.messages.find((m) => pred(m.envelope));
      if (hit) return hit.envelope as StompEnvelope<T>;
      const left = deadline - Date.now();
      if (left <= 0) throw new Error(`no matching STOMP message within ${timeoutMs} ms; got ${JSON.stringify(this.messages.map((m) => m.envelope.event))}`);
      await new Promise<void>((r) => {
        const t = setTimeout(r, left);
        this.waiters.push(() => {
          clearTimeout(t);
          r();
        });
      });
    }
  }

  /** Waits until the broker has sent an ERROR frame (e.g. a refused SUBSCRIBE). */
  async waitForError(timeoutMs = 3_000): Promise<string> {
    const deadline = Date.now() + timeoutMs;
    while (!this.error) {
      if (Date.now() > deadline) throw new Error(`no STOMP ERROR frame within ${timeoutMs} ms`);
      await new Promise((r) => setTimeout(r, 50));
    }
    return this.error;
  }

  close(): void {
    try {
      this.ws.send(frame('DISCONNECT', {}));
      this.ws.close();
    } catch {
      /* already closed */
    }
  }
}

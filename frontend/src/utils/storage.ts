/** localStorage helpers that never throw (private mode, blocked storage). */

/**
 * Mock mode only: the terminal and the session are kept per browser tab (sessionStorage), so a POS
 * tab and a KDS tab in one browser can be different terminals and see each other through the mock
 * event channel. A new tab starts as the last device set up and asks for a login. The real app keeps
 * one device identity per browser (localStorage only).
 */
function perTab(key: string): boolean {
  return __RMS_USE_MOCKS__ && (key === STORAGE_KEYS.terminal || key === STORAGE_KEYS.session)
}

/** Mock mode: a session never carries over to another tab (it belongs to that tab's terminal). */
function tabOnly(key: string): boolean {
  return __RMS_USE_MOCKS__ && key === STORAGE_KEYS.session
}

export function readJson<T>(key: string): T | null {
  try {
    const tab = perTab(key) ? sessionStorage.getItem(key) : null
    const raw = tabOnly(key) ? tab : (tab ?? localStorage.getItem(key))
    return raw ? (JSON.parse(raw) as T) : null
  } catch {
    return null
  }
}

export function writeJson(key: string, value: unknown): void {
  try {
    const raw = JSON.stringify(value)
    if (perTab(key)) sessionStorage.setItem(key, raw)
    if (!tabOnly(key)) localStorage.setItem(key, raw)
  } catch {
    /* storage unavailable: the value lives in memory only */
  }
}

export function removeKey(key: string): void {
  try {
    if (perTab(key)) sessionStorage.removeItem(key)
    localStorage.removeItem(key)
  } catch {
    /* ignore */
  }
}

export const STORAGE_KEYS = {
  /** This device's terminal registration (terminalId + deviceToken). */
  terminal: 'rms.terminal',
  /** Tokens of the logged-in session (survives a reload so KDS screens stay logged in). */
  session: 'rms.session',
} as const

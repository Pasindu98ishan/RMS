/**
 * Alert sounds made with the Web Audio API (no audio files to cache or load). Browsers keep audio
 * blocked until the user taps the page once, so `unlock()` must run inside a tap (decision 11).
 */
export type SoundKind = 'ticket' | 'ready' | 'alert'

export interface SoundPlayer {
  /** Resumes audio after a user gesture. Resolves true when sound can play. */
  unlock(): Promise<boolean>
  /** True once audio is allowed. */
  readonly running: boolean
  play(kind: SoundKind): void
}

/** [frequency Hz, start s, length s] per tone. */
const TUNES: Record<SoundKind, Array<[number, number, number]>> = {
  // New ticket on the KDS: a two-tone ding.
  ticket: [
    [880, 0, 0.18],
    [1320, 0.2, 0.3],
  ],
  // Order ready on the POS: three rising tones.
  ready: [
    [660, 0, 0.15],
    [880, 0.17, 0.15],
    [1175, 0.34, 0.35],
  ],
  // Kitchen offline / line cancelled / print failed: low-high, three times.
  alert: [
    [440, 0, 0.18],
    [880, 0.2, 0.18],
    [440, 0.4, 0.18],
    [880, 0.6, 0.18],
    [440, 0.8, 0.18],
    [880, 1.0, 0.3],
  ],
}

type AudioCtor = typeof AudioContext

export function createWebAudioPlayer(Ctor?: AudioCtor): SoundPlayer {
  const C =
    Ctor ??
    (typeof window !== 'undefined'
      ? (window.AudioContext ?? (window as unknown as { webkitAudioContext?: AudioCtor }).webkitAudioContext)
      : undefined)
  let ctx: AudioContext | null = null

  function context(): AudioContext | null {
    if (!C) return null
    if (!ctx) {
      try {
        ctx = new C()
      } catch {
        return null
      }
    }
    return ctx
  }

  return {
    get running() {
      return ctx?.state === 'running'
    },
    async unlock() {
      const c = context()
      if (!c) return false
      try {
        if (c.state !== 'running') await c.resume()
      } catch {
        return false
      }
      return c.state === 'running'
    },
    play(kind) {
      const c = ctx
      if (!c || c.state !== 'running') return
      const t0 = c.currentTime + 0.02
      for (const [freq, start, len] of TUNES[kind]) {
        const osc = c.createOscillator()
        const gain = c.createGain()
        osc.type = 'sine'
        osc.frequency.value = freq
        gain.gain.setValueAtTime(0.0001, t0 + start)
        gain.gain.exponentialRampToValueAtTime(0.5, t0 + start + 0.02)
        gain.gain.exponentialRampToValueAtTime(0.0001, t0 + start + len)
        osc.connect(gain).connect(c.destination)
        osc.start(t0 + start)
        osc.stop(t0 + start + len + 0.05)
      }
    },
  }
}

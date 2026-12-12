import { defineStore } from 'pinia'
import { ref } from 'vue'
import { createWebAudioPlayer, type SoundKind, type SoundPlayer } from '@/utils/sound'

type PlayerFactory = () => SoundPlayer

let factory: PlayerFactory = () => createWebAudioPlayer()

/** Tests inject a fake player. */
export function setSoundPlayerFactory(f: PlayerFactory | null): void {
  factory = f ?? (() => createWebAudioPlayer())
}

const MUTE_KEY = 'rms.sound.muted'

function readMuted(): boolean {
  try {
    return sessionStorage.getItem(MUTE_KEY) === '1'
  } catch {
    return false
  }
}

function writeMuted(v: boolean): void {
  try {
    if (v) sessionStorage.setItem(MUTE_KEY, '1')
    else sessionStorage.removeItem(MUTE_KEY)
  } catch {
    /* memory only */
  }
}

/**
 * Alert sounds for the POS and the KDS (decision 11, Q-M13-2). Audio starts blocked: the screens show
 * "Tap to enable sound" until the first tap anywhere unlocks it. Mute lasts for the browser session.
 * `repeat` plays a sound now and every `everyMs` until `stopRepeat` (a kitchen that stays offline).
 */
export const useSoundStore = defineStore('sound', () => {
  const player = factory()
  const enabled = ref(player.running)
  const muted = ref(readMuted())
  const repeats = new Map<string, ReturnType<typeof setInterval>>()
  let listening = false

  async function unlock(): Promise<boolean> {
    enabled.value = await player.unlock()
    if (enabled.value) removeListeners()
    return enabled.value
  }

  const onGesture = () => void unlock()

  function removeListeners() {
    if (!listening || typeof window === 'undefined') return
    window.removeEventListener('pointerdown', onGesture, true)
    window.removeEventListener('keydown', onGesture, true)
    listening = false
  }

  /** The first tap or key press anywhere on the page enables sound. */
  function listenForGesture() {
    if (listening || enabled.value || typeof window === 'undefined') return
    window.addEventListener('pointerdown', onGesture, true)
    window.addEventListener('keydown', onGesture, true)
    listening = true
  }

  function setMuted(v: boolean) {
    muted.value = v
    writeMuted(v)
  }

  /** Plays unless muted or still blocked. Returns whether it played. */
  function play(kind: SoundKind): boolean {
    if (muted.value || !enabled.value) return false
    player.play(kind)
    return true
  }

  function repeat(key: string, kind: SoundKind, everyMs = 30_000) {
    if (repeats.has(key)) return
    play(kind)
    repeats.set(
      key,
      setInterval(() => play(kind), everyMs),
    )
  }

  function stopRepeat(key: string) {
    const id = repeats.get(key)
    if (id !== undefined) clearInterval(id)
    repeats.delete(key)
  }

  function stopAll() {
    for (const key of [...repeats.keys()]) stopRepeat(key)
  }

  return { enabled, muted, unlock, listenForGesture, setMuted, play, repeat, stopRepeat, stopAll }
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { mount } from '@vue/test-utils'
import SoundPrompt from '@/components/SoundPrompt.vue'
import { setSoundPlayerFactory, useSoundStore } from '../sound'
import type { SoundKind, SoundPlayer } from '@/utils/sound'

/** A player that starts blocked, like a browser before the first tap. */
function fakePlayer() {
  const played: SoundKind[] = []
  let running = false
  const player: SoundPlayer = {
    get running() {
      return running
    },
    unlock: vi.fn(async () => {
      running = true
      return true
    }),
    play: (k) => played.push(k),
  }
  return { player, played }
}

describe('sound (decision 11)', () => {
  let fake: ReturnType<typeof fakePlayer>

  beforeEach(() => {
    sessionStorage.clear()
    fake = fakePlayer()
    setSoundPlayerFactory(() => fake.player)
    setActivePinia(createPinia())
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
    setSoundPlayerFactory(null)
  })

  it('P1-KDS-03 plays nothing until a tap enables sound, then plays', async () => {
    const s = useSoundStore()
    expect(s.enabled).toBe(false)
    expect(s.play('ready')).toBe(false)
    await s.unlock()
    expect(s.enabled).toBe(true)
    expect(s.play('ready')).toBe(true)
    expect(fake.played).toEqual(['ready'])
  })

  it('the first tap anywhere on the page enables sound', async () => {
    const s = useSoundStore()
    s.listenForGesture()
    window.dispatchEvent(new Event('pointerdown'))
    await vi.waitFor(() => expect(s.enabled).toBe(true))
    expect(fake.player.unlock).toHaveBeenCalledTimes(1)
  })

  it('Q-M13-2 mute holds for the session', async () => {
    const s = useSoundStore()
    await s.unlock()
    s.setMuted(true)
    expect(s.play('ticket')).toBe(false)
    expect(sessionStorage.getItem('rms.sound.muted')).toBe('1')
    setActivePinia(createPinia())
    expect(useSoundStore().muted).toBe(true)
  })

  it('P1-KDS-06 repeats an alert every 30 s until stopped', async () => {
    const s = useSoundStore()
    await s.unlock()
    s.repeat('k', 'alert', 30_000)
    s.repeat('k', 'alert', 30_000) // already repeating: no second timer
    expect(fake.played).toEqual(['alert'])
    vi.advanceTimersByTime(60_000)
    expect(fake.played).toEqual(['alert', 'alert', 'alert'])
    s.stopRepeat('k')
    vi.advanceTimersByTime(60_000)
    expect(fake.played).toHaveLength(3)
  })

  it('shows "Tap to enable sound" until enabled', async () => {
    const w = mount(SoundPrompt, { props: { testid: 'kds-sound-enable' } })
    const btn = w.get('[data-testid="kds-sound-enable"]')
    expect(btn.text()).toContain('Tap to enable sound')
    await btn.trigger('click')
    await vi.waitFor(() => expect(w.find('[data-testid="kds-sound-enable"]').exists()).toBe(false))
    expect(w.emitted('enabled')).toHaveLength(1)
    w.unmount()
  })
})

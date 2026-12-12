import { onBeforeUnmount, onMounted, ref } from 'vue'

interface WakeLockSentinelLike {
  released: boolean
  release(): Promise<void>
}

interface NavigatorWithWakeLock {
  wakeLock?: { request(type: 'screen'): Promise<WakeLockSentinelLike> }
}

/**
 * Keeps the screen on while the component is mounted (KDS, decision 12). The browser drops the lock
 * when the page is hidden, so it is taken again when the page is visible. No-op where unsupported.
 */
export function useWakeLock() {
  const active = ref(false)
  let sentinel: WakeLockSentinelLike | null = null
  const nav = (typeof navigator === 'undefined' ? {} : navigator) as NavigatorWithWakeLock

  async function acquire() {
    if (!nav.wakeLock || document.visibilityState !== 'visible') return
    if (sentinel && !sentinel.released) return
    try {
      sentinel = await nav.wakeLock.request('screen')
      active.value = true
    } catch {
      active.value = false
    }
  }

  const onVisible = () => {
    if (document.visibilityState === 'visible') void acquire()
  }

  onMounted(() => {
    void acquire()
    document.addEventListener('visibilitychange', onVisible)
  })
  onBeforeUnmount(() => {
    document.removeEventListener('visibilitychange', onVisible)
    void sentinel?.release().catch(() => undefined)
    sentinel = null
    active.value = false
  })

  return { active, supported: Boolean(nav.wakeLock) }
}

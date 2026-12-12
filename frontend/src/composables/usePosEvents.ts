import { onBeforeUnmount, onMounted } from 'vue'
import { useRealtimeStore } from '@/stores/realtime'
import { POS_TOPIC, type RealtimeMessage } from '@/realtime/types'

/**
 * Subscribes a screen to /topic/pos.orders while it is mounted. `reload` runs (debounced) for every
 * relevant event and after a reconnect. Alerts (/topic/pos.alerts) are handled by the POS alerts store.
 */
export function usePosEvents(
  reload: (last: RealtimeMessage) => void | Promise<void>,
  relevant: (m: RealtimeMessage) => boolean = () => true,
  debounceMs = 250,
) {
  const rt = useRealtimeStore()
  let timer: ReturnType<typeof setTimeout> | undefined
  let off: (() => void) | undefined

  onMounted(() => {
    off = rt.subscribe((m) => {
      if (m.kind === 'event' && (m.topic !== POS_TOPIC || !relevant(m))) return
      clearTimeout(timer)
      timer = setTimeout(() => void reload(m), debounceMs)
    })
  })
  onBeforeUnmount(() => {
    clearTimeout(timer)
    off?.()
  })
}

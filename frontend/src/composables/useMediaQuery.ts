import { onBeforeUnmount, onMounted, ref } from 'vue'

/** Tracks a CSS media query (for layout decisions the CSS alone cannot make, e.g. tabs vs side column). */
export function useMediaQuery(query: string, fallback = false) {
  const mql =
    typeof window !== 'undefined' && typeof window.matchMedia === 'function' ? window.matchMedia(query) : null
  const matches = ref(mql ? mql.matches : fallback)
  const onChange = (e: { matches: boolean }) => {
    matches.value = e.matches
  }
  onMounted(() => {
    if (!mql) return
    matches.value = mql.matches
    mql.addEventListener?.('change', onChange)
  })
  onBeforeUnmount(() => mql?.removeEventListener?.('change', onChange))
  return matches
}

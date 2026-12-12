<script setup lang="ts">
/**
 * CR-2 (owner decision 2026-12-12): one row of equal, full-height tickets, oldest first on the left.
 * As many cards as fit at 290 px or more (4 at 1280 px); more tickets scroll the rail sideways (touch
 * swipe, snap per card). The count of off-screen tickets goes to the KDS store; the kitchen header
 * shows it as "N more tickets →" (a tap scrolls to the next one), so nothing covers a card.
 */
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useKdsStore } from '@/stores/kds'
import { railColumns, ticketsBeyond } from './kdsLogic'

const props = defineProps<{ count: number; testid: string }>()

const kds = useKdsStore()
const wrap = ref<HTMLElement | null>(null)
const cols = ref(4)
const more = ref(0)

function measure() {
  const el = wrap.value
  if (!el) return
  cols.value = railColumns(el.clientWidth)
  const grid = el.firstElementChild as HTMLElement | null
  const rights = [...(grid?.children ?? [])].map((c) => {
    const h = c as HTMLElement
    return h.offsetLeft + h.offsetWidth
  })
  more.value = ticketsBeyond(rights, el.scrollLeft + el.clientWidth)
  kds.setRail(more.value, showNext)
}

/** Scrolls so the first ticket past the right edge becomes the last one in view. */
function showNext() {
  const el = wrap.value
  const grid = el?.firstElementChild as HTMLElement | null
  if (!el || !grid) return
  const visibleRight = el.scrollLeft + el.clientWidth
  const next = [...grid.children]
    .map((c) => c as HTMLElement)
    .find((c) => c.offsetLeft + c.offsetWidth > visibleRight + 1)
  if (!next) return
  const left = next.offsetLeft + next.offsetWidth - el.clientWidth
  if (typeof el.scrollTo === 'function') el.scrollTo({ left, behavior: 'smooth' })
  else el.scrollLeft = left
  measure()
}

defineExpose({ showNext })

let observer: ResizeObserver | null = null
onMounted(() => {
  measure()
  if (typeof ResizeObserver !== 'undefined' && wrap.value) {
    observer = new ResizeObserver(() => measure())
    observer.observe(wrap.value)
  }
})
onBeforeUnmount(() => {
  observer?.disconnect()
  kds.setRail(0, null)
})
watch(
  () => props.count,
  () => void nextTick(measure),
)
</script>

<template>
  <div class="rail-box">
    <div ref="wrap" class="rail" :style="{ '--kds-cols': cols }" @scroll.passive="measure">
      <div class="row" :data-testid="testid">
        <slot />
      </div>
    </div>
  </div>
</template>

<style scoped>
.rail-box {
  position: relative;
  flex: 1;
  min-height: 0;
  display: flex;
}

.rail {
  flex: 1;
  min-width: 0;
  overflow-x: auto;
  overflow-y: hidden;
  scroll-snap-type: x mandatory;
  overscroll-behavior-x: contain;
  scrollbar-width: thin;
}

.row {
  --gap: 14px;
  height: 100%;
  display: grid;
  grid-auto-flow: column;
  grid-auto-columns: calc((100% - (var(--kds-cols) - 1) * var(--gap)) / var(--kds-cols));
  grid-template-rows: 100%;
  gap: var(--gap);
}

.row > :deep(*) {
  scroll-snap-align: start;
  min-width: 0;
}
</style>

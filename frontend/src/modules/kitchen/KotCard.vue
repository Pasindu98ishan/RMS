<script setup lang="ts">
/**
 * One kitchen ticket (P1-KOT-02, P1-KDS-02/04/05): KOT and order numbers, type, table or customer,
 * ordering point, waiting timer (red past the station target), items with modifiers and notes,
 * cancelled lines struck through, RESENT, "other kitchens have the rest", and one big button.
 * Look: a paper ticket on the pass rail. The status is a band across the top (label in caps, colour
 * never alone); LATE adds a brick border and timer; RESENT is a dashed outline and a stamp. Colours
 * come from the --kds-* variables of KitchenLayout.
 * Fixed size (CR-2): the card fills its grid cell; the header and the button always show and only
 * the item list scrolls, with a fade and "▼ N more items" while items are hidden below.
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { KitchenKot } from '@/api/types'
import { ORDER_TYPE_NAMES } from '@/api/types'
import { formatClock } from '@/utils/time'
import {
  STATUS_LABEL,
  actionLabel,
  formatWait,
  isOverdue,
  itemsBelow,
  olderDayLabel,
  undoRemainingMs,
  waitingSeconds,
} from './kdsLogic'

const props = defineProps<{
  kot: KitchenKot
  /** Server-corrected clock (ms). */
  nowMs: number
  busy?: boolean
  /** Another ticket is being changed: buttons wait. */
  locked?: boolean
  /** The user may step tickets (KDS_OPERATE). */
  canOperate?: boolean
  /** The done list: no buttons, handover time instead of the timer. */
  readonly?: boolean
}>()
const emit = defineEmits<{ step: []; undo: []; clear: [] }>()

const k = computed(() => props.kot)
const late = computed(() => !props.readonly && isOverdue(k.value, props.nowMs))
const wait = computed(() =>
  props.readonly && k.value.prepSeconds !== undefined
    ? formatWait(k.value.prepSeconds)
    : formatWait(waitingSeconds(k.value, props.nowMs)),
)
const undoLeft = computed(() => Math.ceil(undoRemainingMs(k.value.undoUntil, props.nowMs) / 1000))
const label = computed(() => actionLabel(k.value.status))
const cancelled = computed(() => k.value.status === 'CANCELLED')
const handedOver = computed(() => k.value.status === 'HANDED_OVER')

/** Big on the card: the table, else the takeaway token (CR-1), else the customer. */
const place = computed(() => {
  if (k.value.tableNumber) return `Table ${k.value.tableNumber}`
  if (k.value.tokenNo) return `Token ${k.value.tokenNo}`
  return k.value.customerName ?? ''
})
const where = computed(() => {
  const parts: string[] = [`#${k.value.orderNo}`, ORDER_TYPE_NAMES[k.value.orderType]]
  if (k.value.customerName && place.value !== k.value.customerName) parts.push(k.value.customerName)
  return parts.join(' · ')
})
const olderDay = computed(() => olderDayLabel(k.value.sentAt, props.nowMs))

// ---- CR-2: items hidden below the visible part of the list
const scrollEl = ref<HTMLElement | null>(null)
const more = ref(0)
function measure() {
  const el = scrollEl.value
  if (!el) return
  const bottoms = [...el.querySelectorAll<HTMLElement>(':scope > ul > li')].map(
    (li) => li.offsetTop + li.offsetHeight,
  )
  more.value = itemsBelow(bottoms, el.scrollTop + el.clientHeight)
}
let observer: ResizeObserver | null = null
onMounted(() => {
  measure()
  if (typeof ResizeObserver !== 'undefined' && scrollEl.value) {
    observer = new ResizeObserver(() => measure())
    observer.observe(scrollEl.value)
    const list = scrollEl.value.querySelector('ul')
    if (list) observer.observe(list)
  }
})
onBeforeUnmount(() => observer?.disconnect())
watch(
  () => props.kot.lines,
  () => void nextTick(measure),
)
const statusClass = computed(() => `st-${k.value.status.toLowerCase().replace('_', '-')}`)
const tid = (part: string) => `kds-${part}-${k.value.kotNo}`
</script>

<template>
  <article
    class="kot"
    :class="[statusClass, { late, cancelled, resent: kot.resent, done: readonly }]"
    :data-testid="`kds-kot-${kot.kotNo}`"
    :data-status="kot.status"
    :data-kot-id="kot.id"
    :data-order-no="kot.orderNo"
    :aria-label="`Ticket ${kot.kotNo}, ${STATUS_LABEL[kot.status]}${late ? ', late' : ''}`"
  >
    <div class="band">
      <span class="band-label" :data-testid="tid('status')">{{
        STATUS_LABEL[kot.status].toUpperCase()
      }}</span>
      <span v-if="late" class="chip-late" :data-testid="tid('late')">LATE</span>
    </div>

    <div class="paper">
      <header class="top">
        <span class="no">KOT {{ kot.kotNo }}</span>
        <span v-if="kot.resent" class="stamp" :data-testid="tid('resent')">RESENT</span>
        <span v-if="olderDay" class="old-tag" :data-testid="tid('old')">{{ olderDay }}</span>
        <span class="spacer" />
        <span v-if="readonly && kot.handedOverAt" class="time" :data-testid="tid('handed-at')">
          Out {{ formatClock(new Date(kot.handedOverAt)) }}
        </span>
        <span
          class="timer"
          :class="{ late }"
          :data-testid="tid('timer')"
          :aria-label="readonly ? 'Preparation time' : 'Waiting time'"
        >
          <span v-if="readonly" class="lbl">Prep</span>{{ wait }}
        </span>
      </header>

      <div class="where" :data-testid="tid('order')">
        <span v-if="place" class="place">{{ place }}</span>
        <span class="ord">{{ where }}</span>
        <span v-if="kot.orderingPointName" class="point" :data-testid="tid('point')">{{
          kot.orderingPointName
        }}</span>
      </div>

      <div class="list-wrap">
        <div ref="scrollEl" class="scroll" @scroll.passive="measure">
          <ul class="items">
            <li
              v-for="(l, i) in kot.lines"
              :key="l.orderLineId"
              :class="{ gone: l.cancelled }"
              :data-testid="`kds-line-${kot.kotNo}-${i + 1}`"
            >
              <div class="line">
                <span class="q">{{ l.qty }}&times;</span>
                <span class="n">{{ l.name }}</span>
                <span
                  v-if="l.cancelled"
                  class="cancel-stamp"
                  :data-testid="`kds-line-cancelled-${kot.kotNo}-${i + 1}`"
                  >CANCELLED</span
                >
              </div>
              <div v-if="l.modifierNames?.length" class="mods">{{ l.modifierNames.join(', ') }}</div>
              <div v-if="l.note" class="note">{{ l.note }}</div>
            </li>
          </ul>

          <p v-if="kot.otherKitchens" class="others" :data-testid="tid('others')">
            Other kitchens have the rest of this order<template v-if="kot.otherKitchenNames?.length"
              >: {{ kot.otherKitchenNames.join(', ') }}</template
            >
          </p>
        </div>
        <div v-if="more > 0" class="fade" aria-hidden="true" />
        <span v-if="more > 0" class="more" :data-testid="tid('more')"
          >&#9660; {{ more }} more {{ more === 1 ? 'item' : 'items' }}</span
        >
      </div>

      <footer v-if="!readonly" class="actions">
        <button
          v-if="cancelled"
          type="button"
          class="btn clear"
          :disabled="locked"
          :data-testid="tid('clear')"
          @click="emit('clear')"
        >
          Clear
        </button>
        <button
          v-else-if="label && canOperate"
          type="button"
          class="btn step"
          :class="`to-${kot.status.toLowerCase()}`"
          :disabled="busy || locked"
          :aria-busy="busy"
          :data-testid="tid('action')"
          @click="emit('step')"
        >
          <i v-if="busy" class="pi pi-spin pi-spinner" aria-hidden="true" />{{ label }}
        </button>
        <span v-else-if="handedOver" class="done-msg" :data-testid="tid('handed')">Handed over</span>
        <button
          v-if="undoLeft > 0 && canOperate && !cancelled"
          type="button"
          class="btn undo"
          :disabled="busy || locked"
          :data-testid="tid('undo')"
          @click="emit('undo')"
        >
          <i class="pi pi-undo" aria-hidden="true" /> Undo ({{ undoLeft }})
        </button>
      </footer>
    </div>
  </article>
</template>

<style scoped>
/* Paper ticket. Contrast (WCAG): ink on paper 15.7:1, muted 6.7:1, brick 6.2:1, ink on saffron 7.6:1,
   white on teal 5.5:1, white on brick 6.6:1, paper on the NEW band 13.6:1, ink on stone 6.7:1. */
.kot {
  position: relative;
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  background: var(--kds-paper);
  color: var(--kds-ink);
  border-radius: 6px;
  box-shadow: 0 2px 0 rgba(0, 0, 0, 0.35);
  overflow: hidden;
  font-family: var(--kds-font-body);
}

/* ---- status band */
.band {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 32px;
  padding: 2px 10px;
  background: var(--kds-band-new);
  color: var(--kds-paper);
}

.band-label {
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 1.35rem;
  letter-spacing: 0.08em;
  line-height: 1;
}

.st-preparing .band {
  background: var(--kds-saffron);
  color: var(--kds-ink);
}

.st-ready .band {
  background: var(--kds-teal);
  color: #fff;
}

.st-handed-over .band {
  background: var(--kds-stone);
  color: var(--kds-ink);
}

.st-cancelled .band {
  background: var(--kds-brick);
  color: #fff;
}

/* Handed over (undo window, done list): faded. 75 % keeps muted text at 5:1 (60 % would drop it to 4:1). */
.st-handed-over {
  opacity: 0.75;
}

.chip-late {
  margin-left: auto;
  padding: 2px 10px;
  border-radius: 4px;
  background: var(--kds-brick);
  color: #fff;
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 1.15rem;
  letter-spacing: 0.06em;
  box-shadow: 0 0 0 2px var(--kds-paper);
}

/* ---- LATE: brick border with a slow pulse (border only) */
.kot.late {
  box-shadow:
    0 0 0 4px var(--kds-brick),
    0 2px 0 4px rgba(0, 0, 0, 0.35);
  animation: late-pulse 2s ease-in-out infinite;
}

@keyframes late-pulse {
  50% {
    box-shadow:
      0 0 0 4px var(--kds-brick-dim),
      0 2px 0 4px rgba(0, 0, 0, 0.35);
  }
}

@media (prefers-reduced-motion: reduce) {
  .kot.late {
    animation: none;
  }
}

/* ---- paper body */
.paper {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 6px 10px 10px;
  flex: 1;
  min-height: 0;
}

/* RESENT: dashed ink outline inside the paper + a rotated stamp */
.resent .paper {
  outline: 2px dashed var(--kds-ink);
  outline-offset: -6px;
}

.stamp {
  align-self: center;
  transform: rotate(-8deg);
  padding: 1px 8px;
  border: 2px solid var(--kds-ink);
  border-radius: 4px;
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 1.05rem;
  letter-spacing: 0.1em;
  color: var(--kds-ink);
  background: var(--kds-paper);
}

.top {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.no {
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 2.1rem;
  line-height: 1;
}

.spacer {
  flex: 1;
}

.timer {
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 1.85rem;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}

.timer.late {
  color: var(--kds-brick);
}

.lbl {
  margin-right: 4px;
  font-family: var(--kds-font-body);
  font-weight: 400;
  font-size: 0.95rem;
  color: var(--kds-muted);
}

.time {
  font-size: 1rem;
  color: var(--kds-muted);
}

.where {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 2px 10px;
  font-family: var(--kds-font-display);
  line-height: 1.1;
}

.place {
  font-weight: 700;
  font-size: 1.65rem;
}

.ord {
  font-weight: 600;
  font-size: 1.2rem;
}

.point {
  font-family: var(--kds-font-body);
  font-size: 0.95rem;
  color: var(--kds-muted);
}

/* CR-4: a ticket from an earlier day */
.old-tag {
  align-self: center;
  padding: 0 8px;
  border-radius: 4px;
  border: 1px solid var(--kds-stone);
  background: #ebe7e1;
  color: var(--kds-ink);
  font-weight: 700;
}

/* CR-2: only the item list scrolls; a fade and "▼ N more items" while items are hidden below */
.list-wrap {
  position: relative;
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border-top: 1px dashed var(--kds-muted);
}

.scroll {
  position: relative;
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  scrollbar-width: thin;
}

.items {
  list-style: none;
  margin: 0;
  padding: 8px 0 4px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.fade {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 48px;
  background: linear-gradient(to bottom, rgba(251, 247, 239, 0), var(--kds-paper) 75%);
  pointer-events: none;
}

.more {
  position: absolute;
  left: 50%;
  bottom: 2px;
  transform: translateX(-50%);
  padding: 0 10px;
  border-radius: 999px;
  background: var(--kds-ink);
  color: var(--kds-paper);
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 1.1rem;
  white-space: nowrap;
  pointer-events: none;
}

.line {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}

.q {
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 1.6rem;
  min-width: 2.2ch;
}

.n {
  font-family: var(--kds-font-display);
  font-weight: 600;
  font-size: 1.45rem;
  line-height: 1.15;
}

.mods {
  margin-left: calc(2.2ch + 8px);
  font-size: 1.05rem;
  color: var(--kds-muted);
}

.note {
  margin-left: calc(2.2ch + 8px);
  font-size: 1.1rem;
  font-style: italic;
  font-weight: 700;
  background: var(--kds-note);
  border-radius: 3px;
  padding: 1px 6px;
  align-self: flex-start;
}

/* Cancelled lines: struck through in brick with a small stamp */
.gone .q,
.gone .n,
.gone .mods,
.gone .note {
  text-decoration: line-through;
  text-decoration-color: var(--kds-brick);
  text-decoration-thickness: 3px;
  color: var(--kds-brick);
}

.gone .note {
  background: transparent;
}

.cancel-stamp {
  padding: 0 6px;
  border: 2px solid var(--kds-brick);
  border-radius: 3px;
  color: var(--kds-brick);
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 0.95rem;
  letter-spacing: 0.08em;
  transform: rotate(-4deg);
}

.others {
  margin: 2px 0 0;
  font-size: 1rem;
  color: var(--kds-muted);
}

/* ---- buttons: colour = the state the tap leads to */
.actions {
  margin-top: auto;
  padding-top: 6px;
  display: flex;
  gap: 8px;
}

.btn {
  min-height: 56px;
  border-radius: 6px;
  border: 0;
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 1.6rem;
  letter-spacing: 0.02em;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
}

.btn:disabled {
  opacity: 0.6;
  cursor: wait;
}

.step {
  flex: 1;
}

.step.to-new {
  background: var(--kds-saffron);
  color: var(--kds-ink);
}

.step.to-preparing {
  background: var(--kds-teal);
  color: #fff;
}

.step.to-ready,
.clear {
  background: var(--kds-ink);
  color: var(--kds-paper);
}

.clear {
  flex: 1;
}

.undo {
  flex: 0 0 auto;
  padding: 0 14px;
  background: var(--kds-paper);
  color: var(--kds-ink);
  border: 2px solid var(--kds-ink);
  font-size: 1.3rem;
}

.done-msg {
  flex: 1;
  display: grid;
  place-items: center;
  font-family: var(--kds-font-display);
  font-weight: 600;
  font-size: 1.4rem;
  color: var(--kds-muted);
}
</style>

<script setup lang="ts">
/**
 * Modifier picker (P1-ORD-04): required groups, min/max, quantity and a kitchen note. Also used to
 * edit a pending line (groups empty for custom items: quantity and note only). Emits valid input only.
 */
import { computed, ref, watch } from 'vue'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import Textarea from 'primevue/textarea'
import type { PosModifierGroup } from '@/api/types'
import { formatMoney } from '@/utils/money'

const props = defineProps<{
  visible: boolean
  title: string
  groups: PosModifierGroup[]
  /** Pre-selected option ids, quantity and note when editing a line. */
  initial?: { optionIds: string[]; qty: number; note?: string }
  confirmLabel?: string
  busy?: boolean
  error?: string | null
}>()
const emit = defineEmits<{
  'update:visible': [value: boolean]
  confirm: [value: { optionIds: string[]; qty: number; note: string }]
}>()

const chosen = ref<Record<string, string[]>>({})
const qty = ref(1)
const note = ref('')
const touched = ref(false)

watch(
  () => props.visible,
  (open) => {
    if (!open) return
    const picked = new Set(props.initial?.optionIds ?? [])
    chosen.value = Object.fromEntries(
      props.groups.map((g) => [g.id, g.options.filter((o) => picked.has(o.id)).map((o) => o.id)]),
    )
    qty.value = props.initial?.qty ?? 1
    note.value = props.initial?.note ?? ''
    touched.value = false
  },
  { immediate: true },
)

const minOf = (g: PosModifierGroup) => (g.required ? Math.max(1, g.minSelect) : g.minSelect)

function groupError(g: PosModifierGroup): string | null {
  const n = chosen.value[g.id]?.length ?? 0
  if (n < minOf(g)) {
    return minOf(g) === 1 && g.maxSelect === 1
      ? `Choose one ${g.name}.`
      : `${g.name}: choose at least ${minOf(g)}.`
  }
  if (n > g.maxSelect) return `${g.name}: choose at most ${g.maxSelect}.`
  return null
}

const errors = computed(() => props.groups.map((g) => [g.id, groupError(g)] as const).filter(([, e]) => e))
const shownError = computed(
  () => (touched.value ? (errors.value[0]?.[1] ?? null) : null) ?? props.error ?? null,
)
const valid = computed(() => errors.value.length === 0 && qty.value >= 1)

function toggle(g: PosModifierGroup, optionId: string) {
  const cur = chosen.value[g.id] ?? []
  if (g.maxSelect === 1) {
    chosen.value[g.id] = cur.includes(optionId) && !g.required ? [] : [optionId]
    return
  }
  if (cur.includes(optionId)) chosen.value[g.id] = cur.filter((x) => x !== optionId)
  else if (cur.length < g.maxSelect) chosen.value[g.id] = [...cur, optionId]
}

function submit() {
  touched.value = true
  if (!valid.value || props.busy) return
  emit('confirm', { optionIds: Object.values(chosen.value).flat(), qty: qty.value, note: note.value.trim() })
}

const hint = (g: PosModifierGroup) =>
  g.maxSelect === 1
    ? g.required
      ? 'Required, choose one'
      : 'Optional, choose one'
    : `Choose ${minOf(g)} to ${g.maxSelect}`
</script>

<template>
  <Dialog
    :visible="visible"
    modal
    :header="title"
    :draggable="false"
    :closable="!busy"
    :style="{ width: 'min(560px, calc(100vw - 24px))' }"
    data-testid="modifier-dialog"
    @update:visible="(v: boolean) => emit('update:visible', v)"
  >
    <form class="form" novalidate @submit.prevent="submit">
      <fieldset v-for="g in groups" :key="g.id" class="group" :data-testid="`mod-group-${g.name}`">
        <legend>
          {{ g.name }} <span class="hint">{{ hint(g) }}</span>
        </legend>
        <div class="opts">
          <button
            v-for="o in g.options"
            :key="o.id"
            type="button"
            class="opt"
            :class="{ on: chosen[g.id]?.includes(o.id) }"
            :aria-pressed="chosen[g.id]?.includes(o.id)"
            :data-testid="`modifier-option-${o.name}`"
            @click="toggle(g, o.id)"
          >
            <span>{{ o.name }}</span>
            <span v-if="o.priceDelta !== '0.00'" class="delta">+{{ formatMoney(o.priceDelta) }}</span>
          </button>
        </div>
      </fieldset>

      <div class="qtyrow">
        <span class="label">Quantity</span>
        <div class="qty">
          <Button
            icon="pi pi-minus"
            aria-label="Less"
            outlined
            :disabled="qty <= 1"
            data-testid="mod-qty-dec"
            @click="qty--"
          />
          <span class="n" data-testid="mod-qty">{{ qty }}</span>
          <Button
            icon="pi pi-plus"
            aria-label="More"
            outlined
            :disabled="qty >= 99"
            data-testid="mod-qty-inc"
            @click="qty++"
          />
        </div>
      </div>

      <div class="field">
        <label for="mod-note">Note for the kitchen</label>
        <Textarea id="mod-note" v-model="note" rows="2" maxlength="200" auto-resize data-testid="mod-note" />
      </div>

      <p v-if="shownError" class="field-error" role="alert" data-testid="modifier-error">{{ shownError }}</p>
      <div class="actions">
        <Button
          type="button"
          label="Cancel"
          text
          severity="secondary"
          :disabled="busy"
          data-testid="mod-cancel"
          @click="emit('update:visible', false)"
        />
        <Button
          type="submit"
          :label="confirmLabel ?? 'Add to order'"
          icon="pi pi-check"
          :loading="busy"
          :disabled="busy"
          data-testid="modifier-add"
        />
      </div>
    </form>
  </Dialog>
</template>

<style scoped>
.form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.group {
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  padding: 8px 10px 10px;
  margin: 0;
}

.group legend {
  font-weight: 700;
  padding: 0 4px;
}

.hint {
  font-weight: 400;
  color: var(--rms-muted);
  font-size: 0.8rem;
}

.opts {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 6px;
}

.opt {
  min-height: var(--rms-touch);
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  font: inherit;
  cursor: pointer;
}

.opt.on {
  border-color: var(--rms-primary);
  background: var(--rms-primary-soft);
  font-weight: 700;
}

.delta {
  font-size: 0.8rem;
  color: var(--rms-muted);
}

.qtyrow {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.qty {
  display: flex;
  align-items: center;
  gap: 12px;
}

.n {
  min-width: 2ch;
  text-align: center;
  font-size: 1.3rem;
  font-weight: 800;
}

.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>

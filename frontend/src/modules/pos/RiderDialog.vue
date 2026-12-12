<script setup lang="ts">
/** Choose an active rider for a delivery order (P1-DEL-02). */
import { ref, watch } from 'vue'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import { ridersApi } from '@/api/riders'
import type { Rider } from '@/api/types'

const props = defineProps<{
  visible: boolean
  /** Currently assigned rider, shown as selected. */
  currentRiderId?: string | null
  busy?: boolean
  error?: string | null
}>()
const emit = defineEmits<{
  'update:visible': [value: boolean]
  confirm: [riderId: string]
}>()

const riders = ref<Rider[]>([])
const chosen = ref<string | null>(null)
const loadError = ref<string | null>(null)
const touched = ref(false)

watch(
  () => props.visible,
  async (open) => {
    if (!open) return
    chosen.value = props.currentRiderId ?? null
    touched.value = false
    loadError.value = null
    try {
      riders.value = await ridersApi.list(true)
    } catch (e) {
      loadError.value = e instanceof Error ? e.message : 'Could not load the riders.'
    }
  },
  { immediate: true },
)

function submit() {
  touched.value = true
  if (chosen.value && !props.busy) emit('confirm', chosen.value)
}
</script>

<template>
  <Dialog
    :visible="visible"
    modal
    header="Assign rider"
    :draggable="false"
    :closable="!busy"
    :style="{ width: 'min(440px, calc(100vw - 24px))' }"
    data-testid="rider-dialog"
    @update:visible="(v: boolean) => emit('update:visible', v)"
  >
    <form class="form" novalidate @submit.prevent="submit">
      <p v-if="loadError" class="field-error" role="alert">{{ loadError }}</p>
      <p v-if="!riders.length && !loadError" class="muted" data-testid="rider-none">
        No active riders. Add riders in Admin.
      </p>
      <div class="choices" role="radiogroup" aria-label="Riders">
        <button
          v-for="r in riders"
          :key="r.id"
          type="button"
          role="radio"
          class="choice"
          :class="{ on: chosen === r.id }"
          :aria-checked="chosen === r.id"
          :data-testid="`rider-option-${r.name}`"
          @click="chosen = r.id"
        >
          <strong>{{ r.name }}</strong>
          <span class="muted">{{ r.phone }}</span>
        </button>
      </div>
      <p v-if="touched && !chosen" class="field-error" role="alert">Choose a rider.</p>
      <p v-if="error" class="field-error" role="alert" data-testid="rider-error">{{ error }}</p>
      <div class="actions">
        <Button
          type="button"
          label="Cancel"
          text
          severity="secondary"
          :disabled="busy"
          @click="emit('update:visible', false)"
        />
        <Button
          type="submit"
          label="Assign"
          icon="pi pi-check"
          :loading="busy"
          :disabled="busy"
          data-testid="rider-confirm"
        />
      </div>
    </form>
  </Dialog>
</template>

<style scoped>
.form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.choices {
  display: grid;
  gap: 6px;
}

.choice {
  min-height: var(--rms-touch);
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 6px 12px;
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  font: inherit;
  cursor: pointer;
}

.choice.on {
  border-color: var(--rms-primary);
  background: var(--rms-primary-soft);
}

.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>

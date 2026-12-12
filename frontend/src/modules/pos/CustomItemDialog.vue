<script setup lang="ts">
/**
 * Custom item (P1-ORD-05): description, price above zero, kitchen station - or "Counter item (no
 * kitchen)" (CR-3), which hides and clears the station. Needs ORDER_CUSTOM_ITEM.
 */
import { computed, ref, watch } from 'vue'
import ToggleSwitch from 'primevue/toggleswitch'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import InputText from 'primevue/inputtext'
import FormField from '@/components/FormField.vue'
import MoneyInput from '@/components/MoneyInput.vue'
import type { CustomItemInput, KitchenStationOption } from '@/api/types'
import { compareMoney } from '@/utils/money'

const props = defineProps<{
  visible: boolean
  stations: KitchenStationOption[]
  busy?: boolean
  error?: string | null
}>()
const emit = defineEmits<{
  'update:visible': [value: boolean]
  confirm: [value: { item: CustomItemInput; qty: number }]
}>()

const description = ref('')
const price = ref<string | null>(null)
const priceInvalid = ref(false)
const stationId = ref<string | null>(null)
const counterItem = ref(false)
const qty = ref(1)
const touched = ref(false)

watch(
  () => props.visible,
  (open) => {
    if (!open) return
    description.value = ''
    price.value = null
    priceInvalid.value = false
    stationId.value = null
    counterItem.value = false
    qty.value = 1
    touched.value = false
  },
)

const errors = computed(() => {
  const e: Record<string, string> = {}
  if (!touched.value) return e
  if (!description.value.trim()) e.description = 'Enter a description.'
  if (price.value === null || priceInvalid.value || compareMoney(price.value, '0.00') <= 0) {
    e.price = 'Enter a price above zero.'
  }
  if (!counterItem.value && !stationId.value) e.station = 'Choose the kitchen station.'
  return e
})

function submit() {
  touched.value = true
  if (Object.keys(errors.value).length || props.busy) return
  emit('confirm', {
    item: {
      description: description.value.trim(),
      unitPrice: price.value as string,
      ...(counterItem.value
        ? { counterItem: true }
        : { kitchenStationId: stationId.value as string, counterItem: false }),
    },
    qty: qty.value,
  })
}
</script>

<template>
  <Dialog
    :visible="visible"
    modal
    header="Custom item"
    :draggable="false"
    :closable="!busy"
    :style="{ width: 'min(480px, calc(100vw - 24px))' }"
    data-testid="custom-item-dialog"
    @update:visible="(v: boolean) => emit('update:visible', v)"
  >
    <form class="form" novalidate @submit.prevent="submit">
      <FormField label="Description" for="ci-desc" name="description" :error="errors.description">
        <InputText id="ci-desc" v-model="description" maxlength="100" data-testid="custom-description" />
      </FormField>
      <FormField label="Price" for="ci-price" name="price">
        <MoneyInput
          id="ci-price"
          v-model="price"
          :error="errors.price"
          data-testid="custom-price"
          @invalid="priceInvalid = $event"
        />
      </FormField>
      <label class="switch">
        <ToggleSwitch
          v-model="counterItem"
          input-id="ci-counter"
          data-testid="custom-counter"
          @update:model-value="(on: boolean) => on && (stationId = null)"
        />
        <span>Counter item (no kitchen)</span>
      </label>
      <FormField
        v-if="!counterItem"
        label="Kitchen station"
        for="ci-station"
        name="station"
        :error="errors.station"
      >
        <select id="ci-station" v-model="stationId" class="native-select" data-testid="custom-station">
          <option :value="null" disabled>Choose a station</option>
          <option v-for="s in stations" :key="s.id" :value="s.id">{{ s.name }}</option>
        </select>
      </FormField>
      <div class="qtyrow">
        <span class="label">Quantity</span>
        <div class="qty">
          <Button icon="pi pi-minus" aria-label="Less" outlined :disabled="qty <= 1" @click="qty--" />
          <span class="n" data-testid="custom-qty">{{ qty }}</span>
          <Button icon="pi pi-plus" aria-label="More" outlined :disabled="qty >= 99" @click="qty++" />
        </div>
      </div>
      <p v-if="error" class="field-error" role="alert" data-testid="custom-error">{{ error }}</p>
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
          label="Add to order"
          icon="pi pi-check"
          :loading="busy"
          :disabled="busy"
          data-testid="custom-confirm"
        />
      </div>
    </form>
  </Dialog>
</template>

<style scoped>
.switch {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 48px;
}

.form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.native-select {
  min-height: var(--rms-touch);
}

.qtyrow,
.qty,
.actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.qtyrow {
  justify-content: space-between;
}

.actions {
  justify-content: flex-end;
  gap: 8px;
}

.n {
  min-width: 2ch;
  text-align: center;
  font-size: 1.3rem;
  font-weight: 800;
}
</style>

<script setup lang="ts">
/**
 * Edit the order's details after creation (UPDATE_ORDER): guests and waiter (dine-in), name (the token is the server's, CR-1)
 * (takeaway), address and area (delivery), and the customer (delivery / credit). The table is
 * changed with Move, not here. Emits only valid input; the server has the last word.
 */
import { computed, ref, watch } from 'vue'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import InputNumber from 'primevue/inputnumber'
import InputText from 'primevue/inputtext'
import FormField from '@/components/FormField.vue'
import CustomerPicker from './CustomerPicker.vue'
import { settingsApi } from '@/api/settings'
import type { Customer, DeliveryAreaOption, Order, UpdateOrderRequest } from '@/api/types'
import { formatMoney } from '@/utils/money'

const props = defineProps<{
  visible: boolean
  order: Order
  busy?: boolean
  error?: string | null
}>()
const emit = defineEmits<{
  'update:visible': [value: boolean]
  confirm: [body: Omit<UpdateOrderRequest, 'version'>]
}>()

const guests = ref<number | null>(1)
const waiter = ref('')
const takeawayName = ref('')
const address = ref('')
const areaId = ref<string | null>(null)
const areas = ref<DeliveryAreaOption[]>([])
const changingCustomer = ref(false)
const newCustomer = ref<Customer | null>(null)
const touched = ref(false)

const mode = computed(() =>
  props.order.orderType === 'CREDIT' ? (props.order.serviceMode ?? 'DINE_IN') : props.order.orderType,
)
const needsCustomer = computed(
  () => props.order.orderType === 'DELIVERY' || props.order.orderType === 'CREDIT',
)
const customerId = computed(() => newCustomer.value?.id ?? props.order.customer?.id ?? null)
const area = computed(() => areas.value.find((a) => a.id === areaId.value) ?? null)

watch(
  () => props.visible,
  async (open) => {
    if (!open) return
    const o = props.order
    guests.value = o.dineIn?.guests ?? 1
    waiter.value = o.dineIn?.waiterName ?? ''
    takeawayName.value = o.takeaway?.takeawayName ?? ''
    address.value = o.delivery?.address ?? ''
    areaId.value = o.delivery?.deliveryAreaId ?? null
    changingCustomer.value = false
    newCustomer.value = null
    touched.value = false
    if (mode.value === 'DELIVERY') {
      try {
        areas.value = await settingsApi.deliveryAreaOptions()
      } catch {
        areas.value = []
      }
    }
  },
  { immediate: true },
)

// A newly chosen customer's address becomes the suggestion for the delivery address.
watch(newCustomer, (c) => {
  if (c && mode.value === 'DELIVERY') address.value = c.address
})

const errors = computed(() => {
  const e: Record<string, string> = {}
  if (!touched.value) return e
  if (mode.value === 'DINE_IN' && (!guests.value || guests.value < 1)) {
    e.guests = 'Enter the number of guests (1 or more).'
  }
  if (needsCustomer.value && !customerId.value) e.customer = 'Choose the customer.'
  if (
    props.order.orderType === 'CREDIT' &&
    newCustomer.value &&
    newCustomer.value.creditStatus !== 'ACTIVE'
  ) {
    e.customer = 'This customer is blocked for credit.'
  }
  if (mode.value === 'DELIVERY') {
    if (!address.value.trim()) e.address = 'Enter the delivery address.'
    if (!areaId.value) e.areaId = 'Choose the delivery area.'
  }
  return e
})

function submit() {
  touched.value = true
  if (Object.keys(errors.value).length || props.busy) return
  const body: Omit<UpdateOrderRequest, 'version'> = {}
  if (customerId.value) body.customerId = customerId.value
  if (mode.value === 'DINE_IN') {
    body.dineIn = {
      guests: guests.value as number,
      ...(waiter.value.trim() ? { waiterName: waiter.value.trim() } : {}),
    }
  } else if (mode.value === 'TAKEAWAY') {
    body.takeaway = {
      ...(takeawayName.value.trim() ? { takeawayName: takeawayName.value.trim() } : {}),
    }
  } else {
    body.delivery = { address: address.value.trim(), deliveryAreaId: areaId.value as string }
  }
  emit('confirm', body)
}
</script>

<template>
  <Dialog
    :visible="visible"
    modal
    header="Order details"
    :draggable="false"
    :closable="!busy"
    :style="{ width: 'min(520px, calc(100vw - 24px))' }"
    data-testid="order-details-dialog"
    @update:visible="(v: boolean) => emit('update:visible', v)"
  >
    <form class="form" novalidate @submit.prevent="submit">
      <FormField v-if="needsCustomer" label="Customer" name="customer" :error="errors.customer">
        <div v-if="order.customer && !changingCustomer" class="current" data-testid="details-customer">
          <div>
            <strong>{{ newCustomer?.name ?? order.customer.name }}</strong>
            <span class="muted"> {{ newCustomer?.phone ?? order.customer.phone }}</span>
          </div>
          <Button
            type="button"
            label="Change"
            text
            data-testid="details-customer-change"
            @click="changingCustomer = true"
          />
        </div>
        <CustomerPicker v-else v-model="newCustomer" :require-active="order.orderType === 'CREDIT'" />
      </FormField>

      <template v-if="mode === 'DINE_IN'">
        <p v-if="order.dineIn" class="muted small" data-testid="details-table">
          Table {{ order.dineIn.tableNumber }}. Use Move to change the table.
        </p>
        <FormField label="Guests" for="od-guests" name="guests" :error="errors.guests">
          <InputNumber
            v-model="guests"
            input-id="od-guests"
            :min="1"
            :max="99"
            show-buttons
            button-layout="horizontal"
            :pt="{ pcInputText: { root: { 'data-testid': 'details-guests' } } }"
          />
        </FormField>
        <FormField label="Waiter (optional)" for="od-waiter" name="waiterName">
          <InputText id="od-waiter" v-model="waiter" maxlength="100" data-testid="details-waiter" />
        </FormField>
      </template>

      <template v-else-if="mode === 'TAKEAWAY'">
        <p v-if="order.takeaway?.tokenNo" class="token-line" data-testid="details-takeaway-token">
          Token {{ order.takeaway.tokenNo }}
        </p>
        <FormField
          label="Customer name (optional)"
          for="od-name"
          name="takeawayName"
          :error="errors.takeawayName"
        >
          <InputText
            id="od-name"
            v-model="takeawayName"
            maxlength="100"
            data-testid="details-takeaway-name"
          />
        </FormField>
      </template>

      <template v-else>
        <FormField label="Delivery address" for="od-address" name="address" :error="errors.address">
          <InputText id="od-address" v-model="address" maxlength="300" data-testid="details-address" />
        </FormField>
        <FormField label="Delivery area" for="od-area" name="areaId" :error="errors.areaId">
          <select id="od-area" v-model="areaId" class="native-select" data-testid="details-area">
            <option :value="null" disabled>Choose an area</option>
            <option v-for="a in areas" :key="a.id" :value="a.id">{{ a.name }}</option>
          </select>
        </FormField>
        <p v-if="area" class="fee" data-testid="details-fee">
          Delivery fee: <strong>{{ formatMoney(area.fee) }}</strong>
        </p>
      </template>

      <p v-if="error" class="field-error" role="alert" data-testid="details-error">{{ error }}</p>
      <div class="actions">
        <Button
          type="button"
          label="Cancel"
          text
          severity="secondary"
          :disabled="busy"
          data-testid="details-cancel"
          @click="emit('update:visible', false)"
        />
        <Button
          type="submit"
          label="Save details"
          icon="pi pi-check"
          :loading="busy"
          :disabled="busy"
          data-testid="details-save"
        />
      </div>
    </form>
  </Dialog>
</template>

<style scoped>
.token-line {
  margin: 0 0 8px;
  font-size: 1.3rem;
  font-weight: 800;
}

.form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.native-select {
  min-height: var(--rms-touch);
}

.current {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border: 1px solid var(--rms-border);
  border-radius: 8px;
}

.fee {
  margin: 0;
}

.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>

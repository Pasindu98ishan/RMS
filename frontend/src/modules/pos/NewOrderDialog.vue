<script setup lang="ts">
/**
 * New order for every type (P1-ORD-01/02, P1-CRD): dine-in (table + guests), takeaway (name or
 * token from the server, CR-1), delivery (customer, address, area -> fee), credit (service mode + ACTIVE customer).
 * Create sends an Idempotency-Key that stays the same while the same request is retried.
 */
import { computed, ref, watch } from 'vue'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import InputNumber from 'primevue/inputnumber'
import InputText from 'primevue/inputtext'
import FormField from '@/components/FormField.vue'
import CustomerPicker from './CustomerPicker.vue'
import { newIdempotencyKey } from '@/api/client'
import { ordersApi } from '@/api/orders'
import { settingsApi } from '@/api/settings'
import type {
  CreateOrderRequest,
  Customer,
  DeliveryAreaOption,
  Order,
  OrderType,
  ServiceMode,
} from '@/api/types'
import { ORDER_TYPE_NAMES } from '@/api/types'
import { useAction } from '@/composables/useAction'
import { formatMoney } from '@/utils/money'

export interface FreeTable {
  id: string
  number: string
  section: string
}

const props = defineProps<{
  visible: boolean
  type: OrderType
  /** Tables a dine-in order can start on. */
  freeTables: FreeTable[]
  /** Pre-chosen table (tapped on the floor plan). */
  presetTableId?: string | null
}>()
const emit = defineEmits<{
  'update:visible': [value: boolean]
  created: [order: Order]
}>()

const serviceMode = ref<ServiceMode>('DINE_IN')
const tableId = ref<string | null>(null)
const guests = ref<number | null>(1)
const waiter = ref('')
const takeawayName = ref('')
const customer = ref<Customer | null>(null)
const address = ref('')
const areaId = ref<string | null>(null)
const areas = ref<DeliveryAreaOption[]>([])
const touched = ref(false)

const mode = computed<ServiceMode>(() =>
  props.type === 'CREDIT' ? serviceMode.value : (props.type as ServiceMode),
)
const needsCustomer = computed(() => props.type === 'DELIVERY' || props.type === 'CREDIT')
const area = computed(() => areas.value.find((a) => a.id === areaId.value) ?? null)

let key = newIdempotencyKey()
let keyBody = ''

// Delivery address starts as the customer's address and may differ.
watch(customer, (c) => {
  if (c) address.value = c.address
})

const errors = computed(() => {
  const e: Record<string, string> = { ...creator.fieldErrors.value }
  if (!touched.value) return e
  if (mode.value === 'DINE_IN') {
    if (!tableId.value) e.tableId ??= 'Choose a table.'
    if (!guests.value || guests.value < 1) e.guests ??= 'Enter the number of guests (1 or more).'
  }
  if (needsCustomer.value && !customer.value) e.customer = 'Choose or create the customer.'
  if (props.type === 'CREDIT' && customer.value && customer.value.creditStatus !== 'ACTIVE') {
    e.customer = 'This customer is blocked for credit.'
  }
  if (mode.value === 'DELIVERY') {
    if (!address.value.trim()) e.address ??= 'Enter the delivery address.'
    if (!areaId.value) e.areaId ??= 'Choose the delivery area.'
  }
  return e
})

function buildRequest(): CreateOrderRequest {
  const body: CreateOrderRequest = { orderType: props.type }
  if (props.type === 'CREDIT') body.serviceMode = serviceMode.value
  if (customer.value) body.customerId = customer.value.id
  if (mode.value === 'DINE_IN') {
    body.dineIn = {
      tableId: tableId.value as string,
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
  return body
}

const creator = useAction(async () => {
  const body = buildRequest()
  const json = JSON.stringify(body)
  // A different request needs a different key (same key + other body is a 422).
  if (json !== keyBody) {
    key = newIdempotencyKey()
    keyBody = json
  }
  return ordersApi.create(body, key)
})

watch(
  () => props.visible,
  async (open) => {
    if (!open) return
    serviceMode.value = 'DINE_IN'
    tableId.value = props.presetTableId ?? null
    guests.value = 1
    waiter.value = ''
    takeawayName.value = ''
    customer.value = null
    address.value = ''
    areaId.value = null
    touched.value = false
    creator.reset()
    key = newIdempotencyKey()
    keyBody = ''
    if (props.type === 'DELIVERY' || props.type === 'CREDIT') {
      try {
        areas.value = await settingsApi.deliveryAreaOptions()
      } catch {
        areas.value = []
      }
    }
  },
  { immediate: true },
)

const general = computed(() => {
  const err = creator.error.value
  return err && !err.fieldErrors.length ? err.userMessage : null
})

async function submit() {
  touched.value = true
  creator.reset()
  if (Object.keys(errors.value).length) return
  try {
    const order = await creator.run()
    if (order) {
      emit('update:visible', false)
      emit('created', order)
    }
  } catch {
    /* inline */
  }
}

const submitTestId = computed(
  () =>
    ({
      DINE_IN: 'new-dine-in-create',
      TAKEAWAY: 'takeaway-create',
      DELIVERY: 'delivery-create',
      CREDIT: 'credit-create',
    })[props.type],
)
const title = computed(() => `New ${ORDER_TYPE_NAMES[props.type].toLowerCase()} order`)
</script>

<template>
  <Dialog
    :visible="visible"
    modal
    :header="title"
    :draggable="false"
    :closable="!creator.busy.value"
    :style="{ width: 'min(520px, calc(100vw - 24px))' }"
    :data-testid="`new-order-dialog`"
    @update:visible="(v: boolean) => emit('update:visible', v)"
  >
    <form class="form" novalidate :data-testid="`new-order-form-${type}`" @submit.prevent="submit">
      <FormField v-if="type === 'CREDIT'" label="Service" name="serviceMode">
        <div class="seg" role="group" aria-label="Service mode">
          <button
            v-for="m in ['DINE_IN', 'TAKEAWAY', 'DELIVERY'] as const"
            :key="m"
            type="button"
            class="seg-btn"
            :class="{ on: serviceMode === m }"
            :aria-pressed="serviceMode === m"
            :data-testid="`credit-mode-${m}`"
            @click="serviceMode = m"
          >
            {{ ORDER_TYPE_NAMES[m] }}
          </button>
        </div>
      </FormField>

      <FormField v-if="needsCustomer" label="Customer" name="customer" :error="errors.customer">
        <CustomerPicker v-model="customer" :require-active="type === 'CREDIT'" />
      </FormField>

      <template v-if="mode === 'DINE_IN'">
        <FormField label="Table" for="no-table" name="tableId" :error="errors.tableId">
          <select id="no-table" v-model="tableId" class="native-select" data-testid="new-order-table">
            <option :value="null" disabled>Choose a free table</option>
            <option v-for="t in freeTables" :key="t.id" :value="t.id">
              Table {{ t.number }} ({{ t.section }})
            </option>
          </select>
        </FormField>
        <FormField label="Guests" for="no-guests" name="guests" :error="errors.guests">
          <InputNumber
            v-model="guests"
            input-id="no-guests"
            :min="1"
            :max="99"
            show-buttons
            button-layout="horizontal"
            :pt="{ pcInputText: { root: { 'data-testid': 'new-dine-in-guests' } } }"
          />
        </FormField>
        <FormField label="Waiter (optional)" for="no-waiter" name="waiterName">
          <InputText id="no-waiter" v-model="waiter" maxlength="100" data-testid="new-order-waiter" />
        </FormField>
      </template>

      <template v-else-if="mode === 'TAKEAWAY'">
        <FormField
          label="Customer name (optional)"
          for="no-name"
          name="takeawayName"
          :error="errors.takeawayName"
        >
          <InputText id="no-name" v-model="takeawayName" maxlength="100" data-testid="takeaway-name" />
        </FormField>
        <p class="muted small" data-testid="takeaway-token-hint">
          The token number is given automatically when you create the order.
        </p>
      </template>

      <template v-else>
        <FormField label="Delivery address" for="no-address" name="address" :error="errors.address">
          <InputText id="no-address" v-model="address" maxlength="300" data-testid="new-order-address" />
        </FormField>
        <FormField label="Delivery area" for="no-area" name="areaId" :error="errors.areaId">
          <select id="no-area" v-model="areaId" class="native-select" data-testid="new-order-area">
            <option :value="null" disabled>Choose an area</option>
            <option v-for="a in areas" :key="a.id" :value="a.id">{{ a.name }}</option>
          </select>
        </FormField>
        <p v-if="area" class="fee" data-testid="new-order-fee">
          Delivery fee: <strong>{{ formatMoney(area.fee) }}</strong>
        </p>
      </template>

      <p v-if="general" class="field-error" role="alert" data-testid="new-order-error">{{ general }}</p>
      <div class="actions">
        <Button
          type="button"
          label="Cancel"
          text
          severity="secondary"
          :disabled="creator.busy.value"
          data-testid="new-order-cancel"
          @click="emit('update:visible', false)"
        />
        <Button
          type="submit"
          label="Start order"
          icon="pi pi-check"
          :loading="creator.busy.value"
          :disabled="creator.busy.value"
          :data-testid="submitTestId"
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

.native-select {
  min-height: var(--rms-touch);
}

.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.seg {
  display: flex;
  gap: 6px;
}

.seg-btn {
  flex: 1;
  min-height: var(--rms-touch);
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  font: inherit;
  font-weight: 600;
  cursor: pointer;
}

.seg-btn.on {
  background: var(--rms-primary);
  border-color: var(--rms-primary);
  color: #fff;
}

.fee {
  margin: 0;
}
</style>

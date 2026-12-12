<script setup lang="ts">
/**
 * Customer lookup by phone (or name) with quick-create (P1-ORD-08, P1-CUS). Needs CUSTOMER_MANAGE.
 * A BLOCKED customer can be selected for delivery but is flagged; `requireActive` (credit orders)
 * refuses them.
 */
import { computed, ref } from 'vue'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import FormField from '@/components/FormField.vue'
import { customersApi } from '@/api/customers'
import type { Customer } from '@/api/types'
import { useAction } from '@/composables/useAction'

const props = defineProps<{
  modelValue: Customer | null
  requireActive?: boolean
}>()
const emit = defineEmits<{ 'update:modelValue': [value: Customer | null] }>()

const term = ref('')
const results = ref<Customer[]>([])
const searched = ref(false)
const creating = ref(false)

const looksLikePhone = (s: string) => /^[+\d][\d\s-]{5,}$/.test(s.trim())

const finder = useAction(async () => {
  const q = term.value.trim()
  if (!q) return
  const page = await customersApi.find(
    looksLikePhone(q) ? { phone: q.replace(/[\s-]/g, '') } : { q, size: 8 },
  )
  results.value = page.items
  searched.value = true
})

async function find() {
  creating.value = false
  try {
    await finder.run()
  } catch {
    /* shown inline */
  }
}

function pick(c: Customer) {
  emit('update:modelValue', c)
}

const blockedForCredit = (c: Customer) => props.requireActive && c.creditStatus !== 'ACTIVE'

// ---- quick create
const name = ref('')
const phone = ref('')
const address = ref('')
const touched = ref(false)

function startCreate() {
  creating.value = true
  touched.value = false
  creator.reset()
  name.value = looksLikePhone(term.value) ? '' : term.value.trim()
  phone.value = looksLikePhone(term.value) ? term.value.replace(/[\s-]/g, '') : ''
  address.value = ''
}

const creator = useAction(() =>
  customersApi.create({ name: name.value.trim(), phone: phone.value.trim(), address: address.value.trim() }),
)

const createErrors = computed(() => {
  const e: Record<string, string> = { ...creator.fieldErrors.value }
  if (touched.value) {
    if (!name.value.trim()) e.name ??= 'Enter the customer name.'
    if (!/^\+?\d{7,20}$/.test(phone.value.replace(/[\s-]/g, ''))) e.phone ??= 'Enter a phone number.'
    if (!address.value.trim()) e.address ??= 'Enter the address.'
  }
  return e
})
const createGeneral = computed(() => {
  const err = creator.error.value
  return err && !err.fieldErrors.length ? err.userMessage : null
})

async function create() {
  touched.value = true
  creator.reset()
  if (Object.keys(createErrors.value).length) return
  try {
    const c = await creator.run()
    if (c) {
      creating.value = false
      results.value = [c]
      pick(c)
    }
  } catch {
    /* inline */
  }
}
</script>

<template>
  <div class="picker" data-testid="customer-picker">
    <div v-if="modelValue" class="chosen" data-testid="customer-chosen">
      <div>
        <strong data-testid="customer-chosen-name">{{ modelValue.name }}</strong>
        <span class="muted"> {{ modelValue.phone }}</span>
        <div class="small muted">{{ modelValue.address }}</div>
        <span
          v-if="modelValue.creditStatus === 'BLOCKED'"
          class="chip chip-danger"
          data-testid="customer-blocked"
        >
          Credit blocked
        </span>
      </div>
      <Button
        label="Change"
        text
        data-testid="customer-change"
        @click="(emit('update:modelValue', null), (searched = false))"
      />
    </div>

    <template v-else>
      <form class="search" novalidate @submit.prevent="find">
        <InputText
          v-model="term"
          placeholder="Phone number or name"
          inputmode="tel"
          autocomplete="off"
          aria-label="Customer phone or name"
          data-testid="customer-search"
        />
        <Button
          type="submit"
          label="Find"
          icon="pi pi-search"
          :loading="finder.busy.value"
          :disabled="!term.trim()"
          data-testid="customer-find"
        />
      </form>
      <p v-if="finder.error.value" class="field-error" role="alert" data-testid="customer-find-error">
        {{ finder.error.value.userMessage }}
      </p>

      <ul v-if="results.length" class="results" data-testid="customer-results">
        <li v-for="c in results" :key="c.id">
          <button
            type="button"
            class="result"
            :disabled="blockedForCredit(c)"
            :data-testid="`customer-pick-${c.phone}`"
            @click="pick(c)"
          >
            <span>
              <strong>{{ c.name }}</strong> <span class="muted">{{ c.phone }}</span>
              <span class="small muted block">{{ c.address }}</span>
            </span>
            <span v-if="c.creditStatus === 'BLOCKED'" class="chip chip-danger">Credit blocked</span>
          </button>
        </li>
      </ul>
      <p v-else-if="searched && !creating" class="muted" data-testid="customer-none">No customer found.</p>

      <Button
        v-if="searched && !creating"
        label="Create new customer"
        icon="pi pi-user-plus"
        outlined
        data-testid="customer-new"
        @click="startCreate"
      />

      <form v-if="creating" class="create" novalidate data-testid="customer-create" @submit.prevent="create">
        <FormField label="Name" for="cc-name" name="name" :error="createErrors.name">
          <InputText id="cc-name" v-model="name" maxlength="100" data-testid="customer-new-name" />
        </FormField>
        <FormField label="Phone" for="cc-phone" name="phone" :error="createErrors.phone">
          <InputText id="cc-phone" v-model="phone" inputmode="tel" data-testid="customer-new-phone" />
        </FormField>
        <FormField label="Address" for="cc-address" name="address" :error="createErrors.address">
          <InputText id="cc-address" v-model="address" maxlength="300" data-testid="customer-new-address" />
        </FormField>
        <p v-if="createGeneral" class="field-error" role="alert" data-testid="customer-create-error">
          {{ createGeneral }}
        </p>
        <div class="row">
          <Button type="button" label="Cancel" text severity="secondary" @click="creating = false" />
          <Button
            type="submit"
            label="Save customer"
            :loading="creator.busy.value"
            data-testid="customer-new-save"
          />
        </div>
      </form>
    </template>
    <p v-if="requireActive" class="small muted">Credit orders need an active (not blocked) customer.</p>
  </div>
</template>

<style scoped>
.picker {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.search {
  display: flex;
  gap: 8px;
}

.search :deep(input) {
  flex: 1;
  min-height: var(--rms-touch);
}

.results {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.result {
  width: 100%;
  min-height: var(--rms-touch);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  text-align: left;
  padding: 8px 12px;
  border: 1px solid var(--rms-border);
  border-radius: 8px;
  background: #fff;
  font: inherit;
  cursor: pointer;
}

.result:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.block {
  display: block;
}

.chosen {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid var(--rms-primary);
  background: var(--rms-primary-soft);
  border-radius: 8px;
}

.create {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
  border: 1px dashed var(--rms-border);
  border-radius: 8px;
}

.row {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>

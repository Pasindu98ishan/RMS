<script setup lang="ts">
/** /admin/customers - customer list: search, edit, block / unblock credit (P1-CRD-01). */
import { computed, onMounted, ref, watch } from 'vue'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import InputText from 'primevue/inputtext'
import Textarea from 'primevue/textarea'
import ConfirmDialog from '@/components/ConfirmDialog.vue'
import FormField from '@/components/FormField.vue'
import VersionConflictBanner from '@/components/VersionConflictBanner.vue'
import { customersApi } from '@/api/customers'
import type { CreditStatus, Customer, CustomerPage } from '@/api/types'
import { useAction } from '@/composables/useAction'
import { useNotify } from '@/composables/useNotify'

const PAGE_SIZE = 25
const notify = useNotify()

const search = ref('')
const status = ref<'all' | CreditStatus>('all')
const page = ref(0)
const result = ref<CustomerPage | null>(null)

const loader = useAction(async () => {
  result.value = await customersApi.find({
    page: page.value,
    size: PAGE_SIZE,
    ...(search.value.trim() ? { q: search.value.trim() } : {}),
    ...(status.value !== 'all' ? { creditStatus: status.value } : {}),
  })
})
const load = () => loader.run().catch((e) => notify.error(e, 'Could not load customers'))
onMounted(load)

let timer: ReturnType<typeof setTimeout> | undefined
watch(search, () => {
  clearTimeout(timer)
  timer = setTimeout(() => {
    page.value = 0
    void load()
  }, 300)
})
watch(status, () => {
  page.value = 0
  void load()
})

const totalPages = computed(() => Math.max(1, Math.ceil((result.value?.totalItems ?? 0) / PAGE_SIZE)))
function goPage(p: number) {
  page.value = p
  void load()
}

// ---- edit
const open = ref(false)
const editing = ref<Customer | null>(null)
const form = ref({
  name: '',
  phone: '',
  address: '',
  company: '',
  nic: '',
  notes: '',
  creditStatus: 'ACTIVE' as CreditStatus,
})
const touched = ref(false)

/** PUT is a full replacement: every field is sent, blanks clear the optional ones. */
const body = (c: Customer, creditStatus: CreditStatus = c.creditStatus) => ({
  name: c.name,
  phone: c.phone,
  address: c.address,
  ...(c.company ? { company: c.company } : {}),
  ...(c.nic ? { nic: c.nic } : {}),
  ...(c.notes ? { notes: c.notes } : {}),
  creditStatus,
  version: c.version,
})

function openEdit(c: Customer) {
  editing.value = c
  form.value = {
    name: c.name,
    phone: c.phone,
    address: c.address,
    company: c.company ?? '',
    nic: c.nic ?? '',
    notes: c.notes ?? '',
    creditStatus: c.creditStatus,
  }
  touched.value = false
  saver.reset()
  open.value = true
}

const saver = useAction(async () => {
  const f = form.value
  return customersApi.update(editing.value!.id, {
    name: f.name.trim(),
    phone: f.phone.trim(),
    address: f.address.trim(),
    ...(f.company.trim() ? { company: f.company.trim() } : {}),
    ...(f.nic.trim() ? { nic: f.nic.trim() } : {}),
    ...(f.notes.trim() ? { notes: f.notes.trim() } : {}),
    creditStatus: f.creditStatus,
    version: editing.value!.version,
  })
})

const errors = computed(() => {
  const e: Record<string, string> = { ...saver.fieldErrors.value }
  if (touched.value) {
    if (!form.value.name.trim()) e.name ??= 'Enter the name.'
    if (!/^\+?\d{7,20}$/.test(form.value.phone.replace(/[\s-]/g, ''))) e.phone ??= 'Enter a phone number.'
    if (!form.value.address.trim()) e.address ??= 'Enter the address.'
  }
  return e
})
const conflict = computed(() => saver.error.value?.isVersionConflict ?? false)
const general = computed(() => {
  const err = saver.error.value
  return err && !err.fieldErrors.length && !err.isVersionConflict ? err.userMessage : null
})

async function save() {
  touched.value = true
  saver.reset()
  if (Object.keys(errors.value).length) return
  try {
    const saved = await saver.run()
    if (saved) {
      open.value = false
      notify.success('Customer saved', saved.name)
      await load()
    }
  } catch {
    /* inline */
  }
}

async function reloadAndClose() {
  open.value = false
  await load()
}

// ---- block / unblock
const toggleFor = ref<Customer | null>(null)
const toggleError = ref<string | null>(null)
const toggleBusy = ref(false)
const toggleOpen = computed({
  get: () => toggleFor.value !== null,
  set: (v: boolean) => {
    if (!v) toggleFor.value = null
  },
})

async function confirmToggle() {
  const c = toggleFor.value
  if (!c || toggleBusy.value) return
  toggleBusy.value = true
  toggleError.value = null
  try {
    const saved = await customersApi.update(c.id, body(c, c.creditStatus === 'ACTIVE' ? 'BLOCKED' : 'ACTIVE'))
    notify.success(saved.creditStatus === 'BLOCKED' ? 'Credit blocked' : 'Credit unblocked', saved.name)
    toggleFor.value = null
    await load()
  } catch (e) {
    toggleError.value = (e as { userMessage?: string }).userMessage ?? 'Could not change the customer.'
    await load()
  } finally {
    toggleBusy.value = false
  }
}
</script>

<template>
  <div class="page">
    <div class="page-header">
      <h1>Customers</h1>
    </div>
    <p class="muted small">New customers are created at the POS when taking a delivery or credit order.</p>

    <div class="toolbar">
      <div class="field grow">
        <label for="cust-search">Search</label>
        <InputText
          id="cust-search"
          v-model="search"
          placeholder="Name, phone or company"
          autocomplete="off"
          data-testid="customer-search-admin"
        />
      </div>
      <div class="field">
        <label for="cust-status">Credit</label>
        <select id="cust-status" v-model="status" class="native-select" data-testid="customer-status-filter">
          <option value="all">All</option>
          <option value="ACTIVE">Active</option>
          <option value="BLOCKED">Blocked</option>
        </select>
      </div>
    </div>

    <div class="table-wrap">
      <table class="rtable" data-testid="customers-table" :aria-busy="loader.busy.value">
        <thead>
          <tr>
            <th>Name</th>
            <th>Phone</th>
            <th>Company</th>
            <th>Address</th>
            <th>Credit</th>
            <th class="sr-only">Actions</th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="c in result?.items ?? []"
            :key="c.id"
            :class="{ inactive: c.creditStatus === 'BLOCKED' }"
            :data-testid="`customer-row-${c.phone}`"
          >
            <td data-label="Name">
              <strong>{{ c.name }}</strong>
            </td>
            <td data-label="Phone">{{ c.phone }}</td>
            <td data-label="Company">{{ c.company }}</td>
            <td data-label="Address">{{ c.address }}</td>
            <td data-label="Credit">
              <span
                class="chip"
                :class="c.creditStatus === 'ACTIVE' ? 'chip-ok' : 'chip-danger'"
                :data-testid="`customer-credit-${c.phone}`"
                >{{ c.creditStatus === 'ACTIVE' ? 'Active' : 'Blocked' }}</span
              >
            </td>
            <td data-label="" class="no-label">
              <div class="actions">
                <Button
                  label="Edit"
                  icon="pi pi-pencil"
                  size="small"
                  outlined
                  :data-testid="`customer-edit-${c.phone}`"
                  @click="openEdit(c)"
                />
                <Button
                  :label="c.creditStatus === 'ACTIVE' ? 'Block' : 'Unblock'"
                  :icon="c.creditStatus === 'ACTIVE' ? 'pi pi-ban' : 'pi pi-check'"
                  size="small"
                  text
                  :severity="c.creditStatus === 'ACTIVE' ? 'danger' : undefined"
                  :data-testid="`customer-block-${c.phone}`"
                  @click="((toggleError = null), (toggleFor = c))"
                />
              </div>
            </td>
          </tr>
          <tr v-if="result && !result.items.length">
            <td colspan="6" class="no-label empty" data-testid="customers-empty">No customers found.</td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-if="result" class="pager">
      <span class="small muted">{{ result.totalItems }} customers</span>
      <div class="pager-buttons">
        <Button
          icon="pi pi-chevron-left"
          aria-label="Previous page"
          outlined
          :disabled="page === 0 || loader.busy.value"
          @click="goPage(page - 1)"
        />
        <span class="small">Page {{ page + 1 }} of {{ totalPages }}</span>
        <Button
          icon="pi pi-chevron-right"
          aria-label="Next page"
          outlined
          :disabled="page + 1 >= totalPages || loader.busy.value"
          @click="goPage(page + 1)"
        />
      </div>
    </div>

    <Dialog
      v-model:visible="open"
      modal
      :header="editing ? `Edit ${editing.name}` : ''"
      :draggable="false"
      :closable="!saver.busy.value"
      :style="{ width: 'min(520px, calc(100vw - 24px))' }"
      data-testid="customer-dialog"
    >
      <form class="stack" novalidate @submit.prevent="save">
        <VersionConflictBanner v-if="conflict" @reload="reloadAndClose" />
        <FormField label="Name" for="c-name" name="name" :error="errors.name">
          <InputText id="c-name" v-model="form.name" maxlength="100" data-testid="customer-name" />
        </FormField>
        <FormField label="Phone" for="c-phone" name="phone" :error="errors.phone">
          <InputText id="c-phone" v-model="form.phone" inputmode="tel" data-testid="customer-phone" />
        </FormField>
        <FormField label="Address" for="c-address" name="address" :error="errors.address">
          <InputText id="c-address" v-model="form.address" maxlength="300" data-testid="customer-address" />
        </FormField>
        <FormField label="Company" for="c-company" name="company" :error="errors.company">
          <InputText id="c-company" v-model="form.company" maxlength="100" data-testid="customer-company" />
        </FormField>
        <FormField label="NIC" for="c-nic" name="nic" :error="errors.nic">
          <InputText id="c-nic" v-model="form.nic" maxlength="20" data-testid="customer-nic" />
        </FormField>
        <FormField label="Notes" for="c-notes" name="notes" :error="errors.notes">
          <Textarea
            id="c-notes"
            v-model="form.notes"
            rows="2"
            maxlength="500"
            auto-resize
            data-testid="customer-notes"
          />
        </FormField>
        <FormField label="Credit" for="c-credit" name="creditStatus">
          <select
            id="c-credit"
            v-model="form.creditStatus"
            class="native-select"
            data-testid="customer-credit-status"
          >
            <option value="ACTIVE">Active</option>
            <option value="BLOCKED">Blocked</option>
          </select>
        </FormField>
        <p v-if="general" class="field-error" role="alert" data-testid="customer-form-error">{{ general }}</p>
        <div class="dialog-actions">
          <Button
            type="button"
            label="Cancel"
            text
            severity="secondary"
            :disabled="saver.busy.value"
            @click="open = false"
          />
          <Button
            type="submit"
            label="Save"
            :loading="saver.busy.value"
            :disabled="saver.busy.value || conflict"
            data-testid="customer-save"
          />
        </div>
      </form>
    </Dialog>

    <ConfirmDialog
      v-model:visible="toggleOpen"
      :title="toggleFor?.creditStatus === 'ACTIVE' ? 'Block credit?' : 'Unblock credit?'"
      :message="
        toggleFor?.creditStatus === 'ACTIVE'
          ? `${toggleFor?.name} will not be able to start new credit orders.`
          : `${toggleFor?.name} will be able to use credit again.`
      "
      :confirm-label="toggleFor?.creditStatus === 'ACTIVE' ? 'Block' : 'Unblock'"
      :danger="toggleFor?.creditStatus === 'ACTIVE'"
      :busy="toggleBusy"
      :error="toggleError"
      @confirm="confirmToggle"
    />
  </div>
</template>

<style scoped>
.stack {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.grow {
  flex: 1;
  min-width: 200px;
}

.dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.empty {
  text-align: center;
  color: var(--rms-muted);
  padding: 24px;
}

.pager,
.pager-buttons {
  display: flex;
  align-items: center;
  gap: 10px;
}

.pager {
  justify-content: space-between;
}
</style>

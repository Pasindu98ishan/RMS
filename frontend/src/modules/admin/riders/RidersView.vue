<script setup lang="ts">
/** /admin/riders - the rider list (P1-DEL-01). Riders are never deleted, only deactivated. */
import { computed, onMounted, ref } from 'vue'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import InputText from 'primevue/inputtext'
import ToggleSwitch from 'primevue/toggleswitch'
import FormField from '@/components/FormField.vue'
import VersionConflictBanner from '@/components/VersionConflictBanner.vue'
import { ridersApi } from '@/api/riders'
import type { Rider } from '@/api/types'
import { useAction } from '@/composables/useAction'
import { useNotify } from '@/composables/useNotify'

const notify = useNotify()
const riders = ref<Rider[]>([])
const loader = useAction(async () => {
  riders.value = await ridersApi.list()
})
const load = () => loader.run().catch((e) => notify.error(e, 'Could not load riders'))
onMounted(load)

const open = ref(false)
const editing = ref<Rider | null>(null)
const name = ref('')
const phone = ref('')
const active = ref(true)
const touched = ref(false)

const saver = useAction(async () => {
  const body = { name: name.value.trim(), phone: phone.value.trim(), active: active.value }
  return editing.value
    ? ridersApi.update(editing.value.id, { ...body, version: editing.value.version })
    : ridersApi.create(body)
})

function openDialog(r: Rider | null) {
  editing.value = r
  name.value = r?.name ?? ''
  phone.value = r?.phone ?? ''
  active.value = r?.active ?? true
  touched.value = false
  saver.reset()
  open.value = true
}

const errors = computed(() => {
  const e: Record<string, string> = { ...saver.fieldErrors.value }
  if (touched.value) {
    if (!name.value.trim()) e.name ??= 'Enter the rider name.'
    if (!/^\+?\d{7,20}$/.test(phone.value.replace(/[\s-]/g, '')))
      e.phone ??= 'Enter a phone number (digits only).'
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
      notify.success(editing.value ? 'Rider saved' : 'Rider added', saved.name)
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

const toggling = ref<string | null>(null)
async function toggleActive(r: Rider) {
  toggling.value = r.id
  try {
    const saved = await ridersApi.update(r.id, {
      name: r.name,
      phone: r.phone,
      active: !r.active,
      version: r.version,
    })
    notify.success(saved.active ? 'Rider activated' : 'Rider deactivated', saved.name)
  } catch (e) {
    notify.error(e, 'Could not change the rider')
  } finally {
    toggling.value = null
    await load()
  }
}
</script>

<template>
  <div class="page">
    <div class="page-header">
      <h1>Riders</h1>
      <Button label="New rider" icon="pi pi-plus" data-testid="rider-create" @click="openDialog(null)" />
    </div>
    <p class="muted small">Only active riders can be assigned to delivery orders.</p>

    <div class="table-wrap">
      <table class="rtable" data-testid="riders-table" :aria-busy="loader.busy.value">
        <thead>
          <tr>
            <th>Name</th>
            <th>Phone</th>
            <th>Status</th>
            <th class="sr-only">Actions</th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="r in riders"
            :key="r.id"
            :class="{ inactive: !r.active }"
            :data-testid="`rider-row-${r.name}`"
          >
            <td data-label="Name">
              <strong>{{ r.name }}</strong>
            </td>
            <td data-label="Phone">
              <a :href="`tel:${r.phone}`">{{ r.phone }}</a>
            </td>
            <td data-label="Status">
              <span class="chip" :class="r.active ? 'chip-ok' : 'chip-muted'">{{
                r.active ? 'Active' : 'Inactive'
              }}</span>
            </td>
            <td data-label="" class="no-label">
              <div class="actions">
                <Button
                  label="Edit"
                  icon="pi pi-pencil"
                  size="small"
                  outlined
                  :data-testid="`rider-edit-${r.name}`"
                  @click="openDialog(r)"
                />
                <Button
                  :label="r.active ? 'Deactivate' : 'Activate'"
                  :icon="r.active ? 'pi pi-ban' : 'pi pi-check'"
                  size="small"
                  text
                  :severity="r.active ? 'danger' : undefined"
                  :loading="toggling === r.id"
                  :data-testid="`rider-toggle-${r.name}`"
                  @click="toggleActive(r)"
                />
              </div>
            </td>
          </tr>
          <tr v-if="!riders.length && !loader.busy.value">
            <td colspan="4" class="no-label empty">No riders yet.</td>
          </tr>
        </tbody>
      </table>
    </div>

    <Dialog
      v-model:visible="open"
      modal
      :header="editing ? `Edit ${editing.name}` : 'New rider'"
      :draggable="false"
      :closable="!saver.busy.value"
      :style="{ width: 'min(440px, calc(100vw - 24px))' }"
      data-testid="rider-dialog-form"
    >
      <form class="stack" novalidate @submit.prevent="save">
        <VersionConflictBanner v-if="conflict" @reload="reloadAndClose" />
        <FormField label="Name" for="rider-name" name="name" :error="errors.name">
          <InputText id="rider-name" v-model="name" maxlength="100" data-testid="rider-name" />
        </FormField>
        <FormField label="Phone" for="rider-phone" name="phone" :error="errors.phone">
          <InputText id="rider-phone" v-model="phone" inputmode="tel" data-testid="rider-phone" />
        </FormField>
        <label class="switch">
          <ToggleSwitch v-model="active" input-id="rider-active" data-testid="rider-active" />
          <span>Active</span>
        </label>
        <p v-if="general" class="field-error" role="alert" data-testid="rider-form-error">{{ general }}</p>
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
            :label="editing ? 'Save' : 'Add rider'"
            :loading="saver.busy.value"
            :disabled="saver.busy.value || conflict"
            data-testid="rider-save"
          />
        </div>
      </form>
    </Dialog>
  </div>
</template>

<style scoped>
.stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.switch {
  display: flex;
  align-items: center;
  gap: 8px;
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
</style>

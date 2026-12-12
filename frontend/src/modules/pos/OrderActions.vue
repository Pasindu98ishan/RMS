<script setup lang="ts">
/**
 * Order action buttons. Which ones exist is decided only by the server's `allowedActions` (plus
 * ORDER_CUSTOM_ITEM for the custom-item button): nothing is derived from the order status here.
 */
import { computed } from 'vue'
import Button from 'primevue/button'
import type { OrderAction } from '@/api/types'

const props = defineProps<{
  allowed: readonly OrderAction[]
  /** Op in progress, disables everything (no double submit). */
  busy: boolean
  /** The user holds ORDER_CUSTOM_ITEM. */
  customItem: boolean
  pendingCount: number
}>()
const emit = defineEmits<{
  send: []
  hold: []
  recall: []
  served: []
  move: []
  merge: []
  split: []
  assignRider: []
  pickedUp: []
  delivered: []
  customItem: []
  details: []
}>()

const has = (a: OrderAction) => props.allowed.includes(a)
const showCustom = computed(() => has('ADD_LINE') && props.customItem)
</script>

<template>
  <div class="actions" data-testid="order-actions">
    <Button
      v-if="has('SEND_TO_KITCHEN')"
      class="primary"
      icon="pi pi-send"
      :label="`Send to kitchen${pendingCount ? ` (${pendingCount})` : ''}`"
      :disabled="busy"
      data-testid="order-action-SEND_TO_KITCHEN"
      @click="emit('send')"
    />
    <Button
      v-if="has('MARK_SERVED')"
      icon="pi pi-check-circle"
      label="Mark served"
      severity="success"
      :disabled="busy"
      data-testid="order-action-MARK_SERVED"
      @click="emit('served')"
    />
    <Button
      v-if="has('RECALL')"
      class="primary"
      icon="pi pi-play"
      label="Recall"
      :disabled="busy"
      data-testid="order-action-RECALL"
      @click="emit('recall')"
    />
    <Button
      v-if="has('HOLD')"
      icon="pi pi-pause"
      label="Hold"
      outlined
      :disabled="busy"
      data-testid="order-action-HOLD"
      @click="emit('hold')"
    />
    <Button
      v-if="showCustom"
      icon="pi pi-plus-circle"
      label="Custom item"
      outlined
      :disabled="busy"
      data-testid="order-action-CUSTOM_ITEM"
      @click="emit('customItem')"
    />
    <Button
      v-if="has('UPDATE_ORDER')"
      icon="pi pi-user-edit"
      label="Details"
      outlined
      :disabled="busy"
      data-testid="order-action-UPDATE_ORDER"
      @click="emit('details')"
    />
    <Button
      v-if="has('MOVE_TABLE')"
      icon="pi pi-arrows-h"
      label="Move"
      outlined
      :disabled="busy"
      data-testid="order-action-MOVE_TABLE"
      @click="emit('move')"
    />
    <Button
      v-if="has('MERGE')"
      icon="pi pi-link"
      label="Merge"
      outlined
      :disabled="busy"
      data-testid="order-action-MERGE"
      @click="emit('merge')"
    />
    <Button
      v-if="has('SPLIT')"
      icon="pi pi-clone"
      label="Split"
      outlined
      :disabled="busy"
      data-testid="order-action-SPLIT"
      @click="emit('split')"
    />
    <Button
      v-if="has('ASSIGN_RIDER')"
      icon="pi pi-user"
      label="Assign rider"
      outlined
      :disabled="busy"
      data-testid="order-action-ASSIGN_RIDER"
      @click="emit('assignRider')"
    />
    <Button
      v-if="has('MARK_PICKED_UP')"
      icon="pi pi-box"
      label="Picked up"
      :disabled="busy"
      data-testid="order-action-MARK_PICKED_UP"
      @click="emit('pickedUp')"
    />
    <Button
      v-if="has('MARK_DELIVERED')"
      icon="pi pi-check"
      label="Delivered"
      severity="success"
      :disabled="busy"
      data-testid="order-action-MARK_DELIVERED"
      @click="emit('delivered')"
    />
  </div>
</template>

<style scoped>
.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding-top: 10px;
}

.actions :deep(.p-button) {
  min-height: 52px;
  flex: 1 1 140px;
  font-weight: 700;
}

.actions :deep(.primary) {
  flex-basis: 100%;
  min-height: 56px;
  font-size: 1.05rem;
}
</style>

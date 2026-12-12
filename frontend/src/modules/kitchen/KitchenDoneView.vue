<script setup lang="ts">
/** /kitchen/done - this station's tickets handed over in the last 2 hours, newest first (P1-KDS-02). Read only. */
import { onMounted, ref } from 'vue'
import { kitchenApi } from '@/api/kitchen'
import { errorMessage } from '@/api/errors'
import type { KitchenKot } from '@/api/types'
import KotCard from './KotCard.vue'
import TicketRail from './TicketRail.vue'
import { sortNewestHandedOver } from './kdsLogic'

const kots = ref<KitchenKot[]>([])
const loaded = ref(false)
const error = ref<string | null>(null)

async function load() {
  try {
    kots.value = sortNewestHandedOver(await kitchenApi.listDone())
    error.value = null
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    loaded.value = true
  }
}
onMounted(load)
</script>

<template>
  <div class="done" data-testid="kds-done">
    <div class="head">
      <h2>Handed over - last 2 hours</h2>
      <button type="button" class="reload" data-testid="kds-done-reload" @click="load">
        <i class="pi pi-refresh" aria-hidden="true" /> Refresh
      </button>
    </div>
    <p v-if="error" class="error" role="alert" data-testid="kds-done-error">{{ error }}</p>
    <TicketRail v-if="kots.length" :count="kots.length" testid="kds-done-grid">
      <KotCard v-for="k in kots" :key="k.id" :kot="k" :now-ms="Date.now()" readonly />
    </TicketRail>
    <p v-else-if="loaded && !error" class="empty" data-testid="kds-done-empty">
      Nothing handed over in the last 2 hours.
    </p>
  </div>
</template>

<style scoped>
/* Colours from the --kds-* variables of KitchenLayout. */
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
}

h2 {
  font-family: var(--kds-font-display);
  font-size: 1.8rem;
  font-weight: 700;
  margin: 0;
}

.reload {
  min-height: 52px;
  padding: 0 18px;
  border-radius: 6px;
  border: 2px solid var(--kds-paper);
  background: transparent;
  color: var(--kds-paper);
  font-family: var(--kds-font-display);
  font-weight: 700;
  font-size: 1.3rem;
  cursor: pointer;
}

.done {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.empty {
  text-align: center;
  color: var(--kds-rail-text);
  font-size: 1.5rem;
  margin-top: 64px;
}

.error {
  background: var(--kds-brick);
  color: #fff;
  padding: 12px 16px;
  border-radius: 6px;
  font-weight: 700;
}
</style>

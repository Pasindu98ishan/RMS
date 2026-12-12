<script setup lang="ts">
/**
 * DEV BUILD ONLY (real backend, not mock mode): "Dev: use this device as..." on /login. A tap stores
 * the chosen dev terminal's id + device token exactly like a real registration (terminal store,
 * same storage key); "Personal (no device)" forgets it. The login page then shows the new name.
 */
import { useTerminalStore } from '@/stores/terminal'
import { DEV_TERMINALS, type DevTerminal } from './devTerminals'

const terminalStore = useTerminalStore()

function use(t: DevTerminal) {
  terminalStore.problem = null
  terminalStore.adopt({
    terminalId: t.id,
    deviceToken: t.deviceToken,
    terminal: { id: t.id, name: t.name, type: t.type, active: true },
    registeredAt: new Date().toISOString(),
  })
}

function personal() {
  terminalStore.problem = null
  terminalStore.forget()
}
</script>

<template>
  <div class="dev-picker" data-testid="dev-terminal-picker">
    <span class="title">Dev: use this device as…</span>
    <div class="buttons">
      <button
        v-for="t in DEV_TERMINALS"
        :key="t.key"
        type="button"
        class="b"
        :class="{ on: terminalStore.terminalId === t.id }"
        :aria-pressed="terminalStore.terminalId === t.id"
        :data-testid="`dev-terminal-${t.key}`"
        @click="use(t)"
      >
        {{ t.label }}
      </button>
      <button
        type="button"
        class="b"
        :class="{ on: !terminalStore.terminalId }"
        :aria-pressed="!terminalStore.terminalId"
        data-testid="dev-terminal-personal"
        @click="personal"
      >
        Personal (no device)
      </button>
    </div>
  </div>
</template>

<style scoped>
.dev-picker {
  margin-top: 16px;
  padding: 10px;
  border: 1px dashed var(--rms-warn);
  border-radius: 8px;
  background: var(--rms-warn-soft);
}

.title {
  display: block;
  font-size: 0.8rem;
  font-weight: 700;
  color: #7a3b05;
  margin-bottom: 6px;
}

.buttons {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.b {
  min-height: 36px;
  padding: 0 10px;
  border-radius: 6px;
  border: 1px solid var(--rms-border);
  background: #fff;
  font: inherit;
  font-size: 0.85rem;
  cursor: pointer;
}

.b.on {
  border-color: var(--rms-primary);
  background: var(--rms-primary-soft);
  color: var(--rms-primary);
  font-weight: 700;
}
</style>

<script setup lang="ts">
/** Mute / unmute alert sounds for this browser session (Q-M13-2). */
import { computed } from 'vue'
import { useSoundStore } from '@/stores/sound'

const props = defineProps<{ testid?: string; compact?: boolean }>()
const sound = useSoundStore()
const label = computed(() => (sound.muted ? 'Sound off' : 'Sound on'))
</script>

<template>
  <button
    type="button"
    class="sound-toggle"
    :class="{ off: sound.muted }"
    :aria-pressed="sound.muted"
    :aria-label="sound.muted ? 'Sound is off - tap to turn it on' : 'Sound is on - tap to mute'"
    :title="label"
    :data-testid="props.testid ?? 'sound-toggle'"
    @click="sound.setMuted(!sound.muted)"
  >
    <i class="pi" :class="sound.muted ? 'pi-volume-off' : 'pi-volume-up'" aria-hidden="true" />
    <span v-if="!props.compact" class="txt">{{ label }}</span>
  </button>
</template>

<style scoped>
.sound-toggle {
  min-width: 48px;
  min-height: 48px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  border-radius: 10px;
  border: 1px solid rgba(255, 255, 255, 0.25);
  background: transparent;
  color: #fff;
  font: inherit;
  padding: 0 10px;
  cursor: pointer;
}

.sound-toggle.off {
  background: rgba(239, 68, 68, 0.25);
  border-color: #ef4444;
}

.txt {
  font-size: 0.85rem;
}
</style>

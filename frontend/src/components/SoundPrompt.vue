<script setup lang="ts">
/**
 * "Tap to enable sound" (m1.3-scope.md decision 11). Shown while the browser still blocks audio; the
 * first tap anywhere on the page (or on this button) enables it for the rest of the session.
 */
import { onMounted } from 'vue'
import { useSoundStore } from '@/stores/sound'

const props = defineProps<{ dark?: boolean; testid?: string }>()
const emit = defineEmits<{ enabled: [] }>()
const sound = useSoundStore()

onMounted(() => sound.listenForGesture())

async function enable() {
  if (await sound.unlock()) emit('enabled')
}
</script>

<template>
  <button
    v-if="!sound.enabled"
    type="button"
    class="sound-prompt"
    :class="{ dark: props.dark }"
    :data-testid="props.testid ?? 'sound-enable'"
    @click="enable"
  >
    <i class="pi pi-volume-up" aria-hidden="true" />
    <span>Tap to enable sound</span>
  </button>
</template>

<style scoped>
.sound-prompt {
  position: fixed;
  left: 50%;
  bottom: 20px;
  transform: translateX(-50%);
  z-index: 1100;
  display: inline-flex;
  align-items: center;
  gap: 10px;
  min-height: 56px;
  padding: 0 24px;
  border-radius: 999px;
  border: 2px solid var(--rms-warn);
  background: var(--rms-warn-soft);
  color: #7a3b05;
  font: inherit;
  font-size: 1.15rem;
  font-weight: 800;
  box-shadow: 0 6px 24px rgba(0, 0, 0, 0.25);
  cursor: pointer;
}

/* Kitchen screen: saffron with ink text (ink on saffron 7.6:1), from the --kds-* variables. */
.sound-prompt.dark {
  background: var(--kds-saffron, #e3a21a);
  border-color: var(--kds-ink, #1f1d1a);
  color: var(--kds-ink, #1f1d1a);
  font-family: var(--kds-font-display, inherit);
  font-size: 1.6rem;
  min-height: 72px;
  border-radius: 6px;
  box-shadow: 0 2px 0 rgba(0, 0, 0, 0.35);
}

.sound-prompt i {
  font-size: 1.3em;
}
</style>

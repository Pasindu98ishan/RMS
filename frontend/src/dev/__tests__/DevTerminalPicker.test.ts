import { beforeEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import DevTerminalPicker from '../DevTerminalPicker.vue'
import { useTerminalStore } from '@/stores/terminal'
import { STORAGE_KEYS } from '@/utils/storage'

describe('Dev terminal picker (dev build only)', () => {
  beforeEach(() => {
    localStorage.clear()
    setActivePinia(createPinia())
  })

  it('stores the chosen dev terminal like a registration and "Personal" forgets it', async () => {
    const w = mount(DevTerminalPicker)
    const store = useTerminalStore()
    for (const key of ['cashier', 'reception', 'kitchen-1', 'kitchen-2', 'kitchen-3', 'admin', 'personal'])
      expect(w.find(`[data-testid="dev-terminal-${key}"]`).exists()).toBe(true)

    await w.get('[data-testid="dev-terminal-kitchen-2"]').trigger('click')
    expect(store.terminalId).toBe('00000000-0000-0000-0de0-000000000004')
    expect(store.terminal?.name).toBe('DEV Kitchen 2')
    expect(store.terminal?.type).toBe('KITCHEN')
    const saved = JSON.parse(localStorage.getItem(STORAGE_KEYS.terminal) ?? 'null')
    expect(saved).toMatchObject({ terminalId: store.terminalId, deviceToken: 'dev-kitchen-2-token' })
    expect(w.get('[data-testid="dev-terminal-kitchen-2"]').attributes('aria-pressed')).toBe('true')

    await w.get('[data-testid="dev-terminal-personal"]').trigger('click')
    expect(store.terminalId).toBeNull()
    expect(localStorage.getItem(STORAGE_KEYS.terminal)).toBeNull()
  })
})

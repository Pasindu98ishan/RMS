import { defineStore } from 'pinia'
import { computed, ref, shallowRef } from 'vue'
import { menuApi } from '@/api/menu'
import type { PosCategory, PosMenu, PosMenuItem, PosModifierGroup } from '@/api/types'

export interface IndexedItem {
  item: PosMenuItem
  categoryId: string
  /** "code name" lower-cased, for local search. */
  haystack: string
}

/** Builds the search index once per menu load. */
export function indexMenu(menu: PosMenu): IndexedItem[] {
  return menu.categories.flatMap((c) =>
    c.items.map((item) => ({ item, categoryId: c.id, haystack: `${item.code} ${item.name}`.toLowerCase() })),
  )
}

/**
 * Local search by code or name (P1-ORD-03: results while typing, <= 300 ms on 300 items). Every word
 * must match; an exact code match comes first.
 */
export function filterMenuItems(
  index: readonly IndexedItem[],
  term: string,
  categoryId?: string | null,
): PosMenuItem[] {
  const words = term.trim().toLowerCase().split(/\s+/).filter(Boolean)
  const pool = categoryId && !words.length ? index.filter((x) => x.categoryId === categoryId) : index
  if (!words.length) return pool.map((x) => x.item)
  const hits = pool.filter((x) => words.every((w) => x.haystack.includes(w)))
  const code = words.join(' ')
  return hits
    .sort((a, b) => Number(b.item.code.toLowerCase() === code) - Number(a.item.code.toLowerCase() === code))
    .map((x) => x.item)
}

const REFRESH_MS = 5 * 60_000

/**
 * The sellable menu for the order screen (GET /menu/pos), loaded at login and refreshed every few
 * minutes and when the window regains focus (no menu event in M1.2).
 */
export const usePosMenuStore = defineStore('posMenu', () => {
  const menu = shallowRef<PosMenu | null>(null)
  const index = shallowRef<IndexedItem[]>([])
  const loading = ref(false)
  const loadedAt = ref(0)
  let timer: ReturnType<typeof setInterval> | null = null

  const categories = computed<PosCategory[]>(() => menu.value?.categories ?? [])
  const groupsById = computed(() => new Map((menu.value?.modifierGroups ?? []).map((g) => [g.id, g])))
  const itemsById = computed(() => new Map(index.value.map((x) => [x.item.id, x.item])))
  const stations = computed(() => menu.value?.kitchenStations ?? [])

  async function load(force = false) {
    if (loading.value || (!force && menu.value && Date.now() - loadedAt.value < 60_000)) return
    loading.value = true
    try {
      const m = await menuApi.posMenu()
      menu.value = m
      index.value = indexMenu(m)
      loadedAt.value = Date.now()
    } finally {
      loading.value = false
    }
  }

  const onFocus = () => void load().catch(() => undefined)

  function startAutoRefresh() {
    if (timer) return
    timer = setInterval(() => void load(true).catch(() => undefined), REFRESH_MS)
    window.addEventListener('focus', onFocus)
  }

  function stopAutoRefresh() {
    if (timer) clearInterval(timer)
    timer = null
    window.removeEventListener('focus', onFocus)
  }

  function groupsFor(item: PosMenuItem): PosModifierGroup[] {
    return item.modifierGroupIds
      .map((id) => groupsById.value.get(id))
      .filter((g): g is PosModifierGroup => !!g)
  }

  function search(term: string, categoryId?: string | null) {
    return filterMenuItems(index.value, term, categoryId)
  }

  return {
    menu,
    loading,
    categories,
    stations,
    itemsById,
    load,
    startAutoRefresh,
    stopAutoRefresh,
    groupsFor,
    search,
  }
})

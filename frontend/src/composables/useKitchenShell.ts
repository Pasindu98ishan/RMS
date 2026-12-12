import { onBeforeUnmount, onMounted } from 'vue'

export const KITCHEN_MANIFEST = '/kitchen.webmanifest'

/**
 * KDS PWA shell (decision 12): while the kitchen screen is open the page points at the kitchen
 * manifest (installs full screen, landscape, starting at /kitchen). `enterFullScreen` is called from
 * the first tap on a touch tablet (fullscreen and orientation lock need a user gesture).
 */
export function useKitchenShell() {
  let link: HTMLLinkElement | null = null
  let previousHref: string | null = null
  let created = false

  onMounted(() => {
    link = document.querySelector<HTMLLinkElement>('link[rel="manifest"]')
    if (!link) {
      link = document.createElement('link')
      link.rel = 'manifest'
      document.head.appendChild(link)
      created = true
    } else {
      previousHref = link.getAttribute('href')
    }
    link.setAttribute('href', KITCHEN_MANIFEST)
  })

  onBeforeUnmount(() => {
    if (!link) return
    if (created) link.remove()
    else if (previousHref) link.setAttribute('href', previousHref)
    link = null
  })
}

/** Full screen + landscape on touch tablets; ignored on desktops and where the browser refuses. */
export async function enterFullScreen(): Promise<void> {
  if (typeof window === 'undefined' || !window.matchMedia?.('(pointer: coarse)').matches) return
  try {
    if (!document.fullscreenElement) await document.documentElement.requestFullscreen?.()
    const o = screen.orientation as ScreenOrientation & { lock?: (o: string) => Promise<void> }
    await o.lock?.('landscape')
  } catch {
    /* not allowed here (desktop browser, iOS): the installed PWA opens full screen anyway */
  }
}

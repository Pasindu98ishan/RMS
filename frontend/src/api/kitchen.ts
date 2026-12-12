import { api, data } from './client'
import type { KitchenHeartbeat, KitchenKot, KotNextStatus, StationStatus } from './types'

const kot = (kotId: string) => ({ path: { kotId } })

/**
 * Kitchen operations (M1.3, contract 0.5.0). All need a terminal session. A Kitchen terminal reads
 * and steps its own station only (stationId may be left out); KDS_VIEW_ALL users may pass any station.
 */
export const kitchenApi = {
  listKots(stationId?: string) {
    return data<KitchenKot[]>(api.GET('/kots', { params: { query: stationId ? { stationId } : {} } }))
  },
  listDone(stationId?: string) {
    return data<KitchenKot[]>(api.GET('/kots/done', { params: { query: stationId ? { stationId } : {} } }))
  },
  getKot(kotId: string) {
    return data<KitchenKot>(api.GET('/kots/{kotId}', { params: kot(kotId) }))
  },
  step(kotId: string, status: KotNextStatus) {
    return data<KitchenKot>(api.POST('/kots/{kotId}/status', { params: kot(kotId), body: { status } }))
  },
  undo(kotId: string) {
    return data<KitchenKot>(api.POST('/kots/{kotId}/undo', { params: kot(kotId) }))
  },
  resend(kotId: string) {
    return data<KitchenKot>(api.POST('/kots/{kotId}/resend', { params: kot(kotId) }))
  },
  heartbeat() {
    return data<KitchenHeartbeat>(api.POST('/kitchen/heartbeat'))
  },
  stationStatuses() {
    return data<StationStatus[]>(api.GET('/kitchen/stations/status'))
  },
}

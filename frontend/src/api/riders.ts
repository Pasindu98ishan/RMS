import { api, data } from './client'
import type { CreateRiderRequest, Rider, UpdateRiderRequest } from './types'

export const ridersApi = {
  /** Needs ORDER_VIEW (the rider-assign dialog uses it too). */
  list(active?: boolean) {
    return data<Rider[]>(api.GET('/riders', { params: { query: active === undefined ? {} : { active } } }))
  },
  create(body: CreateRiderRequest) {
    return data<Rider>(api.POST('/riders', { body }))
  },
  update(riderId: string, body: UpdateRiderRequest) {
    return data<Rider>(api.PUT('/riders/{riderId}', { params: { path: { riderId } }, body }))
  },
}

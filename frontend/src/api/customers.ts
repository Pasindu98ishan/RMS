import { api, data } from './client'
import type {
  CreateCustomerRequest,
  Customer,
  CustomerPage,
  FindCustomersQuery,
  UpdateCustomerRequest,
} from './types'

export const customersApi = {
  find(query: FindCustomersQuery) {
    return data<CustomerPage>(api.GET('/customers', { params: { query } }))
  },
  get(customerId: string) {
    return data<Customer>(api.GET('/customers/{customerId}', { params: { path: { customerId } } }))
  },
  create(body: CreateCustomerRequest) {
    return data<Customer>(api.POST('/customers', { body }))
  },
  /** Full replacement: optional fields left out are cleared. */
  update(customerId: string, body: UpdateCustomerRequest) {
    return data<Customer>(api.PUT('/customers/{customerId}', { params: { path: { customerId } }, body }))
  },
}

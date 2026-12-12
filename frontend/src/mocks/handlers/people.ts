/** Mock customers and riders (contract 0.4.0): phone lookup, quick-create, full-replacement PUT, block. */
import type { FieldError } from '@/api/errors'
import type { Customer, Rider } from '@/api/types'
import { audit, db, newId, nowIso, persist } from '../db'
import { http, latency, mustCaller, notFound, paginate, problem, validation, versionConflict } from '../http'

/** The server strips spaces and dashes before checking a phone (CustomerPhone / RiderPhone). */
export const normalizePhone = (p: string) => p.replace(/[\s-]/g, '')
const PHONE_RE = /^\+?\d{7,20}$/

function customerErrors(body: {
  name?: string
  phone?: string
  address?: string
  company?: string
  nic?: string
  notes?: string
}): FieldError[] {
  const fe: FieldError[] = []
  if (!body.name?.trim() || body.name.length > 100)
    fe.push({ field: 'name', message: 'Name is required (up to 100 characters)' })
  if (!PHONE_RE.test(normalizePhone(body.phone ?? '')))
    fe.push({ field: 'phone', message: 'Enter a phone number (digits, optional leading +)' })
  if (!body.address?.trim() || body.address.length > 300)
    fe.push({ field: 'address', message: 'Address is required (up to 300 characters)' })
  if (body.company && body.company.length > 100)
    fe.push({ field: 'company', message: 'Company is up to 100 characters' })
  if (body.nic && body.nic.length > 20) fe.push({ field: 'nic', message: 'NIC is up to 20 characters' })
  if (body.notes && body.notes.length > 500)
    fe.push({ field: 'notes', message: 'Notes are up to 500 characters' })
  return fe
}

function riderErrors(body: { name?: string; phone?: string }): FieldError[] {
  const fe: FieldError[] = []
  if (!body.name?.trim() || body.name.length > 100)
    fe.push({ field: 'name', message: 'Name is required (up to 100 characters)' })
  if (!PHONE_RE.test(normalizePhone(body.phone ?? '')))
    fe.push({ field: 'phone', message: 'Enter a phone number (digits, optional leading +)' })
  return fe
}

const phoneTaken = () =>
  problem(409, 'CUSTOMER_PHONE_TAKEN', 'Another customer already has this phone number.')
const riderPhoneTaken = () =>
  problem(409, 'RIDER_PHONE_TAKEN', 'An active rider already has this phone number.')

export const peopleHandlers = [
  http.get('/customers', async ({ query, response }) => {
    await latency()
    const phone = query.get('phone')
    const q = query.get('q')?.trim().toLowerCase()
    const status = query.get('creditStatus')
    let list = db.customers.slice()
    if (phone) list = list.filter((c) => normalizePhone(c.phone) === normalizePhone(phone))
    if (q) {
      list = list.filter(
        (c) =>
          c.name.toLowerCase().includes(q) ||
          c.phone.includes(q) ||
          (c.company ?? '').toLowerCase().includes(q),
      )
    }
    if (status) list = list.filter((c) => c.creditStatus === status)
    list.sort((a, b) => a.name.localeCompare(b.name))
    const page = paginate(list, query.get('page'), query.get('size'))
    if (!page) return response.untyped(problem(400, 'MALFORMED_REQUEST', 'Bad page or size.'))
    return response(200).json(page)
  }),

  http.post('/customers', async ({ request, response }) => {
    await latency()
    const c = mustCaller(request)
    const body = await request.json()
    const fe = customerErrors(body)
    if (fe.length) return response.untyped(validation(fe))
    const phone = normalizePhone(body.phone)
    if (db.customers.some((x) => normalizePhone(x.phone) === phone)) return response.untyped(phoneTaken())
    const now = nowIso()
    const cust: Customer = {
      id: newId(),
      name: body.name.trim(),
      phone,
      address: body.address.trim(),
      ...(body.company?.trim() ? { company: body.company.trim() } : {}),
      ...(body.nic?.trim() ? { nic: body.nic.trim() } : {}),
      ...(body.notes?.trim() ? { notes: body.notes.trim() } : {}),
      creditStatus: body.creditStatus ?? 'ACTIVE',
      version: 1,
      createdAt: now,
      updatedAt: now,
    }
    db.customers.push(cust)
    audit('CREATE', 'CUSTOMER', {
      actor: c.user,
      terminal: c.terminal,
      entityId: cust.id,
      after: { name: cust.name, phone },
    })
    persist()
    return response(201).json(cust)
  }),

  http.get('/customers/{customerId}', async ({ params, response }) => {
    await latency()
    const cust = db.customers.find((x) => x.id === params.customerId)
    return cust ? response(200).json(cust) : response.untyped(notFound('customer'))
  }),

  http.put('/customers/{customerId}', async ({ params, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const cust = db.customers.find((x) => x.id === params.customerId)
    if (!cust) return response.untyped(notFound('customer'))
    const body = await request.json()
    const fe = customerErrors(body)
    if (fe.length) return response.untyped(validation(fe))
    if (body.version !== cust.version) return response.untyped(versionConflict('customer'))
    const phone = normalizePhone(body.phone)
    if (db.customers.some((x) => x.id !== cust.id && normalizePhone(x.phone) === phone))
      return response.untyped(phoneTaken())
    // Full replacement: optional fields left out are cleared.
    const next: Customer = {
      id: cust.id,
      name: body.name.trim(),
      phone,
      address: body.address.trim(),
      ...(body.company?.trim() ? { company: body.company.trim() } : {}),
      ...(body.nic?.trim() ? { nic: body.nic.trim() } : {}),
      ...(body.notes?.trim() ? { notes: body.notes.trim() } : {}),
      creditStatus: body.creditStatus,
      version: cust.version + 1,
      createdAt: cust.createdAt,
      updatedAt: nowIso(),
    }
    db.customers[db.customers.indexOf(cust)] = next
    audit('UPDATE', 'CUSTOMER', {
      actor: c.user,
      terminal: c.terminal,
      entityId: cust.id,
      before: { creditStatus: cust.creditStatus, phone: cust.phone },
      after: { creditStatus: next.creditStatus, phone },
    })
    persist()
    return response(200).json(next)
  }),

  http.get('/riders', async ({ query, response }) => {
    await latency()
    const active = query.get('active')
    let list = db.riders.slice()
    if (active === 'true' || active === 'false') list = list.filter((r) => r.active === (active === 'true'))
    list.sort((a, b) => a.name.localeCompare(b.name))
    return response(200).json(list)
  }),

  http.post('/riders', async ({ request, response }) => {
    await latency()
    const c = mustCaller(request)
    const body = await request.json()
    const fe = riderErrors(body)
    if (fe.length) return response.untyped(validation(fe))
    const phone = normalizePhone(body.phone)
    const active = body.active ?? true
    if (active && db.riders.some((r) => r.active && normalizePhone(r.phone) === phone)) {
      return response.untyped(riderPhoneTaken())
    }
    const now = nowIso()
    const rider: Rider = {
      id: newId(),
      name: body.name.trim(),
      phone,
      active,
      version: 1,
      createdAt: now,
      updatedAt: now,
    }
    db.riders.push(rider)
    audit('CREATE', 'RIDER', {
      actor: c.user,
      terminal: c.terminal,
      entityId: rider.id,
      after: { name: rider.name },
    })
    persist()
    return response(201).json(rider)
  }),

  http.put('/riders/{riderId}', async ({ params, request, response }) => {
    await latency()
    const c = mustCaller(request)
    const rider = db.riders.find((r) => r.id === params.riderId)
    if (!rider) return response.untyped(notFound('rider'))
    const body = await request.json()
    const fe = riderErrors(body)
    if (fe.length) return response.untyped(validation(fe))
    if (body.version !== rider.version) return response.untyped(versionConflict('rider'))
    const phone = normalizePhone(body.phone)
    if (
      body.active &&
      db.riders.some((r) => r.id !== rider.id && r.active && normalizePhone(r.phone) === phone)
    ) {
      return response.untyped(riderPhoneTaken())
    }
    Object.assign(rider, {
      name: body.name.trim(),
      phone,
      active: body.active,
      version: rider.version + 1,
      updatedAt: nowIso(),
    })
    audit('UPDATE', 'RIDER', {
      actor: c.user,
      terminal: c.terminal,
      entityId: rider.id,
      after: { name: rider.name, active: rider.active },
    })
    persist()
    return response(200).json(rider)
  }),
]

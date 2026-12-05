// Role-based access attack test against a running SafeGate backend (dev profile, demo data, OTP 123456).
//
// Configurable roles (V13-V15) must hold on the server, not only in the dashboard:
//  1. Staff holding a read-only template (Read-Only Admin, Auditor) replay every operation of the OpenAPI spec that
//     changes data, with ids from the demo society and bodies generated from the schemas. Any 2xx outside the caller's
//     own account (profile, devices, notifications, Add Home, app feedback) is a violation.
//  2. A role manager who does not hold the money permissions tries to escalate: create, copy or give roles with
//     permissions they lack, change their own roles, edit templates and built-in roles. Each attempt must be refused
//     with its documented error code.
//  3. /users/me of the read-only staff lists view permissions only (what the dashboard builds its buttons from).
//
// It creates data (staff members, roles), so never point it at production.
// Usage: node scripts/security/role_attack.mjs openapi.json [baseUrl]      (exit code 1 on any violation)
import { randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'

const spec = JSON.parse(readFileSync(process.argv[2], 'utf8'))
const BASE = process.argv[3] ?? process.env.SAFEGATE_URL ?? 'http://localhost:8080'
const SC = spec.components?.schemas ?? {}
// 1x1 PNG: passes the server's file sniffing, so uploads reach the access check.
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64')

async function req(method, path, token, body, { headers = {}, multipart = false } = {}) {
  const h = { Accept: 'application/json', 'Idempotency-Key': randomUUID(), ...headers }
  if (token) h.Authorization = `Bearer ${token}`
  let payload
  if (multipart) {
    payload = body
  } else if (body !== undefined && body !== null && method !== 'GET') {
    h['Content-Type'] = 'application/json'
    payload = JSON.stringify(body)
  }
  const res = await fetch(BASE + path, { method, headers: h, body: payload })
  const text = await res.text()
  let parsed = text
  if (text && '[{'.includes(text.trim()[0])) {
    try {
      parsed = JSON.parse(text)
    } catch {
      // keep the text
    }
  }
  return [res.status, parsed]
}

function ok([status, body], what) {
  if (status < 200 || status >= 300) throw new Error(`${what}: ${status} ${JSON.stringify(body)}`)
  return body
}

async function login(mobile) {
  const otp = ok(await req('POST', '/api/v1/auth/request-otp', null, { mobile, countryCode: '+91' }), `OTP for ${mobile}`)
  const tokens = ok(await req('POST', '/api/v1/auth/verify-otp', null, { mobile, otp: '123456', requestId: otp.requestId }),
    `sign-in of ${mobile}`)
  return tokens.accessToken
}

const randMobile = () => '9' + String(Math.floor(100000000 + Math.random() * 900000000))
const letters = (n = 5) => Array.from({ length: n }, () => 'abcdefghijklmnopqrstuvwxyz'[Math.floor(Math.random() * 26)]).join('')
const brief = (body) => (typeof body === 'string' ? body : JSON.stringify(body)).slice(0, 160)

// ------------------------------------------------------------------ people
const admin = await login('9876500100')
const adminMe = ok(await req('GET', '/api/v1/users/me', admin), 'admin /users/me')
const societyId = adminMe.activeSocietyId

async function giveRole(role, name) {
  const mobile = randMobile()
  ok(await req('POST', `/api/v1/roles/${role}/members`, admin, { name, mobile, countryCode: '+91' }), `give ${role}`)
  const token = await login(mobile)
  const me = ok(await req('GET', '/api/v1/users/me', token), `${role} /users/me`)
  return { token, me }
}

const readOnly = await giveRole('READ_ONLY_ADMIN', 'Rohit Readonly')
const auditor = await giveRole('AUDITOR', 'Anand Auditor')
const customRole = ok(await req('POST', '/api/v1/roles', admin, { name: `Gate desk ${letters()}`, description: null,
  permissions: ['SOCIETY_VIEW', 'VISITOR_LOG_VIEW'] }), 'custom role')
console.log(`society ${societyId}: Read-Only Admin ${readOnly.me.id}, Auditor ${auditor.me.id}, custom role ${customRole.code}`)

// ------------------------------------------------------------------ records to attack (the demo data has none)
// Someone holding the custom role, for /roles/{code}/members/{userId}.
const gateDeskMobile = randMobile()
const gateDesk = ok(await req('POST', `/api/v1/roles/${customRole.code}/members`, admin, { name: 'Gita Gate', mobile: gateDeskMobile,
  countryCode: '+91' }), 'give the custom role')
const ids = { societies: societyId, roles: customRole.code, members: gateDesk.userId ?? gateDesk.user?.id ?? gateDesk.id,
  users: readOnly.me.id, admins: adminMe.id }
const resident = await login('9876543210')
const residentFlat = ok(await req('GET', '/api/v1/residents/me', resident), 'resident flats').residencies[0].flat.id
const plate = () => `MH${10 + Math.floor(Math.random() * 89)}${letters(2).toUpperCase()}${1000 + Math.floor(Math.random() * 9000)}`
const day = (offset) => new Date(Date.now() + offset * 86400_000 + 19800_000).toISOString().slice(0, 10) // IST date

async function create(name, path, token, body) {
  const [status, response] = await req('POST', path, token, body)
  if (status >= 200 && status < 300) {
    ids[name] = response.id
  } else {
    console.log(`could not create ${name} (${status} ${brief(response)}); its operations stay untested`)
  }
}

await create('complaints', '/api/v1/complaints', resident, { category: 'LIFT', title: 'Lift stuck',
  description: 'The lift has been stuck since the morning.', flatId: residentFlat })
await create('vehicles', '/api/v1/vehicles', admin, { registrationNumber: plate(), vehicleType: 'CAR', category: 'SERVICE',
  ownerName: 'Lift maintenance' })
await create('amenities', '/api/v1/amenities', admin, { name: `Clubhouse ${letters()}`, opensAt: '09:00', closesAt: '21:00',
  slotMinutes: 180, maxGuests: 60, maxAdvanceDays: 30, requiresApproval: true, cancelCutoffMinutes: 60 })
if (ids.amenities) {
  await create('amenity-bookings', '/api/v1/amenity-bookings', resident, { amenityId: ids.amenities, flatId: residentFlat,
    startsAt: `${day(2)}T06:30:00Z`, endsAt: `${day(2)}T09:30:00Z`, guests: 10 })
}
for (let month = 0; month < 12 && !ids['maintenance-bills']; month += 1) {
  const now = new Date()
  const period = new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth() + month, 1)).toISOString().slice(0, 10)
  const [status, bill] = await req('POST', '/api/v1/maintenance-bills', admin, { flatId: residentFlat, period,
    dueDate: period.slice(0, 8) + '20', lines: [{ label: 'Maintenance', amount: '4500' }] })
  if (status === 201 || status === 200) ids['maintenance-bills'] = bill.id
}
await create('areas', '/api/v1/parking/areas', admin, { code: `RA${letters(3).toUpperCase()}`, name: `Role attack ${letters()}`,
  usage: 'SOCIETY', vehicleTypes: ['CAR'] })
if (ids.areas) {
  await create('slots', '/api/v1/parking/slots', admin, { areaId: ids.areas, number: `RA-${letters(3).toUpperCase()}`,
    vehicleType: 'CAR', usage: 'SOCIETY' })
}
const soon = (hours) => new Date(Date.now() + hours * 3600_000).toISOString()
// A resident slot of the resident's flat, for the allocation operations.
const [, residentArea] = await req('POST', '/api/v1/parking/areas', admin, { code: `RR${letters(3).toUpperCase()}`,
  name: `Role attack residents ${letters()}`, usage: 'RESIDENT', vehicleTypes: ['CAR'] })
const [, residentSlot] = await req('POST', '/api/v1/parking/slots', admin, { areaId: residentArea?.id,
  number: `RR-${letters(3).toUpperCase()}`, vehicleType: 'CAR', usage: 'RESIDENT' })
if (residentSlot?.id) {
  await create('allocations', '/api/v1/parking/allocations', admin, { slotId: residentSlot.id, allocationType: 'PERMANENT',
    flatId: residentFlat, validFrom: soon(0), notes: 'Role attack' })
}
if (ids.vehicles) {
  await create('permits', '/api/v1/parking/permits', admin, { type: 'SERVICE', vehicleId: ids.vehicles, validFrom: soon(0),
    validUntil: soon(24 * 30), holderName: 'Lift maintenance' })
}
await create('requests', '/api/v1/parking/requests', resident, { type: 'TEMPORARY_PERMIT', flatId: residentFlat,
  vehicleNumber: plate(), vehicleType: 'CAR', validFrom: soon(2), validUntil: soon(26), reason: 'Guests for a day' })
await create('rates', '/api/v1/parking/rates', admin, { code: `RA-${letters(4).toUpperCase()}`, name: 'Role attack rate',
  appliesTo: 'ALL', billingUnit: 'HOURLY', amount: '30.00', gracePeriodMinutes: 15, taxPercent: '18.00', taxLabel: 'GST 18%',
  vehicleType: 'CAR' })
// Polls and events are posted by residents (COMMUNITY_PARTICIPATE); the office moderates them.
await create('polls', '/api/v1/polls', resident, { question: 'Repaint the lobby this year?', options: ['Yes', 'No'],
  closesAt: `${day(5)}T12:00:00Z` })
await create('events', '/api/v1/events', resident, { title: 'Diwali get-together', category: 'FESTIVAL', venue: 'Clubhouse',
  startsAt: `${day(6)}T12:00:00Z`, endsAt: `${day(6)}T15:00:00Z` })

// ------------------------------------------------------------------ ids of the demo society
async function first(token, path) {
  const [status, body] = await req('GET', path, token)
  if (status !== 200) return null
  const items = Array.isArray(body) ? body : body?.content
  return Array.isArray(items) && items.length ? items[0].id ?? null : null
}

const collections = {
  visitors: '/api/v1/visitors', deliveries: '/api/v1/deliveries', complaints: '/api/v1/complaints',
  notices: '/api/v1/notices?includeDrafts=true', 'domestic-staff': '/api/v1/domestic-staff', vehicles: '/api/v1/vehicles',
  flats: '/api/v1/flats', towers: '/api/v1/towers', residents: '/api/v1/residents', guards: '/api/v1/guards',
  gates: '/api/v1/gates', areas: '/api/v1/parking/areas', slots: '/api/v1/parking/slots',
  allocations: '/api/v1/parking/allocations', permits: '/api/v1/parking/permits', requests: '/api/v1/parking/requests',
  sessions: '/api/v1/parking/sessions', payments: '/api/v1/parking/payments', rates: '/api/v1/parking/rates',
  'visitor-requests': '/api/v1/parking/visitor-requests', amenities: '/api/v1/amenities',
  'amenity-bookings': '/api/v1/amenity-bookings', 'maintenance-bills': '/api/v1/maintenance-bills',
}
for (const [name, path] of Object.entries(collections)) {
  if (ids[name]) continue
  const id = await first(admin, path)
  if (id) ids[name] = id
}
console.log('ids found for:', Object.keys(ids).sort().join(', '))

const FIELD_IDS = {
  flatId: 'flats', gateId: 'gates', areaId: 'areas', slotId: 'slots', vehicleId: 'vehicles', towerId: 'towers',
  rateId: 'rates', visitorId: 'visitors', sessionId: 'sessions', residentId: 'residents', staffId: 'domestic-staff',
  guardId: 'guards', societyId: 'societies', userId: 'users', paymentId: 'payments', allocationId: 'allocations',
  permitId: 'permits', amenityId: 'amenities', assignedToUserId: 'users', preferredAreaId: 'areas',
}

function sample(schema, name = '') {
  if (schema?.$ref) schema = SC[schema.$ref.split('/').at(-1)]
  if (schema?.allOf) schema = schema.allOf[0]
  if (!schema) return null
  if (schema.enum) return schema.enum[0]
  const type = schema.type
  if (type === 'object' || schema.properties) {
    return Object.fromEntries(Object.entries(schema.properties ?? {}).map(([k, v]) => [k, sample(v, k)]))
  }
  if (type === 'array') {
    if (name.endsWith('Ids')) {
      const key = FIELD_IDS[name.slice(0, -1)]
      return key && ids[key] ? [ids[key]] : []
    }
    const item = schema.items?.$ref ? SC[schema.items.$ref.split('/').at(-1)] : schema.items ?? {}
    if (item.enum) return [item.enum[0]]
    if (name === 'permissions' || name === 'roles') return ['SOCIETY_VIEW']
    if (name === 'options') return ['Yes', 'No']
    return item.properties ? [sample(item, name)] : []
  }
  if (type === 'integer') return schema.minimum ?? (schema.exclusiveMinimum ?? 0) + 1
  if (type === 'number') return Math.max(10, schema.minimum ?? 0)
  if (type === 'boolean') return true
  if (schema.format === 'uuid' || name.endsWith('Id')) return ids[FIELD_IDS[name]] ?? randomUUID()
  if (schema.format === 'date-time') return new Date(Date.now() + 3600_000).toISOString()
  if (schema.format === 'date') return new Date(Date.now() + 86400_000).toISOString().slice(0, 10)
  if (schema.format === 'time' || schema.format === 'time-local' || /^(shift)?(start|end)$/i.test(name)) return '10:00'
  if (/mobile/i.test(name)) return randMobile()
  if (/email/i.test(name)) return 'x@example.com'
  // Values that pass the usual patterns, so the request reaches the access check.
  if (name === 'registrationNumber' || name === 'vehicleNumber') return plate()
  if (name === 'currency') return 'INR'
  if (name === 'code') return `RA${letters(3).toUpperCase()}`
  if (name === 'pinCode') return '411001'
  if (name === 'flatNumber' || name === 'number') return `R${100 + Math.floor(Math.random() * 800)}`
  if (name === 'prefix') return 'RA'
  if (name === 'passCode') return '123456'
  if (name === 'name') return 'Test Name'
  return 'Test request text'.padEnd(schema.minLength ?? 0, '.').slice(0, schema.maxLength ?? 1000)
}

// Operations whose documented body is not the one they take: two records are called CreateFlatRequest (adding a
// flat, and asking to join one), so springdoc shows the second for POST /flats.
const BODY_OVERRIDES = {
  'POST /api/v1/flats': () => ({ towerId: ids.towers, flatNumber: `R${100 + Math.floor(Math.random() * 800)}`, floorNumber: 9 }),
}

/** A JSON body, a multipart form, or nothing, from the operation's request body. */
function bodyFor(op, key) {
  if (BODY_OVERRIDES[key]) return { body: BODY_OVERRIDES[key]() }
  const content = op.requestBody?.content ?? {}
  const json = Object.entries(content).find(([type]) => type.includes('json'))
  if (json) return { body: sample(json[1].schema) }
  const multipart = content['multipart/form-data']
  if (!multipart) return { body: null }
  const schema = multipart.schema?.$ref ? SC[multipart.schema.$ref.split('/').at(-1)] : multipart.schema
  const form = new FormData()
  for (const [part, partSchema] of Object.entries(schema?.properties ?? {})) {
    if (partSchema.format === 'binary' || partSchema.type === 'string' && partSchema.format === 'binary') {
      form.append(part, new Blob([PNG], { type: 'image/png' }), 'test.png')
    } else if (partSchema.type === 'array' && partSchema.items?.format === 'binary') {
      form.append(part, new Blob([PNG], { type: 'image/png' }), 'test.png')
    } else {
      form.append(part, new Blob([JSON.stringify(sample(partSchema, part))], { type: 'application/json' }))
    }
  }
  return { body: form, multipart: true }
}

/** The path with ids of the demo society, or null when there is no id for one of its parameters. */
function concretePath(path) {
  const segments = path.split('/')
  let concrete = path
  for (const [, param] of path.matchAll(/\{(\w+)\}/g)) {
    const index = segments.indexOf(`{${param}}`)
    let collection = segments[index - 1]
    if (collection === 'me') collection = segments[index - 2]
    const id = ids[collection]
    if (!id) return null
    concrete = concrete.replace(`{${param}}`, id)
  }
  return concrete
}

// ------------------------------------------------------------------ 1. read-only staff change nothing
// The caller's own account: profile, devices, notifications, notices they read, Add Home requests, and feedback
// about the app for the app team. Every signed-in user may do these.
const OWN_ACCOUNT = /^\/api\/v1\/(users\/me(\/|$)|auth\/|devices|notifications|notices\/\{id\}\/read$|onboarding\/|feedback$)/
const SKIP = /^\/api\/v1\/(auth\/|files\/)/
const ACCESS_CODES = new Set(['SOCIETY_ACCESS_DENIED', 'NO_ACTIVE_MEMBERSHIP', 'NOT_FLAT_RESIDENT', 'NOT_A_GUARD', 'ACCESS_DENIED'])
const attackers = { readOnlyAdmin: readOnly.token, auditor: auditor.token }
const violations = []
const inconclusive = []
const ownAccount = []
const noIds = new Set()
const statuses = {}
let tested = 0

for (const [path, item] of Object.entries(spec.paths)) {
  if (SKIP.test(path)) continue
  for (const [method, op] of Object.entries(item)) {
    if (!['post', 'put', 'patch', 'delete'].includes(method)) continue
    const concrete = concretePath(path)
    if (!concrete) {
      noIds.add(`${method.toUpperCase()} ${path}`)
      continue
    }
    for (const [who, token] of Object.entries(attackers)) {
      const { body, multipart } = bodyFor(op, `${method.toUpperCase()} ${path}`)
      tested += 1
      const [status, response] = await req(method.toUpperCase(), concrete, token, body, { multipart })
      statuses[status] = (statuses[status] ?? 0) + 1
      const code = typeof response === 'object' ? response?.code : undefined
      const line = [who, method.toUpperCase(), path, status, code ?? '', brief(response)]
      if (status >= 200 && status < 300) {
        ;(OWN_ACCOUNT.test(path) ? ownAccount : violations).push(line)
      } else if (status >= 500) {
        violations.push(line)
      } else if ((status === 400 || status === 404 || status === 409 || status === 415) && !ACCESS_CODES.has(code)
        && !OWN_ACCOUNT.test(path)) {
        inconclusive.push(line)
      }
    }
  }
}

// ------------------------------------------------------------------ 2. no escalation, no self-change
const escalation = []
function expectRefused([status, body], codes, what) {
  const code = typeof body === 'object' ? body?.code : undefined
  const passed = status === 403 && codes.includes(code)
  escalation.push([passed ? 'ok' : 'FAILED', what, status, code ?? brief(body)])
}

const deskRole = ok(await req('POST', '/api/v1/roles', admin, { name: `Role desk ${letters()}`, description: null,
  permissions: ['SOCIETY_VIEW', 'ROLE_VIEW', 'ROLE_ASSIGN', 'ROLE_MANAGE', 'RESIDENT_VIEW', 'NOTICE_READ', 'NOTICE_CREATE'] }),
'role desk')
const deskMobile = randMobile()
ok(await req('POST', `/api/v1/roles/${deskRole.code}/members`, admin, { name: 'Dev Desk', mobile: deskMobile, countryCode: '+91' }),
  'give role desk')
const desk = await login(deskMobile)
const deskId = ok(await req('GET', '/api/v1/users/me', desk), 'role desk /users/me').id

expectRefused(await req('POST', '/api/v1/roles', desk, { name: `Money ${letters()}`, description: null, permissions: ['BILL_WAIVE'] }),
  ['ROLE_ESCALATION'], 'create a role with a permission the caller lacks (BILL_WAIVE)')
expectRefused(await req('POST', '/api/v1/roles/TREASURER/duplicate', desk, { name: `Treasurer copy ${letters()}` }),
  ['ROLE_ESCALATION'], 'copy the Treasurer template')
expectRefused(await req('POST', '/api/v1/roles/TREASURER/members', desk, { userId: readOnly.me.id }),
  ['ROLE_ESCALATION'], 'give the Treasurer role')
expectRefused(await req('PUT', `/api/v1/users/${deskId}/roles`, desk, { roles: [] }),
  ['ROLE_SELF_CHANGE'], 'change their own roles')
expectRefused(await req('PUT', `/api/v1/roles/${deskRole.code}`, desk, { name: deskRole.name, description: null,
  permissions: [...deskRole.permissions, 'BILL_VIEW'], version: deskRole.version }),
['ROLE_SELF_CHANGE', 'ROLE_ESCALATION'], 'widen the role they hold')
expectRefused(await req('PUT', '/api/v1/roles/TREASURER', desk, { name: 'Treasurer', description: null, permissions: ['SOCIETY_VIEW'] }),
  ['ROLE_READ_ONLY'], 'edit a template')
expectRefused(await req('PUT', '/api/v1/roles/SOCIETY_ADMIN', desk, { name: 'Society Admin', description: null, permissions: [] }),
  ['ROLE_READ_ONLY'], 'edit a built-in role')

// ------------------------------------------------------------------ 3. what the dashboard is told
const actionOf = {}
const catalogue = ok(await req('GET', '/api/v1/permissions', readOnly.token), 'permission catalogue')
for (const group of catalogue.groups ?? []) {
  for (const module of group.modules ?? []) {
    for (const permission of module.permissions ?? []) actionOf[permission.code] = permission.action
  }
}
const readOnlyPermissions = readOnly.me.societyPermissions?.[societyId] ?? []
const notViews = readOnlyPermissions.filter((code) => actionOf[code] !== 'VIEW')
escalation.push([notViews.length ? 'FAILED' : 'ok', 'Read-Only Admin /users/me lists view permissions only',
  readOnlyPermissions.length, notViews.join(' ') || '-'])

// ------------------------------------------------------------------ report
const print = (title, rows) => {
  console.log(`\n${title}: ${rows.length}`)
  for (const row of rows) console.log('  ', ...row)
}
console.log(`\n${tested} requests by read-only staff; statuses ${JSON.stringify(statuses)}`)
print('VIOLATIONS (read-only staff changed data, or a server error)', violations)
print('OWN ACCOUNT (allowed for every signed-in user)', ownAccount)
print('INCONCLUSIVE (refused before any access decision; retest by hand)', inconclusive)
print('NOT TESTED (no id of the demo society for a path parameter)', [...noIds].sort().map((op) => [op]))
print('ESCALATION AND SELF-CHANGE CHECKS', escalation)

const failed = violations.length + escalation.filter(([result]) => result !== 'ok').length
console.log(failed ? `\nFAILED: ${failed}` : '\nPASSED')
process.exit(failed ? 1 : 0)

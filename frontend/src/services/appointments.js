import { api } from './api.js'

export async function listAppointments(page, signal, size = 6) {
  return (await api.get('/appointments', { params: { page, size }, signal })).data
}

export async function listSlots(doctorId, range, page, signal) {
  return (await api.get('/slots', { params: { doctorId, ...range, page, size: 10 }, signal })).data
}

export async function changeAppointment(operation, key) {
  const { kind, appointment, slot } = operation
  const path = kind === 'book' ? '/appointments' :
    `/appointments/${encodeURIComponent(appointment.id)}/${kind}`
  const response = kind === 'cancel'
    ? await api.post(path)
    : await api.post(path, { slotId: slot.id }, { headers: { 'Idempotency-Key': key } })
  return response.data
}

export function matchesAppointment(operation, record) {
  if (!record?.id || record.doctorId !== operation.doctorId ||
      !Number.isFinite(Date.parse(record.startsAt)) || !Number.isFinite(Date.parse(record.endsAt)) ||
      record.currency !== 'INR' || typeof record.consultationFee !== 'string' ||
      !/^\d+\.\d{2}$/.test(record.consultationFee)) return false
  const { kind, appointment, slot } = operation
  if (kind !== 'book' && record.id !== appointment.id) return false
  return kind === 'cancel' ? record.status === 'CANCELLED' :
    record.status === 'CONFIRMED' && record.slotId === slot.id
}

export async function findChangedAppointment(operation, signal) {
  for (let page = 0; page <= 10000; page++) {
    const result = await listAppointments(page, signal, 100)
    const found = result.items.find((record) => matchesAppointment(operation, record))
    if (found) return found
    if ((result.page + 1) * result.size >= result.totalElements || !result.items.length) break
  }
  return null
}

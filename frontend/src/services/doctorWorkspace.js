import { api } from './api.js'

const profilePath = (doctorId) => `/doctors/${encodeURIComponent(doctorId)}`
const schedulePath = (doctorId) => profilePath(doctorId) + '/schedule'

export async function getOwnDoctor(signal) {
  return (await api.get('/doctors/me', { signal })).data
}

export async function saveDoctorProfile(doctorId, values) {
  const response = doctorId
    ? await api.patch(profilePath(doctorId), values)
    : await api.post('/doctors', values)
  return response.data
}

export async function getSchedule(doctorId, signal) {
  return (await api.get(schedulePath(doctorId), { signal })).data
}

export async function saveSchedule(doctorId, operation) {
  const path = schedulePath(doctorId)
  const item = operation.original ? path + '/' + encodeURIComponent(operation.original.scheduleId) : path
  if (operation.kind === 'retry') {
    const params = operation.commandId ? { expectedCommandId: operation.commandId } : undefined
    return (await api.post(path + '/publication', undefined, { params })).data
  }
  if (operation.kind === 'retire') return (await api.delete(item)).data
  if (operation.original) return (await api.put(item, operation.values)).data
  return (await api.post(path, operation.values)).data
}

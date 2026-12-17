import { api } from './api.js'

export async function listDoctors(specialization, page, signal, size = 9) {
  const params = { specialization: specialization || undefined, page, size }
  return (await api.get('/doctors', { params, signal })).data
}

export async function getDoctor(doctorId, signal) {
  return (await api.get(`/doctors/${encodeURIComponent(doctorId)}`, { signal })).data
}

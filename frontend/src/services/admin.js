import { api } from './api.js'

export async function listAdminBills(page, signal, size = 10) {
  return (await api.get('/admin/bills', { params: { page, size }, signal })).data
}

export async function createDoctorAccount(credentials) {
  return (await api.post('/admin/doctor-accounts', credentials)).data
}

const patientsPath = '/admin/patients'
const patientPath = id => `${patientsPath}/${encodeURIComponent(id)}`

export async function listAdminPatients({ search, status, page }, signal, size = 10) {
  return (await api.get(patientsPath, { params: { search, status, page, size }, signal })).data
}

export async function getAdminPatient(id, signal) {
  return (await api.get(patientPath(id), { signal })).data
}

export async function updateAdminPatient(id, details) {
  return (await api.put(patientPath(id), { ...details, confirmed: true })).data
}

export async function setAdminPatientActive(id, active) {
  return (await api.patch(`${patientPath(id)}/status`, { active, confirmed: true })).data
}

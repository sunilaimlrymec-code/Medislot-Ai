import { api } from './api.js'

export async function getPatientProfile(signal) {
  return (await api.get('/patients/me', { signal })).data
}

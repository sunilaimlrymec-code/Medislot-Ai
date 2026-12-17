import { api } from './api.js'

const billPath = (id) => `/bills/${encodeURIComponent(id)}`

export async function listBills(page, signal) {
  return (await api.get('/bills', { params: { page, size: 10 }, signal })).data
}

export async function getBill(id, signal) {
  return (await api.get(billPath(id), { signal })).data
}

export async function payBill(id, key) {
  return (await api.post(billPath(id) + '/payments', undefined, {
    headers: { 'Idempotency-Key': key },
  })).data
}

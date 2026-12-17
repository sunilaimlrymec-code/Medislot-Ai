import { api } from './api.js'

export async function sendAssistantMessage(message, conversationId, signal) {
  const request = conversationId ? { message, conversationId } : { message }
  return (await api.post('/assistant/messages', request, { signal, timeout: 25000 })).data
}

export async function confirmAssistantProposal(id, signal) {
  return (await api.post(`/appointment-proposals/${encodeURIComponent(id)}/confirm`, undefined, { signal })).data
}

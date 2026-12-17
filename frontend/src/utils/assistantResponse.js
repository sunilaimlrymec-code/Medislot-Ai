const uuid = value => typeof value === 'string' && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(value)
const text = value => typeof value === 'string' && Boolean(value.trim())
const instant = value => typeof value === 'string' && Number.isFinite(Date.parse(value))
const guides = new Set(['appointment-guide.md', 'cancellation-rescheduling.md', 'billing-guide.md',
  'doctor-specializations.md', 'patient-faq.md', 'application-guide.md', 'privacy-security.md'])
const fee = item => item.currency === 'INR' && typeof item.consultationFee === 'string' &&
  /^\d{1,10}\.\d{2}$/.test(item.consultationFee)
const windowValid = item => instant(item.startsAt) && instant(item.endsAt) && Date.parse(item.startsAt) < Date.parse(item.endsAt)
const slot = item => item && uuid(item.id) && uuid(item.doctorId) && windowValid(item)
const appointment = item => item && uuid(item.id) && uuid(item.slotId) && uuid(item.doctorId) &&
  ['CONFIRMED', 'CANCELLED', 'COMPLETED'].includes(item.status) && windowValid(item) && fee(item)
const bill = item => item && uuid(item.id) && item.currency === 'INR' &&
  typeof item.amount === 'string' && /^\d{1,10}\.\d{2}$/.test(item.amount) &&
  ['PENDING', 'PAID', 'CANCELLED'].includes(item.status) && instant(item.createdAt)
const doctor = item => item && uuid(item.doctorId) && text(item.fullName) && text(item.specialization) &&
  text(item.qualification) && Number.isInteger(item.experienceYears) &&
  item.experienceYears >= 0 && item.experienceYears <= 100 && fee(item) &&
  (item.reference == null || (Number.isInteger(item.reference) && item.reference >= 1 && item.reference <= 20))

function validProposal(item) {
  if (!item || !uuid(item.proposalId) || !instant(item.expiresAt)) return false
  const { operation, appointmentId, currentSlot, destinationSlot } = item
  if (operation === 'BOOK') return appointmentId == null && currentSlot == null && slot(destinationSlot)
  if (operation === 'CANCEL') return uuid(appointmentId) && slot(currentSlot) && destinationSlot == null
  return operation === 'RESCHEDULE' && uuid(appointmentId) && slot(currentSlot) && slot(destinationSlot) &&
    currentSlot.doctorId === destinationSlot.doctorId && currentSlot.id !== destinationSlot.id
}

export function validAssistantResponse(value, conversationId) {
  if (!value || !uuid(value.conversationId) || (conversationId && value.conversationId !== conversationId) ||
      !text(value.message)) return false
  if (value.sources != null) {
    return value.status === 'ANSWERED' && !value.results && !value.proposal &&
      Array.isArray(value.sources) && value.sources.length > 0 && value.sources.length <= guides.size &&
      value.sources.every(source => guides.has(source))
  }
  if (value.status === 'CONFIRMATION_REQUIRED') return !value.results && validProposal(value.proposal)
  if (value.proposal) return false
  if (value.status === 'NEEDS_CLARIFICATION') return !value.results
  if (value.status === 'ANSWERED' && value.results == null) return true
  if (value.status !== 'ANSWERED' || !value.results || typeof value.results !== 'object' ||
      !['doctors', 'slots', 'appointments', 'bills'].some(key => Array.isArray(value.results[key]))) return false
  return Object.entries({ doctors: doctor, slots: slot, appointments: appointment, bills: bill }).every(([key, validate]) => {
    const items = value.results[key]
    return items == null || (Array.isArray(items) && items.length <= 20 && items.every(validate))
  })
}

export function matchesConfirmedProposal(proposal, value) {
  if (!appointment(value)) return false
  const cancelling = proposal.operation === 'CANCEL'
  const target = cancelling ? proposal.currentSlot : proposal.destinationSlot
  return (proposal.operation === 'BOOK' || value.id === proposal.appointmentId) &&
    value.status === (cancelling ? 'CANCELLED' : 'CONFIRMED') && value.doctorId === target.doctorId &&
    value.slotId === target.id && Date.parse(value.startsAt) === Date.parse(target.startsAt) &&
    Date.parse(value.endsAt) === Date.parse(target.endsAt)
}

export function proposalHasExpired(proposal) {
  return Date.now() >= Date.parse(proposal.expiresAt)
}

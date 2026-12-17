import { useEffect, useState } from 'react'
import { Badge, Button, Card, Spinner } from '../common/Primitives.jsx'
import { consultationFee, visitClock, visitDate, visitTime } from '../../utils/visitTime.js'

export function VisitWindow({ value }) {
  return <p>{visitDate(value.startsAt)} · {visitTime(value.startsAt, value.endsAt)}</p>
}

export function AssistantAppointment({ value, label = 'Appointment', doctorName }) {
  return <Card className="assistant-result">
    <h3>{label}</h3>
    {doctorName && <p>{doctorName}</p>}
    <VisitWindow value={value} />
    <p>{consultationFee(value.consultationFee, value.currency)}</p>
    <Badge>{value.status}</Badge>
  </Card>
}

export function AssistantResults({ results, doctorName, busy, showDoctorReferences, onViewSlots, onSelectSlot }) {
  return <div className="assistant-results">
    {results.bills?.map((bill, index) => <Card key={bill.id} className="assistant-result">
      <header><h3>Bill {index + 1} &middot; {bill.currency} {bill.amount}</h3><Badge>{bill.status}</Badge></header>
      <p>Generated {visitDate(bill.createdAt)}, {visitClock(bill.createdAt)} IST</p>
      <Button to={'/patient/billing/' + bill.id} variant="secondary">View Billing</Button>
    </Card>)}
    {results.doctors?.map(doctor => <Card key={doctor.doctorId} className="assistant-result">
      <h3>{showDoctorReferences && doctor.reference ? `Doctor ${doctor.reference} · ` : ''}{doctor.fullName}</h3>
      <p>{doctor.specialization} · {doctor.qualification}</p>
      <p>{doctor.experienceYears} years of experience · {consultationFee(doctor.consultationFee, doctor.currency)}</p>
      <Button type="button" variant="secondary" disabled={busy} onClick={() => onViewSlots(doctor)}>
        View Available Slots
      </Button>
    </Card>)}
    {results.slots?.map((slot, index) => <Card key={slot.id} className="assistant-result">
      <h3>Slot {index + 1}</h3>
      {doctorName(slot.doctorId) && <p>{doctorName(slot.doctorId)}</p>}
      <VisitWindow value={slot} />
      {onSelectSlot && <Button type="button" variant="secondary" disabled={busy} onClick={() => onSelectSlot(slot)}>
        Select Slot
      </Button>}
    </Card>)}
    {results.appointments?.map((value, index) => <AssistantAppointment key={value.id} value={value}
      label={`Appointment ${index + 1}`} doctorName={doctorName(value.doctorId)} />)}
  </div>
}

const operationLabels = { BOOK: 'Book appointment', RESCHEDULE: 'Reschedule appointment', CANCEL: 'Cancel appointment' }
const outcomeLabels = {
  dismissed: 'Proposal dismissed.',
  expired: 'This proposal expired. Ask the assistant for a new proposal.',
  conflict: 'The proposal is no longer available. Review My Appointments before requesting a new change.',
  uncertain: 'The outcome could not be verified. Check My Appointments before requesting another change.',
  unavailable: 'This proposal could not be confirmed.',
  superseded: 'This proposal was closed after another confirmation attempt.',
}

export function AssistantProposal({ entry, doctorName, busy, onConfirm, onDismiss }) {
  const { proposal, outcome, appointment } = entry
  const deadline = Date.parse(proposal.expiresAt)
  const [expired, setExpired] = useState(() => Date.now() >= deadline)
  useEffect(() => {
    if (outcome || expired) return
    const timer = setTimeout(() => setExpired(true), Math.max(0, deadline - Date.now()))
    return () => clearTimeout(timer)
  }, [deadline, expired, outcome])
  const state = outcome || (expired ? 'expired' : null)
  const doctor = doctorName((proposal.destinationSlot ?? proposal.currentSlot).doctorId)

  return <Card className="assistant-proposal">
    <h3>{operationLabels[proposal.operation]}</h3>
    {doctor && <p>{doctor}</p>}
    {proposal.currentSlot && <div><strong>Current appointment</strong><VisitWindow value={proposal.currentSlot} /></div>}
    {proposal.destinationSlot && <div><strong>Proposed time</strong><VisitWindow value={proposal.destinationSlot} /></div>}
    {!state && <p className="muted">Expires {visitDate(proposal.expiresAt)} at {visitClock(proposal.expiresAt)} IST.</p>}
    {state === 'sending' && <Spinner label="Confirming appointment change…" />}
    {state === 'confirmed' && <AssistantAppointment value={appointment} label="Confirmed result" doctorName={doctor} />}
    {outcomeLabels[state] && <p role="status">{outcomeLabels[state]}</p>}
    {(state === 'uncertain' || state === 'conflict') && <Button to="/patient/appointments" variant="secondary">My Appointments</Button>}
    {!state && <div className="patient-actions">
      <Button type="button" disabled={busy} onClick={() => onConfirm(proposal)}>Confirm</Button>
      <Button type="button" variant="secondary" disabled={busy} onClick={() => onDismiss(proposal)}>Dismiss</Button>
    </div>}
  </Card>
}

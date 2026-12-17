import { useEffect, useRef, useState } from 'react'
import { AppointmentActions } from '../../context/appointmentActions.js'
import { changeAppointment, findChangedAppointment, matchesAppointment } from '../../services/appointments.js'
import { requestMessage } from '../../services/api.js'
import { consultationFee, dayInKolkata, visitDate, visitTime } from '../../utils/visitTime.js'
import { Alert, Badge, Button, Modal, Spinner } from '../common/Primitives.jsx'
import { SlotPicker } from './SlotPicker.jsx'

const labels = {
  book: { title: 'Review appointment', confirm: 'Confirm appointment', success: 'Appointment booked' },
  cancel: { title: 'Cancel appointment', confirm: 'Confirm cancellation', success: 'Appointment cancelled' },
  reschedule: { title: 'Reschedule appointment', confirm: 'Confirm reschedule', success: 'Appointment rescheduled' },
}

function operationError(status, kind) {
  if (status === 400) return 'The appointment request was invalid. Review your selection and try again.'
  if (status === 404) return 'The appointment, doctor, or slot is no longer available.'
  if (status === 409) return kind === 'cancel'
    ? 'This appointment can no longer be cancelled. Check the refreshed history.'
    : 'The appointment or slot changed, or the request conflicts with a previous submission. Review the refreshed availability.'
  return requestMessage({ status })
}

function VisitDetails({ label, value }) {
  return <div><strong>{label}</strong><p>{visitDate(value.startsAt)} · {visitTime(value.startsAt, value.endsAt)}</p></div>
}

export function AppointmentActionProvider({ children, appointmentsPath = '/patient/appointments' }) {
  const [operation, setOperation] = useState(null)
  const [open, setOpen] = useState(false)
  const [stage, setStage] = useState('review')
  const [result, setResult] = useState(null)
  const [message, setMessage] = useState('')
  const [revision, setRevision] = useState(0)
  const active = useRef(false)
  const key = useRef(null)
  const lifetime = useRef(null)

  useEffect(() => {
    const controller = new AbortController()
    lifetime.current = controller
    return () => controller.abort()
  }, [])

  function launch(next) {
    if (active.current || stage === 'uncertain' || stage === 'read-error') {
      setOpen(true)
      return
    }
    key.current = null
    setMessage('')
    setResult(null)
    setStage('review')
    setOperation(next)
    setOpen(true)
  }

  function dismiss() {
    if (active.current) return
    setOpen(false)
    if (stage !== 'uncertain' && stage !== 'read-error') {
      key.current = null
      setOperation(null)
    }
  }

  function showConfirmed(record) {
    key.current = null
    setResult(record)
    setStage('success')
    setRevision((value) => value + 1)
  }

  async function reconcile(signal) {
    setStage('checking')
    try {
      const found = await findChangedAppointment(operation, signal)
      if (signal.aborted) return
      if (found) {
        showConfirmed(found)
        return
      }
      setMessage(operation.kind === 'cancel'
        ? 'The cancellation has not been verified. Check appointment history again before taking another action.'
        : 'The change has not been verified. You can check again or retry this exact request with its original key.')
    } catch {
      if (signal.aborted) return
      setMessage('Appointment history could not be checked. Check again to verify the outcome.')
      setStage('read-error')
      return
    }
    setStage('uncertain')
  }

  async function confirm() {
    if (active.current || !operation || !lifetime.current ||
        (operation.kind !== 'cancel' && !operation.slot)) return
    const signal = lifetime.current.signal
    active.current = true
    setStage('sending')
    try {
      if (operation.kind !== 'cancel' && !key.current) key.current = crypto.randomUUID()
    } catch {
      setMessage('This browser could not prepare the confirmation. Open the app over HTTPS or on localhost.')
      setStage('rejected')
      active.current = false
      return
    }
    try {
      const record = await changeAppointment(operation, key.current)
      if (signal.aborted) return
      if (matchesAppointment(operation, record)) showConfirmed(record)
      else await reconcile(signal)
    } catch (error) {
      if (signal.aborted) return
      if ([400, 401, 403, 404, 409, 429].includes(error.status)) {
        key.current = null
        setStage('rejected')
        setMessage(operationError(error.status, operation.kind))
        if ([404, 409].includes(error.status)) setRevision((value) => value + 1)
      } else await reconcile(signal)
    } finally {
      active.current = false
    }
  }

  async function checkAgain() {
    if (active.current || !lifetime.current) return
    active.current = true
    try { await reconcile(lifetime.current.signal) }
    finally { active.current = false }
  }

  const working = stage === 'sending' || stage === 'checking'
  const unresolved = stage === 'uncertain' || stage === 'read-error'
  const copy = operation && labels[operation.kind]
  const displayed = result ?? operation?.appointment ?? operation?.doctor

  return (
    <AppointmentActions.Provider value={{ launch, revision }}>
      {unresolved && !open && (
        <div className="appointment-pending" role="status">
          Appointment outcome needs verification.
          <Button variant="secondary" onClick={() => setOpen(true)}>Review pending appointment</Button>
        </div>
      )}
      {children}
      <Modal open={open} title={copy?.title ?? 'Appointment'} onClose={dismiss} busy={working}>
        {operation && <div className="appointment-dialog-content">
          <div>
            <strong>{operation.doctor?.fullName ?? 'Doctor details unavailable'}</strong>
            {operation.doctor?.specialization && <p className="muted">{operation.doctor.specialization}</p>}
          </div>
          {result ? (
            <>
              <div role="status"><strong>{copy.success}</strong> <Badge>{result.status}</Badge></div>
              <VisitDetails label="Appointment" value={result} />
            </>
          ) : (
            <>
              {operation.appointment && <VisitDetails label="Current appointment" value={operation.appointment} />}
              {operation.kind === 'reschedule' && stage === 'review' && (
                <SlotPicker doctorId={operation.doctorId} exclude={operation.appointment.slotId}
                  initialDate={dayInKolkata(operation.appointment.startsAt)} revision={revision}
                  selection={operation.slot} onSelect={(slot) => setOperation({ ...operation, slot })} />
              )}
              {operation.slot && <VisitDetails label={operation.kind === 'book' ? 'Selected appointment' : 'Proposed appointment'} value={operation.slot} />}
            </>
          )}
          <p>Consultation fee: <strong>{consultationFee(displayed.consultationFee, displayed.currency)}</strong></p>
          {working && <Spinner label={stage === 'checking' ? 'Checking appointment history…' : 'Confirming appointment…'} />}
          {(stage === 'rejected' || unresolved) && <Alert tone="error">{message}</Alert>}
          <div className="patient-actions">
            <Button variant="secondary" onClick={dismiss} disabled={working}>{stage === 'review' ? 'Back' : 'Close'}</Button>
            {stage === 'review' && <Button onClick={confirm} disabled={operation.kind !== 'cancel' && !operation.slot}>{copy.confirm}</Button>}
            {unresolved && <Button variant="secondary" onClick={checkAgain}>Check appointment status</Button>}
            {stage === 'uncertain' && operation.kind !== 'cancel' && <Button onClick={confirm}>Retry same request</Button>}
            {result && <Button to={appointmentsPath} onClick={dismiss}>
              {appointmentsPath === '/patient/appointments' ? 'My appointments' : 'View appointments'}
            </Button>}
          </div>
        </div>}
      </Modal>
    </AppointmentActions.Provider>
  )
}

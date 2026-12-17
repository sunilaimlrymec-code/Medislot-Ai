import { useCallback, useEffect, useState } from 'react'
import { CalendarDays } from 'lucide-react'
import { Alert, Badge, Button, Card, EmptyState, Modal, Spinner } from '../../components/common/Primitives.jsx'
import { Pagination } from '../../components/common/Pagination.jsx'
import { ReadState } from '../../components/common/ReadState.jsx'
import { useRead } from '../../hooks/useRead.js'
import { useDoctorChange } from '../../hooks/useDoctorChange.js'
import { api } from '../../services/api.js'
import { listAppointments } from '../../services/appointments.js'
import { consultationFee, visitDate, visitTime } from '../../utils/visitTime.js'

async function findCompleted(id, signal) {
  for (let page = 0; page <= 10000; page++) {
    const result = await listAppointments(page, signal, 100)
    const appointment = result.items.find((item) => item.id === id)
    if (appointment) return appointment.status === 'COMPLETED' ? appointment : null
    if (result.items.length === 0 || (result.page + 1) * result.size >= result.totalElements) return null
  }
  return null
}

function AppointmentGroup({ title, items, now, onComplete, editable }) {
  return <section className="appointment-group">
    <h3>{title}</h3>
    {items.length ? <ul className="patient-list">{items.map((item) => (
      <li key={item.id}>
        <div><strong>Patient appointment</strong><p className="muted">{visitDate(item.startsAt)} · {visitTime(item.startsAt, item.endsAt)}</p></div>
        <div className="patient-actions"><Badge>{item.status}</Badge><span>{consultationFee(item.consultationFee, item.currency)}</span>
          {editable && item.status === 'CONFIRMED' && Date.parse(item.endsAt) <= now &&
            <Button variant="secondary" onClick={() => onComplete(item)}>Complete appointment</Button>}
        </div>
      </li>
    ))}</ul> : <p className="muted">No appointments in this group on this page.</p>}
  </section>
}

export function DoctorAppointments({ compact = false }) {
  const [page, setPage] = useState(0)
  const [now, setNow] = useState(Date.now)
  const [selected, setSelected] = useState(null)
  const load = useCallback((signal) => listAppointments(page, signal), [page])
  const result = useRead(load)
  const change = useDoctorChange()

  useEffect(() => {
    if (compact) return undefined
    const timer = window.setInterval(() => setNow(Date.now()), 15000)
    return () => window.clearInterval(timer)
  }, [compact])

  function complete() {
    if (!selected || selected.status !== 'CONFIRMED' || Date.now() < Date.parse(selected.endsAt)) return
    const { id } = selected
    void change.submit({
      send: async () => (await api.post(`/appointments/${encodeURIComponent(id)}/complete`)).data,
      reconcile: (signal) => findCompleted(id, signal),
      apply: (appointment) => {
        if (appointment.id !== id || appointment.status !== 'COMPLETED') throw Error('Unexpected completion response')
        return 'Appointment marked COMPLETED.'
      },
      refresh: result.retry,
    })
  }

  return <div className="patient-content">
    {!compact && <h1>My appointments</h1>}
    <Card as="section" className="patient-panel">
      <h2>Assigned appointments</h2>
      <ReadState result={result} label="assigned appointments">{(data) => {
        const upcoming = (item) => item.status === 'CONFIRMED' && Date.parse(item.startsAt) > now
        return data.totalElements === 0 ?
          <EmptyState asHeading="h3" icon={CalendarDays} title="No assigned appointments" /> : <>
            <p className="muted">{data.totalElements} total · Groups reflect this page.</p>
            <AppointmentGroup title="Upcoming" items={data.items.filter(upcoming)} now={now} editable={!compact}
              onComplete={(item) => { change.clear(); setSelected(item) }} />
            <AppointmentGroup title="History and other appointments" items={data.items.filter((item) => !upcoming(item))}
              now={now} editable={!compact} onComplete={(item) => { change.clear(); setSelected(item) }} />
            <Pagination label="Appointment pages" result={data} onPage={setPage} />
          </>
      }}</ReadState>
    </Card>
    <Modal title="Confirm appointment completion" open={Boolean(selected)} onClose={() => setSelected(null)} busy={change.busy}>
      {selected && <div className="appointment-dialog-content">
        <p>{visitDate(selected.startsAt)} · {visitTime(selected.startsAt, selected.endsAt)}</p>
        <p>Completing this appointment can trigger billing.</p>
        {change.message && <Alert tone={change.message.error ? 'error' : 'info'}>{change.message.text}</Alert>}
        {change.busy && <Spinner label="Confirming completion…" />}
        <div className="patient-actions">
          <Button variant="secondary" onClick={() => setSelected(null)} disabled={change.busy}>Close</Button>
          <Button onClick={complete} disabled={change.busy || Boolean(change.message)}>Confirm completion</Button>
        </div>
      </div>}
    </Modal>
  </div>
}

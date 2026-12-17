import { useCallback, useState } from 'react'
import { CalendarDays } from 'lucide-react'
import { Badge, Button, Card, EmptyState } from '../../components/common/Primitives.jsx'
import { Pagination } from '../../components/common/Pagination.jsx'
import { ReadState } from '../../components/common/ReadState.jsx'
import { useRead } from '../../hooks/useRead.js'
import { useAppointmentActions } from '../../context/appointmentActions.js'
import { listAppointments } from '../../services/appointments.js'
import { getDoctor } from '../../services/doctors.js'
import { consultationFee, visitDate, visitTime } from '../../utils/visitTime.js'

function AppointmentRows({ title, items, doctors, empty, manage, admin }) {
  const { launch } = useAppointmentActions()
  return (
    <section className="appointment-group">
      <h3>{title}</h3>
      {items.length ? (
        <ul className="patient-list">
          {items.map((item) => (
            <li key={item.id}>
              <div>
                <strong>{doctors.data?.[item.doctorId]?.fullName ?? (doctors.loading ? 'Loading doctor name…' : 'Doctor details unavailable')}</strong>
                {admin && <p className="muted">Patient appointment</p>}
                <p className="muted">{visitDate(item.startsAt)} · {visitTime(item.startsAt, item.endsAt)}</p>
              </div>
              <div className="appointment-meta">
                <Badge>{item.status}</Badge>
                <span>{consultationFee(item.consultationFee, item.currency)}</span>
              </div>
              {manage && item.status === 'CONFIRMED' && (
                <div className="patient-actions appointment-row-actions">
                  <Button variant="secondary" onClick={() => launch({
                    kind: 'reschedule', appointment: item, doctorId: item.doctorId, doctor: doctors.data?.[item.doctorId],
                  })}>Reschedule</Button>
                  <Button variant="secondary" onClick={() => launch({
                    kind: 'cancel', appointment: item, doctorId: item.doctorId, doctor: doctors.data?.[item.doctorId],
                  })}>Cancel appointment</Button>
                </div>
              )}
            </li>
          ))}
        </ul>
      ) : <p className="muted">{empty}</p>}
    </section>
  )
}

function AppointmentPage({ result, setPage, manage, admin }) {
  const doctorIds = [...new Set(result.items.map(({ doctorId }) => doctorId))].sort().join(',')
  const readNames = useCallback(async (signal) => {
    const records = await Promise.allSettled(doctorIds.split(',').map((id) => getDoctor(id, signal)))
    return Object.fromEntries(records
      .filter(({ status }) => status === 'fulfilled')
      .map(({ value }) => [value.doctorId, value]))
  }, [doctorIds])
  const doctors = useRead(doctorIds ? readNames : null)
  const [now] = useState(Date.now)
  const isUpcoming = (item) => item.status === 'CONFIRMED' && Date.parse(item.startsAt) > now
  const upcoming = result.items.filter(isUpcoming).sort((a, b) => Date.parse(a.startsAt) - Date.parse(b.startsAt))
  const other = result.items.filter((item) => !isUpcoming(item))

  return (
    <>
      <p className="muted">{result.totalElements} total · Groups reflect this page.</p>
      <AppointmentRows title="Upcoming" items={upcoming} doctors={doctors} empty="No upcoming appointments on this page." manage={manage} admin={admin} />
      <AppointmentRows title="History and other appointments" items={other} doctors={doctors} empty="No other appointments on this page." manage={manage} admin={admin} />
      <Pagination result={result} onPage={setPage} label="Appointment pages" />
    </>
  )
}

export function AppointmentOverview({ dashboard = false, admin = false }) {
  const { revision } = useAppointmentActions()
  const [page, setPage] = useState(0)
  const load = useCallback((signal) => listAppointments(page, signal), [page])
  const result = useRead(load, revision)

  return (
    <Card as="section" className="patient-panel">
      <div className="patient-section-heading">
        <h2>{admin ? 'All appointments' : dashboard ? 'Appointment overview' : 'Your appointments'}</h2>
        {dashboard && <Button to="/patient/appointments" variant="secondary">My appointments</Button>}
      </div>
      <ReadState result={result} label="appointments">
        {(data) => data.totalElements === 0 ?
          <EmptyState asHeading="h3" icon={CalendarDays} title="No appointments yet" /> :
          <AppointmentPage result={data} setPage={setPage} manage={!dashboard} admin={admin} />}
      </ReadState>
    </Card>
  )
}

import { useCallback, useState } from 'react'
import { Button, Card } from '../../components/common/Primitives.jsx'
import { ReadState } from '../../components/common/ReadState.jsx'
import { useDoctorWorkspace } from '../../context/doctorWorkspace.js'
import { useRead } from '../../hooks/useRead.js'
import { getSchedule } from '../../services/doctorWorkspace.js'
import { visitDate, visitTime } from '../../utils/visitTime.js'
import { ProfessionalDetails } from './DoctorProfilePage.jsx'
import { DoctorAppointments } from './DoctorAppointments.jsx'

export function DoctorDashboard() {
  const { profile, pending } = useDoctorWorkspace()
  return <div className="patient-content">
    <Card as="header" className="patient-hero">
      <h1>{profile.data ? `Welcome, ${profile.data.fullName}` : 'Doctor dashboard'}</h1>
      <div className="patient-actions">
        <Button to="/doctor/profile">Manage profile</Button>
        <Button to="/doctor/schedule" variant="secondary">Manage schedule</Button>
        <Button to="/doctor/appointments" variant="secondary">My appointments</Button>
      </div>
    </Card>
    {profile.error?.status === 404 ?
      <Card className="patient-panel"><h2>Set up your professional profile</h2><Button to="/doctor/profile">Set up profile</Button></Card> :
      <ReadState result={profile} label="professional profile">{(doctor) =>
        <div className="patient-dashboard-grid">
          <DoctorAppointments compact />
          <div className="patient-aside">
            <Card className="patient-panel"><h2>Professional profile</h2><ProfessionalDetails doctor={doctor} /></Card>
            <ScheduleOverview doctorId={doctor.doctorId} pending={pending} />
          </div>
        </div>}
      </ReadState>}
  </div>
}

function ScheduleOverview({ doctorId, pending }) {
  const load = useCallback((signal) => getSchedule(doctorId, signal), [doctorId])
  const schedules = useRead(load)
  const [now] = useState(Date.now)
  return <Card className="patient-panel">
    <h2>Availability schedule</h2>
    {pending && <p className="muted">A schedule publication is pending or needs verification.</p>}
    <ReadState result={schedules} label="schedule">{(items) => {
      const next = items.filter((item) => item.active && Date.parse(item.endsAt) > now).slice(0, 3)
      return next.length ? <ul className="patient-list">{next.map((item) =>
        <li key={item.scheduleId}>{visitDate(item.startsAt)} · {visitTime(item.startsAt, item.endsAt)}</li>)}</ul> :
        <p className="muted">No upcoming published windows.</p>
    }}</ReadState>
  </Card>
}

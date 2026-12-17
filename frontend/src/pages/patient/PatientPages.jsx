import { Bot, CalendarDays, Receipt, Search, UserRound } from 'lucide-react'
import { Button, Card } from '../../components/common/Primitives.jsx'
import { ReadState } from '../../components/common/ReadState.jsx'
import { useRead } from '../../hooks/useRead.js'
import { getPatientProfile } from '../../services/patient.js'
import { AppointmentOverview } from './AppointmentOverview.jsx'

export function ProfileFields({ profile }) {
  return (
    <dl className="patient-fields">
      <div><dt>Display name</dt><dd>{profile.displayName}</dd></div>
      <div><dt>Email address</dt><dd>{profile.email}</dd></div>
      <div><dt>Account role</dt><dd>{profile.role}</dd></div>
    </dl>
  )
}

export function PatientDashboard() {
  const profile = useRead(getPatientProfile)
  return (
    <div className="patient-content">
      <Card as="section" className="patient-hero">
        <div className="feature-icon"><UserRound size={24} aria-hidden="true" /></div>
        <h1>{profile.data?.displayName ? `Welcome, ${profile.data.displayName}` : 'Patient dashboard'}</h1>
        <div className="patient-actions">
          <Button to="/patient/doctors"><Search size={18} aria-hidden="true" /> Find doctors</Button>
          <Button to="/patient/appointments" variant="secondary"><CalendarDays size={18} aria-hidden="true" /> My appointments</Button>
        </div>
      </Card>
      <div className="patient-dashboard-grid">
        <AppointmentOverview dashboard />
        <div className="patient-aside">
          <Card as="section" className="patient-panel">
            <div className="patient-section-heading"><h2>Profile summary</h2><Button to="/patient/profile" variant="quiet">View profile</Button></div>
            <ReadState result={profile} label="profile">{(data) => <ProfileFields profile={data} />}</ReadState>
          </Card>
          <Card as="section" className="patient-panel">
            <h2>Patient tools</h2>
            <Button to="/patient/billing" variant="secondary"><Receipt size={18} aria-hidden="true" /> Billing</Button>
            <Button to="/patient/assistant" variant="secondary"><Bot size={18} aria-hidden="true" /> MediSlot AI Assistant</Button>
          </Card>
        </div>
      </div>
    </div>
  )
}

export function PatientProfile() {
  const profile = useRead(getPatientProfile)
  return (
    <div className="patient-content">
      <h1>My profile</h1>
      <Card className="patient-panel">
        <ReadState result={profile} label="profile">{(data) => <ProfileFields profile={data} />}</ReadState>
      </Card>
    </div>
  )
}

export function PatientAppointments() {
  return (
    <div className="patient-content">
      <h1>My appointments</h1>
      <AppointmentOverview />
    </div>
  )
}


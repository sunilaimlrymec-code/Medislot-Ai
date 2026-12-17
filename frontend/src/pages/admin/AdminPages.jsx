import { useCallback, useState } from 'react'
import { CalendarDays, Receipt, Stethoscope, Users } from 'lucide-react'
import { Badge, Button, Card, EmptyState } from '../../components/common/Primitives.jsx'
import { Pagination } from '../../components/common/Pagination.jsx'
import { ReadState } from '../../components/common/ReadState.jsx'
import { useRead } from '../../hooks/useRead.js'
import { listAdminBills, listAdminPatients } from '../../services/admin.js'
import { listAppointments } from '../../services/appointments.js'
import { listDoctors } from '../../services/doctors.js'
import { consultationFee, visitDate, visitClock } from '../../utils/visitTime.js'
import { AppointmentOverview } from '../patient/AppointmentOverview.jsx'

const sections = [
  { title: 'Patient Management', label: 'patients', path: '/admin/patients', icon: Users, button: 'View Patients',
    load: (signal) => listAdminPatients({ search: '', status: 'ALL', page: 0 }, signal, 1) },
  { title: 'Doctor directory', label: 'active profiles', path: '/admin/doctors', icon: Stethoscope, load: (signal) => listDoctors('', 0, signal, 1) },
  { title: 'Appointments', label: 'appointments', path: '/admin/appointments', icon: CalendarDays, load: (signal) => listAppointments(0, signal, 1) },
  { title: 'Billing', label: 'bills', path: '/admin/billing', icon: Receipt, load: (signal) => listAdminBills(0, signal, 1) },
]

function AdminOverviewCard({ section }) {
  const result = useRead(section.load)
  const Icon = section.icon
  return <Card as="section" className="patient-panel">
    <div className="feature-icon"><Icon size={23} aria-hidden="true" /></div>
    <h2>{section.title}</h2>
    <ReadState result={result} label={section.label}>
      {(data) => <p><strong>{data.totalElements}</strong> {section.label}</p>}
    </ReadState>
    <Button to={section.path} variant="secondary">{section.button ?? `View ${section.title.toLowerCase()}`}</Button>
  </Card>
}

export function AdminDashboard() {
  return <div className="patient-content">
    <Card as="header" className="patient-hero">
      <h1>Welcome, Administrator</h1>
      <Button to="/admin/doctor-accounts">Create Doctor login</Button>
    </Card>
    <div className="doctor-grid">
      {sections.map((section) => <AdminOverviewCard key={section.path} section={section} />)}
    </div>
  </div>
}

export function AdminAppointments() {
  return <div className="patient-content">
    <h1>Appointment monitoring</h1>
    <AppointmentOverview admin />
  </div>
}

function billDate(value) {
  return value ? `${visitDate(value)} · ${visitClock(value)} IST` : null
}

export function AdminBilling() {
  const [page, setPage] = useState(0)
  const load = useCallback((signal) => listAdminBills(page, signal), [page])
  const result = useRead(load)
  return <div className="patient-content">
    <header><h1>Billing overview</h1><p className="muted">Read-only bill history from Billing Service.</p></header>
    <ReadState result={result} label="bills">{(data) => <>
      <p className="muted" role="status">{data.totalElements} total bills</p>
      {data.items.length ? <ul className="admin-bills">{data.items.map((bill) => (
        <Card as="li" key={bill.id} className="patient-panel">
          <div className="patient-section-heading"><h2>Bill reference</h2><Badge>{bill.status}</Badge></div>
          <dl className="patient-fields">
            <div><dt>Invoice</dt><dd>{bill.invoiceNumber}</dd></div>
            <div><dt>Appointment reference</dt><dd>{bill.appointmentId}</dd></div>
            <div><dt>Amount</dt><dd>{consultationFee(Number(bill.amount).toFixed(2), bill.currency)}</dd></div>
            <div><dt>Created</dt><dd>{billDate(bill.createdAt)}</dd></div>
            {bill.paidAt && <div><dt>Paid</dt><dd>{billDate(bill.paidAt)}</dd></div>}
          </dl>
        </Card>
      ))}</ul> : <EmptyState asHeading="h2" icon={Receipt} title="No bills on this page" />}
      <Pagination result={data} onPage={setPage} label="Billing pages" />
    </>}</ReadState>
  </div>
}

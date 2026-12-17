import { useCallback, useEffect, useRef, useState } from 'react'
import { Search, Stethoscope } from 'lucide-react'
import { useLocation, useParams } from 'react-router'
import { Badge, Button, Card, EmptyState, Input } from '../../components/common/Primitives.jsx'
import { Pagination } from '../../components/common/Pagination.jsx'
import { ReadState } from '../../components/common/ReadState.jsx'
import { useRead } from '../../hooks/useRead.js'
import { getDoctor, listDoctors } from '../../services/doctors.js'
import { consultationFee } from '../../utils/visitTime.js'
import { useAppointmentActions } from '../../context/appointmentActions.js'
import { SlotPicker } from '../../components/appointments/SlotPicker.jsx'

const doctorIdPattern = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i

function DoctorFacts({ doctor }) {
  return (
    <dl className="patient-fields doctor-fields">
      <div><dt>Qualifications</dt><dd>{doctor.qualification}</dd></div>
      <div><dt>Experience</dt><dd>{doctor.experienceYears} years</dd></div>
      <div><dt>Consultation fee</dt><dd>{consultationFee(doctor.consultationFee, doctor.currency)}</dd></div>
    </dl>
  )
}

function DoctorCard({ doctor, admin }) {
  const path = `/${admin ? 'admin' : 'patient'}/doctors/${doctor.doctorId}`
  return (
    <Card as="article" className="patient-panel doctor-card">
      <div className="feature-icon"><Stethoscope size={23} aria-hidden="true" /></div>
      <div><h2>{doctor.fullName}</h2><Badge>{doctor.specialization}</Badge></div>
      <DoctorFacts doctor={doctor} />
      <div className="patient-actions">
        <Button to={path} variant="secondary">View details</Button>
        {!admin && <Button to={path + '#availability'}>View availability</Button>}
      </div>
    </Card>
  )
}

export function FindDoctors({ admin = false }) {
  const [draft, setDraft] = useState('')
  const [filter, setFilter] = useState('')
  const [page, setPage] = useState(0)
  const load = useCallback((signal) => listDoctors(filter, page, signal), [filter, page])
  const result = useRead(load)

  function applyFilter(value) {
    setFilter(value.trim())
    setPage(0)
  }

  return (
    <div className="patient-content">
      <header><h1>{admin ? 'Doctor directory' : 'Find doctors'}</h1><p className="muted">Browse active doctors or filter by exact specialization.</p></header>
      <Card as="form" className="patient-panel patient-filter" onSubmit={(event) => {
        event.preventDefault()
        applyFilter(draft)
      }}>
        <Input label="Specialization" value={draft} maxLength={100} onChange={(event) => setDraft(event.target.value)} />
        <Button type="submit"><Search size={18} aria-hidden="true" /> Apply filter</Button>
        <Button variant="secondary" disabled={!filter && !draft} onClick={() => {
          setDraft('')
          applyFilter('')
        }}>Clear filter</Button>
      </Card>
      <ReadState result={result} label="doctors">
        {(data) => (
          <>
            <p className="muted" role="status">{data.totalElements} {data.totalElements === 1 ? 'doctor' : 'doctors'}{filter ? ` in ${filter}` : ''}</p>
            {data.items.length ? <div className="doctor-grid">{data.items.map((doctor) => <DoctorCard key={doctor.doctorId} doctor={doctor} admin={admin} />)}</div> :
              <EmptyState asHeading="h2" icon={Search} title="No doctors found">Try another specialization or clear the filter.</EmptyState>}
            <Pagination result={data} onPage={setPage} label="Doctor pages" />
          </>
        )}
      </ReadState>
    </div>
  )
}

function AvailableSlots({ doctor }) {
  const section = useRef(null)
  const { hash } = useLocation()
  const { launch, revision } = useAppointmentActions()

  useEffect(() => {
    if (hash !== '#availability') return
    section.current?.focus({ preventScroll: true })
    section.current?.scrollIntoView()
  }, [hash])

  return (
    <Card ref={section} as="section" className="patient-panel" id="availability" tabIndex={-1} aria-labelledby="availability-heading">
      <h2 id="availability-heading">Available appointments</h2>
      <p className="muted">Times are shown in IST (Asia/Kolkata).</p>
      <SlotPicker doctorId={doctor.doctorId} revision={revision}
        onSelect={(slot) => launch({ kind: 'book', doctorId: doctor.doctorId, doctor, slot })} />
    </Card>
  )
}

export function DoctorDetails({ admin = false }) {
  const { doctorId } = useParams()
  const validId = doctorIdPattern.test(doctorId ?? '')
  const load = useCallback((signal) => getDoctor(doctorId, signal), [doctorId])
  const result = useRead(validId ? load : null)
  const unavailable = !validId || result.error?.status === 404

  return (
    <div className="patient-content">
      <Button to={admin ? '/admin/doctors' : '/patient/doctors'} variant="secondary" className="patient-back">Back to doctors</Button>
      {unavailable ? <EmptyState title="Doctor unavailable">This doctor could not be found in the active directory.</EmptyState> : (
        <ReadState result={result} label="doctor details">
          {(doctor) => (
            <>
              <Card as="article" className="patient-panel">
                <div className="feature-icon"><Stethoscope size={23} aria-hidden="true" /></div>
                <h1>{doctor.fullName}</h1>
                <Badge>{doctor.specialization}</Badge>
                <DoctorFacts doctor={doctor} />
                {doctor.description && <p className="muted">{doctor.description}</p>}
              </Card>
              {!admin && <AvailableSlots key={doctor.doctorId} doctor={doctor} />}
            </>
          )}
        </ReadState>
      )}
    </div>
  )
}

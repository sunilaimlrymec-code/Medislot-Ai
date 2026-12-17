import { useState } from 'react'
import { Alert, Button, Card, Input, Modal, Spinner } from '../../components/common/Primitives.jsx'
import { ReadState } from '../../components/common/ReadState.jsx'
import { useDoctorWorkspace } from '../../context/doctorWorkspace.js'
import { useDoctorChange } from '../../hooks/useDoctorChange.js'
import { getOwnDoctor, saveDoctorProfile } from '../../services/doctorWorkspace.js'

const fields = [
  { name: 'fullName', label: 'Doctor name', maxLength: 150 },
  { name: 'specialization', label: 'Specialization', maxLength: 100 },
  { name: 'qualification', label: 'Qualifications', maxLength: 150 },
  { name: 'experienceYears', label: 'Years of experience', type: 'number', min: 0, max: 100, step: 1 },
  { name: 'consultationFee', label: 'Consultation fee (INR)', inputMode: 'decimal', maxLength: 13 },
]

export function ProfessionalDetails({ doctor }) {
  return <dl className="patient-fields">
    {fields.map(({ name, label }) => (
      <div key={name}><dt>{label}</dt><dd>{name === 'consultationFee' ? `INR ${doctor[name]}` : doctor[name]}</dd></div>
    ))}
  </dl>
}

function ProfileForm({ doctor, refresh }) {
  const [review, setReview] = useState(null)
  const [feeError, setFeeError] = useState('')
  const change = useDoctorChange()

  function prepare(event) {
    event.preventDefault()
    const values = Object.fromEntries([...new FormData(event.currentTarget)].map(([key, value]) => [key, value.trim()]))
    if (!/^\d{1,10}(?:\.\d{1,2})?$/.test(values.consultationFee)) {
      setFeeError('Enter a nonnegative fee with at most 10 whole digits and two decimal places.')
      return
    }
    setFeeError('')
    if (!values.fullName || !values.specialization || !values.qualification) {
      setReview({ invalid: true })
      return
    }
    const [whole, fraction = ''] = values.consultationFee.split('.')
    values.consultationFee = String(Number(whole)) + '.' + fraction.padEnd(2, '0')
    values.experienceYears = Number(values.experienceYears)
    change.clear()
    setReview(values)
  }

  function save() {
    if (!review || review.invalid) return
    void change.submit({
      send: () => saveDoctorProfile(doctor?.doctorId, review),
      reconcile: async (signal) => {
        const current = await getOwnDoctor(signal)
        return Object.entries(review).every(([name, value]) => current[name] === value) ? current : null
      },
      apply: (result) => {
        if (doctor && result.doctorId !== doctor.doctorId) throw Error('Unexpected profile response')
        setReview(null)
        refresh()
        return 'Professional profile saved.'
      },
    })
  }

  return <>
    {doctor && <Card className="patient-panel"><h2>Current profile</h2><ProfessionalDetails doctor={doctor} /></Card>}
    <Card as="form" className="patient-panel" onSubmit={prepare}>
      <h2>{doctor ? 'Edit professional profile' : 'Set up professional profile'}</h2>
      <div className="doctor-form-grid">
        {fields.map(({ name, label, ...attributes }) => (
          <Input key={name} name={name} label={label} {...attributes} required
            error={name === 'consultationFee' ? feeError : undefined} defaultValue={doctor?.[name] ?? ''} />
        ))}
      </div>
      {review?.invalid && <Alert tone="error">Enter a name, specialization, and qualifications.</Alert>}
      <Button type="submit">Review profile</Button>
    </Card>
    <Modal title="Confirm profile changes" open={Boolean(review && !review.invalid)}
      busy={change.busy} onClose={() => setReview(null)}>
      <div className="appointment-dialog-content">
        {review && !review.invalid && <ProfessionalDetails doctor={review} />}
        {change.message && <Alert tone={change.message.error ? 'error' : 'info'}>{change.message.text}</Alert>}
        {change.busy && <Spinner label="Saving profile…" />}
        <div className="patient-actions">
          <Button variant="secondary" onClick={() => setReview(null)} disabled={change.busy}>Back</Button>
          <Button onClick={save} disabled={change.busy || Boolean(change.message)}>Confirm profile</Button>
        </div>
      </div>
    </Modal>
  </>
}

export function DoctorProfilePage() {
  const { profile } = useDoctorWorkspace()
  return <div className="patient-content">
    <h1>My professional profile</h1>
    {profile.error?.status === 404 ? <ProfileForm refresh={profile.retry} /> :
      <ReadState result={profile} label="professional profile">{(doctor) =>
        <ProfileForm doctor={doctor} refresh={profile.retry} />}</ReadState>}
  </div>
}

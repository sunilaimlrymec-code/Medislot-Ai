import { useCallback, useRef, useState } from 'react'
import { Search } from 'lucide-react'
import { Alert, Badge, Button, Card, EmptyState, Input, Modal, Spinner } from '../../components/common/Primitives.jsx'
import { Pagination } from '../../components/common/Pagination.jsx'
import { ReadState } from '../../components/common/ReadState.jsx'
import { useRead } from '../../hooks/useRead.js'
import { getAdminPatient, listAdminPatients, setAdminPatientActive, updateAdminPatient } from '../../services/admin.js'
import { requestMessage } from '../../services/api.js'

const initialQuery = { search: '', status: 'ALL', page: 0 }
const statusLabel = active => active ? 'Active' : 'Inactive'
const statusAction = active => active ? 'Activate' : 'Deactivate'

function PatientFacts({ patient, showId = false }) {
  return <dl className="patient-fields">
    <div><dt>Email</dt><dd>{patient.email}</dd></div>
    <div><dt>Phone</dt><dd>{patient.phone || 'Not provided'}</dd></div>
    <div><dt>Date of birth</dt><dd>{patient.dateOfBirth || 'Not provided'}</dd></div>
    {showId && <div><dt>Patient ID</dt><dd>{patient.patientId}</dd></div>}
  </dl>
}

function PatientEditor({ patient, busy, onConfirm }) {
  const [fields, setFields] = useState({
    displayName: patient.displayName, email: patient.email, phone: patient.phone ?? '', dateOfBirth: patient.dateOfBirth ?? '',
  })
  const [review, setReview] = useState(null)
  const field = name => ({ value: fields[name], onChange: event => {
    const value = event.target.value
    setFields(current => ({ ...current, [name]: value }))
  } })

  if (review) return <>
    <p>Save these details for <strong>{patient.displayName}</strong>?</p>
    <p><strong>{review.displayName}</strong></p>
    <PatientFacts patient={review} />
    <div className="patient-actions">
      <Button variant="secondary" disabled={busy} onClick={() => setReview(null)}>Back</Button>
      <Button disabled={busy} onClick={() => onConfirm(review)}>Confirm changes</Button>
    </div>
  </>

  return <form className="grid gap-3" onSubmit={event => {
    event.preventDefault()
    setReview({
      displayName: fields.displayName.trim(), email: fields.email.trim().toLowerCase(),
      phone: fields.phone.trim() || null, dateOfBirth: fields.dateOfBirth || null,
    })
  }}>
    <Input label="Full name" required maxLength={150} pattern={'.*\\S.*'} {...field('displayName')} />
    <Input label="Email address" type="email" required maxLength={254} {...field('email')} />
    <Input label="Phone" type="tel" maxLength={32} pattern={'\\+?[0-9][0-9 \\(\\).\\-]*'} {...field('phone')} />
    <Input label="Date of birth" type="date" max={new Date().toLocaleDateString('en-CA')} {...field('dateOfBirth')} />
    <div className="patient-actions"><Button type="submit">Review changes</Button></div>
  </form>
}

export function PatientManagement() {
  const [query, setQuery] = useState(initialQuery)
  const [search, setSearch] = useState('')
  const [status, setStatus] = useState('ALL')
  const [action, setAction] = useState(null)
  const [revision, refresh] = useState(0)
  const [notice, setNotice] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const saving = useRef(false)
  const loadList = useCallback(signal => listAdminPatients(query, signal), [query])
  const list = useRead(loadList, revision)
  const id = action?.patientId
  const loadPatient = useCallback(signal => getAdminPatient(id, signal), [id])
  const details = useRead(id ? loadPatient : null)

  function open(patient, kind) {
    setError('')
    setNotice('')
    setAction({ kind, patientId: patient.patientId })
  }

  async function save(change) {
    if (saving.current) return
    saving.current = true
    setBusy(true)
    setError('')
    try {
      const updated = action.kind === 'Edit' ? await updateAdminPatient(id, change) :
        await setAdminPatientActive(id, change)
      setNotice(action.kind === 'Edit' ? `Details updated for ${updated.displayName}.` :
        `${updated.displayName} is now ${statusLabel(updated.active).toLowerCase()}.`)
      if (action.kind !== 'Edit' && query.status !== 'ALL') setQuery(current => ({ ...current, page: 0 }))
      refresh(current => current + 1)
      setAction(null)
    } catch (problem) {
      const uncertain = !problem.status || problem.status >= 500
      if (uncertain) refresh(current => current + 1)
      setError(uncertain ? 'The change could not be verified. Close this dialog and check the patient details.' :
        requestMessage(problem, action.kind === 'Edit' ? 'register' : undefined))
    } finally {
      saving.current = false
      setBusy(false)
    }
  }

  return <div className="patient-content">
    <header><h1>Patient Management</h1></header>
    {notice && <div role="status"><Alert>{notice}</Alert></div>}
    <Card as="form" className="patient-panel patient-filter" onSubmit={event => {
      event.preventDefault()
      setQuery({ search: search.trim(), status, page: 0 })
    }}>
      <Input label="Search by patient name or email" type="search" value={search} maxLength={254}
        onChange={event => setSearch(event.target.value)} />
      <div className="field">
        <label htmlFor="patient-account-status">Account status</label>
        <select id="patient-account-status" value={status} onChange={event => setStatus(event.target.value)}>
          <option value="ALL">All accounts</option><option value="ACTIVE">Active</option><option value="INACTIVE">Inactive</option>
        </select>
      </div>
      <Button type="submit"><Search size={18} aria-hidden="true" /> Search</Button>
      <Button variant="secondary" onClick={() => {
        setSearch('')
        setStatus('ALL')
        setQuery(initialQuery)
      }}>Clear filters</Button>
    </Card>
    <ReadState result={list} label="patients">{data => <>
      <p className="muted" role="status">{data.totalElements} {data.totalElements === 1 ? 'patient' : 'patients'}</p>
      {data.items.length ? <div className="doctor-grid">{data.items.map(patient =>
        <Card as="article" className="patient-panel" key={patient.patientId}>
          <div className="patient-section-heading"><h2>{patient.displayName}</h2><Badge>{statusLabel(patient.active)}</Badge></div>
          <PatientFacts patient={patient} />
          <div className="patient-actions">
            <Button variant="secondary" onClick={() => open(patient, 'View')}>View</Button>
            <Button variant="secondary" onClick={() => open(patient, 'Edit')}>Edit</Button>
            <Button variant="secondary" onClick={() => open(patient, 'Status')}>{statusAction(!patient.active)}</Button>
          </div>
        </Card>
      )}</div> : <EmptyState asHeading="h2" icon={Search} title="No patients found">Try another search or account status.</EmptyState>}
      <Pagination result={data} onPage={page => setQuery(current => ({ ...current, page }))} label="Patient pages" />
    </>}</ReadState>
    <Modal open={Boolean(action)} busy={busy} title={action?.kind === 'Status' ? 'Change patient account status' :
      action?.kind === 'Edit' ? 'Edit patient details' : 'Patient details'} onClose={() => setAction(null)}>
      <div className="appointment-dialog-content">
        {error && <Alert tone="error">{error}</Alert>}
        {busy && <Spinner label="Saving changes" />}
        <ReadState result={details} label="patient details">{patient => {
          if (action?.kind === 'Edit') return <PatientEditor patient={patient} busy={busy} onConfirm={save} />
          if (action?.kind === 'Status') {
            const activate = !patient.active
            return <>
              <p>{statusAction(activate)} the account for <strong>{patient.displayName}</strong>?</p>
              <p>{activate ? 'The patient can sign in again.' : 'The patient will lose access. Their appointments and billing records are kept.'}</p>
              <div className="patient-actions">
                <Button variant="secondary" disabled={busy} onClick={() => setAction(null)}>Cancel</Button>
                <Button disabled={busy} onClick={() => save(activate)}>Confirm {statusAction(activate).toLowerCase()}</Button>
              </div>
            </>
          }
          return <>
            <div className="patient-section-heading"><strong>{patient.displayName}</strong><Badge>{statusLabel(patient.active)}</Badge></div>
            <PatientFacts patient={patient} showId />
          </>
        }}</ReadState>
      </div>
    </Modal>
  </div>
}

import { useRef, useState } from 'react'
import { Eye, EyeOff } from 'lucide-react'
import { Alert, Button, Card, Input, Modal, Spinner } from '../../components/common/Primitives.jsx'
import { createDoctorAccount } from '../../services/admin.js'
import { requestMessage } from '../../services/api.js'
import { validateAccountForm } from '../../utils/authValidation.js'

export function DoctorAccounts() {
  const form = useRef(null)
  const submitting = useRef(false)
  const [visible, setVisible] = useState(false)
  const [review, setReview] = useState('')
  const [errors, setErrors] = useState({})
  const [notice, setNotice] = useState(null)
  const [busy, setBusy] = useState(false)

  function credentials() {
    return {
      email: form.current.elements.email.value.trim(),
      password: form.current.elements.password.value,
    }
  }

  function validate(values) {
    const fields = validateAccountForm(values, false, form.current.elements.email.validity.typeMismatch)
    if (!fields.password && values.password.length < 12) fields.password = 'Use at least 12 characters.'
    setErrors(fields)
    return Object.keys(fields)[0]
  }

  function prepare(event) {
    event.preventDefault()
    if (submitting.current || review) return
    setNotice(null)
    const values = credentials()
    const invalid = validate(values)
    if (invalid) {
      form.current.elements.namedItem(invalid).focus()
      return
    }
    setVisible(false)
    setReview(values.email)
  }

  async function confirm() {
    if (submitting.current || !review) return
    const values = credentials()
    if (values.email !== review || validate(values)) {
      setReview('')
      return
    }
    submitting.current = true
    setBusy(true)
    form.current.elements.password.value = ''
    try {
      const result = await createDoctorAccount(values)
      if (result.role !== 'DOCTOR' || result.email !== review.toLowerCase() || !result.userId) {
        throw Error('Unexpected account response')
      }
      form.current?.reset()
      setNotice({ text: `Doctor login created for ${result.email}.` })
    } catch (error) {
      const uncertain = !error.status || error.status >= 500
      setNotice({ error: true, text: uncertain
        ? 'Account creation could not be confirmed. Verify the account before trying again.'
        : requestMessage(error, 'register') })
    } finally {
      submitting.current = false
      setBusy(false)
      setReview('')
    }
  }

  return <div className="patient-content">
    <header><h1>Create Doctor login</h1><p className="muted">The doctor can set up their professional profile after signing in.</p></header>
    {notice && <div role={notice.error ? undefined : 'status'}><Alert tone={notice.error ? 'error' : 'info'}>{notice.text}</Alert></div>}
    <Card as="form" ref={form} className="patient-panel admin-account-form" noValidate onSubmit={prepare}>
      <Input name="email" label="Email address" type="email" required maxLength={254} autoComplete="off" error={errors.email} />
      <div className="password-field">
        <Input id="doctor-account-password" name="password" label="Password" required type={visible ? 'text' : 'password'}
          autoComplete="new-password" minLength={12} maxLength={72} error={errors.password}
          hint="Use at least 12 characters and at most 72 UTF-8 bytes." />
        <Button variant="icon" aria-controls="doctor-account-password" aria-label={visible ? 'Hide password' : 'Show password'}
          onClick={() => setVisible(!visible)}>
          {visible ? <EyeOff size={18} aria-hidden="true" /> : <Eye size={18} aria-hidden="true" />}
        </Button>
      </div>
      <Button type="submit">Review Doctor account</Button>
    </Card>
    <Modal open={Boolean(review)} busy={busy} title="Confirm Doctor account creation" onClose={() => setReview('')}>
      <div className="appointment-dialog-content">
        <p>Create a Doctor login for <strong>{review}</strong>?</p>
        {busy && <Spinner label="Creating account…" />}
        <div className="patient-actions">
          <Button variant="secondary" disabled={busy} onClick={() => setReview('')}>Back</Button>
          <Button onClick={confirm} disabled={busy}>Confirm account creation</Button>
        </div>
      </div>
    </Modal>
  </div>
}

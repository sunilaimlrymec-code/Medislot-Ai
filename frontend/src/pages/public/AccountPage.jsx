import { useEffect, useRef, useState } from 'react'
import { ArrowLeft, Eye, EyeOff, LockKeyhole, UserRoundPlus } from 'lucide-react'
import { useLocation, useNavigate } from 'react-router'
import { Alert, Button, Card, Input, Spinner } from '../../components/common/Primitives.jsx'
import { useAuth } from '../../hooks/useAuth.js'
import { api, requestMessage } from '../../services/api.js'
import { validateAccountForm } from '../../utils/authValidation.js'

export function AccountPage({ register = false }) {
  const { login, notice } = useAuth()
  const navigate = useNavigate()
  const location = useLocation()
  const [errors, setErrors] = useState({})
  const [failure, setFailure] = useState('')
  const [busy, setBusy] = useState(false)
  const [showPassword, setShowPassword] = useState(false)
  const pending = useRef(null)
  const TitleIcon = register ? UserRoundPlus : LockKeyhole

  useEffect(() => () => pending.current?.abort(), [])

  async function submit(event) {
    event.preventDefault()
    if (pending.current) return

    const form = event.currentTarget
    const fields = new FormData(form)
    const credentials = { email: fields.get('email').trim(), password: fields.get('password') }
    const displayName = register ? fields.get('displayName').trim() : ''
    const confirmPassword = register ? fields.get('confirmPassword') : ''
    const invalid = validateAccountForm(
      { ...credentials, displayName, confirmPassword }, register, form.elements.email.validity.typeMismatch,
    )

    setErrors(invalid)
    setFailure('')
    const [firstInvalid] = Object.keys(invalid)
    if (firstInvalid) {
      form.elements.namedItem(firstInvalid).focus()
      return
    }

    const controller = new AbortController()
    pending.current = controller
    setBusy(true)
    setShowPassword(false)
    try {
      if (register) {
        await api.post('/auth/register', { ...credentials, displayName }, { signal: controller.signal })
        if (controller.signal.aborted) return
        form.reset()
        navigate('/login', { replace: true, state: { registered: true } })
      } else {
        await login(credentials, controller.signal)
        if (!controller.signal.aborted) form.reset()
      }
    } catch (error) {
      if (controller.signal.aborted) return
      setFailure(requestMessage(error, register ? 'register' : 'login'))
      if (error.status === 400 && error.fields?.length) {
        setErrors(Object.fromEntries(error.fields.map((field) => [field, 'Check this value.'])))
      }
    } finally {
      if (!controller.signal.aborted) {
        pending.current = null
        setBusy(false)
      }
    }
  }

  return (
    <div className="shell narrow-page auth-page">
      <Button to="/" variant="quiet"><ArrowLeft size={17} aria-hidden="true" /> Back to home</Button>
      <Card className="account-card">
        <header className="account-heading">
          <div className="feature-icon"><TitleIcon size={22} aria-hidden="true" /></div>
          <h1>{register ? 'Create a patient account' : 'Log in to MediSlot AI'}</h1>
        </header>
        {!register && location.state?.registered === true && <Alert>Your patient account is ready. Log in to continue.</Alert>}
        {!register && notice === 'expired' && <Alert>Your session has expired. Log in again to continue.</Alert>}
        {failure && <Alert tone="error">{failure}</Alert>}
        <form className="account-form" onSubmit={submit} noValidate aria-busy={busy}>
          {register && <Input name="displayName" label="Display name" autoComplete="name"
            required maxLength={150} error={errors.displayName} readOnly={busy} />}
          <Input name="email" label="Email address" type="email" required maxLength={254}
            autoComplete="username" error={errors.email} readOnly={busy} />
          <div className="password-field">
            <Input id="account-password" name="password" label="Password" required
              type={showPassword ? 'text' : 'password'} autoComplete={register ? 'new-password' : 'current-password'}
              minLength={register ? 12 : undefined} maxLength={72} readOnly={busy} error={errors.password}
              hint={register ? 'At least 12 characters and no more than 72 UTF-8 bytes.' : undefined} />
            <Button variant="icon" onClick={() => setShowPassword(!showPassword)} disabled={busy}
              aria-controls="account-password" aria-label={showPassword ? 'Hide password' : 'Show password'}>
              {showPassword ? <EyeOff size={18} aria-hidden="true" /> : <Eye size={18} aria-hidden="true" />}
            </Button>
          </div>
          {register && <Input name="confirmPassword" label="Confirm password" type="password"
            autoComplete="new-password" required maxLength={72} error={errors.confirmPassword} readOnly={busy} />}
          <Button type="submit" disabled={busy}>
            {busy ? <Spinner label={register ? 'Creating account…' : 'Signing in…'} /> :
              register ? 'Create account' : 'Sign in'}
          </Button>
        </form>
        <div className="account-switch">
          <span>{register ? 'Already have an account?' : 'New to MediSlot AI?'}</span>
          <Button to={register ? '/login' : '/register'} variant="quiet">{register ? 'Log in' : 'Create an account'}</Button>
        </div>
      </Card>
    </div>
  )
}

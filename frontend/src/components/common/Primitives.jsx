import { useEffect, useId, useRef } from 'react'
import { AlertCircle, Inbox, LoaderCircle, X } from 'lucide-react'
import { Link } from 'react-router'

export function Button({ variant = 'primary', to, className = '', children, ...props }) {
  const classes = `button button-${variant} ${className}`
  if (to) return <Link to={to} className={classes} {...props}>{children}</Link>
  return <button type="button" className={classes} {...props}>{children}</button>
}

export function Input({ id, label, hint, error, ...props }) {
  const generatedId = useId()
  const fieldId = id ?? generatedId
  const description = error || hint
  return (
    <div className="field">
      <label htmlFor={fieldId}>{label}</label>
      <input {...props} id={fieldId} aria-invalid={error ? true : undefined}
        aria-describedby={description ? `${fieldId}-description` : undefined} />
      {description && <span id={`${fieldId}-description`} className={error ? 'text-danger' : 'muted'}>{description}</span>}
    </div>
  )
}

export function Card({ as: Tag = 'div', className = '', ...props }) {
  return <Tag className={`card ${className}`} {...props} />
}

export function Badge({ children }) {
  return <span className="badge">{children}</span>
}

export function Modal({ open, title, onClose, children, busy = false }) {
  const dialog = useRef(null)
  const titleId = useId()
  useEffect(() => {
    const element = dialog.current
    if (open && !element.open) element.showModal()
    if (!open && element.open) element.close()
  }, [open])

  return (
    <dialog ref={dialog} aria-labelledby={titleId} onCancel={(event) => {
      event.preventDefault()
      if (!busy) onClose()
    }} className="modal">
      <div className="flex items-center justify-between gap-4">
        <h2 id={titleId}>{title}</h2>
        <Button variant="icon" onClick={onClose} disabled={busy} aria-label="Close dialog"><X size={20} aria-hidden="true" /></Button>
      </div>
      {children}
    </dialog>
  )
}

export function Spinner({ label = 'Loading' }) {
  return <span className="inline-flex items-center gap-2" role="status"><LoaderCircle aria-hidden="true" className="spinner" />{label}</span>
}

export function Skeleton({ label = 'Loading content', className = '' }) {
  return <div className={`skeleton ${className}`} role="status"><span className="sr-only">{label}</span></div>
}

export function Alert({ children, tone = 'info' }) {
  return <div className={`alert alert-${tone}`} role={tone === 'error' ? 'alert' : undefined}>{children}</div>
}

export function EmptyState({ title, children, action, icon: Icon = Inbox, asHeading: Heading = 'h1' }) {
  return (
    <Card className="state">
      <Icon size={28} aria-hidden="true" />
      <Heading>{title}</Heading>
      {children && <p className="muted">{children}</p>}
      {action}
    </Card>
  )
}

export function ErrorState({ title = 'Something went wrong', children, onRetry, asHeading }) {
  return <EmptyState title={title} icon={AlertCircle} asHeading={asHeading}
    action={onRetry && <Button onClick={onRetry}>Try again</Button>}>{children}</EmptyState>
}

import { useEffect, useRef, useState } from 'react'
import { Alert, Badge, Button, Modal, Spinner } from '../common/Primitives.jsx'
import { PatientPayments } from '../../context/patientPayments.js'
import { getBill, payBill } from '../../services/billing.js'
import { requestMessage } from '../../services/api.js'

function matchesBill(actual, expected) {
  return actual?.id === expected.id && actual.invoiceNumber === expected.invoiceNumber &&
    actual.currency === expected.currency && Number(actual.amount) === Number(expected.amount)
}

export function PatientPaymentProvider({ children }) {
  const [bill, setBill] = useState(null)
  const [open, setOpen] = useState(false)
  const [stage, setStage] = useState('review')
  const [message, setMessage] = useState('')
  const [revision, setRevision] = useState(0)
  const key = useRef(null)
  const active = useRef(false)
  const lifetime = useRef(null)

  useEffect(() => {
    const controller = new AbortController()
    lifetime.current = controller
    return () => controller.abort()
  }, [])

  const pending = stage === 'uncertain' || stage === 'check-failed'
  const busy = stage === 'sending' || stage === 'checking'

  function review(next) {
    if (pending || active.current) {
      setOpen(true)
      return
    }
    if (next.status !== 'PENDING') return
    key.current = null
    setBill(next)
    setStage('review')
    setMessage('')
    setOpen(true)
  }

  function dismiss() {
    if (active.current) return
    setOpen(false)
    if (!pending) {
      key.current = null
      setBill(null)
    }
  }

  function finish(next) {
    key.current = null
    setBill(next)
    setStage('paid')
    setRevision((value) => value + 1)
  }

  function reject(text) {
    key.current = null
    setStage('rejected')
    setMessage(text)
    setRevision((value) => value + 1)
  }

  async function checkStatus(signal, retryAllowed) {
    setStage('checking')
    try {
      const latest = await getBill(bill.id, signal)
      if (signal.aborted) return
      if (matchesBill(latest, bill) && latest.status === 'PAID') {
        finish(latest)
      } else if (matchesBill(latest, bill) && latest.status === 'PENDING' && retryAllowed) {
        setStage('uncertain')
        setMessage('The bill is still pending. Check again or retry this payment with the same key.')
      } else {
        reject('The payment could not be confirmed. Review the refreshed bill before continuing.')
      }
    } catch {
      if (signal.aborted) return
      if (!retryAllowed) {
        reject('Payment was rejected and the bill could not be checked. Review its status before continuing.')
        return
      }
      setStage('check-failed')
      setMessage('The payment outcome is unknown. Check the bill status again.')
    }
  }

  async function confirm() {
    if (active.current || !bill || !lifetime.current) return
    active.current = true
    const { signal } = lifetime.current
    setStage('sending')
    try {
      if (!key.current) {
        try { key.current = crypto.randomUUID() }
        catch {
          reject('Could not prepare the payment. Use a secure browser context such as HTTPS or localhost.')
          return
        }
      }
      try {
        const paid = await payBill(bill.id, key.current)
        if (signal.aborted) return
        if (matchesBill(paid, bill) && paid.status === 'PAID') finish(paid)
        else await checkStatus(signal, true)
      } catch (error) {
        if (signal.aborted) return
        if (error.status === 409) await checkStatus(signal, false)
        else if (!error.status || error.status >= 500) await checkStatus(signal, true)
        else reject(requestMessage(error))
      }
    } finally {
      active.current = false
    }
  }

  async function checkAgain() {
    if (active.current || !bill || !lifetime.current) return
    active.current = true
    try { await checkStatus(lifetime.current.signal, true) }
    finally { active.current = false }
  }

  return <PatientPayments.Provider value={{ review, revision }}>
    {pending && !open && <div className="appointment-pending" role="status">
      A simulated payment needs verification.
      <Button variant="secondary" onClick={() => setOpen(true)}>Review pending payment</Button>
    </div>}
    {children}
    <Modal open={open} busy={busy} title="Simulated payment" onClose={dismiss}>
      {bill && <div className="appointment-dialog-content">
        <p className="muted">{bill.invoiceNumber}</p>
        <p>Amount <strong>{bill.currency} {Number(bill.amount).toFixed(2)}</strong></p>
        {stage === 'review' && <p>This is a simulated payment. No money will be collected.</p>}
        {stage === 'paid' && <div role="status"><strong>Simulated payment recorded</strong> <Badge>PAID</Badge></div>}
        {busy && <Spinner label={stage === 'sending' ? 'Confirming payment…' : 'Checking bill status…'} />}
        {(pending || stage === 'rejected') && <Alert tone="error">{message}</Alert>}
        <div className="patient-actions">
          <Button variant="secondary" disabled={busy} onClick={dismiss}>{stage === 'review' ? 'Back' : 'Close'}</Button>
          {stage === 'review' && <Button onClick={confirm}>Confirm simulated payment</Button>}
          {pending && <Button variant="secondary" onClick={checkAgain}>Check bill status</Button>}
          {stage === 'uncertain' && <Button onClick={confirm}>Retry same payment</Button>}
        </div>
      </div>}
    </Modal>
  </PatientPayments.Provider>
}

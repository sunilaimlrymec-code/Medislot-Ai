import { useEffect, useRef, useState } from 'react'
import { requestMessage } from '../services/api.js'

const errors = {
  SCHEDULE_OVERLAP: 'This window overlaps an active schedule.',
  SLOT_CONFLICT: 'The published slots could not change because of a reservation, appointment history, or another slot conflict.',
  PUBLICATION_PENDING: 'A publication is pending. Retry it before making more schedule changes.',
  PUBLICATION_COMMAND_CHANGED: 'The pending publication changed. Refresh the schedule before trying again.',
  CONCURRENT_CHANGE: 'Another change is in progress. Review the refreshed data before submitting again.',
  DUPLICATE_DOCTOR_PROFILE: 'This account already has a professional profile.',
}

export function useDoctorChange() {
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState(null)
  const active = useRef(false)
  const lifetime = useRef(null)

  useEffect(() => {
    const controller = new AbortController()
    lifetime.current = controller
    return () => controller.abort()
  }, [])

  async function submit({ send, reconcile, apply, refresh, rejected }) {
    if (active.current || !lifetime.current) return
    const { signal } = lifetime.current
    active.current = true
    setBusy(true)
    setMessage(null)
    try {
      try {
        const result = await send()
        if (!signal.aborted) setMessage({ text: apply(result) })
      } catch (error) {
        if (signal.aborted) return
        if (error.status >= 400 && error.status < 500) {
          rejected?.(error)
          const text = errors[error.code] ?? (error.status === 400
            ? 'Review the submitted values and try again.'
            : requestMessage(error))
          setMessage({ error: true, text })
        } else {
          let result
          try { result = await reconcile(signal) } catch { /* Keep the outcome uncertain. */ }
          if (signal.aborted) return
          if (result) setMessage({ text: apply(result) })
          else {
            setMessage({ error: true, text: 'The outcome could not be confirmed. Review the refreshed records before submitting another change.' })
          }
        }
      }
    } finally {
      active.current = false
      if (!signal.aborted) {
        refresh?.()
        setBusy(false)
      }
    }
  }

  return { busy, message, submit, clear: () => setMessage(null) }
}

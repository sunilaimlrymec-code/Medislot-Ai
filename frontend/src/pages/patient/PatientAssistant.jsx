import { createContext, useContext, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { Bot, Minus, Plus, Send, X } from 'lucide-react'
import { Alert, Badge, Button, Spinner } from '../../components/common/Primitives.jsx'
import { AssistantProposal, AssistantResults } from '../../components/assistant/AssistantCards.jsx'
import { requestMessage } from '../../services/api.js'
import { confirmAssistantProposal, sendAssistantMessage } from '../../services/assistant.js'
import { matchesConfirmedProposal, proposalHasExpired, validAssistantResponse } from '../../utils/assistantResponse.js'
import { visitDate, visitTime } from '../../utils/visitTime.js'

const AssistantContext = createContext(null)
const prompts = [
  ['Find Doctors', 'Find doctors by specialization'],
  ['Book Appointment', 'Help me book an appointment'],
  ['My Appointments', 'Show my appointments'],
  ['My Bills', 'Show my bills'],
]
const destinations = new Map([
  ['dashboard', '/patient/dashboard'], ['profile', '/patient/profile'],
  ['doctors', '/patient/doctors'], ['appointments', '/patient/appointments'],
  ['billing', '/patient/billing'], ['bills', '/patient/billing'],
  ['assistant', '/patient/assistant'],
])
const privateDetails = /\b[^\s@]+@[^\s@]+\.[^\s@]+\b|\b(?:password|passcode|bearer|jwt|api[ -]?key|access[ -]?token)\b/i

export function AssistantProvider({ children }) {
  const [draft, setDraft] = useState('')
  const [entries, setEntries] = useState([])
  const [busy, setBusy] = useState(null)
  const [error, setError] = useState('')
  const conversation = useRef(null)
  const finishedProposals = useRef(new Set())
  const active = useRef(null)
  useEffect(() => () => active.current?.abort(), [])

  function clearConversation() {
    if (busy === 'confirming') return
    active.current?.abort()
    active.current = null
    conversation.current = null
    setEntries([])
    setDraft('')
    setError('')
    setBusy(null)
  }

  function finishRequest(controller) {
    if (active.current !== controller) return
    active.current = null
    setBusy(null)
  }

  function showFailure(message) {
    setEntries(current => [...current, { from: 'Assistant', message }])
  }

  async function send(value, displayMessage) {
    const message = value.trim()
    if (active.current || !message || message.length > 1000) return
    if (privateDetails.test(message)) {
      setError('Remove email addresses and credentials before sending your message.')
      return
    }
    const command = message.toLowerCase().match(/^(?:please )?(?:open|go to|take me to|navigate to) (?:my |the )?([a-z]+)(?: page)?[.!?]*$/)
    const destination = command && destinations.get(command[1])
    if (destination) {
      setDraft('')
      setError('')
      setEntries(current => [...current, { from: 'You', message },
        { from: 'Assistant', message: 'Use this link to continue.', page: command[1] }])
      return
    }
    const controller = new AbortController()
    active.current = controller
    const id = conversation.current
    setBusy('sending')
    setError('')
    setDraft('')
    setEntries(current => [...current, { from: 'You', message: displayMessage ?? message }])
    try {
      const response = await sendAssistantMessage(message, id, controller.signal)
      if (controller.signal.aborted) return
      if (!validAssistantResponse(response, id)) {
        showFailure('The assistant returned an unexpected response. Please try a new conversation.')
        return
      }
      conversation.current = response.conversationId
      const outcome = finishedProposals.current.has(response.proposal?.proposalId) ? 'superseded' : null
      setEntries(current => [...current, { ...response, from: 'Assistant', outcome }])
    } catch (problem) {
      if (!controller.signal.aborted) {
        showFailure(problem.status === 404 && problem.code === 'CONVERSATION_NOT_FOUND' ? 'This conversation is unavailable. Start a new conversation.' :
          problem.status === 409 ? 'The assistant is busy with this conversation. Wait a moment and try again.' :
          problem.status === 400 ? 'The assistant could not accept this message. Check its length and remove any private information.' :
          requestMessage(problem))
      }
    } finally {
      finishRequest(controller)
    }
  }

  function updateProposal(id, outcome, appointment) {
    setEntries(current => current.map(entry => entry.proposal?.proposalId === id
      ? { ...entry, outcome, appointment } : entry))
  }

  function dismiss(proposal) {
    if (active.current || finishedProposals.current.has(proposal.proposalId)) return
    finishedProposals.current.add(proposal.proposalId)
    updateProposal(proposal.proposalId, 'dismissed')
  }

  async function confirm(proposal) {
    const id = proposal.proposalId
    if (active.current || finishedProposals.current.has(id)) return
    finishedProposals.current.add(id)
    if (proposalHasExpired(proposal)) {
      updateProposal(id, 'expired')
      return
    }
    const controller = new AbortController()
    active.current = controller
    setBusy('confirming')
    setError('')
    entries.forEach(entry => {
      if (entry.proposal && !entry.outcome) finishedProposals.current.add(entry.proposal.proposalId)
    })
    setEntries(current => current.map(entry => {
      if (entry.proposal?.proposalId === id) return { ...entry, outcome: 'sending' }
      if (!entry.proposal || entry.outcome) return entry
      return { ...entry, outcome: 'superseded' }
    }))
    try {
      const result = await confirmAssistantProposal(id, controller.signal)
      if (controller.signal.aborted) return
      if (matchesConfirmedProposal(proposal, result)) updateProposal(id, 'confirmed', result)
      else updateProposal(id, 'uncertain')
    } catch (problem) {
      if (controller.signal.aborted) return
      const outcome = [404, 409].includes(problem.status) ? 'conflict' :
        !problem.status || problem.status >= 500 ? 'uncertain' : 'unavailable'
      updateProposal(id, outcome)
    } finally {
      finishRequest(controller)
    }
  }

  return <AssistantContext.Provider value={{
    draft, setDraft, entries, busy, error, clearConversation, send, confirm, dismiss,
  }}>{children}</AssistantContext.Provider>
}

export function AssistantWidget() {
  const [open, setOpen] = useState(false)
  const launcher = useRef(null)

  function hide() {
    setOpen(false)
    requestAnimationFrame(() => launcher.current?.focus())
  }

  return <>
    <button ref={launcher} type="button" className="assistant-launcher" hidden={open}
      aria-label="Open MediSlot AI Assistant" title="MediSlot AI Assistant" aria-expanded={open}
      onClick={() => setOpen(true)}>
      <img src="/assistant-doctor.svg" width="56" height="56" alt="" />
    </button>
    {open && <PatientAssistant onHide={hide} />}
  </>
}

export function PatientAssistant({ onHide }) {
  const { draft, setDraft, entries, busy, error, clearConversation, send, confirm, dismiss } = useContext(AssistantContext)
  const compact = Boolean(onHide)
  const prefix = compact ? 'widget' : 'assistant'
  const transcript = useRef(null)
  const composer = useRef(null)
  useEffect(() => {
    if (compact) composer.current.focus({ preventScroll: true })
  }, [compact])
  useLayoutEffect(() => {
    const log = transcript.current
    const reply = log.lastElementChild
    log.scrollTop = log.scrollHeight
    if (reply && reply.getBoundingClientRect().top < log.getBoundingClientRect().top) {
      log.scrollTop += reply.getBoundingClientRect().top - log.getBoundingClientRect().top
    }
  }, [entries, busy, error])

  function startNew() {
    clearConversation()
    composer.current.focus()
  }

  const names = new Map(entries.flatMap(entry => entry.results?.doctors ?? []).map(doctor => [doctor.doctorId, doctor.fullName]))
  const doctorName = id => names.get(id)
  const latestDoctorList = entries.findLastIndex(entry => entry.results?.doctors?.every(doctor => doctor.reference))
  const latestSlotList = entries.findLastIndex(entry => entry.results?.slots || entry.results?.doctors)

  return <section className={compact ? 'assistant-widget' : 'assistant-page'} aria-labelledby={prefix + '-title'}
    onKeyDown={event => { if (event.key === 'Escape') onHide?.() }}>
    {compact ? <header className="widget-header">
      <div><h2 id="widget-title">MediSlot AI</h2><p>AI assistant, not a doctor</p></div>
      <button type="button" title="New conversation" aria-label="New conversation" disabled={busy === 'confirming'} onClick={startNew}><Plus /></button>
      <button type="button" title="Minimize" aria-label="Minimize" onClick={onHide}><Minus /></button>
      <button type="button" title="Close" aria-label="Close" onClick={onHide}><X /></button>
    </header> :
    <header className="assistant-header">
      <div><h1 id="assistant-title">MediSlot AI Assistant</h1>
        <p className="muted">Find doctors, manage appointments and check bills. For medical advice, contact a clinician.</p></div>
      <Button type="button" variant="secondary" onClick={startNew} disabled={busy === 'confirming'}>
        <Plus size={18} aria-hidden="true" /> New Conversation
      </Button>
    </header>}
    <div className="assistant-panel">
      <div className="assistant-transcript" role="log" aria-label="Conversation" aria-relevant="additions text" tabIndex={0} ref={transcript}>
        {!entries.length && <div className="assistant-welcome">
          <Bot size={28} aria-hidden="true" />
          <h2>How can I help?</h2>
          <p>I can share general healthcare information, find doctors, and help with appointments and bills.</p>
          <div className="patient-actions">
            {prompts.map(([label, prompt]) => <Button key={prompt} type="button" variant="secondary" disabled={Boolean(busy)}
              onClick={() => send(prompt)}>{label}</Button>)}
          </div>
        </div>}
        {entries.map((entry, index) => <article key={index} className={`assistant-turn ${entry.from === 'You' ? 'assistant-user' : ''}`}>
          <header><strong>{entry.from}</strong>
            {entry.status === 'NEEDS_CLARIFICATION' && <Badge>Clarification</Badge>}</header>
          <p className="assistant-message">{entry.message}</p>
          {entry.sources && <footer className="assistant-sources muted">
            <strong>{entry.sources.length === 1 ? 'Source' : 'Sources'}</strong>
            {entry.sources.map(source => <span key={source}>{source}</span>)}
          </footer>}
          {destinations.has(entry.page) &&
            <Button to={destinations.get(entry.page)} variant="secondary">Open {entry.page}</Button>}
          {entry.results && <AssistantResults results={entry.results} doctorName={doctorName} busy={Boolean(busy)}
            showDoctorReferences={index === latestDoctorList}
            onViewSlots={doctor => send(`Show available slots for doctor ${doctor.doctorId}`, `View slots for ${doctor.fullName}`)}
            onSelectSlot={index === latestSlotList ? slot => send(`Select slot ${slot.id}`,
              `Select ${visitDate(slot.startsAt)} · ${visitTime(slot.startsAt, slot.endsAt)}`) : undefined} />}
          {entry.proposal && <AssistantProposal entry={entry} doctorName={doctorName} busy={Boolean(busy)}
            onConfirm={confirm} onDismiss={dismiss} />}
        </article>)}
        {busy === 'sending' && <Spinner label="Waiting for the assistant…" />}
        {error && <Alert tone="error">{error}</Alert>}
      </div>
      <form className="assistant-composer" onSubmit={event => { event.preventDefault(); void send(draft) }}>
        <label htmlFor={prefix + '-message'}>Message</label>
        <textarea id={prefix + '-message'} ref={composer} rows={compact ? 1 : 2} maxLength={1000} placeholder="Ask about health, doctors, appointments or bills..."
          aria-describedby={prefix + '-privacy'} value={draft} onChange={event => setDraft(event.target.value)} />
        <div>
          <p id={prefix + '-privacy'} className="muted">Keep private information out of the chat.</p>
          <Button type="submit" disabled={Boolean(busy) || !draft.trim()}><Send size={16} aria-hidden="true" /> Send</Button>
        </div>
      </form>
    </div>
  </section>
}

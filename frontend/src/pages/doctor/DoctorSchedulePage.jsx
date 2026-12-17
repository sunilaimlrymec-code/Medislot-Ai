import { useCallback, useMemo, useState } from 'react'
import { ChevronLeft, ChevronRight } from 'lucide-react'
import { Alert, Badge, Button, Card, EmptyState, Input, Modal, Spinner } from '../../components/common/Primitives.jsx'
import { ReadState } from '../../components/common/ReadState.jsx'
import { useDoctorWorkspace } from '../../context/doctorWorkspace.js'
import { useRead } from '../../hooks/useRead.js'
import { useDoctorChange } from '../../hooks/useDoctorChange.js'
import { getSchedule, saveSchedule } from '../../services/doctorWorkspace.js'
import { matchesSchedule, scheduleFormValues, schedulePreview } from '../../utils/doctorSchedule.js'
import { dayInKolkata, todayInKolkata, visitDate, visitTime } from '../../utils/visitTime.js'

const zone = 'Asia/Kolkata'
const monthText = new Intl.DateTimeFormat('en-IN', { month: 'long', year: 'numeric', timeZone: 'UTC' })
const weekdays = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat']

function ScheduleList({ items, onEdit, onRetire, blocked }) {
  if (!items.length) return <EmptyState asHeading="h3" title="No schedule windows" />
  return <ul className="patient-list">{items.map((item) => (
    <li key={item.scheduleId}>
      <div><strong>{visitDate(item.startsAt)}</strong><p className="muted">{visitTime(item.startsAt, item.endsAt)} · {item.slotDurationMinutes} min slots</p></div>
      <div className="patient-actions"><Badge>{item.active ? 'Active' : 'Retired'}</Badge><Badge>Published</Badge></div>
      {item.active && <div className="patient-actions appointment-row-actions">
        <Button variant="secondary" disabled={blocked} onClick={() => onEdit(item)}>Edit schedule</Button>
        <Button variant="secondary" disabled={blocked} onClick={() => onRetire(item)}>Retire schedule</Button>
      </div>}
    </li>
  ))}</ul>
}

function ScheduleCalendar({ items, onEdit, onRetire, blocked, today, selected, setSelected }) {
  const month = selected.slice(0, 7)
  const byDate = useMemo(() => {
    const groups = new Map()
    for (const item of items) {
      const date = dayInKolkata(item.startsAt)
      groups.set(date, [...(groups.get(date) ?? []), item])
    }
    return groups
  }, [items])
  const first = new Date(month + '-01T00:00:00Z')
  const end = new Date(first)
  end.setUTCMonth(end.getUTCMonth() + 1, 0)
  const days = end.getUTCDate()

  function move(offset) {
    const date = new Date(first)
    date.setUTCMonth(first.getUTCMonth() + offset)
    const next = date.toISOString().slice(0, 7)
    setSelected(next + '-01')
  }

  return <div className="patient-content">
    <div className="patient-section-heading">
      <h3 aria-live="polite">{monthText.format(first)}</h3>
      <div className="patient-actions">
        <Button variant="icon" aria-label="Previous month" disabled={month === '1001-01'} onClick={() => move(-1)}><ChevronLeft size={18} aria-hidden="true" /></Button>
        <Button variant="secondary" onClick={() => setSelected(today)}>Current month</Button>
        <Button variant="icon" aria-label="Next month" disabled={month === '9998-12'} onClick={() => move(1)}><ChevronRight size={18} aria-hidden="true" /></Button>
      </div>
    </div>
    <div className="doctor-calendar" aria-label="Calendar in IST">
      {weekdays.map((day) => <span key={day} className="calendar-weekday">{day}</span>)}
      {Array.from({ length: first.getUTCDay() }, (_, i) => <span key={i} aria-hidden="true" />)}
      {Array.from({ length: days }, (_, i) => {
        const date = month + '-' + String(i + 1).padStart(2, '0')
        const count = byDate.get(date)?.length ?? 0
        return <button key={date} type="button" className="calendar-day" aria-pressed={selected === date}
          aria-current={date === today ? 'date' : undefined} aria-label={`${date} IST, ${count} schedule windows`}
          onClick={() => setSelected(date)}>{i + 1}{Boolean(count) && <span className="calendar-dot" aria-hidden="true" />}</button>
      })}
    </div>
    <h3>Schedules for {selected} (IST)</h3>
    <ScheduleList items={byDate.get(selected) ?? []} onEdit={onEdit} onRetire={onRetire} blocked={blocked} />
  </div>
}

function ScheduleForm({ original, schedules, onReview, onClose }) {
  const [values, setValues] = useState(() => scheduleFormValues(original))
  const [submitted, setSubmitted] = useState(false)
  const preview = schedulePreview(values, schedules, original)
  const fields = [
    { name: 'date', label: 'Schedule date (IST)', type: 'date', min: original ? '1001-01-01' : todayInKolkata(), max: '9998-12-31' },
    { name: 'startTime', label: 'Start time (IST)', type: 'time' },
    { name: 'endTime', label: 'End time (IST)', type: 'time' },
    { name: 'slotDurationMinutes', label: 'Slot duration (minutes)', type: 'number', min: 5, max: 240, step: 1 },
  ]
  const touched = Object.values(values).every(Boolean)

  return <form className="appointment-dialog-content" noValidate onSubmit={(event) => {
    event.preventDefault()
    setSubmitted(true)
    if (!preview.error) onReview({ ...values, slotDurationMinutes: Number(values.slotDurationMinutes), timeZone: zone }, preview.slots)
  }}>
    {original && <p>Current schedule: {visitDate(original.startsAt)} · {visitTime(original.startsAt, original.endsAt)}</p>}
    <div className="doctor-form-grid">{fields.map(({ name, ...field }) => (
      <Input key={name} {...field} required value={values[name]} onChange={(event) => setValues({ ...values, [name]: event.target.value })} />
    ))}</div>
    {preview.error && (touched || submitted) && <Alert tone="error">{preview.error}</Alert>}
    {preview.slots && <SlotPreview slots={preview.slots} />}
    <div className="patient-actions"><Button variant="secondary" onClick={onClose}>Back</Button><Button type="submit">Review schedule</Button></div>
  </form>
}

function SlotPreview({ slots }) {
  return <div>
    <strong>{slots.length} proposed slots</strong>
    <ul className="doctor-slot-preview">{slots.map((slot) => <li key={slot}>{slot}</li>)}</ul>
  </div>
}

function ScheduleManagement({ doctorId }) {
  const { pending, setPending } = useDoctorWorkspace()
  const load = useCallback((signal) => getSchedule(doctorId, signal), [doctorId])
  const schedules = useRead(load)
  const [view, setView] = useState('calendar')
  const [today] = useState(todayInKolkata)
  const [selected, setSelected] = useState(today)
  const [operation, setOperation] = useState(null)
  const change = useDoctorChange()
  const items = schedules.data ?? []

  function open(next) {
    change.clear()
    setOperation(next)
  }

  function confirm() {
    if (!operation) return
    const { kind, original, values } = operation
    void change.submit({
      send: () => saveSchedule(doctorId, operation),
      reconcile: async (signal) => {
        if (kind === 'retry') {
          await getSchedule(doctorId, signal)
          return null
        }
        const latest = await getSchedule(doctorId, signal)
        const matched = latest.find((item) => kind === 'retire'
          ? item.scheduleId === original.scheduleId && !item.active
          : (original ? item.scheduleId === original.scheduleId : !items.some((previous) => previous.scheduleId === item.scheduleId))
            && matchesSchedule(item, values))
        if (!matched && !signal.aborted) setPending({ uncertain: true })
        return matched ? { schedule: matched, publicationStatus: 'PUBLISHED' } : null
      },
      apply: (reply) => {
        if (reply.publicationStatus === 'PENDING') {
          setPending({ commandId: reply.commandId })
          setOperation(null)
          return 'Publication is pending. The last published schedule remains in effect.'
        }
        if (reply.publicationStatus !== 'PUBLISHED' || !reply.schedule) throw Error('Unexpected publication response')
        setPending(null)
        setOperation(null)
        return reply.schedule.active ? 'Schedule published.' : 'Schedule retired and synchronized.'
      },
      rejected: (error) => {
        if (error.code === 'PUBLICATION_PENDING' || error.code === 'PUBLICATION_COMMAND_CHANGED') setPending({ uncertain: true })
        if (kind === 'retry' && (error.status === 404 || error.code === 'SLOT_CONFLICT')) setPending(null)
        setOperation(null)
      },
      refresh: schedules.retry,
    })
  }

  const editing = operation?.kind === 'create' || operation?.kind === 'edit'
  const blocked = Boolean(pending) || change.busy
  const handlers = {
    blocked,
    onEdit: (original) => open({ kind: 'edit', original }),
    onRetire: (original) => open({ kind: 'retire', original }),
  }

  return <>
    <Card as="section" className="patient-panel">
      <div className="patient-section-heading">
        <h2>Availability (IST)</h2>
        <div className="patient-actions">
          <Button onClick={() => open({ kind: 'create' })} disabled={blocked || !schedules.data}>Create schedule</Button>
          <Button variant="secondary" onClick={() => open({ kind: 'retry', commandId: pending?.commandId })}
            disabled={change.busy}>Retry pending publication</Button>
        </div>
      </div>
      {pending && <Alert>{pending.uncertain
        ? 'Check the last published windows. A publication may still need attention.'
        : 'Publication pending. The list shows the last published windows.'}</Alert>}
      {change.message && <Alert tone={change.message.error ? 'error' : 'info'}>{change.message.text}</Alert>}
      <div className="patient-actions" aria-label="Schedule view">
        <Button variant={view === 'calendar' ? 'primary' : 'secondary'} aria-pressed={view === 'calendar'} onClick={() => setView('calendar')}>Calendar</Button>
        <Button variant={view === 'list' ? 'primary' : 'secondary'} aria-pressed={view === 'list'} onClick={() => setView('list')}>Schedule list</Button>
      </div>
      <ReadState result={schedules} label="schedule">{(data) =>
        view === 'calendar' ? <ScheduleCalendar items={data} {...handlers} today={today} selected={selected} setSelected={setSelected} /> :
          <ScheduleList items={data} {...handlers} />}</ReadState>
    </Card>
    <Modal open={Boolean(operation)} busy={change.busy} onClose={() => setOperation(null)} title={
      operation?.kind === 'retry' ? 'Retry pending publication' : operation?.kind === 'retire' ? 'Retire schedule' :
        operation?.kind === 'edit' ? 'Edit schedule' : 'Create schedule'
    }>
      {editing && !operation.values ? (
        <ScheduleForm original={operation.original} schedules={items} onClose={() => setOperation(null)}
          onReview={(values, slots) => setOperation({ ...operation, values, slots })} />
      ) : operation && (
        <div className="appointment-dialog-content">
          {operation.original && <p>Current window: {visitDate(operation.original.startsAt)} · {visitTime(operation.original.startsAt, operation.original.endsAt)}</p>}
          {operation.kind === 'retry' && <p>Retry the existing publication for your schedule.</p>}
          {operation.kind === 'retire' && <p>Retiring removes availability for this window. Existing bookings can block retirement.</p>}
          {operation.values && <>
            <p>Proposed window: {operation.values.date} · {operation.values.startTime}–{operation.values.endTime} IST</p>
            <SlotPreview slots={operation.slots} />
          </>}
          {change.busy && <Spinner label="Checking schedule publication…" />}
          {change.message?.error && <Alert tone="error">{change.message.text}</Alert>}
          <div className="patient-actions">
            <Button variant="secondary" onClick={() => setOperation(null)} disabled={change.busy}>Back</Button>
            <Button onClick={confirm} disabled={change.busy || Boolean(change.message)}>Confirm {operation.kind === 'retry' ? 'retry' : operation.kind === 'retire' ? 'retirement' : 'schedule'}</Button>
          </div>
        </div>
      )}
    </Modal>
  </>
}

export function DoctorSchedulePage() {
  const { profile } = useDoctorWorkspace()
  return <div className="patient-content">
    <h1>Manage schedule</h1>
    {profile.error?.status === 404 ? <EmptyState asHeading="h2" title="Professional profile required"
      action={<Button to="/doctor/profile">Set up profile</Button>} /> :
      <ReadState result={profile} label="professional profile">{(doctor) =>
        <ScheduleManagement doctorId={doctor.doctorId} />}</ReadState>}
  </div>
}

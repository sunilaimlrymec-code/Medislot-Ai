import { useCallback, useState } from 'react'
import { CalendarDays } from 'lucide-react'
import { Badge, Button, EmptyState, Input } from '../common/Primitives.jsx'
import { Pagination } from '../common/Pagination.jsx'
import { ReadState } from '../common/ReadState.jsx'
import { useRead } from '../../hooks/useRead.js'
import { listSlots } from '../../services/appointments.js'
import { kolkataDayRange, todayInKolkata, visitTime } from '../../utils/visitTime.js'

export function SlotPicker({ doctorId, exclude, initialDate, revision, onSelect, selection, disabled }) {
  const today = todayInKolkata()
  const [date, setDate] = useState(initialDate >= today ? initialDate : today)
  const [page, setPage] = useState(0)
  const load = useCallback((signal) => listSlots(doctorId, kolkataDayRange(date), page, signal), [doctorId, date, page])
  const validDate = date >= today && Boolean(kolkataDayRange(date))
  const result = useRead(validDate ? load : null, revision)

  return (
    <>
      <div className="slot-date">
        <Input type="date" label="Date (IST)" min={today} max="9999-12-31" value={date}
          disabled={disabled} error={date && !validDate ? 'Choose today or a future date.' : undefined}
          onChange={(event) => {
            setDate(event.target.value)
            setPage(0)
            if (exclude) onSelect(null)
          }} />
      </div>
      {!date && <p className="muted">Choose a date to see available slots.</p>}
      <ReadState result={result} label="available slots">
        {(data) => {
          const slots = data.items.filter((slot) => slot.id !== exclude && slot.doctorId === doctorId)
          return (
            <>
              {slots.length ? (
                <ul className="patient-list">
                  {slots.map((slot) => (
                    <li key={slot.id}>
                      <strong>{visitTime(slot.startsAt, slot.endsAt)}</strong>
                      <Badge>Available</Badge>
                      <Button variant="secondary" disabled={disabled} onClick={() => onSelect(slot)}
                        aria-pressed={exclude ? selection?.id === slot.id : undefined}>
                        {selection?.id === slot.id ? 'Selected' : 'Select slot'}
                      </Button>
                    </li>
                  ))}
                </ul>
              ) : <EmptyState asHeading="h3" icon={CalendarDays} title="No available slots">Choose another date or page to check availability.</EmptyState>}
              <Pagination result={data} onPage={setPage} label="Slot pages" />
            </>
          )
        }}
      </ReadState>
    </>
  )
}

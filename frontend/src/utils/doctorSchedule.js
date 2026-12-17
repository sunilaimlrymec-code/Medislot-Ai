import { dayInKolkata, kolkataDayRange, todayInKolkata } from './visitTime.js'

export function clockMinutes(value) {
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(value)) return NaN
  const [hour, minute] = value.split(':').map(Number)
  return hour * 60 + minute
}

const clock = (minutes) =>
  `${String(Math.floor(minutes / 60)).padStart(2, '0')}:${String(minutes % 60).padStart(2, '0')}`

export function schedulePreview(values, schedules, original) {
  const start = clockMinutes(values.startTime)
  const end = clockMinutes(values.endTime)
  const duration = Number(values.slotDurationMinutes)
  const day = kolkataDayRange(values.date)
  if (!day || values.date < '1001-01-01' || values.date > '9998-12-31' ||
      (!original && values.date < todayInKolkata())) return { error: 'Choose a supported schedule date.' }
  if (!Number.isFinite(start) || !Number.isFinite(end) || end <= start) return { error: 'Enter a start time before the end time.' }
  if (!Number.isInteger(duration) || duration < 5 || duration > 240) return { error: 'Slot duration must be a whole number from 5 to 240 minutes.' }
  if (start % duration || end % duration || end - start < duration) return { error: 'Align both times to complete slots from midnight.' }

  const begins = Date.parse(day.from) + start * 60000
  const finishes = Date.parse(day.from) + end * 60000
  if (schedules.some((item) => item.active && item.scheduleId !== original?.scheduleId &&
      Date.parse(item.startsAt) < finishes && Date.parse(item.endsAt) > begins)) {
    return { error: 'This window overlaps an active schedule.' }
  }
  return { slots: Array.from({ length: (end - start) / duration }, (_, index) => {
    const time = start + index * duration
    return `${clock(time)}–${clock(time + duration)} IST`
  }) }
}

const localClock = new Intl.DateTimeFormat('en-GB', {
  timeZone: 'Asia/Kolkata', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
})

export function scheduleFormValues(schedule) {
  if (!schedule) return { date: '', startTime: '', endTime: '', slotDurationMinutes: '' }
  return {
    date: dayInKolkata(schedule.startsAt),
    startTime: localClock.format(new Date(schedule.startsAt)),
    endTime: localClock.format(new Date(schedule.endsAt)),
    slotDurationMinutes: String(schedule.slotDurationMinutes),
  }
}

export function matchesSchedule(item, values) {
  const range = kolkataDayRange(values.date)
  return item.active && item.slotDurationMinutes === values.slotDurationMinutes &&
    Date.parse(item.startsAt) === Date.parse(range.from) + clockMinutes(values.startTime) * 60000 &&
    Date.parse(item.endsAt) === Date.parse(range.from) + clockMinutes(values.endTime) * 60000
}

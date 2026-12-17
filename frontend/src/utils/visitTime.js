const zone = 'Asia/Kolkata'
const day = new Intl.DateTimeFormat('en-IN', {
  timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit',
})
const displayDay = new Intl.DateTimeFormat('en-IN', {
  timeZone: zone, day: 'numeric', month: 'short', year: 'numeric',
})
const clock = new Intl.DateTimeFormat('en-GB', {
  timeZone: zone, hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
})

export function todayInKolkata() {
  return dayInKolkata(new Date())
}

export function dayInKolkata(instant) {
  const parts = Object.fromEntries(day.formatToParts(new Date(instant)).map(({ type, value }) => [type, value]))
  return `${parts.year}-${parts.month}-${parts.day}`
}

export function kolkataDayRange(date) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date) || date < '1000-01-02' || date > '9999-12-31') return null
  const midnight = Date.parse(date + 'T00:00:00Z')
  if (!Number.isFinite(midnight) || new Date(midnight).toISOString().slice(0, 10) !== date) return null
  // Asia/Kolkata uses UTC+05:30 for the present and future booking dates.
  const start = midnight - (5 * 60 + 30) * 60_000
  return { from: new Date(start).toISOString(), to: new Date(start + 86_400_000).toISOString() }
}

export function visitDate(instant) {
  return displayDay.format(new Date(instant))
}

export function visitClock(instant) {
  return clock.format(new Date(instant))
}

export function visitTime(startsAt, endsAt) {
  const start = new Date(startsAt)
  const end = new Date(endsAt)
  const endTime = displayDay.format(start) === displayDay.format(end)
    ? clock.format(end) : `${displayDay.format(end)}, ${clock.format(end)}`
  return `${clock.format(start)}–${endTime} IST`
}

export function consultationFee(value, currency) {
  return `${currency} ${value}`
}

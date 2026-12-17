import { ChevronLeft, ChevronRight } from 'lucide-react'
import { Button } from './Primitives.jsx'

export function Pagination({ result, onPage, label }) {
  const { page, size, totalElements } = result
  const last = Math.min(10_000, Math.max(0, Math.ceil(totalElements / size) - 1))
  if (!last && !page) return null
  return (
    <nav className="patient-pagination" aria-label={label}>
      <Button variant="secondary" disabled={page <= 0} onClick={() => onPage(page - 1)}>
        <ChevronLeft size={16} aria-hidden="true" /> Previous
      </Button>
      <span aria-live="polite">Page {page + 1} of {last + 1}</span>
      <Button variant="secondary" disabled={page >= last} onClick={() => onPage(page + 1)}>
        Next <ChevronRight size={16} aria-hidden="true" />
      </Button>
    </nav>
  )
}

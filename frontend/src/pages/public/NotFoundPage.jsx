import { MapPinOff } from 'lucide-react'
import { Button, EmptyState } from '../../components/common/Primitives.jsx'

export function NotFoundPage() {
  return (
    <div className="shell narrow-page">
      <EmptyState title="Page not found" icon={MapPinOff} action={<Button to="/">Back to home</Button>}>
        Check the address or return to the MediSlot AI homepage.
      </EmptyState>
    </div>
  )
}

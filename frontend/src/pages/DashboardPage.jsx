import { Card } from '../components/common/Primitives.jsx'

export function DashboardPage({ title }) {
  return (
    <Card className="dashboard-welcome">
      <h1>{title}</h1>
      <p>Welcome to MediSlot AI.</p>
    </Card>
  )
}

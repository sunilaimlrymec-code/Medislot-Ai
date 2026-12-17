import { ArrowDown, ArrowRight, CalendarDays, Check, ClipboardCheck, Search, Sparkles, Stethoscope } from 'lucide-react'
import { Badge, Button, Card } from '../../components/common/Primitives.jsx'

const features = [
  {
    id: 'doctor-discovery', icon: Stethoscope, title: 'Find a doctor',
    description: 'Browse by specialty and review doctor profiles before choosing an available time.',
  },
  {
    id: 'appointment-booking', icon: CalendarDays, title: 'Book on your schedule',
    description: 'Choose an available slot, then manage changes and cancellations from your appointments.',
  },
  {
    id: 'assistant', icon: Sparkles, title: 'Ask the AI assistant',
    description: 'Get help finding doctors and proposing appointment changes. You review and confirm each action.',
  },
]

function SchedulingIllustration() {
  const steps = [
    { icon: Search, title: 'Find a doctor', detail: 'Explore by specialty' },
    { icon: CalendarDays, title: 'Choose a time', detail: 'Browse available slots' },
    { icon: ClipboardCheck, title: 'Review and confirm', detail: 'Check the appointment details' },
  ]

  return (
    <div className="workflow-art">
      <div className="workflow-heading" id="how-it-works" tabIndex={-1}>
        <span className="workflow-icon"><CalendarDays size={23} aria-hidden="true" /></span>
        <h2>How booking works</h2>
      </div>
      <ol className="workflow-list">
        {steps.map(({ icon: Icon, title, detail }) => (
          <li key={title}>
            <span className="step-icon"><Icon size={21} aria-hidden="true" /></span>
            <div><strong>{title}</strong><span>{detail}</span></div>
          </li>
        ))}
      </ol>
    </div>
  )
}

export function LandingPage() {
  return (
    <>
      <section className="hero">
        <div className="shell hero-grid">
          <div className="hero-copy">
            <Badge><span className="badge-dot" /> Healthcare scheduling</Badge>
            <h1>Find a doctor.<br /><span>Book with clarity.</span></h1>
            <p>Discover doctors by specialty, choose a time that works for you, and manage appointments in one place.</p>
            <div className="hero-actions">
              <Button to="/register">Get started <ArrowRight size={18} aria-hidden="true" /></Button>
              <Button to="/#features" variant="secondary">Explore features <ArrowDown size={17} aria-hidden="true" /></Button>
            </div>
          </div>
          <SchedulingIllustration />
        </div>
      </section>
      <section className="shell features" id="features" tabIndex={-1} aria-labelledby="features-heading">
        <div className="section-heading">
          <h2 id="features-heading">From discovery to confirmation</h2>
          <p>Find the right appointment and manage it in MediSlot AI.</p>
        </div>
        <div className="feature-grid">
          {features.map(({ id, icon: Icon, title, description }) => (
            <Card as="article" className="feature-card" key={id} id={id} tabIndex={-1}>
              <span className="feature-icon"><Icon size={24} aria-hidden="true" /></span>
              <h3>{title}</h3>
              <p>{description}</p>
            </Card>
          ))}
        </div>
        <div className="confirmation-note">
          <Check size={18} aria-hidden="true" />
          <p>AI-assisted bookings, rescheduling, and cancellations require your explicit confirmation.</p>
        </div>
      </section>
    </>
  )
}

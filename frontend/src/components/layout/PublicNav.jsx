import { Menu, X } from 'lucide-react'
import { useState } from 'react'
import { Link, useLocation } from 'react-router'
import { Button } from '../common/Primitives.jsx'
import { ThemeToggle } from '../common/ThemeToggle.jsx'
import { Brand } from './Brand.jsx'
import { useAuth } from '../../hooks/useAuth.js'
import { dashboardPaths } from '../../utils/session.js'

const links = [
  { to: '/#how-it-works', label: 'How it works' },
  { to: '/#features', label: 'Features' },
  { to: '/#assistant', label: 'AI assistant' },
]

export function PublicNav() {
  const location = useLocation()
  return <Navigation key={location.key} />
}

function Navigation() {
  const [open, setOpen] = useState(false)
  const { role } = useAuth()
  return (
    <header className="site-header">
      <div className="shell header-row">
        <Brand />
        <nav className="desktop-nav" aria-label="Main navigation">
          {links.map(({ to, label }) => <Link key={to} to={to}>{label}</Link>)}
        </nav>
        <div className="header-actions">
          <ThemeToggle />
          <div className="desktop-nav">
            {role ? <Button to={dashboardPaths[role]}>Dashboard</Button> : <>
              <Button to="/login" variant="quiet">Log in</Button>
              <Button to="/register">Get started</Button>
            </>}
          </div>
          <Button variant="icon" className="mobile-trigger" onClick={() => setOpen(!open)}
            aria-label={open ? 'Close navigation' : 'Open navigation'} aria-controls="mobile-navigation" aria-expanded={open}>
            {open ? <X size={20} aria-hidden="true" /> : <Menu size={20} aria-hidden="true" />}
          </Button>
        </div>
      </div>
      <nav className="shell mobile-nav" aria-label="Mobile navigation" id="mobile-navigation" hidden={!open}>
        {links.map(({ to, label }) => <Link key={to} to={to}>{label}</Link>)}
        {role ? <Link to={dashboardPaths[role]}>Dashboard</Link> : <>
          <Link to="/login">Log in</Link>
          <Link to="/register">Get started</Link>
        </>}
      </nav>
    </header>
  )
}

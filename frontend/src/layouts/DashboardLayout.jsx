import { AssistantWidget } from '../pages/patient/PatientAssistant.jsx'
import { useState } from 'react'
import { Menu } from 'lucide-react'
import { NavLink, Outlet, useLocation, useNavigate } from 'react-router'
import { Button, Modal } from '../components/common/Primitives.jsx'
import { ThemeToggle } from '../components/common/ThemeToggle.jsx'
import { Brand } from '../components/layout/Brand.jsx'
import { useAuth } from '../hooks/useAuth.js'

function RoleNavigation({ items, onNavigate }) {
  return (
    <nav className="role-nav" aria-label="Dashboard navigation">
      {items.map(({ to, label, nested, pending }) => (
        <NavLink key={to} to={to} end={!nested} onClick={onNavigate}>
          {label}{pending && <span className="nav-pending">Pending</span>}
        </NavLink>
      ))}
    </nav>
  )
}

export function DashboardLayout({ title, items }) {
  const { key } = useLocation()
  return <Dashboard key={key} title={title} items={items} />
}

function Dashboard({ title, items }) {
  const { pathname } = useLocation()
  const [menuOpen, setMenuOpen] = useState(false)
  const { logout, role } = useAuth()
  const navigate = useNavigate()
  return (
    <div className="dashboard">
      <a className="skip-link" href="#dashboard-content">Skip to content</a>
      <aside className="dashboard-sidebar"><Brand /><RoleNavigation items={items} /></aside>
      <div className="dashboard-body">
        <header className="dashboard-header">
          <Button variant="icon" className="mobile-trigger" onClick={() => setMenuOpen(true)} aria-label="Open dashboard navigation"><Menu /></Button>
          <strong>{title}</strong>
          <ThemeToggle />
          <Button variant="secondary" onClick={() => {
            logout()
            navigate('/login', { replace: true })
          }}>Log out</Button>
        </header>
        <main id="dashboard-content" tabIndex={-1}><Outlet /></main>
      </div>
      {role === 'PATIENT' && !/^\/patient\/assistant\/*$/i.test(pathname) && <AssistantWidget />}
      <Modal title={title} open={menuOpen} onClose={() => setMenuOpen(false)}>
        <RoleNavigation items={items} onNavigate={() => setMenuOpen(false)} />
      </Modal>
    </div>
  )
}

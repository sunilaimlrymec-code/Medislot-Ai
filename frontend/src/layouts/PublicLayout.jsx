import { Outlet } from 'react-router'
import { Brand } from '../components/layout/Brand.jsx'
import { PublicNav } from '../components/layout/PublicNav.jsx'

export function PublicLayout() {
  return (
    <div className="site">
      <a className="skip-link" href="#main-content">Skip to content</a>
      <PublicNav />
      <main id="main-content" tabIndex={-1}><Outlet /></main>
      <footer className="site-footer">
        <div className="shell footer-row">
          <Brand />
          <p>Doctor discovery and appointment scheduling</p>
          <span>© MediSlot AI</span>
        </div>
      </footer>
    </div>
  )
}

import { useEffect, useRef } from 'react'
import { Navigate, Outlet, Route, Routes, useLocation } from 'react-router'
import { DashboardLayout } from '../layouts/DashboardLayout.jsx'
import { PublicLayout } from '../layouts/PublicLayout.jsx'
import { LandingPage } from '../pages/public/LandingPage.jsx'
import { AccountPage } from '../pages/public/AccountPage.jsx'
import { NotFoundPage } from '../pages/public/NotFoundPage.jsx'
import { useAuth } from '../hooks/useAuth.js'
import { dashboardPaths } from '../utils/session.js'
import { roleNavigation } from './roleNavigation.js'
import { DoctorDetails, FindDoctors } from '../pages/patient/DoctorPages.jsx'
import { PatientAppointments, PatientDashboard, PatientProfile } from '../pages/patient/PatientPages.jsx'
import { AssistantProvider, PatientAssistant } from '../pages/patient/PatientAssistant.jsx'
import { AppointmentActionProvider } from '../components/appointments/AppointmentActionProvider.jsx'
import { DoctorWorkspaceProvider } from '../context/DoctorWorkspaceProvider.jsx'
import { DoctorDashboard } from '../pages/doctor/DoctorDashboard.jsx'
import { DoctorProfilePage } from '../pages/doctor/DoctorProfilePage.jsx'
import { DoctorSchedulePage } from '../pages/doctor/DoctorSchedulePage.jsx'
import { DoctorAppointments } from '../pages/doctor/DoctorAppointments.jsx'
import { AdminAppointments, AdminBilling, AdminDashboard } from '../pages/admin/AdminPages.jsx'
import { DoctorAccounts } from '../pages/admin/DoctorAccounts.jsx'
import { PatientManagement } from '../pages/admin/PatientManagement.jsx'
import { PatientBilling, PatientBillDetails } from '../pages/patient/PatientBilling.jsx'
import { PatientPaymentProvider } from '../components/billing/PatientPaymentProvider.jsx'

function RoutePosition() {
  const { key, hash } = useLocation()
  const previousKey = useRef(key)

  useEffect(() => {
    if (previousKey.current === key && !hash) return
    previousKey.current = key
    const target = hash ? document.getElementById(hash.slice(1)) :
      document.querySelector('#main-content, #dashboard-content')
    target?.focus({ preventScroll: true })
    if (hash) target?.scrollIntoView()
    else window.scrollTo(0, 0)
  }, [key, hash])

  return null
}

function GuestOnly() {
  const { role } = useAuth()
  return role ? <Navigate to={dashboardPaths[role]} replace /> : <Outlet />
}

function RequireRole({ required }) {
  const { role } = useAuth()
  if (!role) return <Navigate to="/login" replace />
  if (role !== required) return <Navigate to={dashboardPaths[role]} replace />
  return <Outlet />
}

function SiteRoutes() {
  return (
    <>
      <RoutePosition />
      <Routes>
        <Route element={<PublicLayout />}>
          <Route index element={<LandingPage />} />
          <Route element={<GuestOnly />}>
            <Route path="login" element={<AccountPage key="login" />} />
            <Route path="register" element={<AccountPage key="register" register />} />
          </Route>
          <Route path="*" element={<NotFoundPage />} />
        </Route>
        {Object.entries(roleNavigation).map(([role, layout]) => (
          <Route key={role} path={role.toLowerCase()} element={<RequireRole required={role} />}>
            <Route element={<DashboardLayout {...layout} />}>
              <Route index element={<Navigate to="dashboard" replace />} />
              <Route path="dashboard" element={role === 'PATIENT' ? <PatientDashboard /> :
                role === 'DOCTOR' ? <DoctorDashboard /> : <AdminDashboard />} />
              {role === 'ADMIN' && <>
                <Route path="patients" element={<PatientManagement />} />
                <Route path="doctor-accounts" element={<DoctorAccounts />} />
                <Route path="doctors" element={<FindDoctors admin />} />
                <Route path="doctors/:doctorId" element={<DoctorDetails admin />} />
                <Route path="appointments" element={<AdminAppointments />} />
                <Route path="billing" element={<AdminBilling />} />
              </>}
              {role === 'DOCTOR' && <>
                <Route path="profile" element={<DoctorProfilePage />} />
                <Route path="schedule" element={<DoctorSchedulePage />} />
                <Route path="appointments" element={<DoctorAppointments />} />
              </>}
              {role === 'PATIENT' && <>
                <Route path="profile" element={<PatientProfile />} />
                <Route path="doctors" element={<FindDoctors />} />
                <Route path="doctors/:doctorId" element={<DoctorDetails />} />
                <Route path="appointments" element={<PatientAppointments />} />
                <Route path="billing" element={<PatientBilling />} />
                <Route path="billing/:billId" element={<PatientBillDetails />} />
                <Route path="assistant" element={<PatientAssistant />} />
              </>}
              <Route path="*" element={<Navigate to={dashboardPaths[role]} replace />} />
            </Route>
          </Route>
        ))}
      </Routes>
    </>
  )
}

export function AppRoutes() {
  const { role, user } = useAuth()
  if (role === 'PATIENT') return <AppointmentActionProvider>
    <PatientPaymentProvider>
      <AssistantProvider key={user.userId}><SiteRoutes /></AssistantProvider>
    </PatientPaymentProvider>
  </AppointmentActionProvider>
  if (role === 'DOCTOR') return <DoctorWorkspaceProvider><SiteRoutes /></DoctorWorkspaceProvider>
  if (role === 'ADMIN') return <AppointmentActionProvider appointmentsPath="/admin/appointments"><SiteRoutes /></AppointmentActionProvider>
  return <SiteRoutes />
}

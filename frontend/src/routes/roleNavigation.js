import { dashboardPaths } from '../utils/session.js'

export const roleNavigation = Object.fromEntries(
  Object.entries({ PATIENT: 'Patient', DOCTOR: 'Doctor', ADMIN: 'Admin' })
    .map(([role, label]) => [role, {
      title: `${label} dashboard`,
      items: [
        { to: dashboardPaths[role], label: 'Overview' },
        ...(role === 'PATIENT' ? [
          { to: '/patient/profile', label: 'My profile' },
          { to: '/patient/doctors', label: 'Find doctors', nested: true },
          { to: '/patient/appointments', label: 'My appointments' },
          { to: '/patient/billing', label: 'Billing', nested: true },
          { to: '/patient/assistant', label: 'MediSlot AI Assistant' },
        ] : []),
        ...(role === 'DOCTOR' ? [
          { to: '/doctor/profile', label: 'Manage profile' },
          { to: '/doctor/schedule', label: 'Manage schedule' },
          { to: '/doctor/appointments', label: 'My appointments' },
        ] : []),
        ...(role === 'ADMIN' ? [
          { to: '/admin/patients', label: 'Patient Management' },
          { to: '/admin/doctor-accounts', label: 'Create Doctor login' },
          { to: '/admin/doctors', label: 'Doctor directory', nested: true },
          { to: '/admin/appointments', label: 'Appointments' },
          { to: '/admin/billing', label: 'Billing' },
        ] : []),
      ],
    }]),
)

import { useState } from 'react'
import { DoctorWorkspace } from './doctorWorkspace.js'
import { useRead } from '../hooks/useRead.js'
import { getOwnDoctor } from '../services/doctorWorkspace.js'

export function DoctorWorkspaceProvider({ children }) {
  const profile = useRead(getOwnDoctor)
  const [pending, setPending] = useState(null)
  return <DoctorWorkspace.Provider value={{ profile, pending, setPending }}>{children}</DoctorWorkspace.Provider>
}

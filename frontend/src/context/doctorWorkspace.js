import { createContext, useContext } from 'react'

export const DoctorWorkspace = createContext(null)

export function useDoctorWorkspace() {
  return useContext(DoctorWorkspace)
}

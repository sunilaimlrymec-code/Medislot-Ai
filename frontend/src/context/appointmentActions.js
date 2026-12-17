import { createContext, useContext } from 'react'

export const AppointmentActions = createContext(null)

export function useAppointmentActions() {
  return useContext(AppointmentActions)
}

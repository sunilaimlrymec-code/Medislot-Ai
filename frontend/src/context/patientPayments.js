import { createContext, useContext } from 'react'

export const PatientPayments = createContext(null)

export function usePatientPayments() {
  return useContext(PatientPayments)
}

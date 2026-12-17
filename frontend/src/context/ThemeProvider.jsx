import { useEffect, useLayoutEffect, useState } from 'react'
import { ThemeContext } from './theme.js'

const storageKey = 'medislot-theme'
const systemQuery = '(prefers-color-scheme: dark)'

function savedPreference() {
  try {
    const value = localStorage.getItem(storageKey)
    return value === 'light' || value === 'dark' ? value : null
  } catch {
    return null
  }
}

export function ThemeProvider({ children }) {
  const [preference, setPreference] = useState(savedPreference)
  const [systemDark, setSystemDark] = useState(() => window.matchMedia(systemQuery).matches)
  const theme = preference ?? (systemDark ? 'dark' : 'light')

  useEffect(() => {
    const media = window.matchMedia(systemQuery)
    const update = (event) => setSystemDark(event.matches)
    media.addEventListener('change', update)
    return () => media.removeEventListener('change', update)
  }, [])

  useLayoutEffect(() => {
    document.documentElement.dataset.theme = theme
  }, [theme])

  function toggleTheme() {
    const next = theme === 'dark' ? 'light' : 'dark'
    setPreference(next)
    try {
      localStorage.setItem(storageKey, next)
    } catch {
      // The current tab still uses the selected theme when storage is unavailable.
    }
  }

  return <ThemeContext.Provider value={{ theme, toggleTheme }}>{children}</ThemeContext.Provider>
}

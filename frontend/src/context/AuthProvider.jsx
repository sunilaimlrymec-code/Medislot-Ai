import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { AuthContext } from './auth.js'
import { api, connectAuthInterceptors } from '../services/api.js'
import { sessionFromLogin } from '../utils/session.js'

export function AuthProvider({ children }) {
  const [session, setSession] = useState(null)
  const [notice, setNotice] = useState(null)
  const currentSession = useRef(null)

  const updateSession = useCallback((next, nextNotice = null) => {
    currentSession.current = next
    setSession(next)
    setNotice(nextNotice)
  }, [])

  const expire = useCallback((token) => {
    if (currentSession.current?.accessToken === token) updateSession(null, 'expired')
  }, [updateSession])

  useLayoutEffect(() => connectAuthInterceptors(() => {
    const current = currentSession.current
    if (!current) return null
    if (current.expiresAt <= Date.now()) {
      expire(current.accessToken)
      return null
    }
    return current.accessToken
  }, expire), [expire])

  useEffect(() => {
    if (!session) return undefined
    let timer
    function checkExpiry() {
      window.clearTimeout(timer)
      const remaining = session.expiresAt - Date.now()
      if (remaining <= 0) expire(session.accessToken)
      else timer = window.setTimeout(checkExpiry, Math.min(remaining, 2_147_483_647))
    }
    checkExpiry()
    window.addEventListener('focus', checkExpiry)
    document.addEventListener('visibilitychange', checkExpiry)
    return () => {
      window.clearTimeout(timer)
      window.removeEventListener('focus', checkExpiry)
      document.removeEventListener('visibilitychange', checkExpiry)
    }
  }, [session, expire])

  async function login(credentials, signal) {
    const { data } = await api.post('/auth/login', credentials, { signal })
    if (signal.aborted) return
    const next = sessionFromLogin(data)
    if (!next) throw new Error('The server did not return a supported session.')
    updateSession(next)
  }

  function logout() {
    updateSession(null)
  }

  const user = session?.user ?? null
  return (
    <AuthContext.Provider value={{
      user, role: user?.role ?? null, isAuthenticated: Boolean(user), notice, login, logout,
    }}>
      {children}
    </AuthContext.Provider>
  )
}

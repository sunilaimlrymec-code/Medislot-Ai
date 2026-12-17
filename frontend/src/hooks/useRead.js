import { useEffect, useState } from 'react'

// Callers memoize load around the values that identify the request.
export function useRead(load, refresh = 0) {
  const [revision, setRevision] = useState(0)
  const [result, setResult] = useState(null)

  useEffect(() => {
    if (!load) return undefined
    const request = new AbortController()
    async function start() {
      // StrictMode can discard its first setup before any request is dispatched.
      await Promise.resolve()
      if (request.signal.aborted) return
      try {
        const data = await load(request.signal)
        if (!request.signal.aborted) setResult({ load, revision, refresh, data })
      } catch (error) {
        if (!request.signal.aborted) setResult({ load, revision, refresh, error })
      }
    }
    void start()
    return () => request.abort()
  }, [load, revision, refresh])

  const current = result?.load === load && result.revision === revision && result.refresh === refresh ? result : null
  return {
    data: current?.data,
    error: current?.error,
    loading: Boolean(load && !current),
    retry: () => setRevision((value) => value + 1),
  }
}

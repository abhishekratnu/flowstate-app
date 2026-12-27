import { useCallback, useEffect, useState } from 'react'
import { ApiError } from './api'

export const describe = (error: unknown) => (error instanceof Error ? error.message : String(error))

/** Loads something when the page opens. Being signed out leads to the login page. */
export function useLoad<T>(load: () => Promise<T>, deps: unknown[]) {
  const [data, setData] = useState<T | null>(null)
  const [error, setError] = useState<string | null>(null)
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const run = useCallback(load, deps)

  const reload = useCallback(async () => {
    try {
      setData(await run())
      setError(null)
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) {
        window.location.assign('/login')
      } else {
        setError(describe(e))
      }
    }
  }, [run])

  useEffect(() => {
    let current = true
    run().then(
      (value) => current && (setData(value), setError(null)),
      (e: unknown) => {
        if (!current) return
        if (e instanceof ApiError && e.status === 401) window.location.assign('/login')
        else setError(describe(e))
      },
    )
    return () => {
      current = false
    }
  }, [run])

  return { data, setData, error, setError, reload }
}

/** Calls again and again while active, waiting for each answer before the next. */
export function usePoll(active: boolean, every: number, call: () => Promise<void>) {
  useEffect(() => {
    if (!active) return
    let timer: ReturnType<typeof setTimeout>
    let stopped = false
    const next = () => {
      timer = setTimeout(async () => {
        await call().catch(() => undefined) // the next try may work
        if (!stopped) next()
      }, every)
    }
    next()
    return () => {
      stopped = true
      clearTimeout(timer)
    }
  }, [active, every, call])
}

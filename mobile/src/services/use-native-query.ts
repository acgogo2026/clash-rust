import { useCallback, useEffect, useRef, useState } from 'react'
import { native } from './native'
import type { NativeMethods } from './types'

type ReadMethod = 'getState' | 'listProfiles' | 'getProxies' | 'getConnections' | 'getLogs' | 'getSettings'

export function useNativeQuery<M extends ReadMethod>(method: M, enabled = true, interval = 0, scope = '') {
  const [value, setValue] = useState<NativeMethods[M]['result']>()
  const [error, setError] = useState<string>()
  const sequence = useRef(0)
  const mounted = useRef(false)

  const refresh = useCallback(async () => {
    if (!enabled) return
    const current = ++sequence.current
    try {
      const result = await native.invoke(method as ReadMethod) as NativeMethods[M]['result']
      if (mounted.current && sequence.current === current) {
        setValue(result)
        setError(undefined)
      }
    } catch (cause) {
      if (mounted.current && sequence.current === current) {
        setError(cause instanceof Error ? cause.message : String(cause))
      }
    }
  }, [method, enabled, scope])
  const previousPoll = useRef<{ refresh: typeof refresh; interval: number } | undefined>(undefined)

  useEffect(() => {
    mounted.current = true
    const pausing = previousPoll.current?.refresh === refresh && previousPoll.current.interval > 0 && interval === 0
    if (previousPoll.current && previousPoll.current.refresh !== refresh) {
      setValue(undefined)
      setError(undefined)
    }
    previousPoll.current = { refresh, interval }
    let active = true
    let timer: ReturnType<typeof setTimeout>
    const poll = async () => {
      await refresh()
      if (active && interval > 0) timer = setTimeout(poll, interval)
    }
    if (enabled && !pausing) void poll()
    else if (!enabled) {
      setValue(undefined)
      setError(undefined)
    }
    return () => {
      active = false
      mounted.current = false
      ++sequence.current
      clearTimeout(timer)
    }
  }, [refresh, interval, enabled])

  return { value, error, refresh }
}

import { useEffect, useRef } from 'react'

const handlers = new Map<symbol, { priority: number; run: () => void }>()

declare global {
  interface Window { __vergeBack?: () => boolean }
}

if (typeof window !== 'undefined') {
  window.__vergeBack = () => {
    const handler = [...handlers.values()].sort((a, b) => b.priority - a.priority)[0]
    if (!handler) return false
    handler.run()
    return true
  }
}

export function useAndroidBack(handler: () => void, enabled: boolean, priority = 0) {
  const current = useRef(handler)
  current.current = handler
  useEffect(() => {
    if (!enabled) return
    const id = Symbol()
    handlers.set(id, { priority, run: () => current.current() })
    return () => { handlers.delete(id) }
  }, [enabled, priority])
}

export interface DelayProgress {
  total: number
  completed: number
  succeeded: number
  failed: number
  cancelled: boolean
}

// Cancellation cannot abort a probe already running in Android, including after a page remount.
let inFlight = 0
const slotWaiters = new Set<() => void>()

export function createDelayBatch(
  names: string[],
  test: (name: string) => Promise<number>,
  update: (progress: DelayProgress, result?: { name: string; delay: number | 'failed' }) => void,
) {
  const queue = [...new Set(names)]
  const progress: DelayProgress = { total: queue.length, completed: 0, succeeded: 0, failed: 0, cancelled: false }
  let active = true
  let next = 0
  const ownWaiters = new Set<() => void>()
  let finish!: () => void
  const done = new Promise<void>(resolve => { finish = resolve })
  const publish = (result?: { name: string; delay: number | 'failed' }) => update({ ...progress }, result)
  publish()
  const worker = async () => {
    while (active && next < queue.length) {
      while (active && inFlight >= 3) {
        await new Promise<void>(resolve => {
          const wake = () => { slotWaiters.delete(wake); ownWaiters.delete(wake); resolve() }
          slotWaiters.add(wake)
          ownWaiters.add(wake)
        })
      }
      if (!active || next >= queue.length) return
      inFlight++
      const name = queue[next++]!
      let delay: number | 'failed'
      try {
        const value = await test(name)
        delay = Number.isFinite(value) && value > 0 ? value : 'failed'
      } catch { delay = 'failed' }
      finally {
        inFlight--
        for (const wake of [...slotWaiters]) wake()
      }
      if (!active) return
      progress.completed++
      if (delay === 'failed') progress.failed++
      else progress.succeeded++
      publish({ name, delay })
    }
  }
  void Promise.all(Array.from({ length: Math.min(3, queue.length) }, worker)).then(() => {
    active = false
    finish()
  })
  return {
    done,
    cancel() {
      if (!active) return
      active = false
      progress.cancelled = true
      for (const wake of [...ownWaiters]) wake()
      publish()
      finish()
    },
  }
}

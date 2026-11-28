import { describe, expect, it } from 'vitest'
import { createDelayBatch, type DelayProgress } from './delay-batch'

describe('node delay batches', () => {
  it('deduplicates nodes, limits concurrency to three and counts failures', async () => {
    let active = 0
    let maximum = 0
    const called: string[] = []
    let latest: DelayProgress | undefined
    const batch = createDelayBatch(['a', 'b', 'c', 'a', 'd', 'e'], async name => {
      called.push(name)
      maximum = Math.max(maximum, ++active)
      await new Promise(resolve => setTimeout(resolve, 1))
      active--
      if (name === 'b') throw new Error('timeout')
      return name === 'c' ? 0 : 42
    }, progress => { latest = progress })
    await batch.done
    expect(maximum).toBe(3)
    expect(called).toEqual(['a', 'b', 'c', 'd', 'e'])
    expect(latest).toEqual({ total: 5, completed: 5, succeeded: 3, failed: 2, cancelled: false })
  })

  it('cancels immediately, stops queued work and ignores late results', async () => {
    const replies: ((delay: number) => void)[] = []
    const updates: DelayProgress[] = []
    const batch = createDelayBatch(['a', 'b', 'c', 'd'], () => new Promise(resolve => replies.push(resolve)), progress => updates.push(progress))
    expect(replies).toHaveLength(3)
    batch.cancel()
    await batch.done
    expect(updates.at(-1)?.cancelled).toBe(true)
    const count = updates.length
    replies.forEach(resolve => resolve(25))
    await Promise.resolve()
    await Promise.resolve()
    expect(replies).toHaveLength(3)
    expect(updates).toHaveLength(count)
    expect(updates.at(-1)?.completed).toBe(0)
  })

  it('does not submit another native batch while cancelled probes are still running', async () => {
    const previous: ((delay: number) => void)[] = []
    const called: string[] = []
    const first = createDelayBatch(['a', 'b', 'c'], () => new Promise(resolve => previous.push(resolve)), () => {})
    first.cancel()
    await first.done
    const next = createDelayBatch(['d', 'e'], async name => { called.push(name); return 30 }, () => {})
    try {
      await Promise.resolve()
      expect(called).toEqual([])
    } finally {
      previous.forEach(resolve => resolve(20))
      await next.done
    }
    expect(called).toEqual(['d', 'e'])
  })

  it('removes cancelled work that is waiting for a previous batch to drain', async () => {
    const previous: ((delay: number) => void)[] = []
    const called: string[] = []
    const first = createDelayBatch(['a', 'b', 'c'], () => new Promise(resolve => previous.push(resolve)), () => {})
    first.cancel()
    const waiting = createDelayBatch(['d', 'e'], async name => { called.push(name); return 30 }, () => {})
    waiting.cancel()
    await waiting.done
    previous.forEach(resolve => resolve(20))
    await Promise.resolve()
    await Promise.resolve()
    expect(called).toEqual([])
  })
})

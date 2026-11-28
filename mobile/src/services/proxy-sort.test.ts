import { describe, expect, it } from 'vitest'
import { sortProxyNames } from './proxy-sort'

describe('proxy node sorting', () => {
  it('orders successful delays first and preserves equal or unmeasured input order', () => {
    const names = ['unknown', 'slow', 'failed', 'fast-b', 'zero', 'fast-a', 'invalid']
    const delays = { slow: 250, failed: 'failed' as const, 'fast-b': 30, zero: 0, 'fast-a': 30, invalid: Number.NaN }
    expect(sortProxyNames(names, 'delay', name => delays[name as keyof typeof delays]))
      .toEqual(['fast-b', 'fast-a', 'slow', 'unknown', 'failed', 'zero', 'invalid'])
    expect(names).toEqual(['unknown', 'slow', 'failed', 'fast-b', 'zero', 'fast-a', 'invalid'])
  })

  it('reorders on new results and does not treat failure as a low latency', () => {
    const names = ['a', 'b', 'c']
    const delays: Record<string, number | 'failed'> = { a: 100, b: 200, c: 300 }
    expect(sortProxyNames(names, 'delay', name => delays[name])).toEqual(['a', 'b', 'c'])
    delays.c = 20
    delays.a = 'failed'
    expect(sortProxyNames(names, 'delay', name => delays[name])).toEqual(['c', 'b', 'a'])
  })

  it('allows original order and natural name sorting without changing input', () => {
    const names = ['Node 10', 'node 2', 'Node 1', 'NODE 2']
    expect(sortProxyNames(names, 'original', () => 1)).toEqual(names)
    expect(sortProxyNames(names, 'name', () => 1)).toEqual(['Node 1', 'node 2', 'NODE 2', 'Node 10'])
    expect(names).toEqual(['Node 10', 'node 2', 'Node 1', 'NODE 2'])
  })
})

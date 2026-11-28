import { afterEach, describe, expect, it, vi } from 'vitest'
import { createNativeClient, type NativeHost } from './native'
import { formatBytes, validateImport } from './format'

afterEach(() => vi.useRealTimers())

describe('Android bridge', () => {
  it('keeps browser preview disconnected and rejects VPN mutations', async () => {
    const client = createNativeClient({})
    expect(client.isNative).toBe(false)
    expect(await client.invoke('getState')).toEqual({ status: 'stopped' })
    await expect(client.invoke('start')).rejects.toThrow('Android')
    await expect(client.invoke('saveSettings', { mode: 'global' })).rejects.toThrow('Android')
    await client.invoke('saveSettings', { theme: 'dark' })
    expect((await client.invoke('getSettings')).theme).toBe('dark')
  })

  it('correlates concurrent native responses, including out-of-order replies', async () => {
    const requests: string[] = []
    const host: NativeHost = { VergeNative: { request: id => requests.push(id) } }
    const client = createNativeClient(host)
    const first = client.invoke('getState')
    const second = client.invoke('listProfiles')
    host.__vergeResolve!(requests[1], JSON.stringify({ ok: true, data: [] }))
    host.__vergeResolve!(requests[0], JSON.stringify({ ok: true, data: { status: 'running' } }))
    expect(await first).toEqual({ status: 'running' })
    expect(await second).toEqual([])
  })

  it('surfaces permission denial without reporting a connected state', async () => {
    const host: NativeHost = {}
    host.VergeNative = { request: id => host.__vergeResolve!(id, JSON.stringify({ ok: false, error: 'VPN permission denied' })) }
    await expect(createNativeClient(host).invoke('start')).rejects.toThrow('VPN permission denied')
  })

  it('times out unanswered requests and ignores late responses', async () => {
    vi.useFakeTimers()
    let requestId = ''
    const host: NativeHost = { VergeNative: { request: id => { requestId = id } } }
    const promise = createNativeClient(host, 100).invoke('getState')
    const assertion = expect(promise).rejects.toThrow('响应超时')
    await vi.advanceTimersByTimeAsync(101)
    await assertion
    expect(() => host.__vergeResolve!(requestId, '{"ok":true,"data":{"status":"running"}}')).not.toThrow()
  })

  it('rejects malformed native messages', async () => {
    const host: NativeHost = {}
    host.VergeNative = { request: id => host.__vergeResolve!(id, '{}') }
    await expect(createNativeClient(host).invoke('getState')).rejects.toThrow('无效响应')
  })
})

describe('profile import', () => {
  it('requires a name and a source', () => {
    expect(validateImport('', 'https://example.com/sub', '')).toBeTruthy()
    expect(validateImport('My profile', '', '')).toBeTruthy()
    expect(validateImport('Local', '', 'mode: rule')).toBeNull()
    expect(validateImport('Remote', 'https://example.com/sub?token=private', '')).toBeNull()
  })

  it('accepts node links, Base64 content and JSON without requiring YAML', () => {
    expect(validateImport('Node', 'vless://00000000-0000-4000-8000-000000000000@example.com:443#Test', '')).toBeNull()
    expect(validateImport('Base64', '', 'c3M6Ly90ZXN0')).toBeNull()
    expect(validateImport('JSON', '', '{"proxies":[]}')).toBeNull()
    expect(validateImport('x'.repeat(121), '', 'proxies: []')).toBeTruthy()
  })

  it('rejects insecure, executable, and credential-bearing URLs', () => {
    for (const url of ['http://example.com/sub', 'javascript:alert(1)', 'https://user:secret@example.com/sub', 'not a URL']) {
      expect(validateImport('Remote', url, '')).toBeTruthy()
    }
  })
})

it('never displays NaN or negative traffic', () => {
  expect(formatBytes(0, '/s')).toBe('0 B/s')
  expect(formatBytes(-1)).toBe('0 B')
  expect(formatBytes(Number.NaN)).toBe('0 B')
  expect(formatBytes(0.5, '/s')).toBe('1 B/s')
  expect(formatBytes(1024)).toBe('1.0 KB')
})

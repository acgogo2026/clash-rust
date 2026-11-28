import { beforeEach, describe, expect, it, vi } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import { App } from './App'

const mocked = vi.hoisted(() => ({ status: 'starting', profiles: [] as unknown[] }))
vi.mock('./services/use-native-query', () => ({
  useNativeQuery: (method: string) => ({
    value: method === 'getState' ? { status: mocked.status }
      : method === 'listProfiles' ? mocked.profiles
      : method === 'getSettings' ? { mode: 'rule', theme: 'light', ipv6: false }
      : undefined,
    refresh: async () => {},
  }),
}))

beforeEach(() => { mocked.status = 'starting'; mocked.profiles = [] })

describe('VPN connection controls', () => {
  it('keeps cancellation enabled while the core is starting', () => {
    const html = renderToStaticMarkup(<App />)
    const control = html.match(/<button[^>]*aria-label="取消连接"[^>]*>/)?.[0]
    expect(control).toBeDefined()
    expect(control).not.toContain('disabled')
  })

  it('keeps disconnect available when the profile list is unavailable', () => {
    mocked.status = 'running'
    const html = renderToStaticMarkup(<App />)
    const control = html.match(/<button[^>]*aria-label="断开 VPN"[^>]*>/)?.[0]
    expect(control).toBeDefined()
    expect(control).not.toContain('disabled')
    expect(html).toContain('断开连接')
  })
})

import { beforeEach, describe, expect, it, vi } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import { ProxiesPage } from './components/Pages'
import type { Proxy } from './services/types'

const data = vi.hoisted(() => ({ proxies: {} as Record<string, Proxy> }))
vi.mock('./services/use-native-query', () => ({
  useNativeQuery: () => ({ value: { ...data, offline: false }, refresh: async () => {} }),
}))
beforeEach(() => { data.proxies = {} })

const render = () => renderToStaticMarkup(<ProxiesPage state={{ status: 'running' }} settings={{ mode: 'rule', theme: 'light', ipv6: false }} onMode={() => {}} onNavigate={() => {}} run={async () => true} />)

describe('proxy group visibility', () => {
  it('keeps a sole GLOBAL selector available in rule mode', () => {
    data.proxies = {
      GLOBAL: { name: 'GLOBAL', type: 'Selector', all: ['Node A'], now: 'Node A' },
      'Node A': { name: 'Node A', type: 'Trojan' },
    }
    expect(render()).toContain('aria-label="选择 Node A"')
    expect(render()).not.toContain('没有代理组')
  })

  it('shows an empty group instead of silently hiding it', () => {
    data.proxies = { PROXY: { name: 'PROXY', type: 'Selector', all: [] } }
    expect(render()).toContain('此代理组暂无节点')
  })
})

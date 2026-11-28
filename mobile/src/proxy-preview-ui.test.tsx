import { afterEach, describe, expect, it, vi } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import { ProxiesPage } from './components/Pages'

const scenario = vi.hoisted(() => ({ empty: false, ungrouped: false }))
afterEach(() => { scenario.empty = false; scenario.ungrouped = false })

vi.mock('./services/use-native-query', () => ({
  useNativeQuery: () => ({
    value: {
      offline: true,
      profileId: 'profile-one',
      proxies: scenario.empty ? {} : {
        PROXY: { name: 'PROXY', type: 'Selector', all: scenario.ungrouped ? ['DIRECT'] : ['Node One', 'DIRECT', 'PASS-RULE'] },
        'Node One': { name: 'Node One', type: 'Trojan' },
        DIRECT: { name: 'DIRECT', type: 'Direct' },
        'PASS-RULE': { name: 'PASS-RULE', type: 'Pass-rule' },
      },
      unavailableProviders: ['remote'],
      unavailableGroups: ['filtered'],
    },
    refresh: async () => {},
  }),
}))

describe('offline proxy preview', () => {
  it('retains ungrouped provider nodes after the core prepares its list', () => {
    scenario.ungrouped = true
    const html = renderToStaticMarkup(<ProxiesPage state={{ status: 'stopped' }} settings={{ mode: 'rule', theme: 'light', ipv6: false }} onMode={() => {}} onNavigate={() => {}} run={async () => true} />)
    expect(html.includes('aria-label="测试 Node One 延迟"')).toBe(true)
  })
  it('allows batch tests to load uncached provider nodes', () => {
    scenario.empty = true
    const html = renderToStaticMarkup(<ProxiesPage state={{ status: 'stopped' }} settings={{ mode: 'rule', theme: 'light', ipv6: false }} onMode={() => {}} onNavigate={() => {}} run={async () => true} />)
    const buttons = html.match(/<button\b[^>]*>[\s\S]*?<\/button>/g) ?? []
    expect(buttons.find(value => value.includes('批量测延迟（0）'))).not.toContain('disabled')
  })
  it.each(['stopped', 'running'] as const)('allows stored node delay tests but not selection when offline while %s', status => {
    const html = renderToStaticMarkup(<ProxiesPage state={{ status }} settings={{ mode: 'global', theme: 'light', ipv6: false }} onMode={() => {}} onNavigate={() => {}} run={async () => true} />)
    expect(html).toContain('Node One')
    expect(html).toContain('未连接 VPN 也可测延迟')
    expect(html).toContain('1 个节点来源尚未加载')
    expect(html).toContain('1 个代理组需要内核解析')
    const buttons = html.match(/<button\b[^>]*>[\s\S]*?<\/button>/g) ?? []
    for (const label of ['选择 Node One', '测试 DIRECT 延迟', '测试 PASS-RULE 延迟']) {
      const button = buttons.find(value => value.includes(label))
      expect(button).toBeDefined()
      expect(button).toContain('disabled')
    }
    for (const label of ['测试 Node One 延迟', '批量测延迟（1）']) {
      const button = buttons.find(value => value.includes(label))
      expect(button).toBeDefined()
      expect(button).not.toContain('disabled')
    }
    expect(buttons.find(value => value.includes('测试 Node One 延迟'))).toContain('测速')
    expect(buttons.find(value => value.includes('选择 Node One'))).toContain('aria-pressed="false"')
  })
})

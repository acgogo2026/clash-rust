import { describe, expect, it } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import { HomePage, ProxiesPage, ProfilesPage, SettingsPage } from './components/Pages'
import type { Profile, VpnState } from './services/types'

const profiles: Profile[] = [
  { id: 'current', name: 'Current', active: true, updatedAt: 0 },
  { id: 'next', name: 'Next', source: 'https://example.org/sub', active: false, updatedAt: 0 },
]

function profileButtons(status: VpnState['status']) {
  const html = renderToStaticMarkup(<ProfilesPage profiles={profiles} state={{ status }} refresh={async () => {}} run={async () => true} />)
  return html.match(/<button\b[^>]*>[\s\S]*?<\/button>/g) ?? []
}

describe('profile switching controls', () => {
  it('allows stopping during another operation without unlocking mode changes', () => {
    const html = renderToStaticMarkup(<HomePage
      state={{ status: 'running', activeProfileId: 'current' }}
      activeProfile={profiles[0]} profiles={profiles} settings={{ mode: 'rule', theme: 'light', ipv6: false }}
      rates={{ up: 0, down: 0 }} onNavigate={() => {}} onConnect={() => {}} onMode={() => {}} busy
    />)
    expect(html.match(/<button[^>]*aria-label="断开 VPN"[^>]*>/)?.[0]).not.toContain('disabled')
    const modes = html.match(/<button\b[^>]*value="(?:rule|global|direct)"[^>]*>/g) ?? []
    expect(modes).toHaveLength(3)
    for (const button of modes) expect(button).toContain('disabled')
  })

  it('prevents duplicate disconnects while stop is pending', () => {
    const html = renderToStaticMarkup(<HomePage
      state={{ status: 'running' }} profiles={profiles} settings={{ mode: 'rule', theme: 'light', ipv6: false }}
      rates={{ up: 0, down: 0 }} onNavigate={() => {}} onConnect={() => {}} onMode={() => {}} busy={false} disconnecting
    />)
    expect(html.match(/<button[^>]*aria-label="断开 VPN"[^>]*>/)?.[0]).toContain('disabled')
  })

  it('allows profile management while running', () => {
    const buttons = profileButtons('running')
    expect(buttons.find(button => button.includes('使用配置'))).not.toContain('disabled')
    expect(buttons.find(button => button.includes('当前配置'))).toContain('disabled')
    expect(buttons.find(button => button.includes('添加订阅'))).not.toContain('disabled')
    expect(buttons.find(button => button.includes('aria-label="删除 Current"'))).not.toContain('disabled')
    expect(buttons.find(button => button.includes('aria-label="删除 Next"'))).not.toContain('disabled')
    expect(buttons.find(button => button.includes('编辑订阅'))).not.toContain('disabled')
    expect(buttons.find(button => button.includes('aria-label="更新 Next"'))).not.toContain('disabled')
  })

  it.each(['starting', 'stopping'] as const)('locks profile selection while %s', status => {
    expect(profileButtons(status).find(button => button.includes('使用配置'))).toContain('disabled')
    expect(profileButtons(status).find(button => button.includes('编辑订阅'))).toContain('disabled')
    expect(profileButtons(status).find(button => button.includes('添加订阅'))).toContain('disabled')
    expect(profileButtons(status).find(button => button.includes('aria-label="删除 Current"'))).toContain('disabled')
    expect(profileButtons(status).find(button => button.includes('aria-label="更新 Next"'))).toContain('disabled')
  })

  it('shows a cancellable switching state on the home page', () => {
    const html = renderToStaticMarkup(<HomePage
      state={{ status: 'starting', activeProfileId: 'current', switchingProfileId: 'next' }}
      activeProfile={profiles[0]} profiles={profiles} settings={{ mode: 'rule', theme: 'light', ipv6: false }}
      rates={{ up: 0, down: 0 }} onNavigate={() => {}} onConnect={() => {}} onMode={() => {}} busy={false}
    />)
    const cancel = html.match(/<button[^>]*aria-label="取消切换"[^>]*>/)?.[0]
    expect(html).toContain('正在切换订阅')
    expect(cancel).toBeDefined()
    expect(cancel).not.toContain('disabled')
  })
})

describe('mode changes during VPN transitions', () => {
  it.each(['starting', 'stopping'] as const)('disables mode changes on every page while %s', status => {
    const settings = { mode: 'rule' as const, theme: 'light' as const, ipv6: false }
    const state = { status }
    const views = [
      <HomePage state={state} profiles={profiles} settings={settings} rates={{ up: 0, down: 0 }} onNavigate={() => {}} onConnect={() => {}} onMode={() => {}} busy={false} />,
      <ProxiesPage state={state} settings={settings} onMode={() => {}} onNavigate={() => {}} run={async () => true} />,
      <SettingsPage state={state} settings={settings} onSave={() => {}} onNavigate={() => {}} busy={false} />,
    ]
    for (const view of views) {
      const html = renderToStaticMarkup(view)
      const modes = html.match(/<button\b[^>]*value="(?:rule|global|direct)"[^>]*>/g) ?? []
      expect(modes).toHaveLength(3)
      for (const button of modes) expect(button).toContain('disabled')
    }
  })
})

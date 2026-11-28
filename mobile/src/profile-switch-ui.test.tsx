import { describe, expect, it } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import { HomePage, ProfilesPage } from './components/Pages'
import type { Profile, VpnState } from './services/types'

const profiles: Profile[] = [
  { id: 'current', name: 'Current', active: true, updatedAt: 0 },
  { id: 'next', name: 'Next', active: false, updatedAt: 0 },
]

function profileButtons(status: VpnState['status']) {
  const html = renderToStaticMarkup(<ProfilesPage profiles={profiles} state={{ status }} refresh={async () => {}} run={async () => true} />)
  return html.match(/<button\b[^>]*>[\s\S]*?<\/button>/g) ?? []
}

describe('profile switching controls', () => {
  it('allows selecting another profile while running and keeps editing locked', () => {
    const buttons = profileButtons('running')
    expect(buttons.find(button => button.includes('使用配置'))).not.toContain('disabled')
    expect(buttons.find(button => button.includes('当前配置'))).toContain('disabled')
    expect(buttons.find(button => button.includes('添加订阅'))).toContain('disabled')
    expect(buttons.find(button => button.includes('编辑订阅'))).toContain('disabled')
  })

  it.each(['starting', 'stopping'] as const)('locks profile selection while %s', status => {
    expect(profileButtons(status).find(button => button.includes('使用配置'))).toContain('disabled')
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

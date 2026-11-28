import { useEffect, useRef, useState } from 'react'
import {
  Accordion, AccordionDetails, AccordionSummary, Alert, Button, Chip,
  CircularProgress, Dialog, DialogActions, DialogContent, DialogTitle, Divider,
  FormControl, IconButton, InputLabel, MenuItem, Paper, Select, Switch, Tab,
  Tabs, TextField, ToggleButton, ToggleButtonGroup, Typography,
} from '@mui/material'
import type { Page, RunAction } from '../App'
import { native } from '../services/native'
import { elapsed, formatBytes, formatDate, isNodeLink, validateImport } from '../services/format'
import { useNativeQuery } from '../services/use-native-query'
import { useAndroidBack } from '../services/use-android-back'
import { createDelayBatch, type DelayProgress } from '../services/delay-batch'
import { sortProxyNames, type ProxySortOrder } from '../services/proxy-sort'
import type { Connections, NativeMethods, Profile, Proxy, Settings, VpnState } from '../services/types'
import { Icon, type IconName } from './Icon'

const modeLabels = { rule: '规则', global: '全局', direct: '直连' }
const locked = (state: VpnState) => !['stopped', 'error'].includes(state.status)
const testableProxyNames = (proxies: Record<string, Proxy>) => Object.entries(proxies)
  .filter(([, proxy]) => !proxy.all && proxy.testable !== false && !['direct', 'reject', 'rejectdrop', 'pass', 'passrule', 'compatible'].includes(proxy.type.toLowerCase().replace(/[-_\s]/g, '')))
  .map(([name]) => name)

function ModeSelect({ mode, onChange, disabled }: { mode: Settings['mode']; onChange: (mode: Settings['mode']) => void; disabled?: boolean }) {
  return <ToggleButtonGroup exclusive value={mode} onChange={(_, value: Settings['mode'] | null) => value && onChange(value)} disabled={disabled} size="small" aria-label="代理模式" className="mode-select">
    {Object.entries(modeLabels).map(([value, label]) => <ToggleButton key={value} value={value}>{label}</ToggleButton>)}
  </ToggleButtonGroup>
}

function EmptyState({ icon, title, description, action }: { icon: IconName; title: string; description: string; action?: React.ReactNode }) {
  return <Paper className="empty-state"><div className="empty-icon"><Icon name={icon} sx={{ fontSize: 32 }} /></div><Typography component="h2" variant="h6">{title}</Typography><Typography color="text.secondary" variant="body2">{description}</Typography>{action}</Paper>
}

function SectionHeading({ children, end }: { children: React.ReactNode; end?: React.ReactNode }) {
  return <div className="section-heading"><Typography component="h2" variant="h6">{children}</Typography>{end}</div>
}

export function HomePage({ state, activeProfile, profiles, settings, rates, connections, connectionError, onNavigate, onConnect, onMode, busy, disconnecting = false }: {
  state: VpnState; activeProfile?: Profile; profiles: Profile[]; settings: Settings;
  rates: { up: number; down: number }; connections?: Connections; connectionError?: string;
  onNavigate: (page: Page) => void; onConnect: () => void;
  onMode: (mode: Settings['mode']) => void; busy: boolean; disconnecting?: boolean;
}) {
  const running = state.status === 'running'
  const starting = state.status === 'starting'
  const switching = starting && Boolean(state.switchingProfileId)
  const stopping = state.status === 'stopping'
  const powerBusy = stopping || disconnecting || (busy && !running && !starting)
  const onPower = running || starting || activeProfile ? onConnect : () => onNavigate('profiles')
  const status = switching ? '正在切换订阅' : { stopped: '准备好连接', running: '连接已开启', starting: '正在建立连接', stopping: '正在断开连接', error: '连接未成功' }[state.status]
  return <>
    <Paper className={`connection-card ${running ? 'connected' : ''}`}>
      <div className="connection-card-top"><span className="eyebrow">网络连接</span><Chip size="small" icon={<Icon name="shield" />} label={running ? 'VPN 已连接' : 'Android VPN'} color={running ? 'success' : 'default'} variant="outlined" /></div>
      <div className="connection-card-body"><div><div className="connection-status"><span className={`status-dot ${running ? 'online' : ''}`} /><Typography variant="h5" component="h2">{status}</Typography></div><Typography variant="body2" color="text.secondary">{running ? '设备流量正在通过所选配置连接' : switching ? '正在切换配置并重新连接' : starting ? '等待系统授权与连接完成' : activeProfile ? '配置已就绪，点击开启 VPN' : '添加订阅或导入本地配置后即可连接'}</Typography></div>
        <IconButton className={`power-button ${running ? 'active' : ''}`} aria-label={switching ? '取消切换' : starting ? '取消连接' : running ? '断开 VPN' : '连接 VPN'} onClick={onPower} disabled={powerBusy}>
          {powerBusy || starting ? <CircularProgress size={28} color="inherit" /> : <Icon name="power" sx={{ fontSize: 32 }} />}
        </IconButton>
      </div>
      {activeProfile && <div className="connection-profile"><Icon name="profile" fontSize="small" /><span>当前配置</span><strong>{activeProfile.name}</strong></div>}
      <Divider />
      <div className="connection-card-bottom"><span><Icon name="clock" fontSize="small" />{running ? elapsed(state.startedAt) : '00:00:00'}</span><span>{modeLabels[settings.mode]}模式</span><Button size="small" onClick={onPower} disabled={powerBusy} endIcon={<Icon name="chevron" fontSize="small" />}>{switching ? '取消切换' : starting ? '取消连接' : running ? '断开连接' : stopping ? '正在断开' : activeProfile ? '开启连接' : '导入订阅'}</Button></div>
    </Paper>
    {connectionError && <Alert severity="error">无法读取流量：{connectionError}</Alert>}
    <SectionHeading>实时流量</SectionHeading>
    <div className="stats-grid">
      <Paper className="stat-card"><span className="stat-label"><Icon name="up" fontSize="small" />上传速度</span><strong>{formatBytes(rates.up)}<small>/s</small></strong><span className="stat-total">累计 {formatBytes(running ? connections?.uploadTotal ?? 0 : 0)}</span></Paper>
      <Paper className="stat-card"><span className="stat-label"><Icon name="down" fontSize="small" />下载速度</span><strong>{formatBytes(rates.down)}<small>/s</small></strong><span className="stat-total">累计 {formatBytes(running ? connections?.downloadTotal ?? 0 : 0)}</span></Paper>
    </div>
    <SectionHeading>快捷设置</SectionHeading>
    <Paper className="settings-card"><div className="setting-row"><div className="setting-icon"><Icon name="globe" /></div><div className="setting-text"><strong>代理模式</strong><span>按规则分流或代理全部流量</span></div><ModeSelect mode={settings.mode} onChange={onMode} disabled={busy || starting || stopping} /></div></Paper>
    <div className="overview-grid">
      <Paper component="button" className="overview-card" onClick={() => onNavigate('profiles')}><div className="overview-icon"><Icon name="profile" /></div><div><strong>当前订阅</strong><span>{activeProfile?.name ?? '尚未添加配置'}</span></div><Icon name="chevron" fontSize="small" /></Paper>
      <Paper component="button" className="overview-card" onClick={() => onNavigate('connections')}><div className="overview-icon green"><Icon name="connection" /></div><div><strong>活动连接</strong><span>{running ? connections?.connections?.length ?? 0 : 0} 个连接</span></div><Icon name="chevron" fontSize="small" /></Paper>
    </div>
    {profiles.length === 0 && <Paper className="welcome-card"><div className="welcome-icon"><Icon name="profile" /></div><div><Typography component="h2" variant="h6">从一份订阅开始</Typography><Typography color="text.secondary" variant="body2">使用 HTTPS 订阅，或导入节点链接、Base64 列表和配置文件。</Typography><Button variant="contained" startIcon={<Icon name="add" />} onClick={() => onNavigate('profiles')}>添加订阅</Button></div></Paper>}
  </>
}

export function ProxiesPage({ state, settings, onMode, onNavigate, run, busy }: {
  state: VpnState; settings: Settings; onMode: (mode: Settings['mode']) => void;
  onNavigate: (page: Page) => void; run: RunAction; busy?: string;
}) {
  const running = state.status === 'running'
  const transitioning = state.status === 'starting' || state.status === 'stopping'
  const query = useNativeQuery('getProxies', !transitioning, running ? 5000 : 0)
  const [search, setSearch] = useState('')
  const [sortOrder, setSortOrder] = useState<ProxySortOrder>('delay')
  const [delays, setDelays] = useState<Record<string, number | 'failed'>>({})
  const [expanded, setExpanded] = useState<string>()
  const [batchProgress, setBatchProgress] = useState<DelayProgress>()
  const [testing, setTesting] = useState<string>()
  const [testError, setTestError] = useState<string>()
  const [preparing, setPreparing] = useState(false)
  const [prepared, setPrepared] = useState<NativeMethods['getProxies']['result']>()
  const batch = useRef<ReturnType<typeof createDelayBatch> | undefined>(undefined)
  const testPending = useRef(false)
  const hasTested = useRef(false)
  const generation = useRef(0)
  const response = prepared ?? query.value
  const offline = !running || response?.offline === true
  const proxies = response?.proxies ?? {}
  const profileId = response?.profileId ?? state.activeProfileId
  const delayFor = (name: string) => delays[name] ?? (offline ? undefined : proxies[name]?.history?.at(-1)?.delay)
  const allGroups = Object.entries(proxies).filter(([, proxy]) => proxy.all)
  if (offline) {
    const grouped = new Set(allGroups.flatMap(([, group]) => group.all ?? []))
    const remaining = testableProxyNames(proxies).filter(name => !grouped.has(name))
    if (remaining.length > 0) {
      let name = '全部节点'
      for (let suffix = 2; name in proxies; suffix++) name = `全部节点 (${suffix})`
      allGroups.push([name, { name, type: 'Offline', all: remaining }])
    }
  }
  const regularGroups = allGroups.filter(([name]) => name !== 'GLOBAL')
  const groups = offline ? allGroups : settings.mode === 'global'
    ? allGroups.filter(([name]) => name === 'GLOBAL') : regularGroups.length ? regularGroups : allGroups
  const searchText = search.trim().toLowerCase()
  const visibleGroups = groups.map(([name, group]) => ({ name, group,
    nodes: sortProxyNames(group.all!.filter(node => !searchText || name.toLowerCase().includes(searchText) || node.toLowerCase().includes(searchText)), sortOrder, delayFor),
  })).filter(({ name, nodes }) => !searchText || name.toLowerCase().includes(searchText) || nodes.length > 0)
  const testable = testableProxyNames(proxies)
  const testableNames = new Set(testable)
  const ambiguousNodes = Object.values(proxies).filter(proxy => proxy.testable === false).length
  useEffect(() => {
    setDelays({}); setBatchProgress(undefined); setTesting(undefined); setTestError(undefined); setPrepared(undefined); setPreparing(false)
    return () => {
      ++generation.current
      batch.current?.cancel()
      batch.current = undefined
      testPending.current = false
      if (hasTested.current && native.isNative) {
        hasTested.current = false
        void native.invoke('cancelProxyTests').catch(() => { console.warn('Unable to cancel native delay tests during navigation') })
      }
    }
  }, [running, state.activeProfileId])
  const cancelTests = () => {
    batch.current?.cancel()
    ++generation.current
    batch.current = undefined
    testPending.current = false
    setTesting(undefined)
    setPreparing(false)
    setTestError(undefined)
    if (native.isNative) void run('cancel-tests', () => native.invoke('cancelProxyTests'))
  }
  const test = async (names: string[] | undefined, key: string) => {
    if (transitioning || busy || testPending.current || (names && names.length === 0) || (offline && !profileId)) return
    const current = ++generation.current
    testPending.current = true
    setTesting(key)
    setTestError(undefined)
    setBatchProgress(undefined)
    hasTested.current = true
    try {
      let targets = names ?? testable
      if (!names && offline) {
        setPreparing(true)
        const loaded = await native.invoke('prepareProxyTests', { profileId })
        if (generation.current !== current) return
        setPrepared(loaded)
        setPreparing(false)
        targets = testableProxyNames(loaded.proxies)
      }
      if (targets.length === 0) throw new Error('配置中没有可测速的代理节点')
      const task = createDelayBatch(targets, async name => {
        try { return (await native.invoke('testProxy', { name, profileId })).delay }
        catch (error) {
          if (generation.current === current) setTestError(previous => previous ?? (error instanceof Error ? error.message : String(error)))
          throw error
        }
      }, (progress, result) => {
        if (generation.current !== current) return
        setBatchProgress(progress)
        if (result) setDelays(previous => ({ ...previous, [result.name]: result.delay }))
      })
      batch.current = task
      await task.done
    } catch (error) {
      if (generation.current === current) setTestError(error instanceof Error ? error.message : String(error))
    } finally {
      if (generation.current === current) { batch.current = undefined; testPending.current = false; setTesting(undefined); setPreparing(false) }
    }
  }
  const controlsBusy = Boolean(busy || testing)
  const refreshProxies = async () => {
    if (controlsBusy || transitioning) return
    await run('refresh-proxies', async () => {
      ++generation.current
      if (hasTested.current && native.isNative) await native.invoke('cancelProxyTests')
      hasTested.current = false
      setPrepared(undefined); setDelays({}); setBatchProgress(undefined); setTestError(undefined)
      await query.refresh()
    })
  }
  return <>
    <div className="toolbar"><ModeSelect mode={settings.mode} onChange={onMode} disabled={controlsBusy || transitioning} /><IconButton aria-label="刷新代理" onClick={() => void refreshProxies()} disabled={transitioning || controlsBusy}><Icon name="refresh" /></IconButton></div>
    {transitioning ? <EmptyState icon="proxy" title="连接状态正在变化" description="完成连接或断开后，会显示当前配置的节点。" action={<Button onClick={() => onNavigate('home')} variant="contained">返回首页</Button>} /> : <>
      {offline && <Alert severity="info" className="proxy-notice"><p>当前显示已保存配置中的节点。未连接 VPN 也可测延迟，不会接管设备流量；连接后可切换节点。</p>
        {Boolean(response?.unavailableProviders?.length) && <p>有 {response?.unavailableProviders?.length} 个节点来源尚未加载，批量测速会先获取完整节点列表。</p>}
        {Boolean(response?.unavailableGroups?.length) && <p>有 {response?.unavailableGroups?.length} 个代理组需要内核解析，批量测速时会自动加载。</p>}
      </Alert>}
      <div className="proxy-controls">
      <TextField value={search} onChange={event => setSearch(event.target.value)} placeholder="搜索节点或代理组" label="搜索节点" size="small" fullWidth />
      <FormControl size="small" fullWidth><InputLabel id="proxy-sort-label">节点排序</InputLabel><Select labelId="proxy-sort-label" value={sortOrder} label="节点排序" onChange={event => setSortOrder(event.target.value as ProxySortOrder)}><MenuItem value="delay">延迟从低到高</MenuItem><MenuItem value="original">原顺序</MenuItem><MenuItem value="name">名称</MenuItem></Select></FormControl>
      </div>
      <div className="toolbar proxy-batch"><Typography color="text.secondary" variant="caption">{preparing ? '正在加载测速节点…' : `${testable.length} 个节点 · 延迟单位 ms`}</Typography>{testing ? <Button color="inherit" onClick={cancelTests}>取消测试</Button> : <Button variant="outlined" startIcon={<Icon name="speed" />} disabled={transitioning || controlsBusy || (offline ? !profileId : testable.length === 0)} onClick={() => void test(undefined, 'test:all')}>批量测延迟（{testable.length}）</Button>}</div>
      {batchProgress && <Typography role="status" variant="body2" color="text.secondary">{batchProgress.cancelled ? '已取消' : batchProgress.completed === batchProgress.total ? '测试完成' : '正在测试'} · {batchProgress.completed}/{batchProgress.total} · 成功 {batchProgress.succeeded} · 失败 {batchProgress.failed}</Typography>}
      {query.error && <Alert severity="error">{query.error}</Alert>}
      {testError && <Alert severity="error">测速失败：{testError}</Alert>}
      {ambiguousNodes > 0 && <Alert severity="warning">有 {ambiguousNodes} 个重名节点无法确定测速线路，请在订阅中使用不同名称后重试。</Alert>}
      {response && groups.length === 0 && <EmptyState icon="proxy" title={offline ? '没有可预览的节点' : '没有代理组'} description={offline ? '先导入并选择配置；已有订阅可点击批量测速加载远程节点。' : settings.mode === 'direct' ? '当前使用直连模式。' : '当前配置没有可供选择的代理组。'} action={offline ? <Button onClick={() => onNavigate('profiles')}>管理订阅</Button> : undefined} />}
      {response && groups.length > 0 && visibleGroups.length === 0 && <EmptyState icon="search" title="没有匹配的节点" description="尝试其他节点或代理组名称，或清除搜索条件。" action={<Button onClick={() => setSearch('')}>清除搜索</Button>} />}
      {!response && !query.error && <div className="loading-state"><CircularProgress size={26} /><Typography color="text.secondary">正在读取代理组</Typography></div>}
      {visibleGroups.map(({ name, group, nodes }) => {
        return <Accordion key={name} expanded={Boolean(searchText) || expanded === name} onChange={(_, open) => setExpanded(open ? name : undefined)} disableGutters className="proxy-group">
          <AccordionSummary expandIcon={<Icon name="expand" />}><div className="group-icon"><Icon name="proxy" /></div><div className="group-title"><strong>{name}</strong><span><Chip label={group.type === 'Offline' ? '全部节点' : group.type} size="small" variant="outlined" />{offline ? `${group.all!.length} 个节点` : group.now ?? '未选择'}</span></div></AccordionSummary>
          <AccordionDetails>{nodes.length === 0 && <Typography className="group-hint" color="text.secondary">此代理组暂无节点</Typography>}<div className="proxy-grid">{nodes.map(name => {
            const proxy = proxies[name]
            const delay = delayFor(name)
            const selected = !offline && group.now === name
            const selectable = !offline && group.type.toLowerCase() === 'selector'
            return <div key={name} className={`proxy-node ${selected ? 'selected' : ''}`}>
              <button className="proxy-select" disabled={!selectable || controlsBusy} onClick={() => void run('select', async () => { await native.invoke('selectProxy', { group: group.name, name }); await query.refresh() })} aria-pressed={selected} aria-label={`选择 ${name}`}>
                <span className="node-name">{name}</span><span className="node-meta">{proxy?.type ?? 'Proxy'}{selected && <Icon name="check" fontSize="small" />}</span>
              </button>
              <Button size="small" aria-label={`测试 ${name} 延迟`} className={`node-test-button ${delay === 'failed' ? 'failed' : typeof delay === 'number' && delay > 0 ? 'measured' : ''}`} disabled={transitioning || controlsBusy || !testableNames.has(name) || (offline && !profileId)} onClick={() => void test([name], `test:${name}`)}>{testing === `test:${name}` ? <CircularProgress size={16} /> : delay === 'failed' ? '重测' : typeof delay === 'number' && delay > 0 ? `${delay} ms` : '测速'}</Button>
            </div>
          })}</div>{!offline && group.type.toLowerCase() !== 'selector' && <Typography className="group-hint" color="text.secondary" variant="caption">该组由内核自动选择节点。</Typography>}</AccordionDetails>
        </Accordion>
      })}
    </>}
  </>
}

export function ProfilesPage({ profiles, state, refresh, run, busy }: {
  profiles: Profile[]; state: VpnState; refresh: () => Promise<void>; run: RunAction; busy?: string;
}) {
  const [open, setOpen] = useState(false)
  const [deleting, setDeleting] = useState<Profile>()
  const [editing, setEditing] = useState<Profile>()
  const [editName, setEditName] = useState('')
  const [editUrl, setEditUrl] = useState('')
  const [editContent, setEditContent] = useState('')
  const [editTab, setEditTab] = useState<'url' | 'content'>('url')
  const [editLoading, setEditLoading] = useState(false)
  const [editLoaded, setEditLoaded] = useState(false)
  const [editError, setEditError] = useState<string>()
  const editRequest = useRef(0)
  const [exporting, setExporting] = useState<Profile>()
  const [exportData, setExportData] = useState<{ name: string; content: string }>()
  const [exportFormat, setExportFormat] = useState<'yaml' | 'links'>('links')
  const exportRequest = useRef(false)
  const [tab, setTab] = useState<'url' | 'file'>('url')
  const [name, setName] = useState('')
  const [url, setUrl] = useState('')
  const [content, setContent] = useState('')
  const [error, setError] = useState<string>()
  const [readingFile, setReadingFile] = useState(false)
  const fileRead = useRef(0)
  const input = useRef<HTMLInputElement>(null)
  const cancelFileRead = () => { ++fileRead.current; setReadingFile(false) }
  const closeImport = () => { cancelFileRead(); setOpen(false) }
  const closeEdit = () => { ++editRequest.current; setEditing(undefined); setEditContent(''); setEditUrl(''); setEditError(undefined); setEditLoaded(false); setEditLoading(false) }
  useEffect(() => () => { ++fileRead.current; ++editRequest.current }, [])
  useAndroidBack(() => { if (!busy) { closeImport(); setDeleting(undefined); closeEdit(); setExporting(undefined); setExportData(undefined) } }, open || Boolean(deleting) || Boolean(editing) || Boolean(exporting), 1)
  const disabled = Boolean(busy) || state.status === 'starting' || state.status === 'stopping'
  const activationDisabled = Boolean(busy) || state.status === 'starting' || state.status === 'stopping'
  const editDisabled = activationDisabled || editLoading || !editLoaded
  const editingActive = editing?.id === state.activeProfileId || (!state.activeProfileId && editing?.active)
  const deletingActive = state.status === 'running' && Boolean(deleting && (state.activeProfileId ? deleting.id === state.activeProfileId : deleting.active))
  const importProfile = async () => {
    if (readingFile) return
    const invalid = validateImport(name, tab === 'url' ? url : '', tab === 'file' ? content : '')
    if (invalid) { setError(invalid); return }
    setError(undefined)
    const ok = await run('import', async () => {
      try {
        await native.invoke('importProfile', { name: name.trim(), ...(tab === 'url' ? isNodeLink(url) ? { content: url.trim() } : { url: url.trim() } : { content }) })
      } finally { await refresh() }
    }, '配置已导入')
    if (ok) { closeImport(); setName(''); setUrl(''); setContent('') }
  }
  const readFile = async (file?: File) => {
    cancelFileRead()
    const request = fileRead.current
    if (!file) return
    setContent('')
    setError(undefined)
    if (file.size > 8 * 1024 * 1024) { setError('配置文件不能超过 8 MB'); return }
    setReadingFile(true)
    try {
      const text = new TextDecoder('utf-8', { fatal: true }).decode(await file.arrayBuffer())
      if (fileRead.current !== request) return
      setContent(text)
      setName(previous => previous || file.name.replace(/\.(ya?ml|json|txt)$/i, ''))
      setError(undefined)
    } catch (error) {
      if (fileRead.current === request) setError(error instanceof TypeError
        ? '配置文件不是有效的 UTF-8 文本，请转换编码后重试'
        : '无法读取文件，请重新选择')
    } finally {
      if (fileRead.current === request) setReadingFile(false)
    }
  }
  const loadEdit = async (profile: Profile) => {
    if (activationDisabled) return
    const request = ++editRequest.current
    setEditing(profile)
    setEditName(''); setEditUrl(''); setEditContent(''); setEditError(undefined)
    setEditLoaded(false); setEditLoading(true)
    try {
      const detail = await native.invoke('getProfile', { id: profile.id })
      if (editRequest.current !== request) return
      setEditName(detail.name)
      setEditUrl(detail.url)
      setEditContent(detail.content)
      setEditTab(detail.url ? 'url' : 'content')
      setEditLoaded(true)
    } catch (error) {
      if (editRequest.current === request) setEditError(error instanceof Error ? error.message : String(error))
    } finally {
      if (editRequest.current === request) setEditLoading(false)
    }
  }
  const editProfile = async () => {
    if (editDisabled || !editing) return
    const invalid = validateImport(editName, editTab === 'url' ? editUrl : '', editTab === 'content' ? editContent : 'existing-profile')
    if (invalid || (editTab === 'url' && isNodeLink(editUrl))) { setEditError(invalid ?? '节点链接请在「本地内容」中修改。远程订阅需要 HTTPS 地址。'); return }
    if (editTab === 'content' && new TextEncoder().encode(editContent).length > 8 * 1024 * 1024) { setEditError('配置内容不能超过 8 MB'); return }
    setEditError(undefined)
    const ok = await run('edit-profile', async () => {
      try {
        await native.invoke('updateProfile', { id: editing.id, name: editName.trim(), ...(editTab === 'url' ? { url: editUrl.trim() } : { url: '', content: editContent }) })
      } finally { await refresh() }
    }, state.status === 'running' && editingActive ? '配置已保存，内容修改将在下次连接时生效' : '配置已保存')
    if (ok) closeEdit()
  }
  const loadExport = async (profile: Profile, format: 'yaml' | 'links') => {
    if (busy || exportRequest.current) return
    exportRequest.current = true
    try {
      await run('export-profile', async () => {
        setExportData(undefined)
        setExporting(profile)
        setExportFormat(format)
        setExportData(await native.invoke('exportProfile', { id: profile.id, format }))
      })
    } finally { exportRequest.current = false }
  }
  return <>
    <div className="toolbar"><Typography color="text.secondary" variant="body2">{profiles.length} 份配置</Typography><Button variant="contained" startIcon={<Icon name="add" />} onClick={() => setOpen(true)} disabled={disabled}>添加订阅</Button></div>
    {locked(state) && <Alert severity="info">连接时可添加、编辑、更新和删除未使用的订阅。当前配置的内容修改将在下次连接时生效；删除当前订阅将断开 VPN。</Alert>}
    {profiles.length === 0 ? <EmptyState icon="profile" title="还没有订阅" description="导入 HTTPS 订阅、节点链接、Base64 节点列表或 Clash / Mihomo 配置文件。" action={<Button variant="outlined" startIcon={<Icon name="add" />} onClick={() => setOpen(true)} disabled={disabled}>导入第一份配置</Button>} /> : <div className="profile-list">{profiles.map(profile => <Paper key={profile.id} className={`profile-card ${profile.active ? 'active' : ''}`}>
      <div className="profile-card-heading"><div className="profile-icon"><Icon name="profile" /></div><div className="profile-name"><Typography variant="h6" component="h2">{profile.name}</Typography><Typography variant="caption" color="text.secondary">{profile.source ? '远程订阅' : '本地配置'}</Typography></div>{profile.active && <Chip size="small" label="使用中" color="primary" variant="outlined" />}</div>
      <div className="profile-meta"><Icon name="clock" fontSize="small" /><Typography color="text.secondary" variant="caption">更新于 {formatDate(profile.updatedAt)}</Typography></div>
      <div className="profile-actions"><Button variant={profile.active ? 'text' : 'outlined'} disabled={activationDisabled || profile.active} startIcon={<Icon name={profile.active ? 'check' : 'power'} />} onClick={() => void run('activate', async () => { try { await native.invoke('activateProfile', { id: profile.id }) } finally { await refresh() } }, state.status === 'running' ? '正在切换并重新连接' : '已切换配置')}>{profile.active ? '当前配置' : '使用配置'}</Button><div>{profile.source && <IconButton aria-label={`更新 ${profile.name}`} disabled={activationDisabled} onClick={() => void run(`refresh:${profile.id}`, async () => { try { await native.invoke('refreshProfile', { id: profile.id }) } finally { await refresh() } }, state.status === 'running' && profile.active ? '订阅已更新，将在下次连接时生效' : '订阅已更新')}>{busy === `refresh:${profile.id}` ? <CircularProgress size={18} /> : <Icon name="refresh" fontSize="small" />}</IconButton>}<IconButton aria-label={`删除 ${profile.name}`} disabled={disabled} onClick={() => setDeleting(profile)}><Icon name="delete" fontSize="small" /></IconButton></div></div>
      <div className="profile-tools"><Button size="small" disabled={activationDisabled} onClick={() => void loadEdit(profile)}>编辑订阅</Button><Button size="small" disabled={Boolean(busy)} onClick={() => void loadExport(profile, 'links')}>导出 / 分享</Button></div>
    </Paper>)}</div>}
    <Dialog open={open} onClose={() => !busy && closeImport()} fullWidth maxWidth="sm"><DialogTitle>添加订阅</DialogTitle><DialogContent>
      <Tabs value={tab} onChange={(_, next) => { cancelFileRead(); setTab(next); setError(undefined) }} variant="fullWidth" className="import-tabs"><Tab value="url" label="订阅 / 节点链接" disabled={Boolean(busy)} /><Tab value="file" label="粘贴 / 文件" disabled={Boolean(busy)} /></Tabs>
      <TextField fullWidth label="订阅名称" name="profile-name" autoComplete="off" value={name} onChange={event => setName(event.target.value)} margin="normal" disabled={Boolean(busy)} slotProps={{ htmlInput: { maxLength: 120 } }} />
      {tab === 'url' ? <TextField fullWidth label="订阅或节点链接" type="url" value={url} onChange={event => setUrl(event.target.value)} margin="normal" placeholder="https://… 或 vless://…" helperText="HTTPS 订阅可返回 Clash 配置或 Base64 节点列表，也可直接粘贴单个节点链接。" disabled={Boolean(busy)} autoComplete="off" /> : <>
        <input ref={input} hidden type="file" accept=".yaml,.yml,.json,.txt,text/plain,application/yaml,application/json" onChange={event => { void readFile(event.target.files?.[0]); event.target.value = '' }} />
        <Button variant="outlined" fullWidth startIcon={<Icon name="upload" />} onClick={() => input.current?.click()} disabled={Boolean(busy)} sx={{ mt: 1, mb: 1 }}>选择配置或节点文件</Button>
        <TextField fullWidth multiline minRows={7} maxRows={14} label="粘贴节点链接、Base64 或配置" value={content} onChange={event => { cancelFileRead(); setContent(event.target.value) }} margin="normal" disabled={Boolean(busy)} className="yaml-input" helperText={readingFile ? '正在读取文件…' : '节点链接每行一个；支持 Clash / Mihomo YAML 或 JSON。sing-box / Xray JSON 仅导入节点，不保留原路由和 DNS。上限 8 MB。'} />
      </>}
      {error && <Alert severity="error">{error}</Alert>}
    </DialogContent><DialogActions><Button onClick={closeImport} disabled={Boolean(busy)}>取消</Button><Button variant="contained" onClick={() => void importProfile()} disabled={Boolean(busy) || readingFile} startIcon={busy === 'import' || readingFile ? <CircularProgress size={16} color="inherit" /> : <Icon name="add" />}>{readingFile ? '正在读取文件' : busy === 'import' ? '正在导入' : '导入配置'}</Button></DialogActions></Dialog>
    <Dialog open={Boolean(deleting)} onClose={() => !busy && setDeleting(undefined)} fullWidth maxWidth="xs"><DialogTitle>删除配置</DialogTitle><DialogContent><Typography>确定删除「{deleting?.name}」？此操作会移除此设备上保存的配置。</Typography>{deletingActive && <Alert severity="warning" sx={{ mt: 2 }}>此订阅正在使用。确认后会先断开 VPN，再删除配置。</Alert>}</DialogContent><DialogActions><Button onClick={() => setDeleting(undefined)} disabled={Boolean(busy)}>取消</Button><Button color="error" variant="contained" disabled={disabled} onClick={() => deleting && void run('delete', async () => { try { await native.invoke('deleteProfile', { id: deleting.id, ...(deletingActive ? { stopActive: true } : {}) }) } finally { await refresh() } setDeleting(undefined) }, '已删除配置')}>{deletingActive ? '删除并断开' : '删除'}</Button></DialogActions></Dialog>
    <Dialog open={Boolean(editing)} onClose={() => !busy && closeEdit()} fullWidth maxWidth="sm"><DialogTitle>编辑订阅</DialogTitle><DialogContent>
      {editLoading && <div className="loading-state"><CircularProgress size={24} /><Typography>正在读取配置</Typography></div>}
      {editLoaded && <>
        <TextField fullWidth label="订阅名称" name="edit-profile-name" autoComplete="off" value={editName} onChange={event => setEditName(event.target.value)} margin="normal" disabled={editDisabled} slotProps={{ htmlInput: { maxLength: 120 } }} />
        <Tabs value={editTab} onChange={(_, next) => { setEditTab(next); setEditError(undefined) }} variant="fullWidth"><Tab value="url" label="远程订阅" disabled={editDisabled} /><Tab value="content" label="本地内容" disabled={editDisabled} /></Tabs>
        {editTab === 'url' ? <TextField fullWidth label="HTTPS 订阅地址（可选）" value={editUrl} onChange={event => setEditUrl(event.target.value)} margin="normal" disabled={editDisabled} autoComplete="off" helperText="更换地址会下载并验证新配置；清空地址会保留现有内容，转为本地配置。" />
          : <TextField fullWidth multiline minRows={7} maxRows={14} label="节点链接、Base64 或配置内容" value={editContent} onChange={event => setEditContent(event.target.value)} margin="normal" disabled={editDisabled} className="yaml-input" helperText="支持节点链接、Base64、YAML 和 JSON。保存为本地配置后不再从远程地址更新；旧版本导入的数据可能显示为转换后的 YAML。上限 8 MB。" />}
        {state.status === 'running' && editingActive && <Alert severity="info">保存不会中断当前连接；内容修改将在下次连接时生效。</Alert>}
      </>}
      {editError && <Alert severity="error" action={!editLoaded && !editLoading ? <Button disabled={activationDisabled} color="inherit" onClick={() => editing && void loadEdit(editing)}>重试</Button> : undefined}>{editError}</Alert>}
    </DialogContent><DialogActions><Button onClick={closeEdit} disabled={Boolean(busy)}>取消</Button><Button variant="contained" disabled={editDisabled} onClick={() => void editProfile()}>保存</Button></DialogActions></Dialog>
    <Dialog open={Boolean(exporting)} onClose={() => { if (!busy) { setExporting(undefined); setExportData(undefined) } }} fullWidth maxWidth="sm"><DialogTitle>导出「{exporting?.name}」</DialogTitle><DialogContent>
      <Tabs value={exportFormat} variant="fullWidth" onChange={(_, format: 'yaml' | 'links') => exporting && void loadExport(exporting, format)}><Tab value="links" label="节点分享链接" disabled={Boolean(busy)} /><Tab value="yaml" label="Clash YAML" disabled={Boolean(busy)} /></Tabs>
      <Typography variant="body2" color="text.secondary" sx={{ mt: 2 }}>导出内容包含节点凭据，请只分享给信任的人。</Typography>
      {busy === 'export-profile' ? <div className="loading-state"><CircularProgress size={24} /></div> : exportData ? <TextField multiline fullWidth minRows={7} maxRows={14} value={exportData.content} label="导出内容" margin="normal" className="yaml-input" slotProps={{ input: { readOnly: true } }} /> : <Alert severity="info" sx={{ mt: 2 }}>暂时无法生成此格式，可切换为 Clash YAML 导出。</Alert>}
    </DialogContent><DialogActions sx={{ flexWrap: 'wrap' }}><Button onClick={() => { setExporting(undefined); setExportData(undefined) }} disabled={Boolean(busy)}>关闭</Button><Button disabled={Boolean(busy) || !exportData} onClick={() => exportData && void run('copy-export', async () => { if (!navigator.clipboard) throw new Error('无法访问剪贴板，可长按内容复制或保存文件'); await navigator.clipboard.writeText(exportData.content) }, '已复制导出内容')}>复制</Button><Button variant="contained" disabled={Boolean(busy) || !exportData} onClick={() => exportData && void run('save-export', () => native.invoke('saveExport', exportData), '文件已保存')}>保存文件</Button></DialogActions></Dialog>
  </>
}

export function ConnectionsPage({ running, data, error, refresh, run, busy }: {
  running: boolean; data?: Connections; error?: string; refresh: () => Promise<void>; run: RunAction; busy?: string;
}) {
  const [search, setSearch] = useState('')
  const items = (data?.connections ?? []).filter(connection => `${connection.metadata.host ?? ''} ${connection.metadata.destinationIP ?? ''} ${connection.chains?.join(' ') ?? ''}`.toLowerCase().includes(search.toLowerCase()))
  return <>
    <div className="toolbar"><Typography color="text.secondary" variant="body2">{running ? data?.connections?.length ?? 0 : 0} 个活动连接</Typography><IconButton aria-label="刷新连接" onClick={() => void refresh()} disabled={!running}><Icon name="refresh" /></IconButton></div>
    {error && <Alert severity="error">{error}</Alert>}
    <TextField value={search} onChange={event => setSearch(event.target.value)} placeholder="搜索域名、IP 或代理链" label="搜索连接" size="small" fullWidth />
    {!running || items.length === 0 ? <EmptyState icon="connection" title={!running ? 'VPN 尚未连接' : search ? '没有匹配的连接' : '暂无活动连接'} description={!running ? '启用 VPN 后，在这里查看经过内核的连接。' : search ? '尝试搜索其他域名或 IP。' : '其他应用发起网络请求后，连接会出现在这里。'} /> : <div className="connections-list">{items.map(connection => <Paper className="network-card" key={connection.id}>
      <div className="network-heading"><span className="network-type">{connection.metadata.network?.toUpperCase() ?? 'TCP'}</span><strong>{connection.metadata.host || connection.metadata.destinationIP || '未知目标'}</strong><IconButton size="small" aria-label={`关闭连接 ${connection.metadata.host || connection.metadata.destinationIP}`} disabled={Boolean(busy)} onClick={() => void run('close-connection', async () => { await native.invoke('closeConnection', { id: connection.id }); await refresh() })}><Icon name="close" fontSize="small" /></IconButton></div>
      <div className="network-address mono">{connection.metadata.destinationIP ?? ''}{connection.metadata.destinationPort ? `:${connection.metadata.destinationPort}` : ''}</div>
      <Typography className="network-chain" variant="body2" color="text.secondary">{connection.chains?.join(' ← ') || 'DIRECT'}</Typography>
      <div className="network-footer"><Chip size="small" label={connection.rule ?? 'MATCH'} variant="outlined" /><span><Icon name="up" fontSize="inherit" />{formatBytes(connection.upload)}<Icon name="down" fontSize="inherit" />{formatBytes(connection.download)}</span></div>
    </Paper>)}</div>}
  </>
}

export function LogsPage({ run, busy }: { run: RunAction; busy?: string }) {
  const [paused, setPaused] = useState(false)
  const [level, setLevel] = useState('all')
  const query = useNativeQuery('getLogs', true, paused ? 0 : 2500)
  const logs = (query.value ?? []).filter(log => level === 'all' || log.level.toLowerCase() === level)
  return <>
    <div className="toolbar"><FormControl size="small" sx={{ minWidth: 120 }}><InputLabel id="log-level-label">日志级别</InputLabel><Select labelId="log-level-label" value={level} label="日志级别" onChange={event => setLevel(event.target.value)}>{[['all', '全部'], ['info', '信息'], ['warning', '警告'], ['error', '错误'], ['debug', '调试']].map(([value, label]) => <MenuItem key={value} value={value}>{label}</MenuItem>)}</Select></FormControl><div><Button onClick={() => setPaused(!paused)}>{paused ? '继续刷新' : '暂停刷新'}</Button><IconButton aria-label="刷新日志" disabled={Boolean(busy)} onClick={() => void run('logs', query.refresh)}><Icon name="refresh" /></IconButton></div></div>
    {query.error && <Alert severity="error">{query.error}</Alert>}
    {logs.length === 0 ? <EmptyState icon="log" title={level !== 'all' && query.value?.length ? '没有此级别的日志' : '暂无日志'} description={level !== 'all' && query.value?.length ? '切换日志级别可查看其他运行记录。' : '内核启动后的运行记录会显示在这里。'} /> : <Paper className="logs-panel">{logs.map((log, index) => <div key={`${log.time}-${index}`} className="log-entry"><span className="log-time">{formatDate(log.time)}</span><span className={`log-level ${log.level.toLowerCase()}`}>{log.level.toUpperCase()}</span><span className="log-message">{log.message}</span></div>)}</Paper>}
  </>
}

export function SettingsPage({ settings, state, onSave, onNavigate, busy }: {
  settings: Settings; state: VpnState; onSave: (patch: Partial<Settings>) => void; onNavigate: (page: Page) => void; busy: boolean;
}) {
  const transitioning = state.status === 'starting' || state.status === 'stopping'
  return <>
    <SectionHeading>外观</SectionHeading>
    <Paper className="settings-card"><div className="setting-row wrap"><div className="setting-icon"><Icon name="moon" /></div><div className="setting-text"><strong>主题</strong><span>延续熟悉的 Verge 风格</span></div><ToggleButtonGroup value={settings.theme} exclusive size="small" aria-label="界面主题" onChange={(_, theme: Settings['theme'] | null) => theme && onSave({ theme })} disabled={busy}><ToggleButton value="system">跟随系统</ToggleButton><ToggleButton value="light">浅色</ToggleButton><ToggleButton value="dark">深色</ToggleButton></ToggleButtonGroup></div></Paper>
    <SectionHeading>网络</SectionHeading>
    <Paper className="settings-card"><div className="setting-row wrap"><div className="setting-icon"><Icon name="globe" /></div><div className="setting-text"><strong>代理模式</strong><span>规则分流、全局代理或直连</span></div><ModeSelect mode={settings.mode} onChange={mode => onSave({ mode })} disabled={busy || transitioning} /></div><Divider /><div className="setting-row"><div className="setting-icon"><Icon name="connection" /></div><div className="setting-text"><strong>IPv6</strong><span>{locked(state) ? '断开 VPN 后可更改' : '为 VPN 启用 IPv6 路由'}</span></div><Switch checked={settings.ipv6} onChange={(_, ipv6) => onSave({ ipv6 })} disabled={busy || locked(state)} slotProps={{ input: { 'aria-label': '启用 IPv6' } }} /></div></Paper>
    <SectionHeading>诊断</SectionHeading>
    <Paper component="button" className="overview-card" onClick={() => onNavigate('logs')}><div className="overview-icon"><Icon name="log" /></div><div><strong>运行日志</strong><span>查看连接与内核状态</span></div><Icon name="chevron" /></Paper>
    <SectionHeading>关于</SectionHeading>
    <Paper className="about-card"><div className="about-heading"><img src="./icon.png" alt="" width="44" height="44" /><div><Typography variant="h6" component="h2">Clash Verge</Typography><Typography color="text.secondary" variant="body2">0.1.9 · Android 14+</Typography></div></div><Divider /><Typography color="text.secondary" variant="body2">基于 Clash Verge Rev 与 Mihomo 的 Android 客户端。</Typography><Typography color="text.secondary" variant="caption">arm64-v8a / x86_64 · GPL-3.0-only</Typography></Paper>
  </>
}

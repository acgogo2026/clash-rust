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
import type { Connections, Profile, Settings, VpnState } from '../services/types'
import { Icon, type IconName } from './Icon'

const modeLabels = { rule: '规则', global: '全局', direct: '直连' }
const locked = (state: VpnState) => !['stopped', 'error'].includes(state.status)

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

export function HomePage({ state, activeProfile, profiles, settings, rates, connections, connectionError, onNavigate, onConnect, onMode, busy }: {
  state: VpnState; activeProfile?: Profile; profiles: Profile[]; settings: Settings;
  rates: { up: number; down: number }; connections?: Connections; connectionError?: string;
  onNavigate: (page: Page) => void; onConnect: () => void;
  onMode: (mode: Settings['mode']) => void; busy: boolean;
}) {
  const running = state.status === 'running'
  const starting = state.status === 'starting'
  const switching = starting && Boolean(state.switchingProfileId)
  const stopping = state.status === 'stopping'
  const powerBusy = busy || stopping
  const onPower = running || starting || activeProfile ? onConnect : () => onNavigate('profiles')
  const status = switching ? '正在切换订阅' : { stopped: '准备好连接', running: '连接已开启', starting: '正在建立连接', stopping: '正在断开连接', error: '连接未成功' }[state.status]
  return <>
    <Paper className={`connection-card ${running ? 'connected' : ''}`}>
      <div className="connection-card-top"><span className="eyebrow">CLASH VERGE <span>/ ANDROID</span></span><Chip size="small" icon={<Icon name="shield" />} label="VPN" variant="outlined" /></div>
      <div className="connection-card-body"><div><div className="connection-status"><span className={`status-dot ${running ? 'online' : ''}`} /><Typography variant="h5" component="h2">{status}</Typography></div><Typography variant="body2" color="text.secondary">{running ? '网络流量正在由 Mihomo 处理' : switching ? '正在使用所选订阅重新连接，请稍候' : starting ? '请完成系统 VPN 授权，稍候片刻' : activeProfile ? `当前配置：${activeProfile.name}` : '导入一份配置，开始你的第一次连接'}</Typography></div>
        <IconButton className={`power-button ${running ? 'active' : ''}`} aria-label={switching ? '取消切换' : starting ? '取消连接' : running ? '断开 VPN' : '连接 VPN'} onClick={onPower} disabled={powerBusy}>
          {powerBusy || starting ? <CircularProgress size={28} color="inherit" /> : <Icon name="power" sx={{ fontSize: 32 }} />}
        </IconButton>
      </div>
      <Divider />
      <div className="connection-card-bottom"><span><Icon name="clock" fontSize="small" />{running ? elapsed(state.startedAt) : '00:00:00'}</span><span>{modeLabels[settings.mode]}模式</span><Button size="small" onClick={onPower} disabled={powerBusy} endIcon={<Icon name="chevron" fontSize="small" />}>{switching ? '取消切换' : starting ? '取消连接' : running ? '断开连接' : stopping ? '正在断开' : activeProfile ? '开启连接' : '导入订阅'}</Button></div>
    </Paper>
    {connectionError && <Alert severity="error">无法读取流量：{connectionError}</Alert>}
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

export function ProxiesPage({ running, settings, onMode, onNavigate, run, busy }: {
  running: boolean; settings: Settings; onMode: (mode: Settings['mode']) => void;
  onNavigate: (page: Page) => void; run: RunAction; busy?: string;
}) {
  const query = useNativeQuery('getProxies', running, 5000)
  const [search, setSearch] = useState('')
  const [sortOrder, setSortOrder] = useState<ProxySortOrder>('delay')
  const [delays, setDelays] = useState<Record<string, number | 'failed'>>({})
  const [expanded, setExpanded] = useState<string>()
  const [batchProgress, setBatchProgress] = useState<DelayProgress>()
  const [testing, setTesting] = useState<string>()
  const batch = useRef<ReturnType<typeof createDelayBatch> | undefined>(undefined)
  const generation = useRef(0)
  const proxies = query.value?.proxies ?? {}
  const delayFor = (name: string) => delays[name] ?? proxies[name]?.history?.at(-1)?.delay
  const groups = Object.entries(proxies).filter(([name, proxy]) => proxy.all && (settings.mode === 'global' ? name === 'GLOBAL' : name !== 'GLOBAL'))
  const testable = Object.entries(proxies).filter(([, proxy]) => !proxy.all && !['direct', 'reject', 'rejectdrop', 'pass', 'compatible'].includes(proxy.type.toLowerCase())).map(([name]) => name)
  useEffect(() => {
    if (!running) { setDelays({}); setBatchProgress(undefined); setTesting(undefined) }
    return () => {
      ++generation.current
      batch.current?.cancel()
      batch.current = undefined
    }
  }, [running])
  const test = async (names: string[], key: string) => {
    if (!running || busy || batch.current || names.length === 0) return
    const current = ++generation.current
    setTesting(key)
    const task = createDelayBatch(names, async name => (await native.invoke('testProxy', { name })).delay, (progress, result) => {
      if (generation.current !== current) return
      setBatchProgress(progress)
      if (result) setDelays(previous => ({ ...previous, [result.name]: result.delay }))
    })
    batch.current = task
    await task.done
    if (generation.current === current) { batch.current = undefined; setTesting(undefined) }
  }
  const controlsBusy = Boolean(busy || testing)
  return <>
    <div className="toolbar"><ModeSelect mode={settings.mode} onChange={onMode} disabled={controlsBusy} /><IconButton aria-label="刷新代理" onClick={() => void query.refresh()} disabled={!running}><Icon name="refresh" /></IconButton></div>
    {!running ? <EmptyState icon="proxy" title="连接后查看代理" description="先启用 VPN，代理组与节点会从内核实时读取。" action={<Button onClick={() => onNavigate('home')} variant="contained">返回首页</Button>} /> : <>
      <TextField value={search} onChange={event => setSearch(event.target.value)} placeholder="搜索节点或代理组" label="搜索节点" size="small" fullWidth />
      <FormControl size="small" fullWidth><InputLabel id="proxy-sort-label">节点排序</InputLabel><Select labelId="proxy-sort-label" value={sortOrder} label="节点排序" onChange={event => setSortOrder(event.target.value as ProxySortOrder)}><MenuItem value="delay">延迟从低到高</MenuItem><MenuItem value="original">原顺序</MenuItem><MenuItem value="name">名称</MenuItem></Select></FormControl>
      <div className="toolbar"><Typography color="text.secondary" variant="caption">测试连接延迟（ms），不测下载带宽。</Typography>{testing ? <Button color="inherit" onClick={() => batch.current?.cancel()}>取消测试</Button> : <Button variant="outlined" startIcon={<Icon name="speed" />} disabled={controlsBusy || testable.length === 0} onClick={() => void test(testable, 'test:all')}>批量测延迟（{testable.length}）</Button>}</div>
      {batchProgress && <Typography role="status" variant="body2" color="text.secondary">{batchProgress.cancelled ? '已取消' : batchProgress.completed === batchProgress.total ? '测试完成' : '正在测试'} · {batchProgress.completed}/{batchProgress.total} · 成功 {batchProgress.succeeded} · 失败 {batchProgress.failed}</Typography>}
      {query.error && <Alert severity="error">{query.error}</Alert>}
      {query.value && groups.length === 0 && <EmptyState icon="proxy" title="没有代理组" description={settings.mode === 'direct' ? '当前使用直连模式。' : '当前配置没有可供选择的代理组。'} />}
      {!query.value && !query.error && <div className="loading-state"><CircularProgress size={26} /><Typography color="text.secondary">正在读取代理组</Typography></div>}
      {groups.map(([name, group]) => {
        const nodes = sortProxyNames(group.all!.filter(node => !search || name.toLowerCase().includes(search.toLowerCase()) || node.toLowerCase().includes(search.toLowerCase())), sortOrder, delayFor)
        if (nodes.length === 0) return null
        return <Accordion key={name} expanded={Boolean(search) || expanded === name} onChange={(_, open) => setExpanded(open ? name : undefined)} disableGutters className="proxy-group">
          <AccordionSummary expandIcon={<Icon name="expand" />}><div className="group-icon"><Icon name="proxy" /></div><div className="group-title"><strong>{name}</strong><span><Chip label={group.type} size="small" variant="outlined" />{group.now ?? '未选择'}</span></div></AccordionSummary>
          <AccordionDetails><div className="proxy-grid">{nodes.map(name => {
            const proxy = proxies[name]
            const delay = delayFor(name)
            const selected = group.now === name
            const selectable = group.type.toLowerCase() === 'selector'
            return <div key={name} className={`proxy-node ${selected ? 'selected' : ''}`}>
              <button className="proxy-select" disabled={!selectable || controlsBusy} onClick={() => void run('select', async () => { await native.invoke('selectProxy', { group: group.name, name }); await query.refresh() })} aria-pressed={selected} aria-label={`选择 ${name}`}>
                <span className="node-name">{name}</span><span className="node-meta">{proxy?.type ?? 'Proxy'}{selected && <Icon name="check" fontSize="small" />}</span>
              </button>
              <IconButton size="small" aria-label={`测试 ${name} 延迟`} className={`delay-button ${delay === 'failed' ? 'failed' : typeof delay === 'number' && delay > 0 ? 'measured' : ''}`} disabled={controlsBusy} onClick={() => void test([name], `test:${name}`)}>{testing === `test:${name}` ? <CircularProgress size={16} /> : delay === 'failed' ? <span>失败</span> : typeof delay === 'number' && delay > 0 ? <span>{delay}<small> ms</small></span> : <Icon name="speed" fontSize="small" />}</IconButton>
            </div>
          })}</div>{group.type.toLowerCase() !== 'selector' && <Typography className="group-hint" color="text.secondary" variant="caption">该组由内核自动选择节点。</Typography>}</AccordionDetails>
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
  const [editError, setEditError] = useState<string>()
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
  useEffect(() => () => { ++fileRead.current }, [])
  useAndroidBack(() => { if (!busy) { closeImport(); setDeleting(undefined); setEditing(undefined); setExporting(undefined); setExportData(undefined) } }, open || Boolean(deleting) || Boolean(editing) || Boolean(exporting), 1)
  const disabled = Boolean(busy) || locked(state)
  const activationDisabled = Boolean(busy) || state.status === 'starting' || state.status === 'stopping'
  const importProfile = async () => {
    if (readingFile) return
    const invalid = validateImport(name, tab === 'url' ? url : '', tab === 'file' ? content : '')
    if (invalid) { setError(invalid); return }
    setError(undefined)
    const ok = await run('import', async () => {
      await native.invoke('importProfile', { name: name.trim(), ...(tab === 'url' ? isNodeLink(url) ? { content: url.trim() } : { url: url.trim() } : { content }) })
      await refresh()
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
      const text = await file.text()
      if (fileRead.current !== request) return
      setContent(text)
      setName(previous => previous || file.name.replace(/\.(ya?ml|json|txt)$/i, ''))
      setError(undefined)
    } catch {
      if (fileRead.current === request) setError('无法读取文件，请重新选择')
    } finally {
      if (fileRead.current === request) setReadingFile(false)
    }
  }
  const editProfile = async () => {
    const invalid = validateImport(editName, editUrl, 'existing-profile')
    if (invalid || isNodeLink(editUrl)) { setEditError(invalid ?? '订阅地址需要 HTTPS 链接；节点链接请新建导入。'); return }
    setEditError(undefined)
    const ok = await run('edit-profile', async () => {
      await native.invoke('updateProfile', { id: editing!.id, name: editName.trim(), url: editUrl.trim() })
      await refresh()
    }, '配置已保存')
    if (ok) setEditing(undefined)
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
    {locked(state) && <Alert severity="info">连接时切换配置会自动重新连接；导入、编辑和删除仍需先断开 VPN。</Alert>}
    {profiles.length === 0 ? <EmptyState icon="profile" title="还没有订阅" description="导入 HTTPS 订阅、节点链接、Base64 节点列表或 Clash / Mihomo 配置文件。" action={<Button variant="outlined" startIcon={<Icon name="add" />} onClick={() => setOpen(true)} disabled={disabled}>导入第一份配置</Button>} /> : <div className="profile-list">{profiles.map(profile => <Paper key={profile.id} className={`profile-card ${profile.active ? 'active' : ''}`}>
      <div className="profile-card-heading"><div className="profile-icon"><Icon name="profile" /></div><div className="profile-name"><Typography variant="h6" component="h2">{profile.name}</Typography><Typography variant="caption" color="text.secondary">{profile.source ? '远程订阅' : '本地配置'}</Typography></div>{profile.active && <Chip size="small" label="使用中" color="primary" variant="outlined" />}</div>
      <Typography color="text.secondary" variant="caption">更新于 {formatDate(profile.updatedAt)}</Typography>
      <div className="profile-actions"><Button variant={profile.active ? 'text' : 'outlined'} disabled={activationDisabled || profile.active} startIcon={<Icon name={profile.active ? 'check' : 'power'} />} onClick={() => void run('activate', async () => { try { await native.invoke('activateProfile', { id: profile.id }) } finally { await refresh() } }, state.status === 'running' ? '正在切换并重新连接' : '已切换配置')}>{profile.active ? '当前配置' : '使用配置'}</Button><div>{profile.source && <IconButton aria-label={`更新 ${profile.name}`} disabled={disabled} onClick={() => void run(`refresh:${profile.id}`, async () => { await native.invoke('refreshProfile', { id: profile.id }); await refresh() }, '订阅已更新')}>{busy === `refresh:${profile.id}` ? <CircularProgress size={18} /> : <Icon name="refresh" fontSize="small" />}</IconButton>}<IconButton aria-label={`删除 ${profile.name}`} disabled={disabled} onClick={() => setDeleting(profile)}><Icon name="delete" fontSize="small" /></IconButton></div></div>
      <div className="toolbar"><Button size="small" disabled={disabled} onClick={() => { setEditing(profile); setEditName(profile.name); setEditUrl(profile.source ?? ''); setEditError(undefined) }}>编辑订阅</Button><Button size="small" disabled={Boolean(busy)} onClick={() => void loadExport(profile, 'links')}>导出 / 分享</Button></div>
    </Paper>)}</div>}
    <Dialog open={open} onClose={() => !busy && closeImport()} fullWidth maxWidth="sm"><DialogTitle>添加订阅</DialogTitle><DialogContent>
      <Tabs value={tab} onChange={(_, next) => { cancelFileRead(); setTab(next); setError(undefined) }} variant="fullWidth" className="import-tabs"><Tab value="url" label="订阅 / 节点链接" disabled={Boolean(busy)} /><Tab value="file" label="粘贴 / 文件" disabled={Boolean(busy)} /></Tabs>
      <TextField autoFocus fullWidth label="订阅名称" value={name} onChange={event => setName(event.target.value)} margin="normal" disabled={Boolean(busy)} slotProps={{ htmlInput: { maxLength: 120 } }} />
      {tab === 'url' ? <TextField fullWidth label="订阅或节点链接" type="url" value={url} onChange={event => setUrl(event.target.value)} margin="normal" placeholder="https://… 或 vless://…" helperText="HTTPS 订阅可返回 Clash 配置或 Base64 节点列表，也可直接粘贴单个节点链接。" disabled={Boolean(busy)} autoComplete="off" /> : <>
        <input ref={input} hidden type="file" accept=".yaml,.yml,.json,.txt,text/plain,application/yaml,application/json" onChange={event => { void readFile(event.target.files?.[0]); event.target.value = '' }} />
        <Button variant="outlined" fullWidth startIcon={<Icon name="upload" />} onClick={() => input.current?.click()} disabled={Boolean(busy)} sx={{ mt: 1, mb: 1 }}>选择配置或节点文件</Button>
        <TextField fullWidth multiline minRows={7} maxRows={14} label="粘贴节点链接、Base64 或配置" value={content} onChange={event => { cancelFileRead(); setContent(event.target.value) }} margin="normal" disabled={Boolean(busy)} className="yaml-input" helperText={readingFile ? '正在读取文件…' : '节点链接每行一个；支持 Clash / Mihomo YAML 或 JSON。sing-box / Xray JSON 仅导入节点，不保留原路由和 DNS。上限 8 MB。'} />
      </>}
      {error && <Alert severity="error">{error}</Alert>}
    </DialogContent><DialogActions><Button onClick={closeImport} disabled={Boolean(busy)}>取消</Button><Button variant="contained" onClick={() => void importProfile()} disabled={Boolean(busy) || readingFile} startIcon={busy === 'import' || readingFile ? <CircularProgress size={16} color="inherit" /> : <Icon name="add" />}>{readingFile ? '正在读取文件' : busy === 'import' ? '正在导入' : '导入配置'}</Button></DialogActions></Dialog>
    <Dialog open={Boolean(deleting)} onClose={() => !busy && setDeleting(undefined)} fullWidth maxWidth="xs"><DialogTitle>删除配置</DialogTitle><DialogContent><Typography>确定删除「{deleting?.name}」？此操作会移除此设备上保存的配置。</Typography></DialogContent><DialogActions><Button onClick={() => setDeleting(undefined)} disabled={Boolean(busy)}>取消</Button><Button color="error" variant="contained" disabled={Boolean(busy)} onClick={() => deleting && void run('delete', async () => { await native.invoke('deleteProfile', { id: deleting.id }); await refresh(); setDeleting(undefined) }, '已删除配置')}>删除</Button></DialogActions></Dialog>
    <Dialog open={Boolean(editing)} onClose={() => !busy && setEditing(undefined)} fullWidth maxWidth="sm"><DialogTitle>编辑订阅</DialogTitle><DialogContent>
      <TextField autoFocus fullWidth label="订阅名称" value={editName} onChange={event => setEditName(event.target.value)} margin="normal" disabled={disabled} slotProps={{ htmlInput: { maxLength: 120 } }} />
      <TextField fullWidth label="HTTPS 订阅地址（可选）" value={editUrl} onChange={event => setEditUrl(event.target.value)} margin="normal" disabled={disabled} autoComplete="off" helperText="更换地址会下载并验证新配置；清空地址会保留现有内容，转为本地配置。" />
      {editError && <Alert severity="error">{editError}</Alert>}
    </DialogContent><DialogActions><Button onClick={() => setEditing(undefined)} disabled={Boolean(busy)}>取消</Button><Button variant="contained" disabled={disabled} onClick={() => void editProfile()}>保存</Button></DialogActions></Dialog>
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
    {logs.length === 0 ? <EmptyState icon="log" title="暂无日志" description="内核启动后的运行记录会显示在这里。" /> : <Paper className="logs-panel">{logs.map((log, index) => <div key={`${log.time}-${index}`} className="log-entry"><span className="log-time">{formatDate(log.time)}</span><span className={`log-level ${log.level.toLowerCase()}`}>{log.level.toUpperCase()}</span><span className="log-message">{log.message}</span></div>)}</Paper>}
  </>
}

export function SettingsPage({ settings, state, onSave, onNavigate, busy }: {
  settings: Settings; state: VpnState; onSave: (patch: Partial<Settings>) => void; onNavigate: (page: Page) => void; busy: boolean;
}) {
  return <>
    <SectionHeading>外观</SectionHeading>
    <Paper className="settings-card"><div className="setting-row wrap"><div className="setting-icon"><Icon name="moon" /></div><div className="setting-text"><strong>主题</strong><span>延续熟悉的 Verge 风格</span></div><ToggleButtonGroup value={settings.theme} exclusive size="small" aria-label="界面主题" onChange={(_, theme: Settings['theme'] | null) => theme && onSave({ theme })} disabled={busy}><ToggleButton value="system">跟随系统</ToggleButton><ToggleButton value="light">浅色</ToggleButton><ToggleButton value="dark">深色</ToggleButton></ToggleButtonGroup></div></Paper>
    <SectionHeading>网络</SectionHeading>
    <Paper className="settings-card"><div className="setting-row wrap"><div className="setting-icon"><Icon name="globe" /></div><div className="setting-text"><strong>代理模式</strong><span>规则分流、全局代理或直连</span></div><ModeSelect mode={settings.mode} onChange={mode => onSave({ mode })} disabled={busy} /></div><Divider /><div className="setting-row"><div className="setting-icon"><Icon name="connection" /></div><div className="setting-text"><strong>IPv6</strong><span>{locked(state) ? '断开 VPN 后可更改' : '为 VPN 启用 IPv6 路由'}</span></div><Switch checked={settings.ipv6} onChange={(_, ipv6) => onSave({ ipv6 })} disabled={busy || locked(state)} slotProps={{ input: { 'aria-label': '启用 IPv6' } }} /></div></Paper>
    <SectionHeading>诊断</SectionHeading>
    <Paper component="button" className="overview-card" onClick={() => onNavigate('logs')}><div className="overview-icon"><Icon name="log" /></div><div><strong>运行日志</strong><span>查看连接与内核状态</span></div><Icon name="chevron" /></Paper>
    <SectionHeading>关于</SectionHeading>
    <Paper className="about-card"><img src="./icon.png" alt="Clash Verge 图标" /><Typography variant="h6" component="h2">Clash Verge · Android</Typography><Typography color="text.secondary" variant="body2">0.1.4 · Android 14+</Typography><Typography color="text.secondary" variant="body2">arm64-v8a / x86_64 · Mihomo</Typography><Divider sx={{ width: '100%', my: 2 }} /><Typography color="text.secondary" variant="caption">基于 Clash Verge Rev 的 Android 移植版本。<br />使用 Android VPN 服务管理设备流量。<br />GPL-3.0-only</Typography></Paper>
  </>
}

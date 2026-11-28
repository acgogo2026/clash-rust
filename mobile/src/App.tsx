import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  Alert, BottomNavigation, BottomNavigationAction, Box, Button, Chip,
  CircularProgress, CssBaseline, IconButton, Paper, Snackbar, ThemeProvider,
  Typography, createTheme, useMediaQuery,
} from '@mui/material'
import { Icon, type IconName } from './components/Icon'
import { HomePage, ProxiesPage, ProfilesPage, ConnectionsPage, LogsPage, SettingsPage } from './components/Pages'
import { native } from './services/native'
import { formatBytes } from './services/format'
import { useNativeQuery } from './services/use-native-query'
import { useAndroidBack } from './services/use-android-back'
import type { Settings, VpnState } from './services/types'

export type Page = 'home' | 'proxies' | 'profiles' | 'connections' | 'logs' | 'settings'
export type RunAction = (key: string, action: () => Promise<unknown>, success?: string) => Promise<boolean>
const pages: { id: Page; label: string; icon: IconName; description: string }[] = [
  { id: 'home', label: '首页', icon: 'home', description: '连接状态与实时流量' },
  { id: 'proxies', label: '代理', icon: 'proxy', description: '节点列表与线路管理' },
  { id: 'profiles', label: '订阅', icon: 'profile', description: '管理订阅与本地配置' },
  { id: 'connections', label: '连接', icon: 'connection', description: '查看当前网络连接' },
  { id: 'logs', label: '日志', icon: 'log', description: '查看内核运行记录' },
  { id: 'settings', label: '设置', icon: 'settings', description: '外观、网络与应用信息' },
]
const initialSettings: Settings = { mode: 'rule', theme: 'system', ipv6: false }

export function App() {
  const [page, setPage] = useState<Page>('home')
  useAndroidBack(() => setPage('home'), page !== 'home')
  const [busy, setBusy] = useState<string>()
  const operation = useRef(false)
  const [disconnecting, setDisconnecting] = useState(false)
  const disconnectPending = useRef(false)
  const [notice, setNotice] = useState<{ message: string; severity: 'error' | 'success' }>()
  const stateQuery = useNativeQuery('getState', true, 1500)
  const settingsQuery = useNativeQuery('getSettings')
  const profilesQuery = useNativeQuery('listProfiles')
  const state: VpnState = stateQuery.value ?? { status: 'stopped' }
  const settings = settingsQuery.value ?? initialSettings
  const profiles = profilesQuery.value ?? []
  const refreshProfiles = useCallback(async () => {
    await Promise.all([profilesQuery.refresh(), stateQuery.refresh()])
  }, [profilesQuery.refresh, stateQuery.refresh])
  const running = state.status === 'running'
  useEffect(() => {
    if (state.activeProfileId) void profilesQuery.refresh()
  }, [state.activeProfileId, profilesQuery.refresh])
  const connectionScope = `${state.activeProfileId ?? ''}:${state.startedAt ?? ''}`
  const connectionsQuery = useNativeQuery('getConnections', running, 2000, connectionScope)
  const [rates, setRates] = useState({ up: 0, down: 0 })
  const previous = useRef<{ time: number; up: number; down: number; scope: string } | undefined>(undefined)
  const systemDark = useMediaQuery('(prefers-color-scheme: dark)')
  const dark = settings.theme === 'dark' || (settings.theme === 'system' && systemDark)
  const theme = useMemo(() => createTheme({
    palette: {
      mode: dark ? 'dark' : 'light',
      primary: { main: dark ? '#8bb6ef' : '#245b9e' },
      info: { main: dark ? '#8bb6ef' : '#245b9e' },
      success: { main: dark ? '#79cfa7' : '#17724f' },
      error: { main: dark ? '#f09b9b' : '#b44242' },
      background: { default: dark ? '#111820' : '#f3f5f8', paper: dark ? '#18212d' : '#ffffff' },
      text: { primary: dark ? '#e7edf5' : '#1f2937', secondary: dark ? '#a2afc0' : '#637184' },
      divider: dark ? '#2c3949' : '#dce3eb',
    },
    shape: { borderRadius: 12 },
    typography: {
      fontFamily: '-apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", Roboto, sans-serif',
      fontSize: 14,
      h4: { fontSize: '1.625rem', fontWeight: 650, lineHeight: 1.35 },
      h5: { fontSize: '1.375rem', fontWeight: 600, lineHeight: 1.4 },
      h6: { fontSize: '1rem', fontWeight: 600, lineHeight: 1.5 },
      body2: { fontSize: '0.875rem', lineHeight: 1.7 },
      caption: { fontSize: '0.75rem', lineHeight: 1.6 },
      button: { textTransform: 'none', fontWeight: 600 },
    },
    components: {
      MuiPaper: { defaultProps: { elevation: 0 }, styleOverrides: { root: { backgroundImage: 'none' } } },
      MuiButton: { defaultProps: { disableElevation: true }, styleOverrides: { root: { minHeight: 44, borderRadius: 8, fontSize: 13 } } },
      MuiIconButton: { styleOverrides: { root: { minWidth: 44, minHeight: 44 } } },
      MuiChip: { styleOverrides: { root: { borderRadius: 6, fontSize: 12 } } },
      MuiDialog: { styleOverrides: { paper: { borderRadius: 12, border: '1px solid', borderColor: dark ? '#2c3949' : '#dce3eb', boxShadow: '0 16px 64px #00000026' } } },
      MuiDialogTitle: { styleOverrides: { root: { fontSize: 18, fontWeight: 600 } } },
      MuiToggleButton: { styleOverrides: { root: { textTransform: 'none', minHeight: 44, fontSize: 13 } } },
      MuiOutlinedInput: { styleOverrides: { root: { borderRadius: 8, fontSize: 14 } } },
      MuiFormHelperText: { styleOverrides: { root: { marginLeft: 0, marginRight: 0, fontSize: 12, lineHeight: 1.7 } } },
      MuiTab: { styleOverrides: { root: { minHeight: 48, fontSize: 13, minWidth: 0, textTransform: 'none' } } },
      MuiAlert: { styleOverrides: { root: { borderRadius: 8, fontSize: 13, lineHeight: 1.7, overflowWrap: 'anywhere' } } },
    },
  }), [dark])

  useEffect(() => {
    document.documentElement.dataset.theme = dark ? 'dark' : 'light'
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content', dark ? '#111820' : '#f3f5f8')
  }, [dark])

  useEffect(() => {
    const data = connectionsQuery.value
    if (!running || !data || connectionsQuery.error) {
      previous.current = undefined
      setRates({ up: 0, down: 0 })
      return
    }
    const now = Date.now()
    const old = previous.current
    if (old && old.scope === connectionScope && now > old.time) {
      const seconds = (now - old.time) / 1000
      setRates({ up: Math.max(0, (data.uploadTotal - old.up) / seconds), down: Math.max(0, (data.downloadTotal - old.down) / seconds) })
    } else setRates({ up: 0, down: 0 })
    previous.current = { time: now, up: data.uploadTotal, down: data.downloadTotal, scope: connectionScope }
  }, [connectionsQuery.value, connectionsQuery.error, running, connectionScope])

  const run: RunAction = useCallback(async (key, action, success) => {
    if (operation.current) return false
    operation.current = true
    setBusy(key)
    try {
      await action()
      if (success) setNotice({ message: success, severity: 'success' })
      return true
    } catch (error) {
      setNotice({ message: error instanceof Error ? error.message : String(error), severity: 'error' })
      return false
    } finally {
      operation.current = false
      setBusy(undefined)
    }
  }, [])

  const saveSettings = async (patch: Partial<Settings>) => {
    await run('settings', async () => {
      await native.invoke('saveSettings', patch)
      await settingsQuery.refresh()
    })
  }
  const connect = async () => {
    if (running || state.status === 'starting') {
      if (disconnectPending.current) return
      disconnectPending.current = true
      setDisconnecting(true)
      try {
        await native.invoke('stop')
        await stateQuery.refresh()
      } catch (error) {
        setNotice({ message: error instanceof Error ? error.message : String(error), severity: 'error' })
      } finally {
        disconnectPending.current = false
        setDisconnecting(false)
      }
      return
    }
    await run('vpn', async () => {
      await native.invoke('start')
      await stateQuery.refresh()
    })
  }
  const current = pages.find(item => item.id === page)!
  const activeProfile = profiles.find(profile => state.activeProfileId ? profile.id === state.activeProfileId : profile.active)
  const stateLabel = state.switchingProfileId ? '正在切换订阅'
    : { stopped: '未连接', starting: '正在连接', running: '已连接', stopping: '正在断开', error: '连接失败' }[state.status]
  const mobilePage = page === 'logs' ? 'settings' : page

  return <ThemeProvider theme={theme}>
    <CssBaseline />
    <div className="app-shell">
      <aside className="sidebar">
        <div className="brand"><img src="./icon.png" alt="" /><div><strong>Clash Verge</strong><span>网络连接管理</span></div></div>
        <nav aria-label="主导航" className="side-nav">{pages.map(item => <Button key={item.id} fullWidth onClick={() => setPage(item.id)} startIcon={<Icon name={item.icon} />} className={page === item.id ? 'nav-button selected' : 'nav-button'} aria-current={page === item.id ? 'page' : undefined}>{item.label}</Button>)}</nav>
        <div className="sidebar-footer">
          <div className="sidebar-rate"><span><Icon name="up" fontSize="small" /> 上传</span><strong>{formatBytes(rates.up, '/s')}</strong></div>
          <div className="sidebar-rate"><span><Icon name="down" fontSize="small" /> 下载</span><strong>{formatBytes(rates.down, '/s')}</strong></div>
          <div className="sidebar-status"><span className={`status-dot ${running ? 'online' : ''}`} />{stateLabel}<span className="mono">Mihomo</span></div>
        </div>
      </aside>
      <main className="main">
        <header className="page-header">
          <div><span className="page-brand">CLASH VERGE</span><Typography component="h1" variant="h4">{current.label}</Typography><Typography variant="body2" color="text.secondary" className="page-description">{current.description}</Typography></div>
          <div className="header-actions"><Chip className={`header-status ${running ? 'online' : ''}`} size="small" label={stateLabel} variant="outlined" /><IconButton aria-label="查看日志" onClick={() => setPage('logs')}><Icon name="log" /></IconButton></div>
        </header>
        <div className="page-content">
          {!native.isNative && <Alert severity="info" icon={<Icon name="info" />} className="preview-banner">浏览器预览，VPN 需要 Android 应用。</Alert>}
          {(stateQuery.error || settingsQuery.error || profilesQuery.error) && <Alert severity="error" action={<Button color="inherit" onClick={() => { void stateQuery.refresh(); void settingsQuery.refresh(); void profilesQuery.refresh() }}>重试</Button>}>{stateQuery.error || settingsQuery.error || profilesQuery.error}</Alert>}
          {state.error && <Alert severity="error">{state.error}</Alert>}
          {state.warning && <Alert severity="warning">{state.warning}</Alert>}
          {page === 'home' && <HomePage state={state} activeProfile={activeProfile} profiles={profiles} settings={settings} rates={rates} connections={connectionsQuery.value} connectionError={connectionsQuery.error} onNavigate={setPage} onConnect={connect} onMode={mode => saveSettings({ mode })} busy={Boolean(busy)} disconnecting={disconnecting} />}
          {page === 'proxies' && <ProxiesPage key={`${state.status}:${state.activeProfileId ?? ''}:${state.startedAt ?? ''}`} state={state} settings={settings} onMode={mode => saveSettings({ mode })} onNavigate={setPage} run={run} busy={busy} />}
          {page === 'profiles' && <ProfilesPage profiles={profiles} state={state} refresh={refreshProfiles} run={run} busy={busy} />}
          {page === 'connections' && <ConnectionsPage running={running} data={connectionsQuery.value} error={connectionsQuery.error} refresh={connectionsQuery.refresh} run={run} busy={busy} />}
          {page === 'logs' && <LogsPage run={run} busy={busy} />}
          {page === 'settings' && <SettingsPage settings={settings} state={state} onSave={saveSettings} onNavigate={setPage} busy={Boolean(busy)} />}
        </div>
        <footer className="content-footer">Clash Verge <span>·</span> Android <span>·</span> 基于 Mihomo</footer>
      </main>
      <Paper className="bottom-nav" component="nav" aria-label="手机导航"><BottomNavigation value={mobilePage} showLabels onChange={(_, value: Page) => setPage(value)}>{pages.filter(item => item.id !== 'logs').map(item => <BottomNavigationAction key={item.id} value={item.id} label={item.label} icon={<Icon name={item.icon} />} />)}</BottomNavigation></Paper>
    </div>
    <Snackbar open={Boolean(notice)} autoHideDuration={notice?.severity === 'success' ? 4000 : null} onClose={() => setNotice(undefined)} anchorOrigin={{ vertical: 'top', horizontal: 'center' }}><Alert severity={notice?.severity ?? 'error'} variant="filled" onClose={() => setNotice(undefined)} sx={{ width: '100%', maxWidth: 560 }}>{notice?.message}</Alert></Snackbar>
    {busy && <Box className="global-progress" role="status" aria-label="正在处理"><CircularProgress size={14} color="inherit" /><Typography variant="caption">正在处理</Typography></Box>}
  </ThemeProvider>
}

export interface VpnState {
  warning?: string
  status: 'stopped' | 'starting' | 'running' | 'stopping' | 'error'
  error?: string
  activeProfileId?: string
  switchingProfileId?: string
  startedAt?: number
}

export interface Profile {
  id: string
  name: string
  source?: string
  updatedAt: number
  active: boolean
}

export interface Settings {
  mode: 'rule' | 'global' | 'direct'
  theme: 'system' | 'light' | 'dark'
  ipv6: boolean
}

export interface Proxy {
  name: string
  type: string
  now?: string
  all?: string[]
  history?: { time: string; delay: number }[]
  alive?: boolean
  testable?: boolean
  testError?: string
}

export interface Connection {
  id: string
  metadata: {
    network?: string
    type?: string
    host?: string
    destinationIP?: string
    destinationPort?: string
    sourceIP?: string
  }
  upload: number
  download: number
  start: string
  chains?: string[]
  rule?: string
  rulePayload?: string
}

export interface Connections {
  uploadTotal: number
  downloadTotal: number
  connections: Connection[] | null
}

export interface LogEntry {
  time: number | string
  level: string
  message: string
}

export interface NativeMethods {
  getState: { params: undefined; result: VpnState }
  listProfiles: { params: undefined; result: Profile[] }
  getProfile: { params: { id: string }; result: { id: string; name: string; url: string; content: string } }
  importProfile: { params: { name: string; url?: string; content?: string }; result: Profile }
  refreshProfile: { params: { id: string }; result: Profile }
  updateProfile: { params: { id: string; name: string; url?: string; content?: string }; result: Profile }
  exportProfile: { params: { id: string; format: 'yaml' | 'links' }; result: { name: string; content: string } }
  saveExport: { params: { name: string; content: string }; result: void }
  activateProfile: { params: { id: string }; result: VpnState }
  deleteProfile: { params: { id: string; stopActive?: boolean }; result: void }
  start: { params: undefined; result: void }
  stop: { params: undefined; result: void }
  getProxies: { params: undefined; result: { proxies: Record<string, Proxy>; offline?: boolean; profileId?: string; unavailableProviders?: string[]; unavailableGroups?: string[]; providerCount?: number } }
  selectProxy: { params: { group: string; name: string }; result: void }
  testProxy: { params: { name: string; profileId?: string }; result: { delay: number } }
  prepareProxyTests: { params: { profileId?: string }; result: NativeMethods['getProxies']['result'] }
  cancelProxyTests: { params: undefined; result: void }
  getConnections: { params: undefined; result: Connections }
  closeConnection: { params: { id: string }; result: void }
  getLogs: { params: undefined; result: LogEntry[] }
  getSettings: { params: undefined; result: Settings }
  saveSettings: { params: Partial<Settings>; result: void }
}

export function formatBytes(value: number, suffix = '') {
  if (!Number.isFinite(value) || value <= 0) return `0 B${suffix}`
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  const exponent = Math.max(0, Math.min(Math.floor(Math.log(value) / Math.log(1024)), units.length - 1))
  const amount = value / 1024 ** exponent
  return `${amount.toFixed(exponent === 0 ? 0 : amount >= 100 ? 0 : 1)} ${units[exponent]}${suffix}`
}

export function formatDate(value: string | number) {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? String(value) : date.toLocaleString('zh-CN', { hour12: false })
}

export function elapsed(start?: number) {
  if (!start) return '00:00:00'
  const seconds = Math.max(0, Math.floor((Date.now() - start) / 1000))
  return [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, seconds % 60]
    .map(value => String(value).padStart(2, '0')).join(':')
}

export function isNodeLink(value: string) {
  return /^(ss|ssr|vmess|vless|trojan|hysteria2|hy2|tuic|anytls):\/\//i.test(value.trim())
}

export function validateImport(name: string, url: string, content: string) {
  if (!name.trim()) return '请输入订阅名称'
  if (name.trim().length > 120) return '订阅名称不能超过 120 个字符'
  if (!url.trim() && !content.trim()) return '请输入订阅链接、节点链接或配置内容'
  if (url.trim()) {
    if (isNodeLink(url)) return null
    try {
      const parsed = new URL(url.trim())
      if (parsed.protocol !== 'https:' || parsed.username || parsed.password) {
        return '请使用不含用户名和密码的 HTTPS 订阅链接'
      }
    } catch {
      return '请输入有效的 HTTPS 订阅链接'
    }
  }
  return null
}

import type { NativeMethods, Settings } from './types'

export interface NativeHost {
  VergeNative?: { request(id: string, method: string, paramsJson: string): void }
  __vergeResolve?: (id: string, json: string) => void
}

declare global {
  interface Window extends NativeHost {}
}

type PendingRequest = {
  resolve: (value: unknown) => void
  reject: (error: Error) => void
  timer: ReturnType<typeof setTimeout>
}

const ANDROID_REQUIRED = '此功能需要在 Android 应用中使用。浏览器仅用于界面预览。'

export function createNativeClient(host: NativeHost, timeout = 45_000) {
  const pending = new Map<string, PendingRequest>()
  let nextId = 0
  let previewSettings: Settings = { mode: 'rule', theme: 'system', ipv6: false }

  host.__vergeResolve = (id, json) => {
    const request = pending.get(id)
    if (!request) return
    pending.delete(id)
    clearTimeout(request.timer)
    try {
      const response: unknown = JSON.parse(json)
      if (typeof response !== 'object' || response === null || !('ok' in response)) {
        throw new Error('Android 返回了无效响应')
      }
      if (response.ok === true) {
        request.resolve('data' in response ? response.data : undefined)
      } else {
        request.reject(new Error('error' in response ? String(response.error) : 'Android 操作失败'))
      }
    } catch (error) {
      request.reject(error instanceof Error ? error : new Error(String(error)))
    }
  }

  async function invoke<M extends keyof NativeMethods>(
    method: M,
    ...args: NativeMethods[M]['params'] extends undefined
      ? [params?: undefined]
      : [params: NativeMethods[M]['params']]
  ): Promise<NativeMethods[M]['result']> {
    const params = args[0]
    if (!host.VergeNative) {
      const reads: Record<string, unknown> = {
        getState: { status: 'stopped' },
        listProfiles: [],
        getProxies: { proxies: {}, offline: true },
        getConnections: { uploadTotal: 0, downloadTotal: 0, connections: [] },
        getLogs: [],
        getSettings: previewSettings,
      }
      if (method in reads) return reads[method] as NativeMethods[M]['result']
      if (method === 'saveSettings' && params && 'theme' in params && Object.keys(params).length === 1) {
        previewSettings = { ...previewSettings, theme: params.theme as Settings['theme'] }
        return undefined as NativeMethods[M]['result']
      }
      throw new Error(ANDROID_REQUIRED)
    }
    const transport = host.VergeNative
    return new Promise((resolve, reject) => {
      const id = `${Date.now()}-${++nextId}`
      const timer = setTimeout(() => {
        pending.delete(id)
        reject(new Error('Android 响应超时，请检查应用状态后重试'))
      }, method === 'start' || method === 'saveExport' ? Math.max(timeout, 180_000)
        : method === 'importProfile' || method === 'refreshProfile' || method === 'updateProfile' ? Math.max(timeout, 90_000) : timeout)
      pending.set(id, { resolve: value => resolve(value as NativeMethods[M]['result']), reject, timer })
      try {
        transport.request(id, method, JSON.stringify(params ?? {}))
      } catch (error) {
        clearTimeout(timer)
        pending.delete(id)
        reject(error)
      }
    })
  }

  return { invoke, isNative: Boolean(host.VergeNative) }
}

export const native = createNativeClient(typeof window === 'undefined' ? {} : window)

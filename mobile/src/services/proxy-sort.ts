export type ProxySortOrder = 'original' | 'delay' | 'name'

const names = new Intl.Collator('zh-CN', { numeric: true, sensitivity: 'base' })

export function sortProxyNames(
  nodes: readonly string[],
  order: ProxySortOrder,
  delayFor: (name: string) => number | 'failed' | undefined,
): string[] {
  if (order === 'original') return [...nodes]
  if (order === 'name') return [...nodes].sort(names.compare)
  return nodes.map((name, index) => {
    const delay = delayFor(name)
    return { name, index, delay: typeof delay === 'number' && Number.isFinite(delay) && delay > 0 ? delay : Infinity }
  }).sort((a, b) => a.delay === b.delay ? a.index - b.index : a.delay - b.delay).map(node => node.name)
}

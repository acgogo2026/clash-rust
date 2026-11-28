import { createHash, randomUUID } from 'node:crypto'
import { mkdir, readFile, rename, rm, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = fileURLToPath(new URL('../', import.meta.url))
const manifest = JSON.parse(await readFile(new URL('geodata-manifest.json', import.meta.url), 'utf8'))
const destination = path.join(root, 'android', 'app', 'src', 'main', 'assets', 'geodata')
const cache = path.join(root, '.cache', 'geodata')
const sha256 = data => createHash('sha256').update(data).digest('hex')
await mkdir(destination, { recursive: true })
await mkdir(cache, { recursive: true })

async function install(file, data) {
  const temporary = path.join(cache, `${file}.${randomUUID()}.tmp`)
  try {
    await writeFile(temporary, data, { flag: 'wx' })
    await rename(temporary, path.join(destination, file))
  } finally {
    await rm(temporary, { force: true })
  }
}

for (const asset of Object.values(manifest.assets)) {
  try {
    const cached = await readFile(path.join(destination, asset.file))
    if (cached.length === asset.size && sha256(cached) === asset.sha256) {
      console.log(`Verified geodata: ${asset.file}`)
      continue
    }
  } catch (error) {
    if (error.code !== 'ENOENT') throw error
  }
  const sources = [
    `https://raw.githubusercontent.com/${manifest.repository}/${manifest.sourceCommit}/${asset.source}`,
    `https://cdn.jsdelivr.net/gh/${manifest.repository}@${manifest.sourceCommit}/${asset.source}`,
    `https://api.github.com/repos/${manifest.repository}/contents/${asset.source}?ref=${manifest.sourceCommit}`,
  ]
  let downloaded = false
  const errors = []
  for (const url of sources) {
    try {
      console.log(`Downloading geodata: ${asset.file}`)
      const response = await fetch(url, {
        headers: { Accept: 'application/vnd.github.raw+json' },
        signal: AbortSignal.timeout(120_000),
      })
      if (!response.ok) throw new Error(`HTTP ${response.status}`)
      const data = Buffer.from(await response.arrayBuffer())
      if (data.length !== asset.size || sha256(data) !== asset.sha256) {
        throw new Error(`Checksum or size mismatch for ${asset.file}`)
      }
      await install(asset.file, data)
      downloaded = true
      break
    } catch (error) {
      errors.push(`${new URL(url).hostname}: ${error.message}`)
    }
  }
  if (!downloaded) throw new Error(`Cannot prepare ${asset.file}: ${errors.join('; ')}`)
}

const checksums = Object.entries(manifest.assets).map(([key, asset]) => `${key}=${asset.sha256}`).join('\n')
await install('checksums.properties', `${checksums}\n`)
await install('NOTICE.md', await readFile(path.join(root, 'THIRD_PARTY_NOTICES.md')))
await install('COPYING', await readFile(path.join(root, '..', 'LICENSE')))
console.log(`Prepared geodata from ${manifest.repository}@${manifest.sourceCommit}`)

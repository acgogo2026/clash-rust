import { createHash } from 'node:crypto'
import { spawnSync } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdir, readFile, rename, rm, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = fileURLToPath(new URL('../', import.meta.url))
const workspace = path.resolve(root, '..')
const manifestText = (await readFile(new URL('core-manifest.json', import.meta.url), 'utf8')).replaceAll('\r\n', '\n')
const manifest = JSON.parse(manifestText)
const patch = (await readFile(new URL(manifest.patch, import.meta.url), 'utf8')).replaceAll('\r\n', '\n')
const sha256 = data => createHash('sha256').update(data).digest('hex')
if (sha256(patch) !== manifest.patchSha256) throw new Error('Core source patch checksum mismatch')
const requested = process.argv.slice(2)
const architectures = requested.length ? requested : Object.keys(manifest.assets)
for (const abi of architectures) {
  if (!manifest.assets[abi]) throw new Error(`Unsupported ABI: ${abi}`)
}

const nativeDir = path.join(root, 'android', 'app', 'src', 'main', 'jniLibs')
const receiptPath = path.join(nativeDir, 'core-build.json')
const recipeSha256 = sha256(manifestText)
let previous
try {
  previous = JSON.parse(await readFile(receiptPath, 'utf8'))
} catch (error) {
  if (error.code !== 'ENOENT' && !(error instanceof SyntaxError)) throw error
}
const verified = {}
if (previous?.recipeSha256 === recipeSha256) {
  for (const [abi, record] of Object.entries(previous.assets ?? {})) {
    if (!manifest.assets[abi]) continue
    try {
      if (sha256(await readFile(path.join(nativeDir, abi, 'libmihomo.so'))) === record.binarySha256) {
        verified[abi] = record
      }
    } catch (error) {
      if (error.code !== 'ENOENT') throw error
    }
  }
}
const pending = architectures.filter(abi => !verified[abi])
if (pending.length === 0) {
  console.log(`Verified patched Mihomo ${manifest.version}: ${architectures.join(', ')}`)
  process.exit(0)
}

// A failed source build must never leave an earlier core certified for packaging.
await rm(receiptPath, { force: true })
const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT || path.join(workspace, '.tools', 'android-sdk')
const ndk = path.join(sdk, 'ndk', manifest.ndkVersion)
const host = { win32: 'windows-x86_64', linux: 'linux-x86_64', darwin: 'darwin-x86_64' }[process.platform]
if (!host) throw new Error(`Unsupported build host: ${process.platform}`)
const compiler = path.join(ndk, 'toolchains', 'llvm', 'prebuilt', host, 'bin', process.platform === 'win32' ? 'clang.exe' : 'clang')
if (!existsSync(compiler)) throw new Error(`Install Android NDK ${manifest.ndkVersion} in ${sdk}`)
const env = {
  ...process.env,
  GOTELEMETRY: 'off',
  GOTOOLCHAIN: 'local',
  GOMODCACHE: path.join(workspace, '.cache', 'gomod'),
  GOCACHE: path.join(workspace, '.cache', 'gobuild'),
}
function run(command, args, cwd = workspace, overrides = {}, capture = false) {
  const result = spawnSync(command, args, {
    cwd,
    env: { ...env, ...overrides },
    encoding: 'utf8',
    stdio: capture ? ['ignore', 'pipe', 'inherit'] : 'inherit',
  })
  if (result.error) throw result.error
  if (result.status !== 0) throw new Error(`${command} failed with exit code ${result.status}`)
  return result.stdout?.trim()
}
const goVersion = run('go', ['env', 'GOVERSION'], workspace, {}, true)
if (goVersion !== manifest.goVersion) throw new Error(`Use ${manifest.goVersion}; found ${goVersion}`)
const source = path.join(workspace, '.cache', 'mihomo-source')
await mkdir(path.dirname(source), { recursive: true })
if (!existsSync(source)) {
  run('git', [...(process.platform === 'win32' ? ['-c', 'http.sslBackend=openssl'] : []), 'clone', '--depth', '1', '--branch', manifest.sourceTag,
    `https://github.com/${manifest.repository}.git`, source])
}
if (run('git', ['rev-parse', 'HEAD'], source, {}, true) !== manifest.sourceCommit) {
  throw new Error(`Core source must be exactly ${manifest.sourceCommit}; inspect ${source}`)
}
const target = 'listener/sing_tun/server_android.go'
const original = run('git', ['show', `HEAD:${target}`], source, {}, true)
const originalText = `${original}\n`
const patchNeedle = 'func (l *Listener) buildAndroidRules(tunOptions *tun.Options) error {\n'
const patchedText = originalText.replace(patchNeedle, `${patchNeedle}\t// VpnService owns routing for an inherited descriptor; an unprivileged app\n\t// cannot read Android's system package database.\n\tif tunOptions.FileDescriptor > 0 && !tunOptions.AutoRoute {\n\t\treturn nil\n\t}\n`)
if (originalText === patchedText) throw new Error('Pinned Mihomo source no longer matches the patch')
const changed = run('git', ['diff', '--name-only', 'HEAD'], source, {}, true)
if (changed && changed !== target) throw new Error('Unexpected local modifications in core source')
if (run('git', ['ls-files', '--others', '--exclude-standard'], source, {}, true)) {
  throw new Error('Unexpected untracked files in core source')
}
const actualText = (await readFile(path.join(source, target), 'utf8')).replaceAll('\r\n', '\n')
if (actualText === originalText) {
  run('git', ['apply', fileURLToPath(new URL(manifest.patch, import.meta.url))], source)
} else if (actualText !== patchedText) {
  throw new Error('Core source contains an unrecognized patch')
}
run('go', ['mod', 'download'], source)
run('go', ['mod', 'verify'], source)
for (const abi of pending) {
  const asset = manifest.assets[abi]
  const destination = path.join(nativeDir, abi)
  await mkdir(destination, { recursive: true })
  const temporary = path.join(destination, 'libmihomo.so.tmp')
  console.log(`Building patched ${manifest.version} for ${abi}`)
  run('go', ['build', '-mod=readonly', '-tags', manifest.buildTags, '-trimpath', '-buildvcs=false', '-ldflags',
    `-s -w -buildid= -X github.com/metacubex/mihomo/constant.Version=${manifest.version} -extldflags=-Wl,-z,max-page-size=16384`,
    '-o', temporary, '.'], source, {
    GOOS: 'android', GOARCH: asset.goArch, CGO_ENABLED: '1',
    CC: `"${compiler}" --target=${asset.compilerTarget}`,
  })
  const binary = await readFile(temporary)
  if (binary.subarray(0, 4).toString('hex') !== '7f454c46' || binary[4] !== 2
      || binary[5] !== 1 || binary.readUInt16LE(18) !== asset.elfMachine) {
    throw new Error(`Unexpected ELF architecture for ${abi}`)
  }
  verified[abi] = { binarySha256: sha256(binary) }
  await rename(temporary, path.join(destination, 'libmihomo.so'))
}
await mkdir(nativeDir, { recursive: true })
await writeFile(receiptPath, `${JSON.stringify({
  recipeSha256,
  sourceCommit: manifest.sourceCommit,
  patchSha256: manifest.patchSha256,
  goVersion,
  ndkVersion: manifest.ndkVersion,
  assets: verified,
}, null, 2)}\n`)
console.log(`Built and verified patched core: ${architectures.join(', ')}`)

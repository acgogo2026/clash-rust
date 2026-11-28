import { existsSync } from 'node:fs'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import path from 'node:path'

const root = fileURLToPath(new URL('../', import.meta.url))
const workspace = path.resolve(root, '..')
const android = path.join(root, 'android')
const env = { ...process.env }
const localSdk = path.join(workspace, '.tools', 'android-sdk')
if (!env.ANDROID_HOME && existsSync(localSdk)) env.ANDROID_HOME = localSdk
if (!env.ANDROID_HOME && !env.ANDROID_SDK_ROOT && !existsSync(path.join(android, 'local.properties'))) {
  throw new Error('Set ANDROID_HOME to your Android SDK. See mobile/README.md for required SDK packages.')
}
if (process.platform === 'win32' && !env.JAVA_HOME) {
  throw new Error('Set JAVA_HOME to a JDK 17 installation before building Android.')
}
env.GRADLE_USER_HOME ??= path.join(workspace, '.cache', 'gradle')

function run(command, args, cwd = root) {
  const result = spawnSync(command, args, {
    cwd,
    env,
    stdio: 'inherit',
  })
  if (result.error) throw result.error
  if (result.status !== 0) process.exit(result.status ?? 1)
}

run(process.execPath, ['scripts/prepare-core.mjs'])
run(process.execPath, ['scripts/prepare-geodata.mjs'])
run(process.execPath, ['node_modules/typescript/bin/tsc', '--noEmit'])
run(process.execPath, ['node_modules/vite/bin/vite.js', 'build'])
const java = env.JAVA_HOME
  ? path.join(env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java')
  : 'java'
const localLauncher = path.join(workspace, '.tools', 'gradle-8.11.1', 'lib', 'gradle-gradle-cli-main-8.11.1.jar')
const local = existsSync(localLauncher)
const launcher = local ? localLauncher : path.join(android, 'gradle', 'wrapper', 'gradle-wrapper.jar')
run(java, ['-classpath', launcher, local ? 'org.gradle.launcher.GradleMain' : 'org.gradle.wrapper.GradleWrapperMain',
  'testDebugUnitTest', 'lintDebug', 'assembleDebug', '--console=plain'], android)
console.log(`APK: ${path.join(android, 'app', 'build', 'outputs', 'apk', 'debug', 'app-debug.apk')}`)

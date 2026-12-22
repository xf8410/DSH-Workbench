// @dsh-android/plugin-opencode — bundled OpenCode for DSH on Android.
//
// The APK carries the OpenCode Linux arm64-musl ELF plus the Alpine musl loader
// and its C++ runtime as renamed jniLibs (native/opencode.sh). Android extracts
// them into applicationInfo.nativeLibraryDir (the only app-private directory
// executable on modern Android), and this plugin launches:
//
//   libc.musl-aarch64_x.so --library-path <nativeLibraryDir> \
//     <nativeLibraryDir>/libopencode-payload.so run --format json ...
//
// Tools:
//   opencode         run a task with OpenCode (mutating; gated by android-guard)
//   opencode_status  read-only availability/configuration report (does not spawn)
//
// `opencode run --format json` emits one JSON event per line; parseOpenCodeOutput
// folds text / tool_use / step_finish / error events into one tool result. There
// is no global OpenCode server and no network listener beyond what OpenCode
// itself opens for its model provider.

import { spawn } from 'node:child_process'
import { accessSync, constants, statSync } from 'node:fs'
import { join } from 'node:path'

export const name = 'android-opencode'
export const inject = ['tools']

export const OPENCODE_VERSION = '1.19.6'
export const BUNDLED = Object.freeze({
  loader: 'libc.musl-aarch64_x.so',
  payload: 'libopencode-payload.so',
})

const DEFAULT_TIMEOUT_MS = 15 * 60_000
const MAX_STDOUT_BYTES = 8 * 1024 * 1024
const MAX_STDERR_BYTES = 2 * 1024 * 1024
const MAX_TOOL_TEXT = 24_000
const MAX_STDERR_TEXT = 4_000
const MAX_FILES = 20

const isFile = path => {
  try { return statSync(path).isFile() } catch { return false }
}
const isExecutable = path => {
  try { accessSync(path, constants.X_OK); return isFile(path) } catch { return false }
}

/**
 * Pick the OpenCode executable for this environment.
 * Priority: DSH_OPENCODE_BIN override → bundled nativeLibraryDir pair → PATH (desktop).
 */
export function resolveRuntime({ env = process.env, platform = process.platform } = {}) {
  const explicit = typeof env.DSH_OPENCODE_BIN === 'string' ? env.DSH_OPENCODE_BIN.trim() : ''
  if (explicit) {
    return { source: 'env', available: true, command: explicit, argsPrefix: [] }
  }
  const nativeDir = typeof env.DSH_NATIVE_DIR === 'string' ? env.DSH_NATIVE_DIR.trim() : ''
  const android = platform === 'android' || Boolean(env.DSH_ANDROID_PACKAGE)
  if (nativeDir) {
    const loader = join(nativeDir, BUNDLED.loader)
    const payload = join(nativeDir, BUNDLED.payload)
    if (isFile(loader) && isFile(payload)) {
      return {
        source: 'bundled',
        available: true,
        command: loader,
        argsPrefix: ['--library-path', nativeDir, payload],
        loader,
        payload,
        nativeDir,
      }
    }
    if (android) {
      return {
        source: 'bundled',
        available: false,
        reason: `OpenCode native runtime is missing from ${nativeDir}`,
        loader,
        payload,
        argsPrefix: [],
      }
    }
  }
  if (android) {
    return {
      source: 'bundled',
      available: false,
      reason: 'DSH_NATIVE_DIR is not set',
      argsPrefix: [],
    }
  }
  return { source: 'path', available: true, command: 'opencode', argsPrefix: [] }
}

/** Build the OpenCode CLI arguments for one `run --format json` invocation. */
export function buildRunArgs({ runtime, prompt, cwd, model, agent, auto, session, continueSession, title, files }) {
  const args = [...(runtime?.argsPrefix ?? []), 'run', '--format', 'json']
  if (cwd) args.push('--dir', cwd)
  if (model) args.push('--model', model)
  if (agent) args.push('--agent', agent)
  if (session) args.push('--session', session)
  else if (continueSession) args.push('--continue')
  if (title) args.push('--title', title)
  if (auto === true) args.push('--auto')
  for (const file of files ?? []) args.push('--file', file)
  args.push('--', prompt)
  return args
}

/** Environment passed to OpenCode: preserve everything, force non-interactive friendly flags. */
export function opencodeEnv(base = process.env) {
  const env = {
    ...base,
    NO_COLOR: '1',
    OPENCODE_DISABLE_AUTOUPDATE: '1',
    OPENCODE_DISABLE_TERMINAL_TITLE: '1',
    OPENCODE_DISABLE_LSP_DOWNLOAD: '1',
  }
  if (!env.OPENCODE_CONFIG && typeof base.DSH_HOME === 'string' && base.DSH_HOME.trim() !== '') {
    const candidate = join(base.DSH_HOME, 'opencode.json')
    if (isFile(candidate)) env.OPENCODE_CONFIG = candidate
  }
  return env
}

const errorText = error => {
  if (typeof error === 'string') return error
  if (!error || typeof error !== 'object') return String(error ?? '')
  return String(error?.data?.message ?? error?.message ?? error?.name ?? JSON.stringify(error))
}

const number = value => (Number.isFinite(Number(value)) ? Number(value) : 0)
const round = value => Math.round(number(value) * 1e6) / 1e6

/** Fold `opencode run --format json` JSONL into text, tool summaries and usage. */
export function parseOpenCodeOutput(stdout) {
  const textParts = new Map()
  const looseText = []
  const toolMap = new Map()
  const errors = []
  const unparsed = []
  let sessionId = null
  let steps = 0
  let reason = null
  let finalMessage = null
  let events = 0
  const usage = { input: 0, output: 0, reasoning: 0, cacheRead: 0, cacheWrite: 0, cost: 0 }
  let hasUsage = false

  for (const rawLine of String(stdout ?? '').split(/\r?\n/)) {
    const line = rawLine.trim()
    if (!line) continue
    if (line[0] !== '{') { if (unparsed.length < 20) unparsed.push(line.slice(0, 200)); continue }
    let event
    try { event = JSON.parse(line) } catch { unparsed.push(line.slice(0, 200)); continue }
    events += 1
    if (typeof event.sessionID === 'string' && event.sessionID !== '') sessionId = event.sessionID

    if (event.type === 'text') {
      const part = event.part ?? {}
      const text = typeof part.text === 'string' ? part.text : (typeof event.text === 'string' ? event.text : '')
      if (!text) continue
      const id = part.id ?? event.id
      if (typeof id === 'string' && id !== '') textParts.set(id, text)
      else looseText.push(text)
    } else if (event.type === 'tool_use') {
      const part = event.part ?? {}
      const state = part.state ?? {}
      const key = String(part.id ?? part.callID ?? `${part.tool ?? part.name ?? 'tool'}:${toolMap.size}`)
      toolMap.set(key, {
        name: String(part.tool ?? part.name ?? 'tool'),
        status: String(state.status ?? part.status ?? 'unknown'),
        title: String(state.title ?? part.title ?? ''),
        ...(state.error ? { error: errorText(state.error).slice(0, 500) } : {}),
      })
    } else if (event.type === 'step_start') {
      // counted through step_finish; no need to double count here
    } else if (event.type === 'step_finish') {
      steps += 1
      const part = event.part ?? {}
      if (typeof part.reason === 'string') reason = part.reason
      if (typeof part.message === 'string') finalMessage = part.message
      const tokens = part.tokens ?? part.usage
      if (tokens || part.cost !== undefined) {
        hasUsage = true
        usage.input += number(tokens?.input)
        usage.output += number(tokens?.output)
        usage.reasoning += number(tokens?.reasoning)
        usage.cacheRead += number(tokens?.cache?.read ?? tokens?.cacheRead)
        usage.cacheWrite += number(tokens?.cache?.write ?? tokens?.cacheWrite)
        usage.cost += number(part.cost)
      }
    } else if (event.type === 'error') {
      const message = errorText(event.error ?? event.part?.error ?? event)
      if (message) errors.push(message.slice(0, 1000))
    } else if (event.type === 'step_error' || event.type === 'session.error') {
      const message = errorText(event.error ?? event.part?.error ?? event)
      if (message) errors.push(message.slice(0, 1000))
    }
  }

  const text = [...textParts.values(), ...looseText].join('\n').trim()
  return {
    events,
    sessionId,
    text,
    tools: [...toolMap.values()],
    steps,
    reason,
    message: finalMessage,
    usage: hasUsage ? {
      input: usage.input,
      output: usage.output,
      reasoning: usage.reasoning,
      cacheRead: usage.cacheRead,
      cacheWrite: usage.cacheWrite,
      cost: round(usage.cost),
    } : null,
    errors,
    unparsed,
  }
}

function clip(text, max) {
  const value = String(text ?? '')
  if (value.length <= max) return value
  const head = Math.floor(max * 0.35)
  const tail = max - head - 36
  return `${value.slice(0, head)}\n… [${value.length - max} chars omitted] …\n${value.slice(-Math.max(0, tail))}`
}

const tail = (chunks, limit) => {
  const joined = Buffer.concat(chunks).toString('utf8')
  return joined.length <= limit ? joined : joined.slice(-limit)
}

/**
 * Spawn one child with a hard timeout and AbortSignal support. The child gets its
 * own process group so OpenCode's descendants are terminated together.
 */
export function runChild({ command, args, cwd, env, signal, timeoutMs, maxStdout = MAX_STDOUT_BYTES, maxStderr = MAX_STDERR_BYTES }) {
  return new Promise(resolve => {
    let child
    try {
      child = spawn(command, args, {
        cwd,
        env,
        stdio: ['ignore', 'pipe', 'pipe'],
        detached: process.platform !== 'win32',
        windowsHide: true,
      })
    } catch (error) {
      resolve({ spawnError: error?.message ?? String(error), exitCode: null, exitSignal: null, stdout: '', stderr: '', timedOut: false, aborted: false, overflow: false })
      return
    }

    const outChunks = []
    const errChunks = []
    let outBytes = 0
    let errBytes = 0
    let settled = false
    let timedOut = false
    let aborted = false
    let overflow = false
    let killTimer

    const killGroup = sig => {
      if (!child.pid) return
      try { process.kill(-child.pid, sig) } catch {
        try { child.kill(sig) } catch {}
      }
    }
    const terminate = () => {
      killGroup('SIGTERM')
      killTimer = setTimeout(() => killGroup('SIGKILL'), 1500)
      killTimer.unref?.()
    }
    const onAbort = () => {
      if (aborted) return
      aborted = true
      terminate()
    }
    const timer = setTimeout(() => {
      timedOut = true
      terminate()
    }, Math.max(1000, Number(timeoutMs) || DEFAULT_TIMEOUT_MS))
    timer.unref?.()
    if (signal?.aborted) onAbort()
    else signal?.addEventListener('abort', onAbort, { once: true })

    const finish = result => {
      if (settled) return
      settled = true
      clearTimeout(timer)
      if (killTimer) clearTimeout(killTimer)
      signal?.removeEventListener('abort', onAbort)
      resolve({
        spawnError: null,
        exitCode: result.exitCode ?? null,
        exitSignal: result.exitSignal ?? null,
        stdout: Buffer.concat(outChunks).toString('utf8'),
        stderr: Buffer.concat(errChunks).toString('utf8'),
        timedOut,
        aborted,
        overflow,
      })
    }

    child.stdout?.on('data', chunk => {
      if (outBytes >= maxStdout) return
      const take = chunk.length > maxStdout - outBytes ? chunk.subarray(0, maxStdout - outBytes) : chunk
      outChunks.push(take)
      outBytes += take.length
      if (take.length < chunk.length && !overflow) {
        overflow = true
        terminate()
      }
    })
    child.stderr?.on('data', chunk => {
      if (errBytes >= maxStderr) return
      const take = chunk.length > maxStderr - errBytes ? chunk.subarray(0, maxStderr - errBytes) : chunk
      errChunks.push(take)
      errBytes += take.length
    })
    child.on('error', error => {
      if (!settled) {
        // A spawn failure is reported before close; keep an explicit record.
        clearTimeout(timer)
        if (killTimer) clearTimeout(killTimer)
        signal?.removeEventListener('abort', onAbort)
        settled = true
        resolve({
          spawnError: error?.message ?? String(error),
          exitCode: null,
          exitSignal: null,
          stdout: Buffer.concat(outChunks).toString('utf8'),
          stderr: Buffer.concat(errChunks).toString('utf8'),
          timedOut,
          aborted,
          overflow,
        })
      }
    })
    child.on('close', (code, sig) => finish({ exitCode: code, exitSignal: sig }))
  })
}

/** Turn a child run + parsed events into the JSON returned to the model. */
export function summarizeRun({ run, parsed, prompt, timeoutMs, request }) {
  const status = run.spawnError ? 'spawn-error'
    : run.timedOut ? 'timeout'
      : run.aborted ? 'cancelled'
        : run.overflow ? 'output-overflow'
          : run.exitCode === 0 && parsed.errors.length === 0 ? 'ok' : 'error'
  const result = {
    ok: status === 'ok',
    status,
    version: OPENCODE_VERSION,
    exitCode: run.exitCode,
    exitSignal: run.exitSignal,
    sessionId: parsed.sessionId,
    text: clip(parsed.text, MAX_TOOL_TEXT),
    tools: parsed.tools.slice(-50),
    steps: parsed.steps,
    ...(parsed.reason ? { finishReason: parsed.reason } : {}),
    ...(parsed.usage ? { usage: parsed.usage } : {}),
  }
  if (prompt) result.promptPreview = clip(prompt, 300)
  if (request?.model) result.model = request.model
  if (request?.agent) result.agent = request.agent
  if (request?.auto === true) result.auto = true
  if (run.spawnError) result.error = run.spawnError
  if (run.timedOut) result.error = `opencode timed out after ${timeoutMs}ms`
  if (run.aborted) result.error = 'opencode run was cancelled'
  if (run.overflow) result.error = `opencode output exceeded ${MAX_STDOUT_BYTES} bytes`
  if (parsed.errors.length > 0) result.errors = parsed.errors.slice(0, 10)
  if (parsed.unparsed.length > 0) result.unparsedLines = parsed.unparsed.slice(0, 5)
  if (run.stderr.trim()) result.stderr = clip(run.stderr.trim(), MAX_STDERR_TEXT)
  return result
}

export function runtimeStatus(runtime, env = process.env) {
  const status = {
    ok: runtime.available,
    source: runtime.source,
    expectedVersion: OPENCODE_VERSION,
    platform: process.platform,
  }
  if (runtime.source === 'bundled') {
    status.bundled = {
      version: OPENCODE_VERSION,
      loader: BUNDLED.loader,
      payload: BUNDLED.payload,
      nativeDir: runtime.nativeDir ?? null,
    }
    if (!runtime.available) status.error = runtime.reason
  } else if (runtime.source === 'env') {
    status.override = runtime.command
  } else {
    status.command = runtime.command
    status.note = 'Using opencode from PATH; the APK-bundled runtime is not active.'
  }
  if (env.OPENCODE_CONFIG) status.config = env.OPENCODE_CONFIG
  else if (typeof env.DSH_HOME === 'string' && env.DSH_HOME !== '' && isFile(join(env.DSH_HOME, 'opencode.json'))) {
    status.config = join(env.DSH_HOME, 'opencode.json')
  }
  if (!runtime.available) {
    status.hint = 'Rebuild the APK with native/opencode.sh fetch (or set DSH_OPENCODE_BIN).'
  }
  return status
}

const asText = payload => ({
  content: [{ type: 'text', text: typeof payload === 'string' ? payload : JSON.stringify(payload, null, 2) }],
})

const textOutput = () => ({
  schema: {},
  render: (_args, value) => (Array.isArray(value?.content) ? value.content : [{ type: 'text', text: JSON.stringify(value) }]),
})

export function apply(ctx, config = {}) {
  const timeoutMs = Math.max(10_000, Math.min(3_600_000, Number(config.timeoutMs) || DEFAULT_TIMEOUT_MS))

  const sessionCwd = agent => {
    try {
      const cwd = agent === undefined ? undefined : ctx.get('workingDirectory')?.get(agent.session)
      if (typeof cwd === 'string' && cwd !== '' && statSync(cwd).isDirectory()) return cwd
    } catch {}
    return process.env.HOME || process.cwd()
  }

  ctx.tools.register({
    name: 'opencode',
    description: 'Run the OpenCode coding agent bundled in this APK against the current workspace. '
      + 'Use it when the user explicitly asks for OpenCode, wants a second agent to inspect or change a project, '
      + 'or wants a task delegated to a separate coding agent. OpenCode runs its own tools and can edit files in '
      + 'the workspace; this call is approval-gated by DSH. Pass a self-contained prompt. Set auto=true to let '
      + 'OpenCode execute its own tools without interactive prompts (still gated by this DSH tool approval); '
      + 'default false is best for read-only analysis. Returns JSON: ok, status, sessionId, text, tools, steps, '
      + 'usage, errors, stderr. Reuse sessionId or set continueSession=true for a follow-up turn.',
    // Full JSON Schema: ctx.tools.register does not convert the defineTool
    // shorthand, and a bare `title:` key collides with the JSON Schema
    // `title` keyword (must be a string), which providers reject with
    // INVALID_REQUEST ("Invalid schema for function 'opencode' at /title").
    parameters: {
      type: 'object',
      properties: {
        prompt: { type: 'string', description: 'Self-contained task or question for OpenCode.' },
        model: { type: 'string', description: 'Optional provider/model, e.g. deepseek/deepseek-chat.' },
        agent: { type: 'string', description: 'Optional OpenCode agent name (for example build or plan).' },
        auto: { type: 'boolean', description: 'Allow OpenCode to run its tools without its own prompts. Default false. DSH still asks before this tool runs.' },
        session: { type: 'string', description: 'Continue a specific OpenCode session id returned by an earlier call.' },
        continueSession: { type: 'boolean', description: 'Continue the most recent OpenCode session (ignored when session is set).' },
        title: { type: 'string', description: 'Optional session title for a new OpenCode session.' },
        files: { type: 'array', items: { type: 'string' }, description: `Optional file paths to attach (max ${MAX_FILES}); relative paths resolve from the current workspace.` },
      },
      required: ['prompt'],
      additionalProperties: false,
    },
    timeoutMs,
    isConcurrencySafe: () => false,
    output: textOutput(),
    presentCall(args) {
      const preview = String(args?.prompt ?? '').replace(/\s+/g, ' ').trim().slice(0, 60)
      return { card: 'generic', title: preview ? `OpenCode: ${preview}` : 'OpenCode', kind: args?.auto === true ? 'write' : 'read' }
    },
    async execute(args, exec) {
      const prompt = typeof args?.prompt === 'string' ? args.prompt.trim() : ''
      if (!prompt) return asText({ ok: false, status: 'invalid-arguments', error: 'prompt is required' })
      const runtime = resolveRuntime()
      if (!runtime.available) {
        return asText({
          ok: false,
          status: 'unavailable',
          error: runtime.reason ?? 'OpenCode runtime is unavailable',
          hint: 'Rebuild the APK with native/opencode.sh fetch, or set DSH_OPENCODE_BIN.',
        })
      }
      const files = Array.isArray(args?.files)
        ? args.files.filter(item => typeof item === 'string' && item.trim() !== '').slice(0, MAX_FILES)
        : []
      const cwd = sessionCwd(exec?.agent)
      const request = {
        model: typeof args?.model === 'string' && args.model.trim() !== '' ? args.model.trim() : undefined,
        agent: typeof args?.agent === 'string' && args.agent.trim() !== '' ? args.agent.trim() : undefined,
        auto: args?.auto === true,
      }
      const cliArgs = buildRunArgs({
        runtime,
        prompt,
        cwd,
        model: request.model,
        agent: request.agent,
        auto: request.auto,
        session: typeof args?.session === 'string' && args.session.trim() !== '' ? args.session.trim() : undefined,
        continueSession: args?.continueSession === true,
        title: typeof args?.title === 'string' && args.title.trim() !== '' ? args.title.trim() : undefined,
        files,
      })
      const run = await runChild({
        command: runtime.command,
        args: cliArgs,
        cwd,
        env: opencodeEnv(),
        signal: exec?.signal,
        timeoutMs,
      })
      const parsed = parseOpenCodeOutput(run.stdout)
      return asText(summarizeRun({ run, parsed, prompt, timeoutMs, request }))
    },
  })

  ctx.tools.register({
    name: 'opencode_status',
    description: 'Read-only status of the OpenCode integration bundled in this APK: whether the native loader and '
      + 'payload are present, the pinned version, and which config file will be used. Does not launch OpenCode, '
      + 'does not read API keys.',
    parameters: { type: 'object', properties: {}, additionalProperties: false },
    timeoutMs: 10_000,
    isConcurrencySafe: () => true,
    output: textOutput(),
    presentCall() {
      return { card: 'generic', title: 'OpenCode 状态', kind: 'read' }
    },
    async execute() {
      return asText(runtimeStatus(resolveRuntime(), opencodeEnv()))
    },
  })
}
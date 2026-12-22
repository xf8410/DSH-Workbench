// node --test js/test/opencode.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

import {
  BUNDLED,
  OPENCODE_VERSION,
  apply,
  buildRunArgs,
  parseOpenCodeOutput,
  resolveRuntime,
  runChild,
  runtimeStatus,
  summarizeRun,
} from '../packages/plugin-opencode/index.js'
import { categoryOf } from '../packages/plugin-mode/index.js'

test('bundled runtime resolves the musl loader and payload from DSH_NATIVE_DIR', () => {
  const dir = mkdtempSync(join(tmpdir(), 'dsh-opencode-'))
  try {
    writeFileSync(join(dir, BUNDLED.loader), 'loader')
    writeFileSync(join(dir, BUNDLED.payload), 'payload')
    const runtime = resolveRuntime({ platform: 'android', env: { DSH_NATIVE_DIR: dir } })
    assert.equal(runtime.available, true)
    assert.equal(runtime.source, 'bundled')
    assert.equal(runtime.command, join(dir, BUNDLED.loader))
    assert.deepEqual(runtime.argsPrefix, ['--library-path', dir, join(dir, BUNDLED.payload)])
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test('missing bundled runtime is reported without spawning', () => {
  const dir = mkdtempSync(join(tmpdir(), 'dsh-opencode-'))
  try {
    const runtime = resolveRuntime({ platform: 'android', env: { DSH_NATIVE_DIR: dir } })
    assert.equal(runtime.available, false)
    assert.equal(runtime.source, 'bundled')
    assert.match(runtime.reason, /missing/)
    const status = runtimeStatus(runtime, {})
    assert.equal(status.ok, false)
    assert.equal(status.expectedVersion, OPENCODE_VERSION)
    assert.match(status.hint, /native\/opencode\.sh fetch/)
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test('explicit DSH_OPENCODE_BIN overrides the bundled pair', () => {
  const runtime = resolveRuntime({ platform: 'android', env: { DSH_OPENCODE_BIN: '/opt/opencode', DSH_NATIVE_DIR: '/missing' } })
  assert.equal(runtime.source, 'env')
  assert.equal(runtime.command, '/opt/opencode')
  assert.deepEqual(runtime.argsPrefix, [])
})

test('run arguments keep the musl prefix, JSON format and prompt after --', () => {
  const runtime = { argsPrefix: ['--library-path', '/lib', '/lib/libopencode-payload.so'] }
  const args = buildRunArgs({
    runtime,
    prompt: '- explain this project',
    cwd: '/work',
    model: 'deepseek/deepseek-chat',
    agent: 'plan',
    auto: true,
    session: 'ses_123',
    continueSession: true,
    title: 'Check',
    files: ['a.js', 'b.js'],
  })
  assert.deepEqual(args.slice(0, 3), ['--library-path', '/lib', '/lib/libopencode-payload.so'])
  assert.deepEqual(args.slice(3, 6), ['run', '--format', 'json'])
  assert.ok(args.includes('--dir'))
  assert.equal(args[args.indexOf('--dir') + 1], '/work')
  assert.equal(args[args.indexOf('--model') + 1], 'deepseek/deepseek-chat')
  assert.equal(args[args.indexOf('--agent') + 1], 'plan')
  assert.equal(args[args.indexOf('--session') + 1], 'ses_123')
  assert.ok(args.includes('--auto'))
  assert.equal(args[args.indexOf('--title') + 1], 'Check')
  assert.equal(args.filter(item => item === '--file').length, 2)
  assert.ok(!args.includes('--continue'), 'session takes precedence over continueSession')
  assert.equal(args[args.length - 2], '--')
  assert.equal(args[args.length - 1], '- explain this project')
})

test('JSONL events fold into final text, tools, usage and errors', () => {
  const events = [
    { type: 'step_start', sessionID: 'ses_abc', part: { id: 's1', type: 'step-start' } },
    { type: 'text', sessionID: 'ses_abc', part: { id: 'p1', type: 'text', text: 'first line' } },
    { type: 'text', sessionID: 'ses_abc', part: { id: 'p1', type: 'text', text: 'first line (final)' } },
    { type: 'tool_use', sessionID: 'ses_abc', part: { id: 't1', tool: 'bash', state: { status: 'completed', title: 'ls' } } },
    {
      type: 'step_finish',
      sessionID: 'ses_abc',
      part: {
        type: 'step-finish',
        reason: 'stop',
        cost: 0.0123456,
        tokens: { input: 100, output: 20, reasoning: 3, cache: { read: 50, write: 7 } },
      },
    },
    { type: 'error', sessionID: 'ses_abc', error: { name: 'ProviderError', data: { message: 'invalid api key' } } },
  ]
  const parsed = parseOpenCodeOutput(events.map(event => JSON.stringify(event)).join('\n') + '\nnot json\n')
  assert.equal(parsed.sessionId, 'ses_abc')
  assert.equal(parsed.text, 'first line (final)')
  assert.equal(parsed.tools.length, 1)
  assert.deepEqual(parsed.tools[0], { name: 'bash', status: 'completed', title: 'ls' })
  assert.equal(parsed.steps, 1)
  assert.equal(parsed.reason, 'stop')
  assert.deepEqual(parsed.usage, { input: 100, output: 20, reasoning: 3, cacheRead: 50, cacheWrite: 7, cost: 0.012346 })
  assert.deepEqual(parsed.errors, ['invalid api key'])
  assert.equal(parsed.unparsed.length, 1)

  const summary = summarizeRun({
    run: { spawnError: null, exitCode: 0, exitSignal: null, stdout: '', stderr: '', timedOut: false, aborted: false, overflow: false },
    parsed,
    prompt: 'do it',
    timeoutMs: 1000,
    request: { model: 'deepseek/deepseek-chat', auto: false },
  })
  assert.equal(summary.ok, false, 'provider error events make the run non-ok even with exit code 0')
  assert.equal(summary.status, 'error')
  assert.equal(summary.sessionId, 'ses_abc')
})

test('successful summary and timeout/spawn failure statuses', () => {
  const parsed = parseOpenCodeOutput(JSON.stringify({ type: 'text', sessionID: 's', part: { id: 'p', text: 'done' } }) + '\n')
  const baseRun = { spawnError: null, exitCode: 0, exitSignal: null, stdout: '', stderr: '', timedOut: false, aborted: false, overflow: false }
  const ok = summarizeRun({ run: baseRun, parsed, prompt: 'p', timeoutMs: 1000, request: {} })
  assert.equal(ok.ok, true)
  assert.equal(ok.status, 'ok')
  assert.equal(ok.text, 'done')

  const timeout = summarizeRun({ run: { ...baseRun, exitCode: null, timedOut: true }, parsed, prompt: 'p', timeoutMs: 1234, request: {} })
  assert.equal(timeout.status, 'timeout')
  assert.match(timeout.error, /1234ms/)

  const spawn = summarizeRun({ run: { ...baseRun, exitCode: null, spawnError: 'ENOENT' }, parsed, prompt: 'p', timeoutMs: 1000, request: {} })
  assert.equal(spawn.status, 'spawn-error')
  assert.equal(spawn.error, 'ENOENT')
})

test('plugin registers opencode and opencode_status; opencode is shell-category with required prompt', async () => {
  const saved = {
    android: process.env.DSH_ANDROID_PACKAGE,
    native: process.env.DSH_NATIVE_DIR,
    bin: process.env.DSH_OPENCODE_BIN,
  }
  delete process.env.DSH_OPENCODE_BIN
  delete process.env.DSH_NATIVE_DIR
  process.env.DSH_ANDROID_PACKAGE = 'io.github.jackwener.dsh.wb'
  try {
    const tools = []
    const ctx = { tools: { register: definition => tools.push(definition) } }
    apply(ctx, { timeoutMs: 60_000 })
    assert.deepEqual(tools.map(tool => tool.name).sort(), ['opencode', 'opencode_status'])
    const run = tools.find(tool => tool.name === 'opencode')
    const status = tools.find(tool => tool.name === 'opencode_status')
    // Full JSON Schema: bare shorthand made `title` collide with the
    // JSON Schema title keyword and providers rejected the request.
    assert.equal(run.parameters.type, 'object')
    assert.deepEqual(run.parameters.required, ['prompt'])
    assert.equal(run.parameters.properties.prompt.type, 'string')
    assert.equal(run.parameters.properties.auto.type, 'boolean')
    assert.equal(run.parameters.properties.title.type, 'string')
    assert.equal(categoryOf('opencode'), 'shell')
    assert.equal(status.isConcurrencySafe(), true)
    assert.equal(run.isConcurrencySafe(), false)

    const reply = await status.execute({}, {})
    assert.equal(typeof reply.content[0].text, 'string')
    const payload = JSON.parse(reply.content[0].text)
    assert.equal(payload.expectedVersion, OPENCODE_VERSION)
    assert.equal(payload.source, 'bundled')
    assert.equal(payload.bundled.loader, BUNDLED.loader)
  } finally {
    for (const [key, value] of Object.entries({
      DSH_ANDROID_PACKAGE: saved.android,
      DSH_NATIVE_DIR: saved.native,
      DSH_OPENCODE_BIN: saved.bin,
    })) {
      if (value === undefined) delete process.env[key]
      else process.env[key] = value
    }
  }
})

test('runChild captures a real child process and feeds the parser', async () => {
  const script = 'console.log(JSON.stringify({type:"text",sessionID:"ses_live",part:{id:"p",text:"hello from child"}}))'
  const run = await runChild({
    command: process.execPath,
    args: ['-e', script],
    cwd: process.cwd(),
    env: process.env,
    signal: undefined,
    timeoutMs: 5000,
  })
  assert.equal(run.spawnError, null)
  assert.equal(run.exitCode, 0)
  const parsed = parseOpenCodeOutput(run.stdout)
  assert.equal(parsed.sessionId, 'ses_live')
  assert.equal(parsed.text, 'hello from child')
})

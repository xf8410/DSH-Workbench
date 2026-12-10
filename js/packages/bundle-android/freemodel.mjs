#!/usr/bin/env node
// Free-model autopick for the DSH-Android phone build.
//
// The app owns $DSH_HOME/android/app-layer.patch.yml and rewrites it before every engine
// start; its `agent-default-model` row may point at a paid model even though the account
// only has credit for the free ones. This script reads the providers the app wrote, asks
// each provider's /models endpoint what it offers, ranks the free entries, and (with
// --apply) rewrites that row — plus the model table — so the boot that follows uses a
// free model.
//
// Called from android-env.cjs (the --require preload, i.e. before dsh reads the overlay),
// so the pick lands in the same boot it was made. Runs once per baseURL+key signature; the
// signature lives in $DSH_HOME/free-model-cache.json, so later boots cost nothing.
//
//   node freemodel.mjs                 # dry run, prints what it would pick
//   node freemodel.mjs --apply         # rewrite app-layer.patch.yml
//   node freemodel.mjs --auto --apply  # only when the signature changed (preload path)
//   node freemodel.mjs --force         # ignore the cache
//
// Everything it decides is appended to $DSH_HOME/logs/free-model.log.

import fs from 'node:fs'
import path from 'node:path'
import crypto from 'node:crypto'

const argv = new Set(process.argv.slice(2))
const APPLY = argv.has('--apply')
const AUTO = argv.has('--auto')
const FORCE = argv.has('--force')
const TIMEOUT_MS = 6000

const HOME = process.env.HOME || ''
const DSH_HOME = process.env.DSH_HOME || (HOME ? path.resolve(HOME, '..', 'dsh-home') : '')
if (!DSH_HOME) {
  process.stderr.write('freemodel: HOME/DSH_HOME unknown, nothing to do\n')
  process.exit(0)
}

const APP_LAYER = path.join(DSH_HOME, 'android', 'app-layer.patch.yml')
const LOG_DIR = path.join(DSH_HOME, 'logs')
const LOG_FILE = path.join(LOG_DIR, 'free-model.log')
const CACHE_FILE = path.join(DSH_HOME, 'free-model-cache.json')

function log(line) {
  const stamp = new Date().toISOString()
  try {
    fs.mkdirSync(LOG_DIR, { recursive: true })
    fs.appendFileSync(LOG_FILE, `${stamp} ${line}\n`, { mode: 0o600 })
  } catch {
    /* a log that cannot be written must never break boot */
  }
}

// ── read the overlay ────────────────────────────────────────────────────────
// The app writes this file as YAML rows whose `config:` payload is one JSON object per
// line, e.g. `- id: llm-service-lite` then `  config: {"providers":{...}}`. Parsing it
// with a real YAML loader would need the engine's `yaml` package on the preload path, so
// the JSON shape is read and rewritten line-by-line instead — the file is machine-written.
function readOverlay(file) {
  const text = fs.readFileSync(file, 'utf8')
  const lines = text.split('\n')
  const rows = []
  for (let i = 0; i < lines.length; i++) {
    const m = /^- id:\s*(\S+)\s*$/.exec(lines[i])
    if (!m) continue
    let configLine = -1
    for (let j = i + 1; j < lines.length; j++) {
      if (/^- /.test(lines[j])) break
      if (/^\s+config:\s*/.test(lines[j])) { configLine = j; break }
    }
    rows.push({ id: m[1], start: i, configLine })
  }
  const byId = new Map(rows.map((row) => [row.id, row]))
  const configOf = (id) => {
    const row = byId.get(id)
    if (!row || row.configLine < 0) return undefined
    const raw = lines[row.configLine].replace(/^\s+config:\s*/, '')
    try { return JSON.parse(raw) } catch { return undefined }
  }
  return { lines, byId, configOf }
}

// ── free-model ranking ─────────────────────────────────────────────────────
function isFree(model) {
  const id = String(model?.id || '')
  if (/[:/_-]free\b/i.test(id) || /:free$/i.test(id)) return true
  const pricing = model?.pricing
  if (pricing && typeof pricing === 'object') {
    const prompt = Number(pricing.prompt ?? pricing.input ?? NaN)
    const completion = Number(pricing.completion ?? pricing.output ?? NaN)
    if (Number.isFinite(prompt) && Number.isFinite(completion) && prompt === 0 && completion === 0) return true
  }
  return false
}

function contextOf(model) {
  return Number(
    model?.context_length ?? model?.context_window ?? model?.top_provider?.context_length ?? model?.max_context_tokens ?? 0,
  ) || 0
}

function rankFree(models) {
  return models
    .filter((m) => m && typeof m.id === 'string' && isFree(m))
    .map((m) => ({ id: m.id, context: contextOf(m), model: m }))
    .sort((a, b) => (b.context - a.context) || (a.id.length - b.id.length) || a.id.localeCompare(b.id))
}

// ── provider probe ─────────────────────────────────────────────────────────
function modelsUrl(baseURL) {
  const base = String(baseURL || '').replace(/\/+$/, '')
  return `${base}/models`
}

async function fetchModels(provider) {
  const key = provider?.apiKeyEnv ? process.env[provider.apiKeyEnv] : ''
  if (!key) return { ok: false, reason: `no key in ${provider?.apiKeyEnv || '(missing apiKeyEnv)'}` }
  const url = modelsUrl(provider.baseURL)
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), TIMEOUT_MS)
  try {
    const response = await fetch(url, {
      headers: {
        Authorization: `Bearer ${key}`,
        Accept: 'application/json',
        'HTTP-Referer': 'https://github.com/xf8410/DSH-Workbench',
        'X-Title': 'DSH-Android free-model autopick',
      },
      signal: controller.signal,
    })
    if (!response.ok) return { ok: false, reason: `HTTP ${response.status}`, url }
    const body = await response.json()
    const list = Array.isArray(body) ? body : Array.isArray(body?.data) ? body.data : Array.isArray(body?.models) ? body.models : []
    return { ok: true, url, models: list }
  } catch (error) {
    return { ok: false, reason: String(error?.message || error), url }
  } finally {
    clearTimeout(timer)
  }
}

// ── cache ──────────────────────────────────────────────────────────────────
function signatureOf(providers) {
  const hash = crypto.createHash('sha256')
  for (const [name, provider] of Object.entries(providers)) {
    const key = provider?.apiKeyEnv ? process.env[provider.apiKeyEnv] || '' : ''
    hash.update(`${name}\u0000${provider?.baseURL || ''}\u0000${key}\u0000`)
  }
  return hash.digest('hex').slice(0, 32)
}

function readCache() {
  try { return JSON.parse(fs.readFileSync(CACHE_FILE, 'utf8')) } catch { return {} }
}

function writeCache(value) {
  try {
    fs.writeFileSync(CACHE_FILE, `${JSON.stringify(value, null, 2)}\n`, { mode: 0o600 })
  } catch (error) {
    log(`cache write failed: ${error?.message || error}`)
  }
}

// ── rewrite the overlay ────────────────────────────────────────────────────
function rewriteOverlay(text, picked) {
  const overlay = readOverlay(APP_LAYER)
  const lines = overlay.lines.slice()
  const llm = overlay.configOf('llm-service-lite')
  if (!llm || !picked) return null

  const provider = llm.providers?.[picked.provider]
  if (!provider) return null

  provider.models = Array.isArray(provider.models) ? provider.models : []
  if (!provider.models.some((m) => m?.id === picked.model)) {
    provider.models.push({
      id: picked.model,
      contextWindow: picked.context || 131072,
      maxTokens: 16384,
      defaults: { maxTokens: 16384 },
      capabilities: { modalities: ['text'] },
    })
  }

  const llmRow = overlay.byId.get('llm-service-lite')
  lines[llmRow.configLine] = `  config: ${JSON.stringify(llm)}`

  const defaultRow = overlay.byId.get('agent-default-model')
  if (defaultRow && defaultRow.configLine >= 0) {
    lines[defaultRow.configLine] = `  config: ${JSON.stringify({ provider: picked.provider, model: picked.model })}`
  }

  const next = lines.join('\n')
  if (next === text) return null
  return next
}

function writeOverlay(next) {
  const backup = `${APP_LAYER}.bak-freemodel`
  try {
    fs.copyFileSync(APP_LAYER, backup)
    fs.writeFileSync(APP_LAYER, next, { mode: 0o600 })
    // Re-parse to make sure the file the engine is about to read still looks sane.
    const check = readOverlay(APP_LAYER)
    if (!check.configOf('llm-service-lite')) throw new Error('llm-service-lite row unreadable after write')
    return true
  } catch (error) {
    try { fs.copyFileSync(backup, APP_LAYER) } catch { /* keep whatever is there */ }
    log(`apply failed, overlay restored: ${error?.message || error}`)
    return false
  }
}

// ── main ───────────────────────────────────────────────────────────────────
async function main() {
  if (!fs.existsSync(APP_LAYER)) {
    log('skip: no app-layer.patch.yml')
    return
  }
  const overlay = readOverlay(APP_LAYER)
  const llm = overlay.configOf('llm-service-lite')
  const providers = llm?.providers
  if (!providers || Object.keys(providers).length === 0) {
    log('skip: llm-service-lite has no providers (enter an api + key in 设置 → 模型服务 first)')
    return
  }

  const sig = signatureOf(providers)
  const cache = readCache()
  if (AUTO && !FORCE && cache.signature === sig && cache.picked?.model) {
    log(`skip: signature unchanged (${cache.picked.provider}/${cache.picked.model})`)
    return
  }

  const results = []
  for (const [name, provider] of Object.entries(providers)) {
    const probe = await fetchModels(provider)
    if (!probe.ok) {
      log(`provider ${name}: ${probe.reason} (${probe.url || provider?.baseURL || '?'})`)
      results.push({ name, ok: false, reason: probe.reason })
      continue
    }
    const free = rankFree(probe.models)
    log(`provider ${name}: ${probe.models.length} models, ${free.length} free${free.length ? ` -> ${free.slice(0, 5).map((f) => f.id).join(', ')}` : ''}`)
    results.push({ name, ok: true, total: probe.models.length, free })
  }

  const candidates = results
    .filter((r) => r.ok && r.free.length > 0)
    .sort((a, b) => (b.free[0].context - a.free[0].context) || a.name.localeCompare(b.name))

  if (candidates.length === 0) {
    log('no free model found on any provider')
    process.stdout.write(JSON.stringify({ ok: false, reason: 'no free model found', results }, null, 2) + '\n')
    return
  }

  const best = candidates[0]
  const picked = { provider: best.name, model: best.free[0].id, context: best.free[0].context, at: new Date().toISOString() }
  log(`picked ${picked.provider}/${picked.model} (context ${picked.context || 'unknown'})`)

  if (APPLY) {
    const text = fs.readFileSync(APP_LAYER, 'utf8')
    const next = rewriteOverlay(text, picked)
    if (next === null) {
      log('overlay already points at the picked model, nothing to write')
    } else if (writeOverlay(next)) {
      log('app-layer.patch.yml rewritten (agent-default-model + model table)')
    }
  }

  writeCache({ signature: sig, picked, providerCount: Object.keys(providers).length })
  process.stdout.write(JSON.stringify({ ok: true, picked, candidates: candidates.map((c) => ({ provider: c.name, free: c.free.slice(0, 5).map((f) => f.id) })) }, null, 2) + '\n')
}

main().catch((error) => {
  log(`fatal: ${error?.stack || error}`)
})
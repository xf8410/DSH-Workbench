// context.js — 上下文构成分解 + 面板格式化（只统计长度，不保留任何文本）
//
// 数据来源：最新的 session 日志（$DSH_HOME/sessions/<project>/<session>/session.vN.jsonl[.zstd]）
// 读取每行的长度与实际 token usage，绝不保留 prompt/回复/工具输出正文。
import { readLogText } from './reader.js'

const num = (v) => { const n = Number(v); return Number.isFinite(n) && n > 0 ? Math.floor(n) : 0 }

const countCjk = (s) => {
  let n = 0
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i)
    if (c >= 0x4e00 && c <= 0x9fff) n++
  }
  return n
}

const estTokens = (chars, cjk) => Math.round(cjk + (chars - cjk) / 3.5)

/** 读一份日志，返回按事件类型的体积分解 + usage 汇总 + 会话计数。 */
export function readContextBreakdown(file) {
  const text = readLogText(file)
  const byType = new Map()
  let totalChars = 0
  let totalCjk = 0
  let rows = 0
  let header = null

  const usage = { input: 0, cacheRead: 0, cacheWrite: 0, output: 0, reasoning: 0 }
  let turns = 0
  let steps = 0
  let firstTime = null
  let lastTime = null
  let modelSeen = null

  for (const line of text.split('\n')) {
    if (line.length === 0) continue
    let e
    try { e = JSON.parse(line) } catch { continue }

    const type = String(e?.type ?? '?')
    const cjk = countCjk(line)
    const b = byType.get(type) ?? { rows: 0, chars: 0, cjk: 0 }
    b.rows += 1; b.chars += line.length; b.cjk += cjk
    byType.set(type, b)
    totalChars += line.length; totalCjk += cjk; rows += 1

    const t = Number(e?.time)
    if (Number.isFinite(t) && t > 0) {
      if (firstTime === null || t < firstTime) firstTime = t
      if (lastTime === null || t > lastTime) lastTime = t
    }

    if (type === 'request/header' && e?.data?.header) header = e.data.header
    if (type === 'turn/start') turns += 1
    if (type === 'step/start') steps += 1

    if (type === 'assistant/message') {
      const u = e?.data?.usage
      if (u) {
        usage.input += num(u.inputTokens ?? u.input_tokens)
        usage.cacheRead += num(u.cacheReadTokens ?? u.cached_input_tokens)
        usage.cacheWrite += num(u.cacheWriteTokens ?? u.cache_creation_input_tokens)
        usage.output += num(u.outputTokens ?? u.output_tokens)
        usage.reasoning += num(u.reasoningOutputTokens ?? u.reasoning_output_tokens)
        if (!modelSeen) {
          const src = e?.data?.message?.source ?? {}
          if (src.model) modelSeen = { provider: src.provider ?? null, model: src.model }
        }
      }
    }
  }

  const types = [...byType.entries()]
    .map(([type, b]) => ({ type, rows: b.rows, chars: b.chars, cjk: b.cjk, estTokens: estTokens(b.chars, b.cjk) }))
    .sort((a, b) => b.chars - a.chars)

  let model = modelSeen
  let toolCount = 0
  let toolChars = 0
  if (header) {
    const cfg = header.config ?? {}
    model = {
      provider: cfg.provider ?? model?.provider ?? null,
      model: cfg.model ?? model?.model ?? null,
      reasoningEffort: cfg.reasoningEffort ?? null,
      maxTokens: cfg.maxTokens ?? null,
    }
    const tools = Array.isArray(header.tools) ? header.tools : []
    toolCount = tools.length
    for (const t of tools) { try { toolChars += JSON.stringify(t).length } catch { /* circular */ } }
  }

  // 语义归类（对齐 UI 面板的三段式）
  const pick = (...names) => types.filter(t => names.includes(t.type)).reduce((a, t) => a + t.estTokens, 0)
  const conversation = pick('assistant/message', 'user/message', 'tool/result', 'tool/call', 'developer/message')
  const toolSchema = estTokens(toolChars, 0)
  const overhead = types.filter(t => !['assistant/message', 'user/message', 'tool/result', 'tool/call', 'developer/message'].includes(t.type))
    .reduce((a, t) => a + t.estTokens, 0)

  return {
    file,
    rows,
    totalChars,
    totalCjk,
    estTokens: estTokens(totalChars, totalCjk),
    types,
    model,
    tools: { count: toolCount, chars: toolChars, estTokens: toolSchema },
    usage,
    cacheHitRate: usage.cacheRead + usage.input > 0
      ? Math.round((usage.cacheRead / (usage.cacheRead + usage.input)) * 100) : null,
    turns,
    steps,
    spanMs: firstTime !== null && lastTime !== null ? lastTime - firstTime : null,
    groups: { conversation, toolSchema, overhead },
    note: 'chars-based estimate (CJK≈1 tok/char, others≈3.5 chars/tok); usage numbers are the real ones DSH metered',
  }
}

const K = (n) => {
  const v = Number(n) || 0
  if (Math.abs(v) >= 1e6) return (v / 1e6).toFixed(2) + 'M'
  if (Math.abs(v) >= 1e3) return (v / 1e3).toFixed(1) + 'K'
  return String(Math.round(v))
}
const pad = (s, n) => String(s).padEnd(n)
const lpad = (s, n) => String(s).padStart(n)
const dur = (ms) => {
  if (!Number.isFinite(ms) || ms <= 0) return '—'
  const s = Math.round(ms / 1000)
  const m = Math.floor(s / 60)
  return m > 0 ? `${m}分${s % 60}秒` : `${s}秒`
}

/** 把 breakdown 渲染成面板文本（对齐 DSH 的上下文统计样式）。 */
export function formatContext(b, session = {}) {
  const usage = b.usage ?? {}
  const ctxUsed = (usage.input || 0) + (usage.cacheRead || 0)
  const win = b.model?.maxTokens ?? null
  const pct = win ? Math.round((ctxUsed / win) * 100) : null
  const out = []

  out.push(`上下文用量${session.id ? `（会话 ${String(session.id).slice(0, 8)}）` : ''}`)
  out.push(`  已用 ${K(ctxUsed)}${win ? ` / ${K(win)}（${pct}%）` : ''}`)
  out.push('')

  out.push('构成')
  out.push(`  系统提示词 ${lpad('—', 10)}   不写入 session 日志`)
  out.push(`  工具定义   ${lpad(K(b.tools?.estTokens), 10)}   ${K(b.tools?.chars)} 字符 / ${b.tools?.count ?? 0} 个`)
  out.push(`  对话消息   ${lpad(K(b.groups?.conversation), 10)}   估算`)
  out.push(`  其他事件   ${lpad(K(b.groups?.overhead), 10)}   估算`)
  out.push('')

  out.push('会话统计')
  out.push(`  轮次 ${lpad(b.turns ?? 0, 6)}    步数 ${lpad(b.steps ?? 0, 6)}    日志行 ${lpad(b.rows ?? 0, 7)}`)
  out.push(`  跨度 ${lpad(dur(b.spanMs), 10)}    解压 ${lpad(K(b.totalChars), 8)} 字符`)
  if (b.model) out.push(`  模型 ${b.model.provider ?? '?'} / ${b.model.model ?? '?'}${b.model.reasoningEffort ? ` / ${b.model.reasoningEffort}` : ''}`)
  out.push('')

  out.push('Token 用量（assistant/message 实际计量）')
  out.push(`  未缓存输入 ${lpad(K(usage.input), 10)}    缓存读取 ${lpad(K(usage.cacheRead), 10)}`)
  out.push(`  输出       ${lpad(K(usage.output), 10)}    缓存命中 ${lpad(b.cacheHitRate === null ? '—' : b.cacheHitRate + '%', 10)}`)
  if (usage.cacheWrite) out.push(`  缓存写入   ${lpad(K(usage.cacheWrite), 10)}`)
  if (usage.reasoning) out.push(`  推理输出   ${lpad(K(usage.reasoning), 10)}`)
  out.push('')

  out.push('构成明细（按事件类型，前 12）')
  for (const t of (b.types ?? []).slice(0, 12)) {
    out.push(`  ${pad(t.type, 26)} ${lpad(t.rows, 5)} 行  ${lpad(K(t.chars), 8)} 字符  ~${lpad(K(t.estTokens), 8)} tok`)
  }
  out.push('')
  out.push('注：字符数为估算（中文≈1 tok/字，其余≈3.5 字符/tok）；Token 用量为 DSH 实测值。')

  return out.join('\n')
}

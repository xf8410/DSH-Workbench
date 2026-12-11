// context.js — 上下文构成分解（只统计长度，不保留任何文本）
import { readLogText } from './reader.js'

// context breakdown: where the context actually goes
//
// Reads the newest session log and classifies every line by its `type`, keeping
// ONLY lengths (chars / CJK count) — no prompt text, assistant body, tool
// argument or command output is retained. Then folds the `request/header`
// record for the model config and the tool-definition payload size, so a caller
// can see which bucket grows (assistant bodies, tool results, tool schemas).
//
// Token estimate: CJK chars ≈ 1 token each, everything else ≈ 3.5 chars/token.
// ---------------------------------------------------------------------------

const countCjk = (s) => {
  let n = 0
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i)
    if (c >= 0x4e00 && c <= 0x9fff) n++
  }
  return n
}

const estTokens = (chars, cjk) => Math.round(cjk + (chars - cjk) / 3.5)

export function readContextBreakdown(file) {
  const text = readLogText(file)
  const byType = new Map()
  let totalChars = 0
  let totalCjk = 0
  let rows = 0
  let header = null
  let headerChars = 0

  for (const line of text.split('\n')) {
    if (line.length === 0) continue
    let entry
    try { entry = JSON.parse(line) } catch { continue }
    const type = String(entry?.type ?? '?')
    const cjk = countCjk(line)
    const bucket = byType.get(type) ?? { rows: 0, chars: 0, cjk: 0 }
    bucket.rows += 1
    bucket.chars += line.length
    bucket.cjk += cjk
    byType.set(type, bucket)
    totalChars += line.length
    totalCjk += cjk
    rows += 1
    if (type === 'request/header' && entry?.data?.header) {
      header = entry.data.header
      headerChars = line.length
    }
  }

  const types = [...byType.entries()]
    .map(([type, b]) => ({ type, rows: b.rows, chars: b.chars, cjk: b.cjk, estTokens: estTokens(b.chars, b.cjk) }))
    .sort((a, b) => b.chars - a.chars)

  let model = null
  let toolCount = 0
  let toolChars = 0
  if (header) {
    const cfg = header.config ?? {}
    model = {
      provider: cfg.provider ?? null,
      model: cfg.model ?? null,
      reasoningEffort: cfg.reasoningEffort ?? null,
      maxTokens: cfg.maxTokens ?? null,
    }
    const tools = Array.isArray(header.tools) ? header.tools : []
    toolCount = tools.length
    for (const t of tools) {
      try { toolChars += JSON.stringify(t).length } catch { /* circular */ }
    }
  }

  return {
    file,
    rows,
    totalChars,
    totalCjk,
    estTokens: estTokens(totalChars, totalCjk),
    types,
    model,
    tools: { count: toolCount, chars: toolChars, estTokens: estTokens(toolChars, 0) },
    headerChars,
    note: 'chars-based estimate (CJK≈1 tok/char, others≈3.5 chars/tok). '
      + 'The durable log holds the whole history; the live context window is smaller '
      + 'because DSH compacts it (see compaction/summary rows).',
  }
}

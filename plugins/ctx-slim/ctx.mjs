#!/usr/bin/env node
/**
 * ctx-analyze.mjs — DSH 会话上下文分析
 *
 * 目标：找出 token 消耗的大头，给出压缩建议。
 *
 * 用法:
 *   node ctx-analyze.mjs                      # 分析最新 session
 *   node ctx-analyze.mjs --all                # 分析全部 session
 *   node ctx-analyze.mjs --top 20             # 列 top 20 大消息
 */
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';

const DSH = process.env.DSH_HOME || '/data/user/0/io.github.jackwener.dsh.wb/files/dsh-home';
const SESS = path.join(DSH, 'sessions');

function findSessions() {
  const out = [];
  (function walk(d) {
    for (const e of fs.readdirSync(d, { withFileTypes: true })) {
      const p = path.join(d, e.name);
      if (e.isDirectory()) walk(p);
      else if (e.name.endsWith('.jsonl.zstd')) out.push(p);
    }
  })(SESS);
  return out;
}

function readSession(file) {
  const raw = fs.readFileSync(file);
  let text;
  try {
    text = zlib.zstdDecompressSync(raw).toString('utf8');
  } catch (e) {
    // 尝试带 dictionary 的变体 / 直接当文本
    try { text = raw.toString('utf8'); } catch { return []; }
  }
  return text.split('\n').filter(Boolean).map(l => { try { return JSON.parse(l); } catch { return null; } }).filter(Boolean);
}

/** 估算 token（DeepSeek: 1 token ≈ 3.5 字符 中文 / 4 字符 英文） */
function estTokens(s) {
  if (typeof s !== 'string') s = JSON.stringify(s);
  let cjk = 0, other = 0;
  for (const ch of s) {
    const c = ch.codePointAt(0);
    if ((c >= 0x4e00 && c <= 0x9fff) || (c >= 0x3040 && c <= 0x30ff) || (c >= 0xac00 && c <= 0xd7af)) cjk++;
    else other++;
  }
  return Math.round(cjk / 1.5 + other / 4);
}

function analyze(files, topN) {
  const stats = {
    sessions: 0, events: 0, totalChars: 0, totalTokens: 0,
    byKind: {}, top: [], firstAt: Infinity, lastAt: 0,
  };
  for (const f of files) {
    const evs = readSession(f);
    if (!evs.length) continue;
    stats.sessions++;
    for (const ev of evs) {
      stats.events++;
      const kind = ev.type || ev.role || ev.kind || 'unknown';
      const json = JSON.stringify(ev);
      const len = json.length;
      const tok = estTokens(json);
      stats.totalChars += len;
      stats.totalTokens += tok;
      if (!stats.byKind[kind]) stats.byKind[kind] = { n: 0, chars: 0, tokens: 0 };
      stats.byKind[kind].n++;
      stats.byKind[kind].chars += len;
      stats.byKind[kind].tokens += tok;
      const ts = ev.ts || ev.at || ev.time || 0;
      if (ts && ts < stats.firstAt) stats.firstAt = ts;
      if (ts && ts > stats.lastAt) stats.lastAt = ts;
      // 记录大事件
      if (len > 4096) {
        let preview = '';
        try {
          const c = ev.content || ev.text || ev.message || ev.output || '';
          preview = (typeof c === 'string' ? c : JSON.stringify(c)).slice(0, 100);
        } catch {}
        stats.top.push({ file: path.basename(path.dirname(f)), kind, len, tok, preview });
      }
    }
  }
  stats.top.sort((a, b) => b.len - a.len);
  stats.top = stats.top.slice(0, topN);
  return stats;
}

function fmt(n) { return n.toLocaleString('en-US'); }
function mb(n) { return (n / 1048576).toFixed(2) + ' MB'; }

// ── main ──
const args = process.argv.slice(2);
const all = args.includes('--all');
const topN = args.includes('--top') ? parseInt(args[args.indexOf('--top') + 1]) || 20 : 20;

let files = findSessions();
if (!files.length) { console.log(`找不到 session（${SESS}）`); process.exit(1); }
files.sort((a, b) => fs.statSync(b).mtimeMs - fs.statSync(a).mtimeMs);
if (!all) files = files.slice(0, 1);

console.log(`DSH_HOME: ${DSH}`);
console.log(`分析 ${files.length} 个 session${all ? '（全部）' : '（最新）'}\n`);

const st = analyze(files, topN);

console.log(`=== 总量 ===`);
console.log(`  事件     ${fmt(st.events)}`);
console.log(`  字符     ${fmt(st.totalChars)}  (${mb(st.totalChars)})`);
console.log(`  估算 token ${fmt(st.totalTokens)}`);
if (st.lastAt > st.firstAt) {
  const hours = (st.lastAt - st.firstAt) / 3600000;
  console.log(`  时间跨度  ${hours.toFixed(1)} 小时`);
  console.log(`  平均 rate ${fmt(Math.round(st.totalTokens / Math.max(1, hours)))} token/小时`);
}

console.log(`\n=== 按类型 ===`);
const kinds = Object.entries(st.byKind).sort((a, b) => b[1].chars - a[1].chars);
for (const [k, v] of kinds) {
  const pct = (v.chars / st.totalChars * 100).toFixed(1);
  console.log(`  ${k.padEnd(20)} ${String(v.n).padStart(6)} 次  ${fmt(v.chars).padStart(12)} 字符  ${pct.padStart(5)}%  ~${fmt(v.tokens)} tok`);
}

console.log(`\n=== 最大的 ${st.top.length} 个事件 ===`);
for (const t of st.top) {
  console.log(`  ${fmt(t.len).padStart(10)} 字符  ~${fmt(t.tok).padStart(7)} tok  [${t.kind}]  ${t.preview.replace(/\n/g, ' ')}`);
}

// 压缩建议
console.log(`\n=== 压缩建议 ===`);
const toolKinds = kinds.filter(([k]) => /tool|result|output|function/i.test(k));
const toolChars = toolKinds.reduce((s, [, v]) => s + v.chars, 0);
if (toolChars > st.totalChars * 0.5) {
  console.log(`  ⚠ 工具输出占 ${(toolChars / st.totalChars * 100).toFixed(0)}% —— 最大优化点`);
  console.log(`    建议：>8KB 的工具输出改为"存文件 + 返回摘要"`);
}
const bigEvents = st.top.filter(t => t.len > 16384);
if (bigEvents.length) {
  const save = bigEvents.reduce((s, t) => s + t.len, 0) * 0.8;
  console.log(`  ⚠ ${bigEvents.length} 个 >16KB 的事件共 ${mb(bigEvents.reduce((s, t) => s + t.len, 0))}`);
  console.log(`    截断到 4KB 可省 ~${mb(save)}（~${fmt(Math.round(save / 3.5))} tok/轮）`);
}
console.log(`\n提示: 每次请求会重读全部历史（cacheRead），所以省 1 MB ≈ 每轮省 28 万 tok`);

#!/usr/bin/env node
/**
 * apply.mjs — 把 session 日志里的大事件剪成"存文件 + 指针"
 *
 * 原理：DSH 恢复会话时从 session.v4.jsonl.zstd 读历史 → 剪小它 = 真正腾出上下文。
 * 只处理非活跃会话（无 session.lock 归属），每个文件先备份 .orig。
 *
 * 用法:
 *   node apply.mjs --scan                 只统计能省多少
 *   node apply.mjs --apply --min 8000     实际剪（>8KB 的事件）
 *   node apply.mjs --apply --id <sid>     只处理指定 session
 *   node apply.mjs --restore --id <sid>   还原
 */
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';

const DSH = process.env.DSH_HOME || '/data/user/0/io.github.jackwener.dsh.wb/files/dsh-home';
const SESS = path.join(DSH, 'sessions');
const SPILL = '/sdcard/umameta/out/ctx-spill';

const args = process.argv.slice(2);
const mode = args.includes('--apply') ? 'apply' : args.includes('--restore') ? 'restore' : 'scan';
const MIN = args.includes('--min') ? parseInt(args[args.indexOf('--min') + 1]) || 2048 : 2048;
const KEEP = args.includes('--keep') ? parseInt(args[args.indexOf('--keep') + 1]) || 1500 : 1500;
const ONLY = args.includes('--id') ? args[args.indexOf('--id') + 1] : null;

function sessions() {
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

const TEXT_KEYS = ['text', 'content', 'output', 'message', 'result', 'stdout', 'stderr'];

/** 收集一个事件里所有超长字符串的路径 */
function bigStrings(obj, base = [], out = []) {
  if (typeof obj === 'string') {
    if (obj.length > MIN) out.push({ path: base, len: obj.length });
    return out;
  }
  if (Array.isArray(obj)) { obj.forEach((v, i) => bigStrings(v, [...base, i], out)); return out; }
  if (obj && typeof obj === 'object') for (const k of Object.keys(obj)) bigStrings(obj[k], [...base, k], out);
  return out;
}

function getAt(obj, p) { return p.reduce((a, k) => a?.[k], obj); }
function setAt(obj, p, v) {
  const last = p[p.length - 1];
  const parent = p.slice(0, -1).reduce((a, k) => a[k], obj);
  parent[last] = v;
}

function processFile(file, doApply) {
  const sid = path.basename(path.dirname(file));
  if (ONLY && sid !== ONLY) return null;
  // 活跃判断：5 分钟内被写过

  const active = Date.now() - fs.statSync(file).mtimeMs < 5 * 60 * 1000;  // 5分钟内写过=活跃

  const raw = fs.readFileSync(file);
  let text;
  try { text = zlib.zstdDecompressSync(raw).toString('utf8'); } catch { return null; }
  const lines = text.split('\n').filter(Boolean);

  let before = 0, after = 0, cut = 0, cutChars = 0;
  const newLines = [];
  for (const line of lines) {
    before += line.length;
    let ev;
    try { ev = JSON.parse(line); } catch { newLines.push(line); after += line.length; continue; }

    const big = bigStrings(ev).filter(b => TEXT_KEYS.includes(b.path[b.path.length - 1]));
    if (!big.length) { newLines.push(line); after += line.length; continue; }

    if (doApply && !active) {
      fs.mkdirSync(SPILL, { recursive: true });
      for (const b of big) {
        const v = getAt(ev, b.path);
        const fn = path.join(SPILL, `${sid}-${ev.seq ?? 0}-${b.path.join('.')}.txt`);
        fs.writeFileSync(fn, typeof v === 'string' ? v : JSON.stringify(v));
        const keepN = Math.min(KEEP, b.len);
        const head = (typeof v === "string" ? v : JSON.stringify(v)).slice(0, keepN);
        setAt(ev, b.path, `${head}
…[余 ${b.len - keepN} 字符已剪，全文 ${fn}]`);
        cut++; cutChars += b.len;
      }
      const out = JSON.stringify(ev);
      newLines.push(out);
      after += out.length;
    } else {
      after += line.length;
      cut++; cutChars += big.reduce((s, b) => s + b.len, 0);
    }
  }

  if (!cut) return null;
  const result = { sid, file, active, events: cut, cutChars, savedChars: after - before, before, after };

  if (doApply && !active && cutChars) {
    const bak = file + '.orig';
    if (!fs.existsSync(bak)) fs.copyFileSync(file, bak);
    const newText = newLines.join('\n') + '\n';
    fs.writeFileSync(file, zlib.zstdCompressSync(Buffer.from(newText)));
    result.applied = true;
    result.newSize = fs.statSync(file).size;
  }
  return result;
}

const files = sessions();
console.log(`DSH_HOME=${DSH}\n模式=${mode}  阈值=${MIN}\n`);

if (mode === 'restore') {
  let n = 0;
  for (const f of files) {
    const sid = path.basename(path.dirname(f));
    if (ONLY && sid !== ONLY) continue;
    const bak = f + '.orig';
    if (fs.existsSync(bak)) { fs.copyFileSync(bak, f); n++; console.log(`  还原 ${sid}`); }
  }
  console.log(`还原 ${n} 个`);
  process.exit(0);
}

const rows = files.map(f => processFile(f, mode === 'apply')).filter(Boolean);
rows.sort((a, b) => b.cutChars - a.cutChars);
for (const r of rows.slice(0, 15)) {
  const pct = (r.cutChars / r.before * 100).toFixed(0);
  console.log(`  ${r.active ? '[活跃]' : '      '} ${r.sid.slice(0, 8)}  ${r.events} 处  ${(r.cutChars / 1048576).toFixed(2)} MB  ${pct}%  文件 ${(r.before / 1048576).toFixed(1)}→${(r.after / 1048576).toFixed(1)} MB${r.applied ? '  已剪' : ''}`);
}
const tot = rows.reduce((s, r) => s + r.cutChars, 0);
const tok = Math.round(tot / 3.5);
console.log(`\n合计可剪 ${(tot / 1048576).toFixed(2)} MB ≈ ${tok.toLocaleString()} tok`);
if (mode === 'scan') console.log(`实际执行: node apply.mjs --apply --min ${MIN}`);
if (rows.some(r => r.active)) console.log(`注意: 活跃会话已跳过（有 session.lock）`);

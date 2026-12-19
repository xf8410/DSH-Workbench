import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, existsSync, mkdirSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { zstdCompressSync } from 'node:zlib'
import { apply } from '../packages/plugin-tokentracker/index.js'
import { readSessions, READER_LIMITS } from '../packages/plugin-tokentracker/reader.js'

const dir = mkdtempSync(join(tmpdir(), 'wb063-'))
const root = join(dir, 'stats')
const sessionsRoot = join(dir, 'sessions')
mkdirSync(sessionsRoot)

test('no startup writes, explicit scan still works', async () => {
  let tool
  apply({ tools: { register(t) { tool = t } }, on() {} }, {root, sessionsRoot})
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(existsSync(root), false)
  await tool.execute({action:'scan'})
  assert.ok(existsSync(join(root, 'usage.json')))
})

test('oversized and corrupt compressed histories do not poison healthy logs', () => {
  const log = (n, body) => writeFileSync(join(sessionsRoot, `session.v${n}.jsonl.zstd`), body)
  log(1, zstdCompressSync(Buffer.alloc(READER_LIMITS.MAX_BYTES + 1, 65)))
  log(2, Buffer.from('bad frame'))
  log(3, zstdCompressSync(Buffer.from(JSON.stringify({type:'assistant/message',time:Date.now(),data:{usage:{inputTokens:24,outputTokens:2,totalTokens:26}}})+'\n')))
  const stats = readSessions(sessionsRoot)
  assert.equal(stats.files, 3)
  assert.equal(stats.errors.length, 2)
  assert.ok(stats.errors.some(row => row.error === 'TOO_LARGE'))
  assert.equal(stats.records.length, 1)
  assert.equal(stats.records[0].total, 26)
})
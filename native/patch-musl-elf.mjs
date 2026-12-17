#!/usr/bin/env node
// Rewrite DT_NEEDED / DT_SONAME names inside an ELF64 .dynstr in place.
//
// Android's package manager only extracts native libraries whose names end in
// ".so". The Alpine musl loader and its C++ runtime use SONAMEs such as
// "libc.musl-aarch64.so.1" and "libstdc++.so.6". Every replacement below has
// the same byte length as the original, so the dynamic string table layout
// (which ELF linkers freely suffix-share) never changes and no offset moves.
//
//   node native/patch-musl-elf.mjs FILE OLD=NEW [OLD=NEW ...]
//
// The search is restricted to the exact .dynstr section and to NUL-terminated
// strings, so embedded copies elsewhere (for example Bun's .bun payload) are
// left untouched. Missing / duplicate matches are reported as a count; the
// caller verifies the resulting dependency graph with verify-opencode-runtime.mjs.
import { readFileSync, writeFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

export const SECTION_NAME = '.dynstr'

/** Return { start, size } of an ELF64 section, or throw when it is missing. */
export function findSection(buf, wanted) {
  if (buf.length < 64 || buf.readUInt32BE(0) !== 0x7f454c46 || buf[4] !== 2 || buf[5] !== 1) {
    throw new Error('not an ELF64 little-endian file')
  }
  const shoff = Number(buf.readBigUInt64LE(40))
  const shentsize = buf.readUInt16LE(58)
  const shnum = buf.readUInt16LE(60)
  const shstrndx = buf.readUInt16LE(62)
  if (shoff <= 0 || shentsize < 64 || shnum === 0 || shstrndx >= shnum) throw new Error('ELF has no section table')
  const shstr = shoff + shstrndx * shentsize
  const namesOff = Number(buf.readBigUInt64LE(shstr + 24))
  const namesSize = Number(buf.readBigUInt64LE(shstr + 32))
  if (namesOff + namesSize > buf.length) throw new Error('bad section-name table')
  const names = buf.subarray(namesOff, namesOff + namesSize)
  for (let i = 0; i < shnum; i += 1) {
    const p = shoff + i * shentsize
    const nameIndex = buf.readUInt32LE(p)
    if (nameIndex >= names.length) continue
    const end = names.indexOf(0, nameIndex)
    const name = names.subarray(nameIndex, end === -1 ? names.length : end).toString('utf8')
    if (name !== wanted) continue
    return { start: Number(buf.readBigUInt64LE(p + 24)), size: Number(buf.readBigUInt64LE(p + 32)) }
  }
  throw new Error(`ELF section ${wanted} not found`)
}

/** Replace every exact NUL-terminated match inside .dynstr. Returns { buffer, counts }. */
export function patchDynstr(buf, replacements) {
  const { start, size } = findSection(buf, SECTION_NAME)
  const end = start + size
  if (end > buf.length) throw new Error('.dynstr extends past end of file')
  const out = Buffer.from(buf)
  const counts = {}
  for (const [oldName, newName] of Object.entries(replacements)) {
    if (oldName === newName) continue
    if (Buffer.byteLength(oldName) !== Buffer.byteLength(newName)) {
      throw new Error(`replacement length differs: ${oldName} -> ${newName}`)
    }
    const needle = Buffer.from(oldName, 'latin1')
    const repl = Buffer.from(newName, 'latin1')
    let from = start
    let count = 0
    for (;;) {
      const at = out.indexOf(needle, from)
      if (at === -1 || at + needle.length > end) break
      // Only strings that start at a string boundary count (a match in the
      // middle of a longer symbol name is not a SONAME).
      const before = at === start ? 0 : out[at - 1]
      if (before === 0) {
        repl.copy(out, at)
        count += 1
      }
      from = at + 1
    }
    counts[oldName] = count
  }
  return { buffer: out, counts }
}

const isMain = process.argv[1] !== undefined && import.meta.url === pathToFileURL(resolve(process.argv[1])).href
if (isMain) {
  const [, , file, ...pairs] = process.argv
  if (!file || pairs.length === 0 || pairs.some(p => !p.includes('='))) {
    console.error('usage: patch-musl-elf.mjs ELF OLD=NEW [OLD=NEW ...]')
    process.exit(2)
  }
  const replacements = Object.fromEntries(pairs.map(p => p.split(/=(.*)/s).slice(0, 2)))
  const source = readFileSync(file)
  const { buffer, counts } = patchDynstr(source, replacements)
  writeFileSync(file, buffer)
  console.log(JSON.stringify({ file, counts }))
}
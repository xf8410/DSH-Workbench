#!/usr/bin/env node
// Verify the four native-library files that native/opencode.sh puts in jniLibs.
//
// Android only extracts `lib*.so` entries, so the musl loader and its runtime are
// renamed with equal-length names (see patch-musl-elf.mjs). This script reads the
// ELF dynamic section (not strings) and asserts the dependency graph points only
// at files that will actually exist in nativeLibraryDir on the phone.
import { readFileSync, statSync } from 'node:fs'
import { join } from 'node:path'

export const LOADER = 'libc.musl-aarch64_x.so'
export const PAYLOAD = 'libopencode-payload.so'
export const STDCXX = 'libstdc++_x.so'
export const LIBGCC = 'libgcc_s_x.so'

export const EXPECTED = {
  [LOADER]: { soname: LOADER, needed: [] },
  [STDCXX]: { soname: STDCXX, needed: [LIBGCC, LOADER] },
  [LIBGCC]: { soname: LIBGCC, needed: [LOADER] },
  [PAYLOAD]: { soname: null, needed: [LOADER, STDCXX] },
}

/** Read DT_NEEDED and DT_SONAME from an ELF64 LE aarch64 file. */
export function dynamicInfo(buf) {
  if (buf.length < 64 || buf.readUInt32BE(0) !== 0x7f454c46 || buf[4] !== 2 || buf[5] !== 1) {
    throw new Error('not an ELF64 little-endian file')
  }
  if (buf.readUInt16LE(18) !== 183) throw new Error(`not aarch64 (e_machine=${buf.readUInt16LE(18)})`)
  const phoff = Number(buf.readBigUInt64LE(32))
  const phentsize = buf.readUInt16LE(54)
  const phnum = buf.readUInt16LE(56)
  if (phoff <= 0 || phentsize < 56 || phnum === 0) throw new Error('ELF has no program table')
  const loads = []
  let dyn
  for (let i = 0; i < phnum; i += 1) {
    const p = phoff + i * phentsize
    const type = buf.readUInt32LE(p)
    if (type === 1) {
      loads.push({
        off: Number(buf.readBigUInt64LE(p + 8)),
        va: Number(buf.readBigUInt64LE(p + 16)),
        filesz: Number(buf.readBigUInt64LE(p + 32)),
      })
    } else if (type === 2) {
      dyn = { off: Number(buf.readBigUInt64LE(p + 8)), size: Number(buf.readBigUInt64LE(p + 32)) }
    }
  }
  if (!dyn) throw new Error('ELF has no PT_DYNAMIC')
  const mapVa = va => {
    for (const load of loads) {
      if (va >= load.va && va < load.va + load.filesz) return load.off + (va - load.va)
    }
    return -1
  }
  const entries = []
  let strtabVa
  let strsz
  for (let o = dyn.off; o + 16 <= dyn.off + dyn.size; o += 16) {
    const tag = Number(buf.readBigInt64LE(o))
    const val = Number(buf.readBigUInt64LE(o + 8))
    entries.push([tag, val])
    if (tag === 5) strtabVa = val
    if (tag === 10) strsz = val
    if (tag === 0) break
  }
  if (strtabVa === undefined || !strsz) throw new Error('ELF dynamic table has no DT_STRTAB/DT_STRSZ')
  const strtabAt = mapVa(strtabVa)
  if (strtabAt < 0 || strtabAt + strsz > buf.length) throw new Error('ELF DT_STRTAB does not map into the file')
  const readStr = offset => {
    if (offset >= strsz) throw new Error(`string offset ${offset} outside .dynstr`)
    let e = strtabAt + offset
    const limit = strtabAt + strsz
    while (e < limit && buf[e] !== 0) e += 1
    if (e >= limit) throw new Error('unterminated dynamic string')
    return buf.subarray(strtabAt + offset, e).toString('utf8')
  }
  const needed = []
  let soname = null
  for (const [tag, val] of entries) {
    if (tag === 1) needed.push(readStr(val))
    if (tag === 14) soname = readStr(val)
  }
  return { needed, soname }
}

export function verifyRuntime(dir) {
  const errors = []
  const files = {}
  for (const [name, expected] of Object.entries(EXPECTED)) {
    const path = join(dir, name)
    let size = 0
    try { size = statSync(path).size } catch { errors.push(`missing native library: ${name}`); continue }
    if (size === 0) { errors.push(`empty native library: ${name}`); continue }
    if (!name.endsWith('.so')) errors.push(`Android will not extract ${name} (needs .so)`)
    let info
    try { info = dynamicInfo(readFileSync(path)) } catch (error) { errors.push(`${name}: ${error.message}`); continue }
    const wantNeeded = [...expected.needed].sort()
    const haveNeeded = [...info.needed].sort()
    if (JSON.stringify(wantNeeded) !== JSON.stringify(haveNeeded)) {
      errors.push(`${name}: needed ${JSON.stringify(haveNeeded)}, expected ${JSON.stringify(wantNeeded)}`)
    }
    if (expected.soname !== null && info.soname !== expected.soname) {
      errors.push(`${name}: soname ${JSON.stringify(info.soname)}, expected ${JSON.stringify(expected.soname)}`)
    }
    for (const dep of info.needed) {
      if (!dep.endsWith('.so')) errors.push(`${name}: dependency ${dep} is not an Android native-library name`)
      if (!(dep in EXPECTED)) errors.push(`${name}: unexpected dependency ${dep}`)
    }
    files[name] = { bytes: size, soname: info.soname, needed: info.needed }
  }
  const payload = files[PAYLOAD]
  if (payload && payload.bytes < 100 * 1024 * 1024) {
    errors.push(`${PAYLOAD}: ${payload.bytes} bytes is smaller than the pinned OpenCode payload`)
  }
  return { ok: errors.length === 0, dir, files, errors }
}

const isMain = process.argv[1] !== undefined && process.argv[1].endsWith('verify-opencode-runtime.mjs')
if (isMain) {
  const dir = process.argv[2]
  if (!dir) {
    console.error('usage: verify-opencode-runtime.mjs JNI_ABI_DIR')
    process.exit(2)
  }
  const result = verifyRuntime(dir)
  console.log(JSON.stringify(result, null, 2))
  if (!result.ok) process.exit(1)
}
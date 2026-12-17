#!/usr/bin/env bash
# Fetch the pinned OpenCode Linux arm64-musl runtime and place it in jniLibs so the
# app can run it without Termux, root, or a separately installed Linux userspace.
#
#   native/opencode.sh fetch
#
# Output files (arm64-v8a, all accepted by Android's native-library extractor):
#   libopencode-payload.so   OpenCode 1.19.6 (Bun standalone ELF, 219 MB)
#   libc.musl-aarch64_x.so   Alpine musl 1.2.5 loader
#   libstdc++_x.so           Alpine libstdc++ 14.2.0
#   libgcc_s_x.so            Alpine libgcc 14.2.0
#
# The loader and C++ libraries are renamed with equal-length names (the original
# SONAMEs end in ".so.1"/".so.6", which Android does not extract), and their
# .dynstr entries are rewritten in place by patch-musl-elf.mjs. Nothing links
# against Android's bionic linker: the plugin spawns libc.musl-aarch64_x.so with
# `--library-path <nativeLibraryDir> <nativeLibraryDir>/libopencode-payload.so`.
#
# Run AFTER native/prebuilt.sh fetch (that script clears jniLibs/*.so first).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/.." && pwd)"
WORK="${WORK:-$(cd "$REPO/.." && pwd)/toolchains}"
JNI_DIR="${JNI_DIR:-$WORK/out/jniLibs}"
ABI=arm64-v8a
DEST="$JNI_DIR/$ABI"
CACHE="${OPENCODE_CACHE:-$WORK/opencode}"
UNPACKED="$CACHE/unpacked"

pin() { sed -n "s/^$1=//p" "$HERE/opencode.pin"; }

download() {
  local label="$1" url="$2" out="$3" want="$4"
  if [[ -f "$out" && "$(sha256sum "$out" | cut -d' ' -f1)" == "$want" ]]; then
    echo "[opencode] cached $label ($(basename "$out"))"
    return 0
  fi
  echo "[opencode] downloading $label: $url"
  mkdir -p "$(dirname "$out")"
  curl -fL --retry 3 --retry-delay 2 -o "$out.part" "$url"
  local got
  got="$(sha256sum "$out.part" | cut -d' ' -f1)"
  if [[ "$got" != "$want" ]]; then
    echo "[opencode] sha256 mismatch for $label: want $want, got $got" >&2
    rm -f "$out.part"
    exit 1
  fi
  mv "$out.part" "$out"
}

fetch() {
  local version
  version="$(pin version)"
  printf '%s\n' "$version" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$' || {
    echo "[opencode] bad version in opencode.pin" >&2
    exit 1
  }
  mkdir -p "$CACHE" "$DEST"

  download "OpenCode $version" "$(pin opencode_url)" "$CACHE/opencode.tgz" "$(pin opencode_sha256)"
  download "musl loader" "$(pin musl_url)" "$CACHE/musl.apk" "$(pin musl_sha256)"
  download "libstdc++" "$(pin libstdcxx_url)" "$CACHE/libstdcxx.apk" "$(pin libstdcxx_sha256)"
  download "libgcc" "$(pin libgcc_url)" "$CACHE/libgcc.apk" "$(pin libgcc_sha256)"

  rm -rf "$UNPACKED"
  mkdir -p "$UNPACKED"
  tar -xzf "$CACHE/opencode.tgz" -C "$UNPACKED" package/bin/opencode
  tar -xzf "$CACHE/musl.apk" -C "$UNPACKED" lib/ld-musl-aarch64.so.1
  tar -xzf "$CACHE/libstdcxx.apk" -C "$UNPACKED" usr/lib/libstdc++.so.6.0.33
  tar -xzf "$CACHE/libgcc.apk" -C "$UNPACKED" usr/lib/libgcc_s.so.1

  cp "$UNPACKED/package/bin/opencode" "$DEST/libopencode-payload.so"
  cp "$UNPACKED/lib/ld-musl-aarch64.so.1" "$DEST/libc.musl-aarch64_x.so"
  cp "$UNPACKED/usr/lib/libstdc++.so.6.0.33" "$DEST/libstdc++_x.so"
  cp "$UNPACKED/usr/lib/libgcc_s.so.1" "$DEST/libgcc_s_x.so"

  node "$HERE/patch-musl-elf.mjs" "$DEST/libc.musl-aarch64_x.so" \
    libc.musl-aarch64.so.1=libc.musl-aarch64_x.so
  node "$HERE/patch-musl-elf.mjs" "$DEST/libstdc++_x.so" \
    libc.musl-aarch64.so.1=libc.musl-aarch64_x.so \
    libstdc++.so.6=libstdc++_x.so \
    libgcc_s.so.1=libgcc_s_x.so
  node "$HERE/patch-musl-elf.mjs" "$DEST/libgcc_s_x.so" \
    libc.musl-aarch64.so.1=libc.musl-aarch64_x.so \
    libgcc_s.so.1=libgcc_s_x.so
  node "$HERE/patch-musl-elf.mjs" "$DEST/libopencode-payload.so" \
    libc.musl-aarch64.so.1=libc.musl-aarch64_x.so \
    libstdc++.so.6=libstdc++_x.so \
    libgcc_s.so.1=libgcc_s_x.so

  chmod 0755 "$DEST/libc.musl-aarch64_x.so" "$DEST/libopencode-payload.so" \
    "$DEST/libstdc++_x.so" "$DEST/libgcc_s_x.so"
  node "$HERE/verify-opencode-runtime.mjs" "$DEST"
  echo "[opencode] $version → $DEST"
}

case "${1:-}" in
  fetch) fetch ;;
  *) echo 'usage: native/opencode.sh fetch'; exit 1 ;;
esac
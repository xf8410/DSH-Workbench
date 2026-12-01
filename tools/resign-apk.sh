#!/usr/bin/env bash
# 用固定证书把构建产物补齐成 v1 + v2 + v3 三种签名方案。
#
# 背景：AGP 在 minSdk ≥ 24 时会丢掉 v1（JAR）签名，某些厂商安装器 / 文件管理器只认
# META-INF/*.SF，看到没有就把包判成"未签名"。signingConfig 的 enableV1Signing = true
# 在新版 AGP 上不一定生效，所以构建完再签一遍，代价几秒，换的是"任何安装器都能装"。
#
#   bash tools/resign-apk.sh <apk>
#
# 口令来源与 app/build.gradle.kts 一致：DSH_SIGNING_* 环境变量 › 仓库默认值。
set -euo pipefail

apk="${1:?usage: resign-apk.sh <apk>}"
[ -f "$apk" ] || { echo "no such apk: $apk" >&2; exit 1; }

sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
find_tool() {
  local name="$1"
  command -v "$name" 2>/dev/null && return 0
  [ -n "$sdk" ] && ls "$sdk"/build-tools/*/"$name" 2>/dev/null | tail -n 1 && return 0
  return 1
}
APKSIGNER="$(find_tool apksigner || true)"
ZIPALIGN="$(find_tool zipalign || true)"
[ -n "$APKSIGNER" ] && [ -x "$APKSIGNER" ] || { echo "apksigner not found" >&2; exit 1; }
[ -n "$ZIPALIGN" ] && [ -x "$ZIPALIGN" ] || { echo "zipalign not found" >&2; exit 1; }

KS="${DSH_SIGNING_STORE_FILE:-signing/release.keystore}"
KS_PASS="${DSH_SIGNING_STORE_PASSWORD:-hualuo-override-install-2026}"
KEY_PASS="${DSH_SIGNING_KEY_PASSWORD:-$KS_PASS}"
ALIAS="${DSH_SIGNING_KEY_ALIAS:-hualuo}"

work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT
"$ZIPALIGN" -f -p 4 "$apk" "$work/aligned.apk"
# --min-sdk-version 21 是关键：apksigner 按"最低支持版本"决定要不要吐 v1/v2 签名块，
# 只看 APK 自己的 minSdk(29) 它会认为 v1 多余而跳过；对签名参数声明 21 才会三种方案都写。
"$APKSIGNER" sign -v \
  --ks "$KS" --ks-pass "pass:$KS_PASS" --ks-key-alias "$ALIAS" --key-pass "pass:$KEY_PASS" \
  --min-sdk-version 21 \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$work/signed.apk" "$work/aligned.apk" 2>&1 | tee "$work/sign.txt"
echo "--- apksigner sign ---"; cat "$work/sign.txt"
cp "$work/signed.apk" "$apk"

if ! "$APKSIGNER" verify -v --print-certs --min-sdk-version 21 "$apk" > "$work/verify.txt" 2>&1; then
  cat "$work/verify.txt" >&2
  echo "re-signed apk does not verify" >&2
  exit 1
fi
for scheme in "v1 scheme (JAR signing): true" "v2 scheme (APK Signature Scheme v2): true" "v3 scheme (APK Signature Scheme v3): true"; do
  grep -Fq "$scheme" "$work/verify.txt" || { echo "missing $scheme" >&2; cat "$work/verify.txt" >&2; exit 1; }
  echo "ok: $scheme"
done
sed -n 's/^Signer #1 certificate SHA-256 digest: /signed by: /p' "$work/verify.txt" | head -1

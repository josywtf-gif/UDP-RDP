#!/usr/bin/env bash
# Production uses the private permanent key. Legacy receiver uses its isolated public debug key.
set -euo pipefail
umask 077
legacy=false
if [[ "${1:-}" == "--legacy-receiver" ]]; then
  legacy=true
  shift
  [[ $# == 2 && "$(basename "$2")" == "UDP-RDP-receiver-legacy.apk" ]] || exit 2
fi
if (( $# == 0 || $# % 2 != 0 )); then
  echo "Usage: sign-apks.sh [--legacy-receiver] INPUT.apk OUTPUT.apk [INPUT.apk OUTPUT.apk ...]" >&2
  exit 2
fi
signer="${ANDROID_HOME:?Missing ANDROID_HOME}/build-tools/35.0.0/apksigner"
signing_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
temp="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/udprdp-signing.XXXXXX")"
trap 'rm -rf "$temp"' EXIT
if $legacy; then
  # The legacy package is separate from all production apps. This key is
  # deliberately public and is not proof of authenticity.
  aapt="$ANDROID_HOME/build-tools/35.0.0/aapt"
  "$aapt" dump badging "$1" > "$temp/legacy-badging.txt"
  grep -F "package: name='com.udprdp.receiver.legacy'" "$temp/legacy-badging.txt"
  grep -Fx "sdkVersion:'26'" "$temp/legacy-badging.txt"
  expected="c4f894c5d7519468fbaaea5d5234c1a8e6218400ab96420909193aeba164f39c"
  keystore="$signing_dir/legacy-debug.jks"
  alias=androiddebugkey
  export KEYSTORE_PASSWORD=android KEY_PASSWORD=android
  signing_args=(--v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false)
  min_api=26
else
  : "${KEYSTORE_BASE64:?Missing KEYSTORE_BASE64}"
  : "${KEYSTORE_PASSWORD:?Missing KEYSTORE_PASSWORD}"
  : "${KEY_ALIAS:?Missing KEY_ALIAS}"
  : "${KEY_PASSWORD:?Missing KEY_PASSWORD}"
  lineage="$signing_dir/signing-lineage.bin"
  expected="40c7e484d880478940eb5e47c75ba4e022b43a7a1d444172d0c6423f5d4d27f1"
  printf '%s  %s\n' f4210ba6cd1729d69c09de470328dc44b4a9c08ad18f5aaf5d03324dba174ede "$lineage" | sha256sum --check
  keystore="$temp/release.jks"
  printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$keystore"
  unset KEYSTORE_BASE64
  alias="$KEY_ALIAS"
  signing_args=(--rotation-min-sdk-version 28 --lineage "$lineage" --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true --v4-signing-enabled false)
  min_api=29
fi
keytool -exportcert -keystore "$keystore" -storepass:env KEYSTORE_PASSWORD -alias "$alias" -file "$temp/release.der"
printf '%s  %s\n' "$expected" "$temp/release.der" | sha256sum --check
while (( $# )); do
  input="$1"
  output="$2"
  shift 2
  test -f "$input"
  test "$input" != "$output"
  "$signer" sign "${signing_args[@]}" \
    --ks "$keystore" --ks-key-alias "$alias" --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD \
    --out "$output" "$input"
  "$signer" verify --verbose --print-certs "$output"
  for ((api=min_api; api<=35; api++)); do
    "$signer" verify --min-sdk-version "$api" --max-sdk-version "$api" --print-certs "$output" > "$temp/verify.txt"
    grep -Fx "Signer #1 certificate SHA-256 digest: $expected" "$temp/verify.txt"
    echo "$(basename "$output") API $api: configured certificate verified"
  done
  chmod 644 "$output"
done

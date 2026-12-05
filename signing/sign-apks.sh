#!/usr/bin/env bash
# Sign only with the permanent release key; the public lineage is not a private key.
set -euo pipefail
umask 077
if (( $# == 0 || $# % 2 != 0 )); then
  echo "Usage: sign-apks.sh INPUT.apk OUTPUT.apk [INPUT.apk OUTPUT.apk ...]" >&2
  exit 2
fi
: "${KEYSTORE_BASE64:?Missing KEYSTORE_BASE64}"
: "${KEYSTORE_PASSWORD:?Missing KEYSTORE_PASSWORD}"
: "${KEY_ALIAS:?Missing KEY_ALIAS}"
: "${KEY_PASSWORD:?Missing KEY_PASSWORD}"
signer="${ANDROID_HOME:?Missing ANDROID_HOME}/build-tools/35.0.0/apksigner"
lineage="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/signing-lineage.bin"
expected="40c7e484d880478940eb5e47c75ba4e022b43a7a1d444172d0c6423f5d4d27f1"
printf '%s  %s\n' f4210ba6cd1729d69c09de470328dc44b4a9c08ad18f5aaf5d03324dba174ede "$lineage" | sha256sum --check
temp="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/udprdp-signing.XXXXXX")"
trap 'rm -rf "$temp"' EXIT
printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$temp/release.jks"
unset KEYSTORE_BASE64
keytool -exportcert -keystore "$temp/release.jks" -storepass:env KEYSTORE_PASSWORD -alias "$KEY_ALIAS" -file "$temp/release.der"
printf '%s  %s\n' "$expected" "$temp/release.der" | sha256sum --check
while (( $# )); do
  input="$1"
  output="$2"
  shift 2
  test -f "$input"
  test "$input" != "$output"
  "$signer" sign --rotation-min-sdk-version 28 --lineage "$lineage" \
    --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true --v4-signing-enabled false \
    --ks "$temp/release.jks" --ks-key-alias "$KEY_ALIAS" --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD \
    --out "$output" "$input"
  "$signer" verify --verbose --print-certs "$output"
  for api in 29 30 31 32 33 34 35; do
    "$signer" verify --min-sdk-version "$api" --max-sdk-version "$api" --print-certs "$output" > "$temp/verify.txt"
    grep -Fx "Signer #1 certificate SHA-256 digest: $expected" "$temp/verify.txt"
    echo "$(basename "$output") API $api: permanent release certificate verified"
  done
  chmod 644 "$output"
done

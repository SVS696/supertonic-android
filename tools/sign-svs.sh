#!/usr/bin/env bash
# Локальная подпись. Передайте путь к каталогу Android build-tools и реквизиты ключа через окружение.
set -euo pipefail
: "${BUILD_TOOLS:?}" "${KEYSTORE:?}" "${KEY_ALIAS:?}" "${KEYSTORE_PASSWORD:?}"
export KEY_PASSWORD="${KEY_PASSWORD:-$KEYSTORE_PASSWORD}"
if [[ $# != 2 || ! -f $1 || -e $2 ]]; then
    echo "Usage: $0 unsigned.apk new-signed.apk" >&2
    exit 2
fi
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
"$BUILD_TOOLS/aapt" dump badging "$1" > "$temp/metadata"
grep -F "package: name='com.svs696.skaz'" "$temp/metadata"
grep -Fx "native-code: 'arm64-v8a'" "$temp/metadata"
"$BUILD_TOOLS/zipalign" -P 16 4 "$1" "$temp/aligned.apk"
"$BUILD_TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD \
    --out "$temp/signed.apk" "$temp/aligned.apk"
"$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$temp/signed.apk"
"$BUILD_TOOLS/zipalign" -c -P 16 4 "$temp/signed.apk"
mv "$temp/signed.apk" "$2"

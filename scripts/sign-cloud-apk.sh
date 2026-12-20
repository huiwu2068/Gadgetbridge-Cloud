#!/usr/bin/env bash
set -euo pipefail
umask 077
if [[ $# -ne 4 ]]; then
  echo 'Usage: sign-cloud-apk.sh unsigned.apk signed.apk encrypted-keystore.p12 password-file' >&2
  exit 2
fi
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK path}"
sdk_tools="${ANDROID_HOME}/build-tools/37.0.0"
input=$1
output=$2
keystore=$3
password_file=$4
expected_package='nodomain.freeyourgadget.gadgetbridge.cloud'
expected_sha256='c4688bfbb9bb4b5a85eb27182d4ef9c66cc2f3c864d0cd48225264be9296ff1a'
if [[ -e "$output" || ! -s "$input" || ! -s "$keystore" || ! -s "$password_file" ]]; then
  echo 'Missing input or existing output; signing stopped.' >&2
  exit 1
fi
actual_package=$("$sdk_tools/aapt" dump badging "$input" | sed -n "1s/package: name='\([^']*\)'.*/\1/p")
[[ "$actual_package" == "$expected_package" ]] || { echo 'Unexpected package ID.' >&2; exit 1; }
staging=$(mktemp -d -- "$(dirname -- "$output")/.cloud-sign-XXXXXXXX")
trap 'rm -f -- "$staging/aligned.apk" "$staging/signed.apk"; rmdir -- "$staging"' EXIT
"$sdk_tools/zipalign" -P 16 -f 4 "$input" "$staging/aligned.apk"
"$sdk_tools/apksigner" sign --ks "$keystore" --ks-type PKCS12 \
  --ks-key-alias gadgetbridge-cloud-release --ks-pass "file:$password_file" \
  --v4-signing-enabled false \
  --out "$staging/signed.apk" "$staging/aligned.apk"
verification=$("$sdk_tools/apksigner" verify --print-certs "$staging/signed.apk")
actual_sha256=$(awk '/certificate SHA-256 digest:/ {print tolower($NF)}' <<<"$verification" | sort -u)
[[ "$actual_sha256" == "$expected_sha256" ]] || { echo 'Signing certificate mismatch; no APK produced.' >&2; exit 1; }
mv --no-clobber -- "$staging/signed.apk" "$output"
test ! -e "$staging/signed.apk" || { echo 'Output was created concurrently; no overwrite performed.' >&2; exit 1; }
sha256sum -- "$output"

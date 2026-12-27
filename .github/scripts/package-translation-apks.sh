#!/usr/bin/env bash
# Sign both packages from one Gradle build. Remaining arguments are apksigner key options.
set -euo pipefail
unsigned=$1
output=$2
mode=$3
shift 3
tools="$ANDROID_HOME/build-tools/36.0.0"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
expected=org.thoughtcrime.securesms.translation
case "$mode" in
  standalone) expected+=.standalone ;;
  linked) ;;
  *) exit 1 ;;
esac

# Remove only the weights before signing. Keep the native runtime and licenses.
unzip -Z1 "$unsigned" 'assets/translation/*.gguf' > "$work/models"
test "$(wc -l < "$work/models")" -eq 1
zip -q -d "$unsigned" 'assets/translation/*.gguf' --out "$work/stripped.apk"
"$tools/zipalign" -P 16 -f 4 "$work/stripped.apk" "$work/update.apk"

update="${output/-$mode-/-$mode-update-}"
test "$update" != "$output"
"$tools/apksigner" sign "$@" --out "$output" "$unsigned"
"$tools/apksigner" sign "$@" --out "$update" "$work/update.apk"
for apk in "$output" "$update"; do
  "$tools/apksigner" verify --print-certs "$apk" > "$work/certs"
  grep -F 'certificate SHA-256 digest:' "$work/certs" > "$work/$(basename "$apk").cert"
  "$tools/aapt2" dump badging "$apk" | grep '^package:' > "$work/$(basename "$apk").package"
  test "$("$tools/aapt2" dump packagename "$apk")" = "$expected"
  unzip -tq "$apk" lib/arm64-v8a/libsignal_translation.so
done
cmp "$work/$(basename "$output").cert" "$work/$(basename "$update").cert"
cmp "$work/$(basename "$output").package" "$work/$(basename "$update").package"
"$tools/zipalign" -c -P 16 4 "$update"
unzip -Z1 "$update" > "$work/entries"
if grep -qi '\.gguf$' "$work/entries"; then exit 1; fi
cat "$work/$(basename "$output").cert"
echo "Verified $output and $update"

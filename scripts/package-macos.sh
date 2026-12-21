#!/bin/bash
# Called by :desktop:portableZip from the repository root on macOS.
set -euo pipefail
cpu=$(uname -m)
case "$cpu" in
  arm64) arch=ARM64 ;;
  x86_64) arch=x64 ;;
  *) exit 1 ;;
esac
dist="$PWD/build/dist"
mkdir -p "$dist"
work=$(mktemp -d "$PWD/desktop/build/mac.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
stage="$work/stage"
app=Img-to-SVG.app
zip="Img-to-SVG-macOS-$arch.zip"
mkdir "$stage"
ditto "desktop/build/compose/binaries/main/app/$app" "$stage/$app"
cp desktop/build/notices/THIRD-PARTY-NOTICES.txt "$stage/"
cp desktop/packaging/README-macOS.txt "$stage/README.txt"

# Seal nested runtime code before the outer bundle. No Developer ID or hardened runtime.
contents="$stage/$app/Contents"
runtime="$contents/runtime"
while IFS= read -r -d '' library; do
  codesign --force --sign - "$library"
done < <(find "$runtime" -type f -name '*.dylib' -print0)
codesign --force --sign - "$runtime"
codesign --force --sign - "$stage/$app"
ditto -c -k --norsrc "$stage" "$work/$zip"

# Validate the actual payload after a round trip, including paths with spaces.
out="$work/extracted app"
ditto -x -k "$work/$zip" "$out"
contents="$out/$app/Contents"
launcher="$contents/MacOS/Img-to-SVG"
home="$contents/runtime/Contents/Home"
test -x "$launcher"
test -s "$home/lib/modules"
test -d "$home/legal"
test -s "$out/THIRD-PARTY-NOTICES.txt"
test -s "$out/README.txt"
plutil -lint "$contents/Info.plist"
codesign --verify --deep --strict --verbose=2 "$out/$app"
jar=( "$contents"/app/skiko-awt-runtime-macos-*.jar )
# Skiko ships both architectures in one JAR. Extract only the library the JVM loads.
skia="libskiko-macos-$(echo "$arch" | tr '[:upper:]' '[:lower:]').dylib"
unzip -p "${jar[0]}" "$skia" > "$work/skiko.dylib"
for binary in "$launcher" "$home/lib/server/libjvm.dylib" "$work/skiko.dylib"; do
  file "$binary"
  lipo "$binary" -verify_arch "$cpu"
done
env -u JAVA_HOME PATH=/usr/bin:/bin "$launcher" --self-check "$work/check" || {
  cat "$work/check/self-check.txt"
  exit 1
}
cat "$work/check/self-check.txt"
grep -F 'RESULT: PASSED' "$work/check/self-check.txt"
grep -F 'runtime inside the application folder' "$work/check/self-check.txt"
mv "$work/$zip" "$dist/"
cd "$dist"
shasum -a 256 "$zip" > "$zip.sha256"

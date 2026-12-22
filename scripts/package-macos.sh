#!/bin/bash
# Called by :desktop:portableZip from the repository root on macOS.
set -euo pipefail
version=${1:?missing release version}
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
printf "Img-to-SVG %s (%s)\n" "$version" "$arch" > "$stage/VERSION.txt"
ditto "desktop/build/compose/binaries/main/app/$app" "$stage/$app"
cp desktop/build/notices/THIRD-PARTY-NOTICES.txt "$stage/"
cp desktop/packaging/README-macOS.txt "$stage/README.txt"

# Seal nested runtime code before the outer bundle. No Developer ID or hardened runtime.
contents="$stage/$app/Contents"
runtime="$contents/runtime"
# Match the deployment target of the JDK 17 launcher and runtime.
/usr/libexec/PlistBuddy -c 'Set :LSMinimumSystemVersion 11.0' "$contents/Info.plist"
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
grep -Fx "Img-to-SVG $version ($arch)" "$out/VERSION.txt"
plutil -lint "$contents/Info.plist"
codesign --verify --deep --strict --verbose=2 "$out/$app"
for binary in "$launcher" "$home/lib/server/libjvm.dylib"; do
  file "$binary"
  lipo "$binary" -verify_arch "$cpu"
done

# Compose may unpack native resources during packaging. Check loose libraries
# and the remaining JAR entries individually, never a concatenated byte stream.
mkdir "$work/natives"
for jar in "$contents"/app/skiko-awt-runtime-macos-*.jar; do
  unzip -Z1 "$jar"
  unzip -o -q "$jar" '*.dylib' -d "$work/natives" || test "$?" = 11
done
found=false
while IFS= read -r -d '' library; do
  file "$library"
  if lipo "$library" -verify_arch "$cpu"; then found=true; fi
done < <(find "$contents" "$work/natives" -iname '*skiko*.dylib' -print0)
if ! "$found"; then
  echo "Missing Skiko library for $cpu" >&2
  exit 1
fi
check_args=(--self-check "$work/check")
if [[ "$cpu" == x86_64 ]]; then
  python3 scripts/check-monterey.py "$contents"
  # Model JVM heap sizing on the 4 GiB Air, using only the public synthetic badge.
  sips -Z 1024 desktop/src/test/resources/fixtures/badge.png --out "$work/badge.png"
  check_args+=("$work/badge.png")
  export JAVA_TOOL_OPTIONS="-XX:MaxRAM=4g"
fi
env -u JAVA_HOME PATH=/usr/bin:/bin /usr/bin/time -l "$launcher" "${check_args[@]}" || {
  cat "$work/check/self-check.txt"
  exit 1
}
cat "$work/check/self-check.txt"
grep -Fx "Img-to-SVG self-check $version" "$work/check/self-check.txt"
grep -F 'RESULT: PASSED' "$work/check/self-check.txt"
grep -F 'runtime inside the application folder' "$work/check/self-check.txt"
if [[ "$cpu" == x86_64 ]]; then
  cat "$work/check/performance.csv"
  awk '/^max heap:/ {ok = ($3 > 0 && $3 <= 806)} END {exit !ok}' "$work/check/self-check.txt"
fi
mv "$work/$zip" "$dist/"
cd "$dist"
shasum -a 256 "$zip" > "$zip.sha256"

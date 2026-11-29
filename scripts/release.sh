#!/usr/bin/env bash
# Builds, checks and publishes a release. The signing key is not in this repository: see
# the top of app/build.gradle.kts. Usage: scripts/release.sh <notes.md> [--dry-run]
set -euo pipefail
cd "$(dirname "$0")/.."
notes="${1:?notes file}"
dry="${2:-}"
cert=7d1ba6c005193ccd79846ec70b2ff7aaac9de5ccacb1da1f9a02897fea542f07

version="$(sed -n 's/^val version = .*"\([0-9.]*\)"$/\1/p' app/build.gradle.kts)"
[ -n "$version" ] || { echo "no version found"; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "uncommitted changes"; exit 1; }
git fetch -q origin
[ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] || { echo "HEAD is not origin/main"; exit 1; }
! git rev-parse -q --verify "refs/tags/v$version" >/dev/null || { echo "v$version exists already"; exit 1; }

bash native/build.sh
./gradlew -q :app:testDebugUnitTest :app:assembleRelease

out="$(mktemp -d)"
apk="$out/pocketbolt-$version.apk"
cp app/build/outputs/apk/release/app-release.apk "$apk"

case "$(uname -s)" in
  MINGW*|MSYS*) sdk="${ANDROID_HOME:-$(cygpath -u "$LOCALAPPDATA")/Android/Sdk}"; bat=.bat ;;
  Darwin) sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; bat= ;;
  *) sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"; bat= ;;
esac
tools="$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)"
badging="$("$tools/aapt2" dump badging "$apk")"
grep -q "name='app.pocketbolt' versionCode='[0-9]*' versionName='$version'" <<<"$badging" || { echo "wrong app or version"; exit 1; }
! grep -q application-debuggable <<<"$badging" || { echo "debuggable"; exit 1; }
certs="$("$tools/apksigner$bat" verify --print-certs "$apk")"
grep -q "SHA-256 digest: $cert" <<<"$certs" || { echo "not signed with the release key"; exit 1; }
files="$(unzip -l "$apk")"
grep -q lib/arm64-v8a/libproot.so <<<"$files" || { echo "proot is missing"; exit 1; }

src="$out/third-party-sources-$version"
mkdir -p "$src"
cp native/.cache/proot-*.zip native/.cache/talloc-*.tar.gz native/build.sh THIRD-PARTY.md "$src"
cp -r LICENSES "$src"
(cd "$out" && python -c "import shutil,sys; shutil.make_archive(sys.argv[1], 'zip', '.', sys.argv[1])" "third-party-sources-$version")

ls -l "$out"
if [ "$dry" = --dry-run ]; then
  echo "dry run: nothing published. Files are in $out"
  exit 0
fi
gh release create "v$version" "$apk" "$src.zip" --repo skulitom/Pocketbolt --target main --title "Pocketbolt $version" --notes-file "$notes"

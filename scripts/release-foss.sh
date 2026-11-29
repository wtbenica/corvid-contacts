#!/usr/bin/env bash
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
#
# Builds, checks and publishes the Google-free (foss) release APK as a GitHub release.
# Without --publish it does everything except publish, and prints what it would publish.
#
#   scripts/release-foss.sh            check and build only
#   scripts/release-foss.sh --publish  also create the v<version> tag and the GitHub release

set -euo pipefail

cd "$(dirname "$0")/.."

publish=false
case "${1:-}" in
    "") ;;
    --publish) publish=true ;;
    *) echo "usage: scripts/release-foss.sh [--publish]" >&2; exit 2 ;;
esac

die() { echo "error: $*" >&2; exit 1; }

version=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
[ -n "$version" ] || die "can't read versionName from app/build.gradle.kts"
tag="v$version"

branch=$(git branch --show-current)
[ -n "$branch" ] || die "not on a branch"
[ -z "$(git status --porcelain)" ] || die "the working tree has uncommitted changes"
git fetch -q origin
[ "$(git rev-parse HEAD)" = "$(git rev-parse "origin/$branch")" ] || die "HEAD isn't the same as origin/$branch; push first"
git rev-parse -q --verify "refs/tags/$tag" >/dev/null && die "tag $tag already exists locally"
[ -z "$(git ls-remote --tags origin "$tag")" ] || die "tag $tag already exists on origin"
[ -f app/keystore.foss.properties ] || die "app/keystore.foss.properties is missing, so the APK would be unsigned"
if $publish; then gh auth status >/dev/null 2>&1 || die "gh isn't logged in; run gh auth login"; fi

changes=$(awk -v v="$version" '$0 ~ "^## " v "( |$)" {f=1; next} /^## / {f=0} f' CHANGELOG.md | sed '/./,$!d')
[ -n "$changes" ] || die "CHANGELOG.md has no section for $version"

./gradlew :app:assembleFossRelease
apk=app/build/outputs/apk/foss/release/app-foss-release.apk

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
tools=$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)
"$tools/apksigner" verify --print-certs "$apk" | grep -E 'certificate (DN|SHA-256)'
badging=$("$tools/aapt2" dump badging "$apk")
grep -q "versionName='$version'" <<<"$badging" || die "the APK's versionName isn't $version"
gms=$(unzip -p "$apk" 'classes*.dex' | strings | grep -c 'com/google/android/gms' || true)
[ "$gms" = 0 ] || die "the APK has $gms references to Google Play services"

out=app/build/release-foss
mkdir -p "$out"
file="$out/corvid-contacts-$version-foss.apk"
cp "$apk" "$file"
sha=$(sha256sum "$file" | cut -d' ' -f1)

notes="$out/notes-$version.md"
cat > "$notes" <<EOF
$changes

This is the Google-free build of Corvid Contacts, for phones without Google services. It has no Google Play services and no Google Places address lookup, so address lookup uses Photon or is turned off.

It can't be installed over the Google Play version, because the two are signed with different keys. Uninstalling the Play version deletes its local data, so make sure your contacts are synced first.

SHA-256 of ${file##*/}: $sha
EOF

title="Corvid Contacts $version (Google-free)"
commit=$(git rev-parse HEAD)

if ! $publish; then
    echo
    echo "Dry run. Would publish $tag at ${commit:0:7} as \"$title\" with ${file##*/}:"
    echo
    cat "$notes"
    echo
    echo "Run again with --publish to publish."
    exit 0
fi

gh release create "$tag" "$file" --title "$title" --notes-file "$notes" --target "$commit"

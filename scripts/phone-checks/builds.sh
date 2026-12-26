#!/bin/bash
# builds.sh FOLDER : what the phone checks need, from the commit that is checked out: new.apk (this commit), old.apk (the release before it),
# and fake/ (the fake agent). Both apps are test builds, signed with the debug key this machine makes for itself: Android only updates an app
# signed with the same key, and the release key never comes here. The versions go to GITHUB_OUTPUT.
set -euo pipefail
out=$1; mkdir -p "$out/fake"; out=$(cd "$out" && pwd)
value() { git show "$1:app/build.gradle.kts" | grep -oP "^\s+$2 = \"?\K[^\" ]+"; }
new=$(value HEAD versionCode) name=$(value HEAD versionName)
# The release before: of all release tags with a lower version code (Android updates by that number), the highest.
old=$(git tag | { grep -E '^v[0-9]+(\.[0-9]+)+$' || true; } | while read -r t; do c=$(value "$t" versionCode); [ "$c" -ge "$new" ] || echo "$c $t"; done | sort -n | tail -1 | cut -d' ' -f2)
[ -n "$old" ] || { echo "::error::No release tag has a version code below $new. Raise versionCode and versionName in app/build.gradle.kts first."; exit 1; }
echo "$name ($new), updating from $old ($(value "$old" versionCode))"

git worktree add --detach previous "refs/tags/$old"
(cd previous && bash ../scripts/ci/gradle.sh :app:assembleStaging -x :app:lintVitalStaging)
cp previous/app/build/outputs/apk/staging/app-staging.apk "$out/old.apk"
bash scripts/ci/gradle.sh :app:writeFakeClasspath :app:assembleStaging -x :app:lintVitalStaging
cp app/build/outputs/apk/staging/app-staging.apk "$out/new.apk"
n=0
tr ':' '\n' < app/build/fake-classpath.txt | while read -r p || [ -n "$p" ]; do n=$((n + 1))
  if [ -d "$p" ]; then jar cf "$out/fake/$n.jar" -C "$p" .
  # Not the ones without a single class: Robolectric's pictures and fonts, two thirds of it all, are for the tests only.
  elif [ -f "$p" ] && [ "$(jar tf "$p" | grep -c '\.class$')" -gt 0 ]; then cp "$p" "$out/fake/$n.jar"; fi; done

tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
key() { "$tools/apksigner" verify --print-certs "$1" | grep 'SHA-256'; }
oldkey=$(key "$out/old.apk"); newkey=$(key "$out/new.apk") # a build whose key can't be read stops here
[ "$oldkey" = "$newkey" ] || { echo "::error::The two builds have different keys"; exit 1; }
for a in old new; do "$tools/aapt2" dump badging "$out/$a.apk" | sed -n 1p; done
printf '%s\n' "name=$name" "old=$old" >> "${GITHUB_OUTPUT:-/dev/null}"

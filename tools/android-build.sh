#!/usr/bin/env bash
# Linux x86_64. Build from source without any signing credentials.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME to an SDK with platform 35 and build tools 35.0.0}"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the NDK r28c directory}"
: "${JOBS:=3}"
export CARGO_BUILD_JOBS="${CARGO_BUILD_JOBS:-$JOBS}"
export ANDROID_HOME ANDROID_NDK_HOME
chmod +x gradlew
sdk="$ANDROID_HOME/build-tools/35.0.0"
# RIICHI_ABI=x86_64 for a CPU emulator. Keep Ninja outputs separate so
# switching back to the normal device build never reuses the wrong ABI.
export RIICHI_ABI="${RIICHI_ABI:-arm64-v8a}"
case "$RIICHI_ABI" in
  arm64-v8a) triple=aarch64-linux-android ;;
  x86_64) triple=x86_64-linux-android ;;
  *) echo "Unsupported Android ABI: $RIICHI_ABI" >&2; exit 2 ;;
esac
dest="app/src/main/jniLibs/$RIICHI_ABI"
mkdir -p "$dest" build
summary=build/checks.txt
ui=0
if [[ ${1:-} == --ui ]]; then
  ui=1
  shift
  (( $# == 0 )) || { echo 'Use --ui without extra Gradle tasks.' >&2; exit 2; }
fi
printf 'source SHA-256 %s\n' "${SOURCE_SHA256:-unpackaged}" > "$summary"
passed() { printf 'PASS %s\n' "$*" | tee -a "$summary"; }

if (( ui )); then
  echo 'UI-only build. Not full verification. No tests, lint or test APK.' | tee -a "$summary"
else
  for script in tools/*.sh native/ai/prepare.sh checks/lan/loopback.sh; do
    bash -n "$script"
  done
  sh -n gradlew
  passed "Shell syntax"
fi
bash native/ai/prepare.sh app/src/main/assets/miai

# Ninja tracks CMake and shader changes. Avoid a forced reconfigure that
# would rewrite Mikiri's generated catalog.cpp on every Kotlin-only edit.
build_native() {
  local src=$1 dir=$2 target=$3
  shift 3
  if [[ ! -f "$dir/build.ninja" ]]; then
    cmake -G Ninja -S "$src" -B "$dir" -DCMAKE_BUILD_TYPE=Release "$@"
  fi
  cmake --build "$dir" -j "$JOBS" --target "$target"
}

export JAVA_HOME="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}"
if (( !ui )); then
  for source in native/table/tests/*.cpp; do
    binary="build/check-$(basename "$source" .cpp)"
    c++ -std=c++17 -O2 "$source" -o "$binary"
    "$binary"
    passed "C++ $source"
  done
  build_native native/ai build/host player
  java -Djava.library.path="$PWD/build/host" native/ai/test/Player.java "$PWD/app/src/main/assets/miai"
  passed "Host Java / Player JNI"
fi

rules=native/rules/upstream
if [ ! -f "$rules/riichienv-core/Cargo.toml" ]; then
  archive=build/RiichiEnv-0.4.12.tar.gz
  curl -fsSL --retry 3 'https://codeload.github.com/smly/RiichiEnv/tar.gz/refs/tags/v0.4.12' -o "$archive"
  echo "00eda0e313bee29d74744db05ef3fea25a79c53923071886d3a0c4118a542b44  $archive" | sha256sum -c -
  mkdir -p "$rules"
  tar -xzf "$archive" --strip-components=1 -C "$rules"
fi
cmp "$rules/LICENSE" app/src/main/assets/licenses/riichienv.txt
cmp "$rules/THIRD_PARTY_NOTICES.md" app/src/main/assets/licenses/riichienv-notices.txt
cargo_target="${triple//-/_}"
export "CARGO_TARGET_${cargo_target^^}_LINKER=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/${triple}26-clang"
export "CARGO_TARGET_${cargo_target^^}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384"
if (( !ui )); then
  cargo test --manifest-path native/rules/Cargo.toml --locked --release -- --nocapture | tee build/rust-tests.log
  grep '^test result: ok\.' build/rust-tests.log >> "$summary"
  passed "Rust rules tests and license checks"
fi
cargo build --manifest-path native/rules/Cargo.toml --locked --release --target "$triple"
cp "native/rules/target/$triple/release/librules.so" "$dest/"
for spec in ai:player table:table; do
  part=${spec%:*}
  target=${spec#*:}
  dir="build/$RIICHI_ABI/$part"
  build_native "native/$part" "$dir" "$target" \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$RIICHI_ABI" -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static
  cp "$dir/lib$target.so" "$dest/"
done
passed "$RIICHI_ABI JNI builds (rules, player, table)"

# Explicit tasks remain available for a focused remote invocation.
if (( $# )); then
  exec "${GRADLE:-./gradlew}" --max-workers="$JOBS" --console plain "$@"
fi
if (( ui )); then
  # Release assembly normally pulls in AGP's fatal-issue lint task.
  "${GRADLE:-./gradlew}" --max-workers="$JOBS" --console plain :app:assembleDebug :app:assembleRelease -x :app:lintVitalRelease
else
  "${GRADLE:-./gradlew}" --max-workers="$JOBS" --console plain :app:lintDebug :app:testDebugUnitTest \
    :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
  python3 - <<'PY' | tee -a "$summary"
from collections import Counter
from pathlib import Path
from xml.etree import ElementTree as ET

reports = Path("app/build")
suites = [ET.parse(f).getroot() for f in (reports / "test-results/testDebugUnitTest").glob("TEST-*.xml")]
tests, skipped, failures, errors = [sum(int(s.get(k, 0)) for s in suites)
                                    for k in ("tests", "skipped", "failures", "errors")]
if failures or errors or tests <= skipped:
    raise SystemExit("Missing or failing JVM tests")
print(f"PASS JVM tests: {tests - skipped} passed, {skipped} skipped")
lint = ET.parse(reports / "reports/lint-results-debug.xml")
issues = Counter(item.get("severity") for item in lint.iter("issue"))
if issues["Error"] or issues["Fatal"]:
    raise SystemExit(f"lintDebug failed: {issues}")
print("PASS Android lintDebug:", dict(issues) or "no issues")
PY
  cp app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk build/qa-test.apk
fi

cp app/build/outputs/apk/release/app-release-unsigned.apk build/release.apk
cp app/build/outputs/apk/debug/app-debug.apk build/qa.apk
python3 tools/check-apk.py --abi "$RIICHI_ABI" --unsigned build/release.apk | tee -a "$summary"
passed "Release APK (unsigned)"
python3 tools/check-apk.py --abi "$RIICHI_ABI" --qa build/qa.apk | tee -a "$summary"
passed "QA signature, alignment and package dev.riichi.table.qa"
if (( !ui )); then
  file=build/qa-test.apk
  "$sdk/apksigner" verify "$file"
  "$sdk/zipalign" -c -P 16 4 "$file"
  "$sdk/aapt" dump badging "$file" > "$file.badging"
  package=dev.riichi.table.qa.test
  grep -F "package: name='$package'" "$file.badging" | tee -a "$summary"
  passed "QA signature, alignment and package $package"
fi

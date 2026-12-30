#!/usr/bin/env bash
# Run at the project root on the prepared Linux Android builder.
set -euo pipefail
cd "$(dirname "$0")/../.."
cargo build --locked --release --manifest-path native/rules/Cargo.toml
./gradlew -I checks/lan/loopback.gradle --console plain :app:testDebugUnitTest --tests '*LanNativeTrip'

#!/usr/bin/env bash
# Builds amphora-core for the host, generates the Swift bindings and runs
# main.swift against them in Swift 6 language mode (macOS only).
set -euo pipefail
cd "$(dirname "$0")/.."

out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT

cargo build --release --locked -p amphora-core
cargo run --release --locked -q -p uniffi-bindgen -- generate \
  --library target/release/libamphora_core.dylib --language swift --out-dir "$out/bindings"

mkdir -p "$out/tree/bin" "$out/tree/lib"
printf 'loader\n' > "$out/tree/bin/wine"
chmod 755 "$out/tree/bin/wine"
printf 'MZ' > "$out/tree/lib/ntdll.dll"
tar --format ustar -cJf "$out/runtime.tar.xz" -C "$out/tree" bin lib
sha="$(shasum -a 256 "$out/runtime.tar.xz" | cut -d' ' -f1)"
size="$(stat -f %z "$out/runtime.tar.xz")"

swiftc -swift-version 6 -warnings-as-errors \
  -module-name AmphoraCoreSmoke \
  -Xcc -fmodule-map-file="$out/bindings/AmphoraCoreFFI.modulemap" -I "$out/bindings" \
  -L target/release -lamphora_core -Xlinker -rpath -Xlinker "$PWD/target/release" \
  "$out/bindings/AmphoraCore.swift" swift/main.swift -o "$out/smoke"
"$out/smoke" "$out/runtime.tar.xz" "$out/dest" "$sha" "$size"

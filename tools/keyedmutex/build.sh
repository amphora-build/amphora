#!/usr/bin/env bash
# Builds keyedmutex64.exe into out/ using llvm-mingw (PATH or amphora-engine's
# sdk/toolchain.bst) or local x86_64-w64-mingw32-gcc.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p out

LIBS="-ld3d11 -ldxgi -ldxguid -luuid"

if [ -n "${CC:-}" ]; then
  # shellcheck disable=SC2086
  "$CC" -O2 -Wall -Werror -o out/keyedmutex64.exe keyedmutex.c $LIBS
elif command -v x86_64-w64-mingw32-clang >/dev/null 2>&1; then
  # shellcheck disable=SC2086
  x86_64-w64-mingw32-clang -O2 -Wall -Werror -o out/keyedmutex64.exe keyedmutex.c $LIBS
elif command -v x86_64-w64-mingw32-gcc >/dev/null 2>&1; then
  # shellcheck disable=SC2086
  x86_64-w64-mingw32-gcc -O2 -Wall -Werror -o out/keyedmutex64.exe keyedmutex.c $LIBS
else
  engine="${AMPHORA_ENGINE:-$(cd ../../../amphora-engine && pwd -P)}"
  if command -v orb >/dev/null 2>&1; then
    orb -m bst-amd64 sh -c "cd '$engine' && ./bst shell --mount '$PWD' /w sdk/toolchain.bst -- sh -eu -c '
      export PATH=/opt/llvm-mingw/bin:\$PATH
      cd /w
      x86_64-w64-mingw32-clang -O2 -Wall -Werror -o out/keyedmutex64.exe keyedmutex.c $LIBS
    '"
  else
    src="$PWD"
    ( cd "$engine" && ./bst shell --mount "$src" /w sdk/toolchain.bst -- sh -eu -c "
      export PATH=/opt/llvm-mingw/bin:\$PATH
      cd /w
      x86_64-w64-mingw32-clang -O2 -Wall -Werror -o out/keyedmutex64.exe keyedmutex.c $LIBS
    " )
  fi
fi
ls -l out/keyedmutex64.exe

#!/usr/bin/env bash
# Builds crash64.exe and crash32.exe into out/ using llvm-mingw (PATH or
# amphora-engine's sdk/toolchain.bst) or local mingw-w64 GCC.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p out

if command -v x86_64-w64-mingw32-clang >/dev/null 2>&1 && command -v i686-w64-mingw32-clang >/dev/null 2>&1; then
  x86_64-w64-mingw32-clang -O2 -Wall -Werror -o out/crash64.exe crashtest.c
  i686-w64-mingw32-clang   -O2 -Wall -Werror -o out/crash32.exe crashtest.c
elif command -v x86_64-w64-mingw32-gcc >/dev/null 2>&1 && command -v i686-w64-mingw32-gcc >/dev/null 2>&1; then
  x86_64-w64-mingw32-gcc -O2 -Wall -Werror -o out/crash64.exe crashtest.c
  i686-w64-mingw32-gcc   -O2 -Wall -Werror -o out/crash32.exe crashtest.c
else
  engine="${AMPHORA_ENGINE:-$(cd ../../../amphora-engine && pwd -P)}"
  if command -v orb >/dev/null 2>&1; then
    orb -m bst-amd64 sh -c "cd '$engine' && ./bst shell --mount '$PWD' /w sdk/toolchain.bst -- sh -eu -c '
      export PATH=/opt/llvm-mingw/bin:\$PATH
      cd /w
      x86_64-w64-mingw32-clang -O2 -Wall -Werror -o out/crash64.exe crashtest.c
      i686-w64-mingw32-clang   -O2 -Wall -Werror -o out/crash32.exe crashtest.c
    '"
  else
    src="$PWD"
    ( cd "$engine" && ./bst shell --mount "$src" /w sdk/toolchain.bst -- sh -eu -c '
      export PATH=/opt/llvm-mingw/bin:$PATH
      cd /w
      x86_64-w64-mingw32-clang -O2 -Wall -Werror -o out/crash64.exe crashtest.c
      i686-w64-mingw32-clang   -O2 -Wall -Werror -o out/crash32.exe crashtest.c
    ' )
  fi
fi
ls -l out/crash64.exe out/crash32.exe

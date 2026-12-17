---
name: runtime-release
description: Nix Flake runtime release workflow across amphora-engine and amphora-steam — pins.json rev/hash bump, same-repo PR/main CI (R2 cache + Blacksmith routing), GitHub Release, automatic recipe.json push, build-time safety gates, and device verification.
---

# Runtime Release Playbook (`amphora-engine` → `amphora-steam`)

`amphora-engine` is a pure Nix Flake. **Official Android runtimes are built only by GitHub Actions** (`.github/workflows/build.yml`); never compile them on a local Mac / VM or install a locally packaged runtime on a device. The BuildStream-era flow is archived at tag `archive/buildstream-last-m3.35`.

## 1. How CI builds

- `pins.json` is the single source of truth for every upstream version, rev and hash (`ci/nix/check-pins.py` validates it).
- `build.yml` `plan` runs `nix build .#android-runtime --dry-run` against the Cloudflare R2 signed binary cache (`ci/nix/plan-runner.sh`):
  - full cache hit or light packaging → free `ubuntu-24.04`;
  - real misses of heavy components (Wine/FEX/Turnip/Wrapper/Mesa/DXVK/vkd3d/LLVM/GStreamer) → **Blacksmith 8 vCPU**; force with `[blacksmith]` in the commit message or `gh workflow run build.yml -R amphora-build/amphora-engine -f runner=blacksmith-16vcpu-ubuntu-2404`;
  - external fork PRs skip `plan` and always use the free runner.
- Same-repo branches / PRs build and push to R2 with `--no-prune`; only `main` publishes the Release, updates `roots/<target>.json` and prunes (see `amphora-engine/docs/CACHE.md`).
- macOS runtimes build independently in `macos.yml` on the free `xcode-27` runner.

## 2. Changing a component

1. **Wine**: commit in `../wine-arm64ec` (branch `amphora/exp-11.0-20261123b`, upstream-style messages like `ntdll: Do X.`) and push to `amphora-build/proton-wine`.
   **Other components**: edit or add an isolated patch under `amphora-engine/patches/{android,common,macos}/<comp>/` (Android-shipped patches enter the `gfx-*` fingerprint in `scripts/runtime.sh`).
2. Update `rev` (and descriptive fields such as `describe` / `version`) plus `hash` in `pins.json`. To get the hash, set it to `""`, run `nix build .#android-<component>` (or let CI fail) and copy the `got: sha256-…` value. Version deviations from the Valve Proton tag need a device-reproduced issue in `docs/TRACKING.md`.
3. Run the lint gate (same as `lint.yml`):

```bash
cd ../amphora-engine
find ci/nix scripts dev -name '*.sh' -print0 | xargs -0 -n1 bash -n
find ci/nix scripts dev -name '*.sh' -exec shellcheck -S warning -f gcc {} +
find ci scripts -name '*.py' -print0 | xargs -0 python3 -m py_compile
python3 ci/nix/check-pins.py .
python3 -m unittest discover -s ci -p 'test_*.py' -v
python3 -m unittest discover -s ci/nix -p 'test_*.py' -v
nix flake check --no-build
nix eval --raw .#packages.x86_64-linux.android-runtime.drvPath
```

4. Open a same-repo PR (CI builds and caches the candidate) or push to `main`.

For debugging a candidate before release, unpack the CI artifact and push only the needed files onto the device's installed runtime: `ANDROID_SERIAL=HA262AAH dev/push.sh --tree <dir>` (checks non-zero bytes and `MZ` headers). Record any such patched device state in `docs/TRACKING.md`; it is not a release path.

## 3. Build-time safety gates (`scripts/runtime.sh` and Nix derivations)

1. **Zero-byte & `MZ`**: every file under `lib/wine/*-windows/*` starts with `MZ`; no all-zero files.
2. **16 KB page alignment** for every Android ELF (`aarch64-linux-android30`, set once in `pins.json` `android.targetTriple`).
3. **H6 isolation**: shipped `lib/` files and `SONAME`s never collide with NDK API 30 or `scripts/android-system-libs.txt` (Android 16 system libraries); every `DT_NEEDED` resolves to shipped or NDK libs; zero `libandroid.so`.
4. **Zero `/nix/store` (or other absolute) RPATH** in the final runtime.
5. **ARM64EC unwind**: `scripts/check-arm64ec-unwind.py` requires full `ExtraRFETable` coverage on the graphics ARM64EC DLLs.
6. For builder or toolchain changes, compare against the previous release with `python3 ci/nix/diff-runtime.py <baseline.tar.xz> <candidate.tar.xz>`.

## 4. Release & `recipe.json`

1. On `main`, `build.yml` publishes an immutable GitHub Release `<name>` with `<name>.tar.xz`, `.sha256` and `runtime.env` (idempotent; refuses to overwrite a different sha256).
2. `ci/open-recipe-pr.py` then **pushes the `recipe.json` bump directly to `amphora-build/amphora` `main`** (commit `recipe <id>: bump runtime to <name>`): increments `id` and `channelSeq`, fills `runtime.{name,url,sha256,size,files,bytes}`. Skipped if `AMPHORA_PR_TOKEN` is not configured.
3. In `amphora-steam`, `git pull`, and update `components` by hand only if a component (`wine`, `fex`, `dxvk`, `vkd3d`, `mesa`, `opengl`, `audio`, `media`) was added or removed (it gates `SettingsCatalog` availability).
4. Build and install the debug APK on Y700, install the **clean CI runtime** (`RunActivity --es install 1` or the System page), run `tools/device/smoke.sh` once (`smoke.sh full` for broad engine changes), and record the Release name, sha256, CI run and evidence in `docs/TRACKING.md`. Use real games and GCP FTL (`tools/device/ftl-matrix.sh`) for compatibility claims.

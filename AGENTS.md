# AGENTS.md

Amphora: an engine for running Windows games on Android, designed as an embeddable SDK. This repository contains the SDK and App (`amphora-build/amphora`).

## Read First

1. `docs/TRACKING.md`: current milestone status, device evidence, and known issues.
2. `docs/research/12-REWRITE-DESIGN.md`: settled architectural decisions D1–D17. Ask the user before proposing or implementing any change that conflicts with them.
3. `docs/research/13-SETTINGS-CATALOG.md`: settings catalog and precedence layers.
4. `docs/UI-DESIGN-SYSTEM.md`: `:ui` component catalog, tokens, motion rules, header budget, and IME focus contract (read before changing any UI).

## Related Repositories (all local under `~/co/github/`)

| Directory | Role |
|---|---|
| `amphora-build/amphora` (this repo) | `:sdk`, `:ui`, `:app`, `:sample` (`:sdk`-only second host), `:plugin-{api,host,fixture,tck}` (doc 17), docs, `tools/` |
| `amphora-build/amphora-engine` | BuildStream build for Wine, FEX, DXVK, vkd3d-proton, Turnip, Wrapper; CI publishes runtime Releases on `main` |
| `amphora-build/amphora-plugin-itch` | Standalone itch.io game-source plugin APK (`build.amphora.plugin.itch`, consumes `build.amphora:amphora-plugin-api`) |
| `amphora-build/proton-wine` | Wine source on `amphora/exp-11.0-20261123b` (`amphora-build/proton-wine`) |
| `depotcore` | Standalone Steam depot library (`:depotcore-core`, `:depotcore-steam`) and companion plugin APK (`io.github.depotcore.amphora`) |

## Commands

```bash
./gradlew spotlessApply
./gradlew spotlessCheck lint testDebugUnitTest assembleDebug   # CI gate (.github/workflows/android.yml)
./gradlew :sample:assembleDebug :ui:publishToMavenLocal :sdk:publishToMavenLocal && tools/check-sdk-api.sh
adb -s HA262AAH install -r app/build/outputs/apk/debug/app-debug.apk   # Package: build.amphora
tools/device/smoke.sh            # Fast smoke (~20s); `smoke.sh full` runs full 39-item suite
tools/device/plugin-tck.sh       # 7-test Plugin Protocol v1.0 TCK (`PLUGIN_PKG=...` for external plugins)
```

After editing Kotlin, run `spotlessCheck` and relevant `testDebugUnitTest`; after UI or session lifecycle changes, verify on Y700. For runtime changes, test locally via `amphora-engine/dev/push.sh` + `smoke.sh` before cutting a CI release. Test scripts wait on headless `RunActivity` completion events—never add `sleep N`.

## Conventions

- `:app` may only consume `:sdk`'s public API; keep engine internals in `build.amphora.sdk.internal` marked `internal`. `:sample` must never depend on `:ui`: it proves a non-Amphora-themed host can embed `:sdk`.
- `:ui` is the single source of truth for reusable UI controls (`SearchField`, `TextInput`, `Segmented`, `Chip`, `GameCover`, `Modifier.pressScale`, etc.) per `docs/UI-DESIGN-SYSTEM.md`; never duplicate `BasicTextField`, search bars, card press animations, or cover placeholders inside `:app`.
- `:plugin-api` (AIDL contract, doc 17) depends on nothing but the Android SDK and Kotlin stdlib: no `:sdk`, `:ui`, Compose or coroutines (its build script strips the convention's coroutines dependency); AIDL methods and parcelable fields are append-only, and never use `Bundle`.
- Do not add speculative extension points or interfaces until a second implementation exists (D1). Do not add Box64 or leave an interface for it (D5).
- Every user-facing setting belongs in `SettingsCatalog` with group, description, default, and rationale (D6); override precedence is `Recipe Default < User Global < Maintained Per-Game Fix < User Per-Game` (D15).
- Zero backwards compatibility with legacy implementations (`amphora_old`, `imagefs`); treat them as read-only reference (D11).
- GPU driver is strictly the runtime-bundled Turnip—never fall back to the system Vulkan driver or add a driver switch (D4, 13 §4).
- Pin runtime component versions to the Valve Proton tag; any deviation requires a device-reproduced issue documented in `TRACKING.md` first (12 §5.3).
- Commit messages: `<scope>: <lowercase summary>`, e.g. `sdk`, `app`, `ui`, `docs`, `recipe 2026.11-m2`, `M2`.
- Keep docs concise and lead with conclusions (Chinese for internal design/tracking docs); `TRACKING.md` records only status and reproducible evidence, while decisions and rationale belong in `12-REWRITE-DESIGN.md`.
- `docs/conversations/` holds local AI chat archives (`.gitignore`d, never committed).

## Runtime & Recipe

- `sdk/src/main/assets/amphora/recipe.json` pins the CI-published runtime (`name`, `url`, `sha256`, `size`, `files`, `bytes` from `runtime.env`; bump `id` and sync `components`).
- **Only install CI-published runtimes** (local VM `bst build` has produced all-zero i386 DLLs). For Wine dev, use `amphora-engine/dev/push.sh` to swap incremental outputs into an installed CI runtime.

## Device

- Primary reference device: Lenovo Legion Y700 `HA262AAH` (Adreno 830); test binaries live under `/sdcard/Download/amphora-test/` (see `tools/README.md`).
- DroidDeck (`com.droiddeck.launcher`) on the tablet is for controlled A/B comparisons only; turn off its debug switches afterwards.

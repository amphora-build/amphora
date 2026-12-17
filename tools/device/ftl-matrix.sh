#!/usr/bin/env bash
# Run Amphora's Layer 1 (UI + DeviceInfo) and Layer 2 (Runtime + FEX + Turnip)
# instrumentation matrix on physical Android devices in GCP Firebase Test Lab.
#
# Usage:
#   tools/device/ftl-matrix.sh single                  # 1 physical phone: Galaxy S24 (API 34, Adreno 750)
#   tools/device/ftl-matrix.sh nonqc                   # 2 non-Qualcomm flagships: Pixel 9 (Mali-G715) + S24 Exynos (Xclipse 940)
#   tools/device/ftl-matrix.sh matrix                  # 5 physical devices across API 32-36 & phone/tablet
#   tools/device/ftl-matrix.sh --suite multigame       # Cave Story + OpenRA + Mono/prefix rebuild on S24
#   tools/device/ftl-matrix.sh --suite unity           # YARG (Unity 6 DX11) + classic osu! (.NET 4/Mono)
#   tools/device/ftl-matrix.sh --class build.amphora.ShaderCacheCloudTest
#   tools/device/ftl-matrix.sh --class build.amphora.SteamPluginLaunchEndToEndTest --additional-apk plugin.apk
#   tools/device/ftl-matrix.sh --device model=pa3q,version=36
#   tools/device/ftl-matrix.sh --pacing                # PowerPacingTest on pa3q, e1q, dm1q (unless preset/--device)
#
# Options:
#   --suite NAME            Test suite: cloud (default), multigame, unity, pacing
#   --class SPEC            Run a custom instrumentation class/method (overrides --suite test target)
#   --layer all|ui          Run Layer 1+2 (default: all) or Layer 1 UI/DeviceInfo only (ui)
#   --heaven                Also stage Unigine Heaven 4.0 (278 MB from GCS) and run DX11 3D smoke
#   --pacing                Alias for --suite pacing: Heaven at 60/45/30/game FPS caps (implies --heaven)
#   --additional-apk PATH   Install extra APK (e.g. Steam/itch plugin) onto FTL devices (repeatable)
#   --other-file SPEC       Stage extra file: /device/path=gs://... or filename=gs://... (repeatable)
#   --env KEY=VAL           Pass extra instrumentation environment variable (repeatable)
#   --stage-runtime         Ensure pinned recipe runtime tarball is uploaded to GCS before running
#   --no-runtime-sideload   Skip GCS runtime sideload (force device download from recipe URL)
#   --pull-logcat           Pull full device logcat even when all tests pass (auto-pulled on failure)
#   --tu-debug FLAGS        Pass TU_DEBUG=<FLAGS> (comma-separated, e.g. noubwc) to Vulkan/Heaven cases
#   --fd-features SPEC      Pass FD_DEV_FEATURES=<SPEC> (e.g. enable_tp_ubwc_flag_hint=1) to Vulkan/Heaven cases
#   --turnip-so PATH        Stage a custom libvulkan_freedreno.so override (CloudMatrixTest Layer 2 only)
#   --hal-so PATH           Stage a Vulkan HAL replacing all bundled HALs (CloudMatrixTest Layer 2 on
#                           ephemeral FTL devices; pair with nonqc/--device for Mali, sets SHADER_CLOUD=off)
#   --device SPEC           Add a gcloud --device spec (repeatable; overrides preset)
#   --project PROJECT_ID    GCP project (default: gen-lang-client-0960997960)
#   --bucket BUCKET_NAME    GCS bucket without gs:// (default: amphora-ftl-<project>)
#   --timeout DURATION      FTL test timeout (default: 15m; physical devices support up to 45m)
#   --skip-build            Reuse existing debug + androidTest APKs
#   --out DIR               Local directory for pulled artifacts (default: build/ftl/<run-id>)
set -euo pipefail

# Disable sliced downloads (`threshold=0`) so `gcloud storage cp` hashes in-stream instead of
# spawning `gcloud-crc32c`, which hangs indefinitely on macOS when quarantined by Gatekeeper.
export CLOUDSDK_STORAGE_SLICED_OBJECT_DOWNLOAD_THRESHOLD="${CLOUDSDK_STORAGE_SLICED_OBJECT_DOWNLOAD_THRESHOLD:-0}"

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PROJECT="${FTL_PROJECT:-gen-lang-client-0960997960}"
BUCKET="${FTL_BUCKET:-}"
SUITE="cloud"
CUSTOM_CLASS=""
LAYER="all"
HEAVEN=0
PACING=0
STAGE_RUNTIME=0
NO_RUNTIME_SIDELOAD=0
PULL_LOGCAT=0
TU_DEBUG=""
FD_FEATURES=""
TURNIP_SO=""
HAL_SO=""
TIMEOUT="15m"
SKIP_BUILD=0
OUT_DIR=""
PRESET="single"
PRESET_SET=0
DEVICES=()
ADDITIONAL_APKS=()
EXTRA_OTHER_FILES=()
EXTRA_ENVS=()

while [ $# -gt 0 ]; do
  case "$1" in
    single|nonqc|matrix) PRESET="$1"; PRESET_SET=1; shift ;;
    --suite)
      SUITE="$2"
      if [ "$SUITE" != "pacing" ] && [ "$PACING" -eq 1 ]; then
        PACING=0
        HEAVEN=0
      fi
      shift 2
      ;;
    --class) CUSTOM_CLASS="$2"; shift 2 ;;
    --layer) LAYER="$2"; shift 2 ;;
    --heaven) HEAVEN=1; shift ;;
    --pacing) PACING=1; SUITE="pacing"; HEAVEN=1; shift ;;
    --additional-apk) ADDITIONAL_APKS+=("$2"); shift 2 ;;
    --other-file) EXTRA_OTHER_FILES+=("$2"); shift 2 ;;
    --env) EXTRA_ENVS+=("$2"); shift 2 ;;
    --stage-runtime) STAGE_RUNTIME=1; shift ;;
    --no-runtime-sideload) NO_RUNTIME_SIDELOAD=1; shift ;;
    --pull-logcat) PULL_LOGCAT=1; shift ;;
    --tu-debug) TU_DEBUG="$2"; shift 2 ;;
    --fd-features) FD_FEATURES="$2"; shift 2 ;;
    --turnip-so) TURNIP_SO="$2"; shift 2 ;;
    --hal-so) HAL_SO="$2"; shift 2 ;;
    --device) DEVICES+=("$2"); shift 2 ;;
    --project) PROJECT="$2"; shift 2 ;;
    --bucket) BUCKET="$2"; shift 2 ;;
    --timeout) TIMEOUT="$2"; shift 2 ;;
    --skip-build) SKIP_BUILD=1; shift ;;
    --out) OUT_DIR="$2"; shift 2 ;;
    -h|--help) sed -n '2,/^set -euo/{/^#/p;}' "$0"; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; exit 2 ;;
  esac
done

case "$SUITE" in
  cloud|multigame|unity|pacing) ;;
  *) echo "Unknown --suite: $SUITE (expected: cloud, multigame, unity, pacing)" >&2; exit 2 ;;
esac

if [ -n "$TURNIP_SO" ] && [ -n "$HAL_SO" ]; then
  echo "--turnip-so and --hal-so are mutually exclusive" >&2
  exit 2
fi
if [ -n "${TURNIP_SO}${HAL_SO}" ]; then
  if [ "$SUITE" != "cloud" ] || [ "$LAYER" = "ui" ] ||
    { [ -n "$CUSTOM_CLASS" ] && [[ "$CUSTOM_CLASS" != *CloudMatrixTest* ]]; }; then
    echo "--turnip-so/--hal-so are only applied by CloudMatrixTest Layer 2" >&2
    exit 2
  fi
fi

if [ "$SUITE" = "pacing" ]; then
  PACING=1
  HEAVEN=1
fi

if [ -z "$BUCKET" ]; then
  BUCKET="amphora-ftl-${PROJECT}"
fi

if [ "$SUITE" != "cloud" ] && [ "$LAYER" = "ui" ]; then
  echo "--suite ${SUITE} needs the runtime; it cannot be combined with --layer ui" >&2
  exit 2
fi

if [ "$PACING" -eq 1 ] && [ "${#DEVICES[@]}" -eq 0 ] && [ "$PRESET_SET" -eq 0 ]; then
  PRESET="pacing"
  DEVICES=(
    "model=pa3q,version=36,locale=en,orientation=landscape"
    "model=e1q,version=34,locale=en,orientation=landscape"
    "model=dm1q,version=35,locale=en,orientation=landscape"
  )
fi

if [ "${#DEVICES[@]}" -eq 0 ]; then
  case "$PRESET" in
    single)
      if [ "$SUITE" = "multigame" ] || [ "$SUITE" = "unity" ]; then
        DEVICES=("model=e1q,version=34,locale=en,orientation=landscape")
      else
        DEVICES=("model=e1q,version=34,locale=en,orientation=portrait")
      fi
      ;;
    nonqc)
      DEVICES=(
        "model=tokay,version=36,locale=en,orientation=landscape"
        "model=e1s,version=36,locale=en,orientation=landscape"
      )
      ;;
    matrix)
      DEVICES=(
        "model=oriole,version=32,locale=en,orientation=portrait"
        "model=gts8uwifi,version=33,locale=en,orientation=landscape"
        "model=e1q,version=34,locale=en,orientation=portrait"
        "model=dm1q,version=35,locale=en,orientation=portrait"
        "model=pa3q,version=36,locale=en,orientation=portrait"
      )
      ;;
  esac
fi

RUN_SUFFIX="$PRESET"
if [ -n "$CUSTOM_CLASS" ]; then
  CLASS_SHORT="${CUSTOM_CLASS##*.}"
  CLASS_SHORT="${CLASS_SHORT%%#*}"
  RUN_SUFFIX="${PRESET}-${CLASS_SHORT}"
elif [ "$SUITE" != "cloud" ] && [ "$PRESET" != "$SUITE" ]; then
  RUN_SUFFIX="${PRESET}-${SUITE}"
fi
RUN_ID="$(date +%Y%m%d-%H%M%S)-${RUN_SUFFIX}-$$-${RANDOM}"
OUT_DIR="${OUT_DIR:-${ROOT}/build/ftl/${RUN_ID}}"
RESULTS_DIR="runs/${RUN_ID}"
APP_APK="${ROOT}/app/build/outputs/apk/debug/app-debug.apk"
TEST_APK="${ROOT}/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
RECIPE_JSON="${ROOT}/sdk/src/main/assets/amphora/recipe.json"
APP_EXT_FILES="/sdcard/Android/data/build.amphora/files"

if [ "$SKIP_BUILD" -eq 0 ]; then
  echo "==> Building debug + androidTest APKs..."
  (cd "$ROOT" && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest)
fi

test -f "$APP_APK" || { echo "Missing APK: $APP_APK" >&2; exit 1; }
test -f "$TEST_APK" || { echo "Missing test APK: $TEST_APK" >&2; exit 1; }
if [ "${#ADDITIONAL_APKS[@]}" -gt 0 ]; then
  for extra_apk in "${ADDITIONAL_APKS[@]}"; do
    test -f "$extra_apk" || { echo "Missing additional APK: $extra_apk" >&2; exit 1; }
  done
fi

IFS=$'\t' read -r RUNTIME_NAME RUNTIME_URL RUNTIME_SHA256 < <(
  python3 -c 'import json, sys; r = json.load(open(sys.argv[1]))["runtime"]; print(r["name"], r["url"], r["sha256"], sep="\t")' "$RECIPE_JSON"
)
OTHER_FILES=()

stage_gcs_asset() {
  local label="$1"
  local gcs_uri="$2"
  local device_name="$3"
  if gcloud storage ls "$gcs_uri" >/dev/null 2>&1; then
    echo "==> Staging ${label} from GCS: ${gcs_uri}"
    OTHER_FILES+=("${APP_EXT_FILES}/${device_name}=${gcs_uri}")
  else
    echo "ERROR: ${gcs_uri} not found in GCS. Upload ${device_name} first." >&2
    exit 1
  fi
}

stage_override() {
  local label="$1"
  local local_path="$2"
  local gcs_prefix="$3"
  local device_name="$4"
  test -f "$local_path" || { echo "Missing ${label} override: ${local_path}" >&2; exit 1; }
  local sha gcs_uri
  sha="$(shasum -a 256 "$local_path" | awk '{print substr($1,1,12)}')"
  gcs_uri="gs://${BUCKET}/assets/tmp/${gcs_prefix}-${sha}.so"
  if ! gcloud storage ls "$gcs_uri" >/dev/null 2>&1; then
    echo "==> Uploading ${label} override to ${gcs_uri}..."
    gcloud storage cp "$local_path" "$gcs_uri"
  else
    echo "==> Reusing staged ${label} override: ${gcs_uri}"
  fi
  OTHER_FILES+=("${APP_EXT_FILES}/${device_name}=${gcs_uri}")
}

if [ "$LAYER" != "ui" ]; then
  RUNTIME_GCS="gs://${BUCKET}/assets/runtime/${RUNTIME_NAME}.tar.xz"
  if [ "$NO_RUNTIME_SIDELOAD" -eq 1 ]; then
    echo "==> Skipping GCS runtime sideload (--no-runtime-sideload); device will download from recipe URL."
  else
    if ! gcloud storage ls "$RUNTIME_GCS" >/dev/null 2>&1 && [ "$STAGE_RUNTIME" -eq 1 ]; then
      echo "==> Downloading pinned runtime ${RUNTIME_NAME} to stage in GCS..."
      TMP_RT="$(mktemp -t amphora-runtime.XXXXXX.tar.xz)"
      trap 'rm -f "$TMP_RT"' EXIT
      curl -fSL "$RUNTIME_URL" -o "$TMP_RT"
      ACTUAL_SHA="$(shasum -a 256 "$TMP_RT" | awk '{print $1}')"
      if [ "$ACTUAL_SHA" != "$RUNTIME_SHA256" ]; then
        echo "ERROR: runtime sha256 mismatch (expected ${RUNTIME_SHA256}, got ${ACTUAL_SHA})" >&2
        exit 1
      fi
      echo "==> Uploading verified runtime to ${RUNTIME_GCS}..."
      gcloud storage cp "$TMP_RT" "$RUNTIME_GCS"
      rm -f "$TMP_RT"
      trap - EXIT
    fi
    if gcloud storage ls "$RUNTIME_GCS" >/dev/null 2>&1; then
      echo "==> Using pre-staged GCS runtime sideload: ${RUNTIME_GCS}"
      OTHER_FILES+=("${APP_EXT_FILES}/${RUNTIME_NAME}.tar.xz=${RUNTIME_GCS}")
    else
      echo "==> Note: ${RUNTIME_GCS} not in GCS (pass --stage-runtime to upload); device will download from recipe URL."
    fi
  fi

  if [ "$HEAVEN" -eq 1 ]; then
    stage_gcs_asset "Unigine Heaven 4.0" "gs://${BUCKET}/assets/bench/heaven.zip" "heaven.zip"
  fi

  case "$SUITE" in
    multigame)
      stage_gcs_asset "Cave Story" "gs://${BUCKET}/assets/games/cavestory-x86.zip" "cavestory-x86.zip"
      stage_gcs_asset "OpenRA" "gs://${BUCKET}/assets/games/openra-x64.zip" "openra-x64.zip"
      ;;
    unity)
      stage_gcs_asset "YARG (Unity 6)" "gs://${BUCKET}/assets/games/yarg-x64.zip" "yarg-x64.zip"
      stage_gcs_asset "osu! installer" "gs://${BUCKET}/assets/games/osu-install.exe" "osu-install.exe"
      ;;
  esac

  if [ -n "$TURNIP_SO" ]; then
    stage_override "Turnip" "$TURNIP_SO" "ftl-turnip" "ftl-turnip.so"
  fi

  if [ -n "$HAL_SO" ]; then
    stage_override "HAL" "$HAL_SO" "ftl-hal" "ftl-hal.so"
  fi
fi

if [ "${#EXTRA_OTHER_FILES[@]}" -gt 0 ]; then
  for spec in "${EXTRA_OTHER_FILES[@]}"; do
    case "$spec" in
      *=*) ;;
      *) echo "ERROR: --other-file must be DEVICE_PATH=SRC_URI or FILENAME=SRC_URI (got: $spec)" >&2; exit 2 ;;
    esac
    dev_part="${spec%%=*}"
    src_part="${spec#*=}"
    if [[ "$src_part" == gs://* ]] && ! gcloud storage ls "$src_part" >/dev/null 2>&1; then
      echo "ERROR: GCS asset not found: ${src_part}" >&2
      exit 1
    fi
    if [[ "$dev_part" == /* ]]; then
      OTHER_FILES+=("${dev_part}=${src_part}")
    else
      OTHER_FILES+=("${APP_EXT_FILES}/${dev_part}=${src_part}")
    fi
  done
fi

ENV_VARS="ftlLayer=${LAYER}"
case "$SUITE" in
  cloud)
    TEST_TARGETS="class build.amphora.CloudMatrixTest"
    if [ "$HEAVEN" -eq 1 ]; then
      ENV_VARS="${ENV_VARS},ftlHeaven=1"
    fi
    ;;
  pacing)
    ENV_VARS="${ENV_VARS},ftlPacing=1"
    TEST_TARGETS="class build.amphora.PowerPacingTest"
    ;;
  multigame)
    TEST_TARGETS="class build.amphora.MultiGameMatrixTest"
    ;;
  unity)
    TEST_TARGETS="class build.amphora.UnityAndOsuMatrixTest"
    ;;
esac
if [ -n "$CUSTOM_CLASS" ]; then
  case "$CUSTOM_CLASS" in
    class\ *|package\ *|size\ *|annotation\ *) TEST_TARGETS="$CUSTOM_CLASS" ;;
    *) TEST_TARGETS="class ${CUSTOM_CLASS}" ;;
  esac
fi
if [ -n "$TU_DEBUG" ]; then
  ENV_VARS="${ENV_VARS},ftlTuDebug=${TU_DEBUG//,/+}"
fi
if [ -n "$FD_FEATURES" ]; then
  FD_ENC="${FD_FEATURES//,/+}"
  FD_ENC="${FD_ENC//=/:}"
  ENV_VARS="${ENV_VARS},ftlFdFeatures=${FD_ENC}"
fi
if [ "${#EXTRA_ENVS[@]}" -gt 0 ]; then
  for kv in "${EXTRA_ENVS[@]}"; do
    ENV_VARS="${ENV_VARS},${kv}"
  done
fi

CMD=(
  gcloud firebase test android run
  --project="$PROJECT"
  --type=instrumentation
  --app="$APP_APK"
  --test="$TEST_APK"
  --test-targets="$TEST_TARGETS"
  --results-bucket="gs://${BUCKET}"
  --results-dir="$RESULTS_DIR"
  --directories-to-pull="${APP_EXT_FILES}/ftl-out"
  --environment-variables="$ENV_VARS"
  --timeout="$TIMEOUT"
)

if [ "${#ADDITIONAL_APKS[@]}" -gt 0 ]; then
  IFS=,
  CMD+=(--additional-apks="${ADDITIONAL_APKS[*]}")
  unset IFS
fi

if [ "${#OTHER_FILES[@]}" -gt 0 ]; then
  IFS=,
  CMD+=(--other-files="${OTHER_FILES[*]}")
  unset IFS
fi

for dev in "${DEVICES[@]}"; do
  CMD+=(--device "$dev")
done

echo "==> Running Firebase Test Lab (${RUN_ID}) on ${#DEVICES[@]} device(s)..."
FTL_RC=0
"${CMD[@]}" || FTL_RC=$?

echo "==> Pulling device artifacts from gs://${BUCKET}/${RESULTS_DIR} -> ${OUT_DIR}"
mkdir -p "$OUT_DIR"
# Pull only per-device results & ftl-out artifacts (skip FTL's mirrored APKs and 82MB runtime archive).
while IFS= read -r axis_uri; do
  axis_name="$(basename "${axis_uri%/}")"
  case "$axis_name" in
    sdcard|""|*.apk) continue ;;
  esac
  axis_out="${OUT_DIR}/${axis_name}"
  mkdir -p "$axis_out"
  gcloud storage cp -r "${axis_uri}artifacts" "$axis_out/" 2>/dev/null || true
  gcloud storage cp "${axis_uri}test_result_1.xml" "${axis_uri}instrumentation.results" "$axis_out/" 2>/dev/null || true
  if [ "$FTL_RC" -ne 0 ] || [ "$PULL_LOGCAT" -eq 1 ]; then
    gcloud storage cp "${axis_uri}logcat" "$axis_out/" 2>/dev/null || true
  fi
done < <(gcloud storage ls "gs://${BUCKET}/${RESULTS_DIR}/" | grep '/$' || true)

python3 - "$OUT_DIR" <<'PY'
import glob, json, os, sys, xml.etree.ElementTree as ET

root = sys.argv[1]
summaries = sorted(glob.glob(os.path.join(root, "**", "summary.json"), recursive=True))
multigames = sorted(glob.glob(os.path.join(root, "**", "multi-game-matrix.json"), recursive=True))
unity_reports = sorted(glob.glob(os.path.join(root, "**", "unity-osu-report.json"), recursive=True))
devices = sorted(glob.glob(os.path.join(root, "**", "device-info.json"), recursive=True))
xmls = sorted(glob.glob(os.path.join(root, "**", "test_result_1.xml"), recursive=True))
pngs = sorted(glob.glob(os.path.join(root, "**", "*.png"), recursive=True))

print(
    f"\n=== FTL Matrix Report ({len(devices)} device probe(s), {len(summaries)} cloud, "
    f"{len(multigames)} multigame, {len(unity_reports)} unity, {len(xmls)} junit xml(s), {len(pngs)} screenshot(s)) ==="
)
if summaries:
    for path in summaries:
        data = json.load(open(path))
        d = data["device"]
        print(f"\nDevice: {d['manufacturer']} {d['model']} ({d['device']}) | Android {d['android']} (API {d['sdk']}) | GPU: {d.get('gpu')} | {d['displayWidth']}x{d['displayHeight']}")
        print(f"Support: {d['support']}")
        print(f"Runtime: {data['runtimeName']} | sideloaded={data['runtimeSideloaded']} | install={data['runtimeInstallMs']/1000:.1f}s | verify={data['runtimeVerifyOk']} ({data['runtimeVerifySummary']})")
        for c in data.get("cases", []):
            print(f"  [{c['status']:4s}] {c['name']:14s} {c['durationMs']/1000:5.1f}s  {c['detail']}")
elif multigames:
    for path in multigames:
        data = json.load(open(path))
        print(f"\nDevice: {data['manufacturer']} {data['model']} ({data['device']}) | API {data['sdk']} | GPU: {data.get('gpu')} (Adreno {data.get('adreno')})")
        print(f"Runtime: {data['runtimeName']} | install={data['runtimeInstallMs']/1000:.1f}s")
        for e in data.get("entries", []):
            status = "PASS" if e.get("ok") else "FAIL"
            print(f"  [{status:4s}] {e['name']:26s} {e.get('wallMs', 0)/1000:5.1f}s  {e.get('detail', '')}")
elif unity_reports:
    for path in unity_reports:
        data = json.load(open(path))
        print(f"\nDevice: {data['manufacturer']} {data['model']} ({data['device']}) | API {data['sdk']} | GPU: {data.get('gpu')} (Adreno {data.get('adreno')})")
        print(f"Runtime: {data['runtimeName']} | install={data['runtimeInstallMs']/1000:.1f}s")
        for t in data.get("titles", []):
            status = "PASS" if t.get("ok") else "FAIL"
            print(f"  [{status:4s}] {t['name']:22s} {t.get('wallMs', 0)/1000:5.1f}s  {t.get('detail', '')}")
elif devices:
    for path in devices:
        d = json.load(open(path))
        print(f"Device: {d['manufacturer']} {d['model']} ({d['device']}) | Android {d['android']} (API {d['sdk']}) | GPU: {d.get('gpu')} | {d['support']}")
elif xmls:
    for path in xmls:
        axis = os.path.basename(os.path.dirname(path))
        tree = ET.parse(path)
        print(f"\nAxis: {axis}")
        for tc in tree.findall(".//testcase"):
            fail = tc.find("failure")
            err = tc.find("error")
            skipped = tc.find("skipped")
            if fail is not None:
                status = "FAIL"
                msg = (fail.text or fail.attrib.get("message") or "").strip().splitlines()[0] if (fail.text or fail.attrib.get("message")) else ""
            elif err is not None:
                status = "ERR"
                msg = (err.text or err.attrib.get("message") or "").strip().splitlines()[0] if (err.text or err.attrib.get("message")) else ""
            elif skipped is not None:
                status = "SKIP"
                msg = (skipped.text or skipped.attrib.get("message") or "").strip().splitlines()[0] if (skipped.text or skipped.attrib.get("message")) else ""
            else:
                status = "PASS"
                msg = ""
            t = tc.attrib.get("time", "0")
            cls = tc.attrib.get("classname", "").split(".")[-1]
            name = tc.attrib.get("name", "")
            print(f"  [{status:4s}] {cls}#{name} ({t}s) {msg}")
else:
    print("No pulled summary/report json or junit xml found under", root)
PY

if [ "$PACING" -eq 1 ]; then
  PACING_REPORTS=0
  while IFS= read -r -d '' report; do
    PACING_REPORTS=$((PACING_REPORTS + 1))
    echo
    echo "=== ${report#"${OUT_DIR}/"} ==="
    cat "$report"
  done < <(find "$OUT_DIR" -name pacing-report.md -print0 | sort -z)
  if [ "$PACING_REPORTS" -eq 0 ]; then
    echo "No pulled pacing-report.md found under ${OUT_DIR}"
  fi
fi

if [ -x "${ROOT}/tools/device/check-ftl-screenshots.py" ] && [ -n "$(find "$OUT_DIR" -name '*.png' -print -quit 2>/dev/null)" ]; then
  echo
  if ! python3 "${ROOT}/tools/device/check-ftl-screenshots.py" "$OUT_DIR"; then
    [ "$FTL_RC" -eq 0 ] && FTL_RC=1
  fi
fi

echo "==> Artifacts saved at: ${OUT_DIR}"
exit "$FTL_RC"

#!/usr/bin/env bash
# Zero-root developer profiler for live Amphora sessions over ADB.
# Inspects CPU frequency caps, thermal/battery state, KGSL GPU private VRAM
# (dumpsys meminfo), child RSS/PSS/SwapPss/IO, Top-8 hot threads + live wchan,
# SurfaceFlinger compositor frame latency, cache sizes, and filtered logs.
#
#   profile.sh [snapshot]            Full one-shot diagnostic snapshot (default)
#   profile.sh watch [sec] [count]   Periodic compact timeline (default: 5s x 12)
#   profile.sh latency [sec] [layer] SurfaceFlinger compositor FPS / 1% low / p95 / p99
#   profile.sh pull-logs [out_dir]   Pull newest session log + recent Unity/UE engine & crash logs
#
# Environment: ANDROID_SERIAL (default: HA262AAH), PKG (default: build.amphora)
set -uo pipefail

S="${ANDROID_SERIAL:-HA262AAH}"
PKG="${PKG:-build.amphora}"

adb_sh() {
  adb -s "$S" shell "$@"
}

print_cpu_caps() {
  adb_sh '
    for p in /sys/devices/system/cpu/cpufreq/policy*; do
      [ -d "$p" ] || continue
      s=$(cat "$p/scaling_max_freq" 2>/dev/null)
      m=$(cat "$p/cpuinfo_max_freq" 2>/dev/null)
      c=$(cat "$p/scaling_cur_freq" 2>/dev/null)
      [ -n "$s" ] && [ -n "$m" ] && [ "$m" -gt 0 ] || continue
      pct=$((s * 100 / m))
      printf "%s: cur=%dMHz max=%d/%dMHz (%d%%)  " "${p##*/}" "$(( ${c:-0} / 1000 ))" "$((s / 1000))" "$((m / 1000))" "$pct"
    done
    echo
  '
}

print_thermal_battery() {
  adb_sh '
    gm=$(dumpsys game 2>/dev/null | grep -m1 "Name:'"$PKG"'" | tr -d "\r" | sed "s/^[[:space:]]*//")
    bat=$(dumpsys battery 2>/dev/null | awk -F": " "
      /^  level:/ { lvl=\$2 }
      /^  temperature:/ { temp=\$2 }
      /^  voltage:/ { volt=\$2 }
      /^  (AC|USB|Wireless) powered:/ { if (\$2 == \"true\") ac=1 }
      END { printf \"bat=%s%% temp=%.1fC volt=%smV ac=%d\", lvl, temp/10.0, volt, ac+0 }
    ")
    therm=$(dumpsys thermalservice 2>/dev/null | awk "
      /^Thermal Status:/ { st=\$3 }
      /mName=CPU0,/ { if (match(\$0, /mValue=[0-9.]+/)) cpu0=substr(\$0, RSTART+7, RLENGTH-7) }
      END { printf \"thermalStatus=%s cpu0=%sC\", (st==\"\"?\"?\":st), (cpu0==\"\"?\"?\":cpu0) }
    ")
    echo "${gm:-gameMode=default} | ${bat} | ${therm}"
  '
}

print_mem_and_threads() {
  adb_sh "run-as $PKG sh -c '
    echo \"--- /proc/meminfo ---\"
    grep -E \"^(MemTotal|MemAvailable|SwapTotal|SwapFree):\" /proc/meminfo

    echo \"--- Wine / Game Processes (RSS / PSS / SwapPss / IO) ---\"
    best_pid=\"\"
    best_rss=0
    for d in /proc/[0-9]*; do
      pid=\${d#/proc/}
      [ -r \"\$d/cmdline\" ] || continue
      arg0=\$(awk -v RS=\"\\0\" \"NR==1{print; exit}\" \"\$d/cmdline\" 2>/dev/null)
      [ -n \"\$arg0\" ] || continue
      case \"\$arg0\" in
        \"$PKG\"|\"$PKG\":*|sh|/system/bin/sh) continue ;;
      esac
      name=\$(awk \"/^Name:/{print \\\$2}\" \"\$d/status\" 2>/dev/null)
      state=\$(awk \"/^State:/{print \\\$2}\" \"\$d/status\" 2>/dev/null)
      [ \"\$state\" = \"Z\" ] && continue
      thr=\$(awk \"/^Threads:/{print \\\$2}\" \"\$d/status\" 2>/dev/null)
      rss=\$(awk \"/^VmRSS:/{print \\\$2}\" \"\$d/status\" 2>/dev/null)
      hwm=\$(awk \"/^VmHWM:/{print \\\$2}\" \"\$d/status\" 2>/dev/null)
      pss=\$(awk \"/^Pss:/{print \\\$2}\" \"\$d/smaps_rollup\" 2>/dev/null)
      swap=\$(awk \"/^SwapPss:/{print \\\$2}\" \"\$d/smaps_rollup\" 2>/dev/null)
      rbytes=\$(awk \"/^read_bytes:/{print \\\$2}\" \"\$d/io\" 2>/dev/null)
      wbytes=\$(awk \"/^write_bytes:/{print \\\$2}\" \"\$d/io\" 2>/dev/null)
      printf \"pid=%-6s %-18s thr=%-3s rss=%4dMiB hwm=%4dMiB pss=%4dMiB swap=%3dMiB read=%5dMiB write=%4dMiB\n\" \
        \"\$pid\" \"\${name:-?}\" \"\${thr:-1}\" \"\$(( \${rss:-0} / 1024 ))\" \"\$(( \${hwm:-0} / 1024 ))\" \
        \"\$(( \${pss:-0} / 1024 ))\" \"\$(( \${swap:-0} / 1024 ))\" \
        \"\$(( \${rbytes:-0} / 1048576 ))\" \"\$(( \${wbytes:-0} / 1048576 ))\"
      case \"\$name\" in
        wineserver|linker64|explorer.exe|services.exe|winedevice*|plugplay.exe|rpcss.exe|svchost.exe|conhost.exe|tabtip.exe) ;;
        *)
          if [ \"\${rss:-0}\" -gt \"\$best_rss\" ]; then
            best_rss=\"\${rss:-0}\"
            best_pid=\"\$pid\"
          fi
          ;;
      esac
    done

    if [ -n \"\$best_pid\" ]; then
      echo \"--- Top-8 Hot Threads + wchan (pid=\$best_pid) ---\"
      for t in /proc/\"\$best_pid\"/task/*; do
        tid=\${t##*/}
        [ -r \"\$t/stat\" ] || continue
        wchan=\$(cat \"\$t/wchan\" 2>/dev/null)
        [ -n \"\$wchan\" ] || wchan=\"-\"
        awk -v tid=\"\$tid\" -v w=\"\$wchan\" \"{
          s = \\\$0
          l = index(s, \\\"(\\\")
          r = 0
          for (i = length(s); i >= 1; i--) { if (substr(s, i, 1) == \\\")\\\") { r = i; break } }
          if (l == 0 || r <= l) next
          comm = substr(s, l + 1, r - l - 1)
          rest = substr(s, r + 2)
          n = split(rest, f, \\\" \\\")
          tot = f[12] + f[13]
          if (tot > 0) printf \\\"%010d tid=%-6s %-18s cpu=%6.1fs state=%s wchan=%s\\n\\\", tot, tid, comm, tot / 100.0, f[1], w
        }\" \"\$t/stat\" 2>/dev/null
      done | sort -rn | head -n 8 | cut -d\" \" -f2-
    else
      echo \"(no active game child process found)\"
    fi
  '"
}

print_kgsl_meminfo() {
  echo "--- dumpsys meminfo (KGSL / GL / EGL GPU private) ---"
  local wine_pid
  wine_pid="$(adb_sh "pidof $PKG:wine" 2>/dev/null | tr -d '\r' | awk '{print $1}')"
  if [ -n "$wine_pid" ]; then
    echo "[$PKG:wine pid=$wine_pid]"
    adb_sh "dumpsys meminfo $wine_pid" 2>/dev/null | grep -E "Native Heap|Gfx dev|EGL mtrack|GL mtrack|Graphics|TOTAL PSS:" | head -n 10 || true
  fi
  local child_pid
  child_pid="$(adb_sh "run-as $PKG sh -c '
    best=\"\"; max=0
    for d in /proc/[0-9]*; do
      p=\${d#/proc/}
      [ -r \"\$d/cmdline\" ] || continue
      arg0=\$(awk -v RS=\"\\0\" \"NR==1{print; exit}\" \"\$d/cmdline\" 2>/dev/null)
      case \"\$arg0\" in
        \"\"|\"$PKG\"|\"$PKG\":*|sh|/system/bin/sh) continue ;;
      esac
      name=\$(awk \"/^Name:/{print \\\$2}\" \"\$d/status\" 2>/dev/null)
      rss=\$(awk \"/^VmRSS:/{print \\\$2}\" \"\$d/status\" 2>/dev/null)
      case \"\$name\" in
        wineserver|linker64|explorer.exe|services.exe|winedevice*|plugplay.exe|rpcss.exe|svchost.exe|tabtip.exe) continue ;;
      esac
      if [ \"\${rss:-0}\" -gt \"\$max\" ]; then max=\"\${rss:-0}\"; best=\"\$p\"; fi
    done
    echo \"\$best\"
  '" 2>/dev/null | tr -d '\r')"
  if [ -n "$child_pid" ]; then
    echo "[game child pid=$child_pid]"
    adb_sh "dumpsys meminfo $child_pid" 2>/dev/null | grep -E "Native Heap|Gfx dev|EGL mtrack|GL mtrack|Graphics|TOTAL PSS:|Unknown" | head -n 10 || true
  fi
}

print_caches_and_logs() {
  echo "--- Cache Footprint & Recent Session Milestones ---"
  adb_sh "run-as $PKG sh -c '
    if [ -d cache/amphora/games ]; then
      du -sk cache/amphora/games/* 2>/dev/null | sort -rn | head -n 5 | awk \"{printf \\\"%6.1fMiB  %s\\n\\\", \\\$1/1024.0, \\\$2}\"
    fi
    latest=\$(ls -t files/amphora/logs/*.log 2>/dev/null | head -n 1)
    if [ -n \"\$latest\" ]; then
      echo \"latest log: \$latest\"
      grep -E \"^amphora: (session |runtime |desktop |performance:|cache-summary:|boot-timeline:|cpu-cap|memory-|boot-hot-threads:|hot-threads:|shader-cache|fossilize-replay|pacing |failed:|process exit )\" \"\$latest\" | tail -n 25
    fi
  '"
  echo "--- Recent Filtered Logcat (wine / kgsl / Adreno / lmkd) ---"
  adb_sh "logcat -d -t 400" 2>/dev/null | grep -E "Amphora|I wine |E wine |kgsl|Adreno|lmkd|lowmemorykiller|Fatal signal" | tail -n 15 || true
}

cmd_snapshot() {
  echo "=== Amphora Profile Snapshot ($S · $(date '+%H:%M:%S')) ==="
  printf "CPU caps: "
  print_cpu_caps
  print_thermal_battery
  print_mem_and_threads
  print_kgsl_meminfo
  print_caches_and_logs
}

cmd_watch() {
  local interval="${1:-5}"
  local count="${2:-12}"
  local start_ts
  start_ts="$(date +%s)"
  printf "%-6s | %-22s | %-6s | %-8s | %-8s | %-8s | %-8s | %s\n" \
    "T+s" "CPU max (MHz)" "Temp" "GameRSS" "GPUpriv" "SysAvail" "ReadMB" "Top thread (wchan)"
  printf -- "-------+------------------------+--------+----------+----------+----------+----------+--------------------------\n"
  local i=0
  while [ "$i" -lt "$count" ]; do
    local now elapsed caps temp_c info rss_mb avail_mb read_mb top_thr child_pid gpu_kb gpu_mb
    now="$(date +%s)"
    elapsed=$((now - start_ts))
    caps="$(adb_sh 'for p in /sys/devices/system/cpu/cpufreq/policy*; do s=$(cat "$p/scaling_max_freq" 2>/dev/null); [ -n "$s" ] && printf "%d/" "$((s/1000))"; done' 2>/dev/null | tr -d '\r' | sed 's|/$||')"
    temp_c="$(adb_sh 'dumpsys battery 2>/dev/null | awk -F": " "/^  temperature:/{printf \"%.1fC\", \$2/10.0; exit}"' 2>/dev/null | tr -d '\r')"
    info="$(adb_sh "run-as $PKG sh -c '
      avail=\$(awk \"/^MemAvailable:/{print int(\\\$2/1024)}\" /proc/meminfo 2>/dev/null)
      best=\"\"; max=0
      for d in /proc/[0-9]*; do
        p=\${d#/proc/}
        [ -r \"\$d/cmdline\" ] || continue
        arg0=\$(awk -v RS=\"\\0\" \"NR==1{print; exit}\" \"\$d/cmdline\" 2>/dev/null)
        case \"\$arg0\" in
          \"\"|\"$PKG\"|\"$PKG\":*|sh|/system/bin/sh) continue ;;
        esac
        name=\$(awk \"/^Name:/{print \\\$2}\" \"\$d/status\" 2>/dev/null)
        rss=\$(awk \"/^VmRSS:/{print \\\$2}\" \"\$d/status\" 2>/dev/null)
        case \"\$name\" in
          wineserver|linker64|explorer.exe|services.exe|winedevice*|plugplay.exe|rpcss.exe|svchost.exe|tabtip.exe) continue ;;
        esac
        if [ \"\${rss:-0}\" -gt \"\$max\" ]; then max=\"\${rss:-0}\"; best=\"\$p\"; fi
      done
      if [ -n \"\$best\" ]; then
        rb=\$(awk \"/^read_bytes:/{print int(\\\$2/1048576)}\" /proc/\"\$best\"/io 2>/dev/null)
        top=\$(for t in /proc/\"\$best\"/task/*; do
          [ -r \"\$t/stat\" ] || continue
          w=\$(cat \"\$t/wchan\" 2>/dev/null); [ -n \"\$w\" ] || w=\"-\"
          awk -v w=\"\$w\" \"{
            s=\\\$0; l=index(s,\\\"(\\\"); r=0
            for(j=length(s);j>=1;j--) if(substr(s,j,1)==\\\")\\\"){r=j;break}
            if(l==0||r<=l) next
            c=substr(s,l+1,r-l-1); split(substr(s,r+2),f,\\\" \\\"); tot=f[12]+f[13]
            if(tot>0) printf \\\"%010d %s:%.1fs(%s)\\n\\\", tot, c, tot/100.0, w
          }\" \"\$t/stat\" 2>/dev/null
        done | sort -rn | head -n 1 | cut -d\" \" -f2-)
        printf \"%s|%d|%d|%d|%s\n\" \"\$best\" \"\$((max/1024))\" \"\${avail:-0}\" \"\${rb:-0}\" \"\${top:--}\"
      else
        printf \"|0|%d|0|idle\n\" \"\${avail:-0}\"
      fi
    '" 2>/dev/null | tr -d '\r')"
    IFS='|' read -r child_pid rss_mb avail_mb read_mb top_thr <<< "$info"
    gpu_mb="na"
    if [ -n "$child_pid" ]; then
      gpu_kb="$(adb_sh "dumpsys meminfo $child_pid" 2>/dev/null | awk '/GL mtrack|EGL mtrack|Graphics/ {sum += $3} END {print sum+0}' | tr -d '\r')"
      [ "${gpu_kb:-0}" -gt 0 ] && gpu_mb="$((gpu_kb / 1024))M"
    fi
    printf "T+%-4ds | %-22s | %-6s | %6dM  | %8s | %6dM  | %6dM  | %s\n" \
      "$elapsed" "${caps:-?}" "${temp_c:-?}" "${rss_mb:-0}" "$gpu_mb" "${avail_mb:-0}" "${read_mb:-0}" "${top_thr:--}"
    i=$((i + 1))
    [ "$i" -lt "$count" ] && sleep "$interval"
  done
}

cmd_latency() {
  local seconds="${1:-5}"
  local layer="${2:-}"
  if [ -z "$layer" ]; then
    local layers
    layers="$(adb_sh "dumpsys SurfaceFlinger --list" 2>/dev/null | tr -d '\r' |
      sed -e 's/^RequestedLayerState{//' -e 's/ parentId=.*$//' -e 's/}$//')"
    layer="$(printf '%s\n' "$layers" | grep -E "^wine-vulkan#" | tail -n 1 || true)"
    if [ -z "$layer" ]; then
      layer="$(printf '%s\n' "$layers" | grep -E "SurfaceView\[$PKG/build\.amphora\.sdk\.internal\.session\.SessionActivity|$PKG/build\.amphora\.sdk\.internal\.session\.SessionActivity" | tail -n 1 || true)"
    fi
  fi
  if [ -z "$layer" ]; then
    echo "profile.sh latency: no active Amphora SurfaceFlinger layer found (start a session first or pass layer name)" >&2
    exit 1
  fi
  echo "Sampling SurfaceFlinger layer: $layer (${seconds}s)..."
  adb_sh "dumpsys SurfaceFlinger --latency-clear '$layer'" >/dev/null 2>&1 || true
  sleep "$seconds"
  adb_sh "dumpsys SurfaceFlinger --latency '$layer'" | python3 -c '
import math, sys
lines = [l.strip() for l in sys.stdin if l.strip()]
if len(lines) < 3:
    print("No compositor frame timestamps collected (is the game actively presenting?)")
    sys.exit(1)
refresh_ns = int(lines[0])
present_ts = []
for line in lines[1:]:
    parts = line.split()
    if len(parts) < 3:
        continue
    ts = int(parts[1])
    if ts > 0 and ts != (1 << 63) - 1:
        present_ts.append(ts)
present_ts.sort()
deltas = [(present_ts[i] - present_ts[i - 1]) / 1e6 for i in range(1, len(present_ts))]
deltas = [d for d in deltas if 0.5 < d < 500.0]
if len(deltas) < 5:
    print(f"Too few contiguous frames ({len(deltas)})")
    sys.exit(1)
s = sorted(deltas)
n = len(s)
def pct(p):
    return s[min(n - 1, max(0, math.ceil(p * n) - 1))]
avg_ms = sum(s) / n
worst = max(1, n // 100)
low1 = 1000.0 * worst / sum(s[n - worst:])
jank = sum(1 for d in s if d > 25.0)
print(f"refresh={1e9 / refresh_ns:.1f}Hz frames={n} avgFps={1000.0 / avg_ms:.1f} low1Fps={low1:.1f} "
      f"p50={pct(0.50):.2f}ms p95={pct(0.95):.2f}ms p99={pct(0.99):.2f}ms jank(>25ms)={jank}")
'
}

summarize_crash_context() {
  local xml_file="$1"
  python3 - "$xml_file" <<'PY'
import html, re, sys, xml.etree.ElementTree as ET

path = sys.argv[1]
try:
    raw = open(path, "rb").read().decode("utf-8", errors="replace")
except OSError as e:
    print(f"CrashType=? | ErrorMessage=<read error: {e}>")
    sys.exit(0)

crash_type = ""
err_msg = ""
try:
    root = ET.fromstring(raw.lstrip("\ufeff"))
    ct = root.find(".//CrashType")
    em = root.find(".//ErrorMessage")
    if ct is not None and ct.text:
        crash_type = ct.text
    if em is not None and em.text:
        err_msg = em.text
except ET.ParseError:
    m_ct = re.search(r"<CrashType[^>]*>(.*?)</CrashType>", raw, re.DOTALL)
    m_em = re.search(r"<ErrorMessage[^>]*>(.*?)</ErrorMessage>", raw, re.DOTALL)
    if m_ct:
        crash_type = html.unescape(m_ct.group(1))
    if m_em:
        err_msg = html.unescape(m_em.group(1))

def clean(s, limit=180):
    s = " ".join(s.split())
    if not s:
        return "-"
    return s if len(s) <= limit else s[: limit - 1] + "…"

print(f"CrashType={clean(crash_type, 64)} | ErrorMessage={clean(err_msg, 180)}")
PY
}

cmd_pull_logs() {
  local out_dir="${1:-./amphora-profile-$(date '+%Y%m%d-%H%M%S')}"
  mkdir -p "$out_dir"
  local latest
  latest="$(adb_sh "run-as $PKG sh -c 'ls -t files/amphora/logs/*.log 2>/dev/null | head -n 1'" | tr -d '\r')"
  if [ -z "$latest" ]; then
    echo "profile.sh pull-logs: no session logs found on $S" >&2
    exit 1
  fi
  local base="${latest##*/}"
  adb_sh "run-as $PKG cat '$latest'" > "$out_dir/$base"
  echo "pulled: $out_dir/$base"

  local pfx_id
  pfx_id="$(sed -n 's|^amphora: prefix .*/||p' "$out_dir/$base" | head -n 1 | tr -d '\r')"
  if [ -n "$pfx_id" ]; then
    local engine_files
    engine_files="$(adb_sh "run-as $PKG sh -c '
      u=\"files/amphora/userdata/$pfx_id/steamuser/AppData\"
      [ -d \"\$u\" ] || exit 0
      find \"\$u/LocalLow\" -maxdepth 3 -name \"Player.log\" -type f 2>/dev/null
      find \"\$u/Local\" -maxdepth 4 -path \"*/Saved/Logs/*.log\" -type f 2>/dev/null
      find \"\$u/Roaming/Godot/app_userdata\" -maxdepth 3 -path \"*/logs/*.log\" -type f 2>/dev/null
    '" | tr -d '\r')"
    local idx=0
    while IFS= read -r f; do
      [ -n "$f" ] || continue
      idx=$((idx + 1))
      local safe
      safe="$(echo "${f#files/amphora/userdata/$pfx_id/steamuser/AppData/}" | tr '/ ' '__')"
      adb_sh "run-as $PKG cat '$f'" > "$out_dir/engine-${idx}-${safe}"
      echo "pulled: $out_dir/engine-${idx}-${safe}"
    done <<< "$engine_files"

    local crash_files
    crash_files="$(adb_sh "run-as $PKG sh -c '
      u=\"files/amphora/userdata/$pfx_id/steamuser/AppData\"
      [ -d \"\$u/Local\" ] || exit 0
      find \"\$u/Local\" -maxdepth 5 -path \"*/Saved/Crashes/*/CrashContext.runtime-xml\" -type f 2>/dev/null \
        | while IFS= read -r p; do
            [ -f \"\$p\" ] || continue
            ts=\$(stat -c %Y \"\$p\" 2>/dev/null || echo 0)
            printf \"%s\t%s\n\" \"\$ts\" \"\$p\"
          done | sort -rn | head -n 6 | cut -f2-
    '" | tr -d '\r')"
    local cidx=0
    while IFS= read -r f; do
      [ -n "$f" ] || continue
      cidx=$((cidx + 1))
      local safe dest summary
      safe="$(echo "${f#files/amphora/userdata/$pfx_id/steamuser/AppData/}" | tr '/ ' '__')"
      dest="$out_dir/crash-${cidx}-${safe}"
      adb_sh "run-as $PKG cat '$f'" > "$dest"
      summary="$(summarize_crash_context "$dest")"
      echo "pulled: $dest"
      echo "  summary: $summary"
    done <<< "$crash_files"
  fi
}

case "${1:-snapshot}" in
  snapshot) cmd_snapshot ;;
  watch) cmd_watch "${2:-5}" "${3:-12}" ;;
  latency) cmd_latency "${2:-5}" "${3:-}" ;;
  pull-logs) cmd_pull_logs "${2:-}" ;;
  -h|--help) sed -n '2,12p' "$0" ;;
  *) echo "Unknown command: $1" >&2; sed -n '2,12p' "$0" >&2; exit 2 ;;
esac

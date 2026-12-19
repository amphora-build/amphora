#!/usr/bin/env bash
# The device tests, one line each, as fast as the programs themselves allow
# (run.sh starts sessions directly and waits for results, not for a clock).
#
#   smoke.sh            the quick set: x86 translation (hello64, hello32), Vulkan off screen
#                       on the three architectures, DXGI KeyedMutex (keyedmutex64), cross-arch
#                       ARM64EC SEH crash (crash64-ec), one Direct3D back end per bitness
#                       (64-bit dx11, 32-bit dx9), each with a look at the picture
#   smoke.sh full       everything: quick + all AIO back ends (vk, gl, dx7-dx12 x 64/32) +
#                       presentwait64/32, audio64/32, media64/32, tls64/32, dns64/32, input64/32,
#                       font (zh_CN + CJK), cow (D13), maps (H6), winver, fsyncstress (D16), p0test (ARM64EC P0),
#                       keyedmutex64, crash64/32, crash64-ec, crash64-d3d11 (unhandled SEH -> winedbg --auto exits cleanly)
#   smoke.sh <name>...  only these: hello64 hello32 vk-arm64 vk-x64 vk-x86 presentwait64 presentwait32
#                       aio64-<api> aio32-<api> audio64 audio32 media64 media32 tls64 tls32 dns64 dns32
#                       input64 input32 font cow maps winver fsyncstress p0test keyedmutex64
#                       crash64 crash32 crash64-ec crash64-d3d11
#
# AIO runs for BENCH seconds (default 4: keeps a margin over high-res screencap
# latency so the cube is captured reliably; use aio.sh for benchmark numbers).
# Stateless probes (vk-*, audio*, media*, tls*, dns*, fsyncstress, p0test, keyedmutex64) are
# automatically batched inside one shared default-prefix Wine session when >=2
# are selected; set SMOKE_ISOLATED=1 to run every test in its own session.
# The test programs are expected under /sdcard/Download/amphora-test/ (tools/README.md).
# Exit status: the number of failed tests.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
RUN="$HERE/run.sh"
BENCH="${BENCH:-4}"
LOG='Z:\data\user\0\build.amphora\cache\smoke.log'
AIO_RESULTS='/sdcard/Download/amphora-test/aio/AIO Results/Benchmark'
S="${ANDROID_SERIAL:-HA262AAH}"
failed=0

# report <name> <started at, seconds> <ok|fail> <detail>
report() {
  printf '%-4s %-12s %5.1fs  %s\n' "$([ "$3" = ok ] && echo PASS || echo FAIL)" "$1" \
    "$(python3 -c "import time; print(time.time() - $2)")" "$4"
  [ "$3" = ok ] || failed=$((failed + 1))
}
now() { python3 -c 'import time; print(time.time())'; }

# A program that writes its own report (--log) and ends it with a verdict line. With a
# fourth argument the program is one that exits by itself, and the session must end with
# it: a translator that hangs while the process terminates fails here.
# Any extra arguments ($5...) are passed as per-game setting=value overrides to run.sh.
program() {
  local name="$1" exe="$2" args="$3" exits="${4:-}" verdict t0 out
  shift 4 2>/dev/null || shift $#
  t0="$(now)"
  adb -s "$S" shell "run-as build.amphora rm -f cache/smoke.log"
  if ! out="$("$RUN" start "$exe" "$args --log $LOG" "$@" 2>&1)"; then report "$name" "$t0" fail "$out"; return; fi
  if "$RUN" wait-line cache/smoke.log '^(RESULT (PASS|FAIL)|PASS \(|FAIL \(|PASSED|FAILED)' 45; then
    verdict="$("$RUN" cat cache/smoke.log | tr -d '\r' | grep -E '^(RESULT (PASS|FAIL)|PASS \(|FAIL \(|PASSED|FAILED)' | tail -n 1)"
    case "$verdict" in
      PASS*|"RESULT PASS"*)
        if [ -z "$exits" ]; then report "$name" "$t0" ok "$verdict"
        elif "$RUN" wait-exit 15; then report "$name" "$t0" ok "$verdict, exited by itself"
        else
          adb -s "$S" shell 'run-as build.amphora sh -c "
            for p in /proc/[0-9]*; do
              [ -r \"\$p/cmdline\" ] || continue
              c=\$(tr \"\\000\" \" \" < \"\$p/cmdline\" 2>/dev/null || true)
              case \"\$c\" in *.exe*|*wineserver*|*amphora:wine*)
                pid=\${p#/proc/}
                echo \"PID \$pid: \$c\"
                for t in \"\$p\"/task/*; do
                  tid=\${t##*/}
                  comm=\$(cat \"\$t/comm\" 2>/dev/null || true)
                  wchan=\$(cat \"\$t/wchan\" 2>/dev/null || true)
                  echo \"  tid=\$tid comm=\$comm wchan=\$wchan\"
                done
              ;; esac
            done
          "' 2>/dev/null | tr -d '\000\r' > "/tmp/smoke-fail-${name}.log" || true
          local stuck_pid
          stuck_pid="$(grep -a '^PID ' "/tmp/smoke-fail-${name}.log" | grep -v 'explorer\.exe' | grep -m1 "$(basename "$exe")" | awk '{print $2}' | tr -d ':')"
          if [ -n "$stuck_pid" ]; then
            echo "=== debuggerd -b $stuck_pid ===" >> "/tmp/smoke-fail-${name}.log"
            adb -s "$S" shell "su 0 debuggerd -b $stuck_pid 2>&1 || debuggerd -b $stuck_pid 2>&1" | tr -d '\r' >> "/tmp/smoke-fail-${name}.log" || true
          fi
          report "$name" "$t0" fail "$verdict, but the process did not exit within 15 s"
        fi ;;
      *) report "$name" "$t0" fail "$verdict" ;;
    esac
  else
    local tail_log
    tail_log="$("$RUN" cat cache/smoke.log 2>/dev/null | tr -d '\r' | tail -n 3 | tr '\n' '|' | sed 's/|$//')"
    adb -s "$S" logcat -d -v time 2>/dev/null \
      | grep -E 'DEBUG|FATAL|AndroidRuntime|tombstone|SIGSEGV|SIGABRT|wineandroid|wine:|Amphora|libc|FEX' \
      | grep -v -E '(dequeue|queue)Buffer_ioctl' \
      | tail -n 200 > "/tmp/smoke-fail-${name}.log" || true
    report "$name" "$t0" fail "no verdict; ${tail_log:-empty smoke.log}; $("$RUN" log 3 | tail -n 1)"
  fi
  "$RUN" end
}

# D13 thin-prefix copy-on-write: link C:\cowtest\*.txt to a real 0444 file inside
# WINE_COW_STORE (the installed runtime), run cowtest64.exe, and verify both that
# the store file is byte-for-byte untouched and every mutated entry became a real file.
cow() {
  local t0 out pfx rt_file rt_name hash0 hash1 mode0 mode1 verdict log_body check_err="" note=""
  t0="$(now)"
  rt_file="$(adb -s "$S" shell 'run-as build.amphora sh -c "ls /data/user/0/build.amphora/files/amphora/runtimes/*/amphora-runtime.json | head -n 1"' | tr -d '\r')"
  if [ -z "$rt_file" ]; then report cow "$t0" fail "no installed runtime manifest found"; return; fi
  rt_name="$(basename "$(dirname "$rt_file")")"
  pfx="$(adb -s "$S" shell 'run-as build.amphora cat files/amphora/library.json 2>/dev/null' | python3 -c '
import json, sys
try:
    data = json.load(sys.stdin)
    for g in data.get("games", []):
        if g.get("exePath", "").endswith("/cow/cowtest64.exe"):
            print(g.get("prefixId", g.get("id", "")))
            break
except Exception:
    pass
')"
  if [ -z "$pfx" ] ||
     ! adb -s "$S" shell "run-as build.amphora test -d 'files/amphora/prefixes/$pfx/drive_c'" ||
     ! adb -s "$S" shell "run-as build.amphora grep -q '\"$rt_name\"' 'files/amphora/prefixes/$pfx/.amphora/prefix.json' 2>/dev/null"; then
    # Prime once so the game is registered and its thin prefix matches the current runtime
    # (otherwise starting cowtest64 rebuilds the prefix from the new template and wipes cowtest/).
    "$RUN" start cow/cowtest64.exe "--log $LOG" >/dev/null 2>&1 || { report cow "$t0" fail "failed to prime cowtest prefix"; return; }
    "$RUN" wait-exit 20 || "$RUN" end >/dev/null 2>&1 || true
    pfx="$(adb -s "$S" shell 'run-as build.amphora cat files/amphora/library.json 2>/dev/null' | python3 -c '
import json, sys
for g in json.load(sys.stdin).get("games", []):
    if g.get("exePath", "").endswith("/cow/cowtest64.exe"):
        print(g.get("prefixId", g.get("id", "")))
        break
')"
  fi
  if [ -z "$pfx" ]; then report cow "$t0" fail "could not locate cowtest prefix id"; return; fi

  hash0="$(adb -s "$S" shell "run-as build.amphora sha256sum '$rt_file'" | awk '{print $1}')"
  mode0="$(adb -s "$S" shell "run-as build.amphora stat -c '%a' '$rt_file'" | tr -d '\r')"
  adb -s "$S" shell "run-as build.amphora sh -eu -c '
    d=\"files/amphora/prefixes/$pfx/drive_c/cowtest\"
    rm -rf \"\$d\" && mkdir -p \"\$d\"
    for n in read delete move create_always truncate overwrite attrib map replace_dst; do
      ln -s \"$rt_file\" \"\$d/\$n.txt\"
    done
    rm -f cache/smoke.log
  '"

  if ! out="$("$RUN" start cow/cowtest64.exe "${COW_ARGS:---expect-replace} --log $LOG" 2>&1)"; then report cow "$t0" fail "$out"; return; fi
  if ! "$RUN" wait-line cache/smoke.log '^RESULT (PASS|FAIL)' 30; then
    report cow "$t0" fail "no verdict; $("$RUN" log 3 | tail -n 1)"; "$RUN" end; return
  fi
  log_body="$("$RUN" cat cache/smoke.log | tr -d '\r')"
  verdict="$(printf '%s\n' "$log_body" | grep -E '^RESULT (PASS|FAIL)' | tail -n 1)"
  "$RUN" wait-exit 15 || true
  "$RUN" end

  hash1="$(adb -s "$S" shell "run-as build.amphora sha256sum '$rt_file'" | awk '{print $1}')"
  mode1="$(adb -s "$S" shell "run-as build.amphora stat -c '%a' '$rt_file'" | tr -d '\r')"
  [ "$hash0" = "$hash1" ] || check_err="store hash mutated! "
  [ "$mode0" = "$mode1" ] || check_err="${check_err}store mode changed $mode0->$mode1! "
  check_err="${check_err}$(adb -s "$S" shell "run-as build.amphora sh -c '
    d=\"files/amphora/prefixes/$pfx/drive_c/cowtest\"
    [ -L \"\$d/read.txt\" ] || printf \"read-not-link \"
    [ ! -e \"\$d/delete.txt\" ] && [ ! -L \"\$d/delete.txt\" ] || printf \"delete-remains \"
    [ ! -e \"\$d/move.txt\" ] && [ ! -L \"\$d/move.txt\" ] || printf \"move-src-remains \"
    for n in moved create_always truncate overwrite attrib map; do
      if [ ! -f \"\$d/\$n.txt\" ] || [ -L \"\$d/\$n.txt\" ]; then printf \"%s-not-real \" \"\$n\"; fi
    done
  '" | tr -d '\r')"
  if printf '%s\n' "$log_body" | grep -q 'MoveFileEx_REPLACE.*XFAIL'; then
    note=", MoveFileEx_REPLACE XFAIL (known server/fd.c:3109)"
  else
    check_err="${check_err}$(adb -s "$S" shell "run-as build.amphora sh -c '
      f=\"files/amphora/prefixes/$pfx/drive_c/cowtest/replace_dst.txt\"
      [ -f \"\$f\" ] && [ ! -L \"\$f\" ] || printf \"replace_dst-not-real \"
    '" | tr -d '\r')"
  fi

  if [[ "$verdict" == "RESULT PASS"* ]] && [ -z "$check_err" ]; then
    report cow "$t0" ok "$verdict, store 0$mode1 untouched${note}"
  else
    local failed_lines
    failed_lines="$(printf '%s\n' "$log_body" | grep 'FAILED' | tr '\n' ';' | sed 's/;$/ /')"
    report cow "$t0" fail "$verdict ${failed_lines}${check_err}"
  fi
}

# Scan /proc/<pid>/maps across every non-JVM Wine process running under build.amphora
# (excludes the Android JVM host processes build.amphora / build.amphora:wine and helper shells).
scan_wine_maps() {
  adb -s "$S" shell 'run-as build.amphora sh -c "
    pids=\"\"
    for p in /proc/[0-9]*; do
      [ -r \"\$p/cmdline\" ] || continue
      cmd=\$(tr \"\\0\" \" \" < \"\$p/cmdline\" 2>/dev/null || true)
      [ -n \"\$cmd\" ] || continue
      case \"\$cmd\" in
        build.amphora|build.amphora\\ *|build.amphora:wine|build.amphora:wine\\ *) continue ;;
        /system/bin/linker64\\ *) pids=\"\$pids \${p#/proc/}\" ;;
        sh|sh\\ *|/system/bin/*|run-as|run-as\\ *) continue ;;
        *) pids=\"\$pids \${p#/proc/}\" ;;
      esac
    done
    [ -n \"\$pids\" ] || { echo NO_WINE_PIDS; exit 0; }
    for pid in \$pids; do
      grep -oE \"lib(android|android_runtime|nativewindow|aaudio|freetype)\\.so\" \"/proc/\$pid/maps\" 2>/dev/null | sort -u
    done | sort -u
  "' | tr -d '\r'
}

# H6 runtime process cleanliness: verify Wine processes map libnativewindow.so and
# libaaudio.so without pulling libandroid.so / libandroid_runtime.so into non-JVM processes.
maps_check() {
  local t0 out bad good
  t0="$(now)"
  if ! out="$("$RUN" start audio/audiotest64.exe "--hold --seconds 4 --log $LOG" 2>&1)"; then
    report maps "$t0" fail "$out"; return
  fi
  if ! "$RUN" wait-line cache/smoke.log '^PASS enum:' 20; then
    report maps "$t0" fail "audiotest did not start; $("$RUN" log 3 | tail -n 1)"; "$RUN" end; return
  fi
  sleep 0.5
  out="$(scan_wine_maps)"
  "$RUN" end
  bad="$(printf '%s\n' "$out" | grep -E '^(libandroid\.so|libandroid_runtime\.so)$' || true)"
  good="$(printf '%s\n' "$out" | grep -E '^(libnativewindow\.so|libaaudio\.so)$' | tr '\n' ',' | sed 's/,$//')"
  if echo "$out" | grep -q 'NO_WINE_PIDS'; then
    report maps "$t0" fail "could not find live Wine processes"
  elif [ -n "$bad" ]; then
    report maps "$t0" fail "forbidden system libs mapped: $(echo "$bad" | tr '\n' ' ')"
  elif [ -z "$good" ]; then
    report maps "$t0" fail "expected native libs not found in maps"
  else
    report maps "$t0" ok "0 libandroid.so; mapped: $good"
  fi
}

# DNS smoke test + H6 libandroid.so map scan while dnstest64.exe holds briefly after verdict.
dns64_check() {
  local t0 out verdict maps_out bad
  t0="$(now)"
  adb -s "$S" shell "run-as build.amphora rm -f cache/smoke.log"
  if ! out="$("$RUN" start dns/dnstest64.exe "--hold --seconds 3 --log $LOG ${DNS_ARGS:-}" 2>&1)"; then
    report dns64 "$t0" fail "$out"; return
  fi
  if ! "$RUN" wait-line cache/smoke.log '^RESULT (PASS|FAIL)' 30; then
    report dns64 "$t0" fail "no verdict; $("$RUN" log 3 | tail -n 1)"; "$RUN" end; return
  fi
  verdict="$("$RUN" cat cache/smoke.log | tr -d '\r' | grep -E '^RESULT (PASS|FAIL)' | tail -n 1)"
  maps_out="$(scan_wine_maps)"
  "$RUN" end
  bad="$(printf '%s\n' "$maps_out" | grep -E '^(libandroid\.so|libandroid_runtime\.so)$' || true)"
  if [[ "$verdict" != "RESULT PASS"* ]]; then
    report dns64 "$t0" fail "$verdict"
  elif [ -n "$bad" ]; then
    report dns64 "$t0" fail "$verdict, but forbidden libs mapped: $(echo "$bad" | tr '\n' ' ')"
  else
    report dns64 "$t0" ok "$verdict (0 libandroid.so)"
  fi
}

# End-to-end input verification: virtual gamepad hotplug (memfd+eventfd -> winebus ->
# XInput + DirectInput 8), non-blocking rumble back to host, ClipCursor pointer capture,
# relative mouse WM_INPUT (RIM_TYPEMOUSE), and hotplug removal. Driven by PHASE_* handshakes.
input_test() {
  local name="$1" bits="$2" t0 out verdict log_body host_log extra_err=""
  local recv="build.amphora/build.amphora.sdk.internal.session.DebugInputReceiver"
  t0="$(now)"
  adb -s "$S" shell "run-as build.amphora rm -f cache/smoke.log"
  if ! out="$("$RUN" start "input/inputtest${bits}.exe" "--log $LOG" 2>&1)"; then
    report "$name" "$t0" fail "$out"; return
  fi
  if ! "$RUN" wait-line cache/smoke.log '^PHASE_READY_GAMEPAD' 30; then
    report "$name" "$t0" fail "no PHASE_READY_GAMEPAD; $("$RUN" log 3 | tail -n 1)"; "$RUN" end; return
  fi
  adb -s "$S" shell am broadcast -n "$recv" --es cmd gp_connect --ei id 9001 --es name '"Amphora Testpad"' --ez rumble true >/dev/null
  if ! "$RUN" wait-line cache/smoke.log '^PHASE_GAMEPAD_CONNECTED' 20; then
    report "$name" "$t0" fail "gamepad did not connect; $("$RUN" log 3 | tail -n 1)"; "$RUN" end; return
  fi
  # buttons = A(1) | RB(32) | START(128) = 161; hat=(1,-1) -> UP+RIGHT; lt=16448 (~128/255), rt=25700 (~200/255)
  adb -s "$S" shell am broadcast -n "$recv" --es cmd gp_state --ei id 9001 \
    --ei buttons 161 --ei lx 16384 --ei ly 32767 --ei rx -16384 --ei ry -32768 \
    --ei lt 16448 --ei rt 25700 --ei hat_x 1 --ei hat_y -1 >/dev/null
  if ! "$RUN" wait-line cache/smoke.log '^PHASE_READY_MOUSE' 20; then
    report "$name" "$t0" fail "no PHASE_READY_MOUSE; $("$RUN" cat cache/smoke.log | tail -n 3 | tr '\n' ';')"; "$RUN" end; return
  fi
  adb -s "$S" shell am broadcast -n "$recv" --es cmd mouse_rel --ei dx 42 --ei dy -17 >/dev/null
  if ! "$RUN" wait-line cache/smoke.log '^PHASE_READY_DISCONNECT' 20; then
    report "$name" "$t0" fail "no PHASE_READY_DISCONNECT; $("$RUN" cat cache/smoke.log | tail -n 3 | tr '\n' ';')"; "$RUN" end; return
  fi
  adb -s "$S" shell am broadcast -n "$recv" --es cmd gp_disconnect --ei id 9001 >/dev/null
  if ! "$RUN" wait-line cache/smoke.log '^RESULT (PASS|FAIL)' 20; then
    report "$name" "$t0" fail "no verdict; $("$RUN" cat cache/smoke.log | tail -n 3 | tr '\n' ';')"; "$RUN" end; return
  fi
  log_body="$("$RUN" cat cache/smoke.log | tr -d '\r')"
  verdict="$(printf '%s\n' "$log_body" | grep -E '^RESULT (PASS|FAIL)' | tail -n 1)"
  "$RUN" wait-exit 15 || true
  host_log="$("$RUN" log 200 | tr -d '\r')"
  "$RUN" end

  printf '%s\n' "$host_log" | grep -q 'amphora: gamepad rumble id=9001 low=40000 high=20000' || extra_err="${extra_err}no-rumble-start "
  printf '%s\n' "$host_log" | grep -q 'amphora: gamepad rumble id=9001 low=0 high=0' || extra_err="${extra_err}no-rumble-stop "
  printf '%s\n' "$host_log" | grep -q 'amphora: pointer capture=true' || extra_err="${extra_err}no-capture-on "
  printf '%s\n' "$host_log" | grep -q 'amphora: pointer capture=false' || extra_err="${extra_err}no-capture-off "

  if [[ "$verdict" == "RESULT PASS"* ]] && [ -z "$extra_err" ]; then
    report "$name" "$t0" ok "$verdict (xinput+dinput8+rumble+capture+rawinput+hotplug)"
  else
    local failed_lines
    failed_lines="$(printf '%s\n' "$log_body" | grep '^FAIL ' | tr '\n' ';')"
    report "$name" "$t0" fail "$verdict ${failed_lines}${extra_err}"
  fi
}

# Windows version switching: win10 -> win7 -> win10 via headless winecfg /v before launch.
winver() {
  local t0 out pfx stamp
  t0="$(now)"
  if ! out="$("$RUN" start x86/hello64.exe "-q" wine.windowsVersion=win7 2>&1)"; then
    report winver "$t0" fail "$out"; return
  fi
  if ! "$RUN" wait-exit 45; then
    report winver "$t0" fail "hello64 (win7) did not exit within 45 s"; "$RUN" end; return
  fi
  "$RUN" end
  pfx="$(adb -s "$S" shell "run-as build.amphora sh -c 'cd files/amphora/logs; f=\$(ls | tail -1); head -n 20 \"\$f\"'" | sed -n 's/^amphora: prefix //p' | head -n1)"
  stamp="$(adb -s "$S" shell "run-as build.amphora cat '$pfx/.amphora/winver'" 2>/dev/null | tr -d '\r\n' || true)"
  if [ "$stamp" != "win7" ] ||
     ! adb -s "$S" shell "run-as build.amphora grep -q '\"CurrentBuildNumber\"=\"7601\"' '$pfx/system.reg'" 2>/dev/null; then
    report winver "$t0" fail "win7 not applied (stamp=$stamp)"; return
  fi
  if ! out="$("$RUN" start x86/hello64.exe "-q" wine.windowsVersion=win10 2>&1)"; then
    report winver "$t0" fail "$out"; return
  fi
  if ! "$RUN" wait-exit 45; then
    report winver "$t0" fail "hello64 (win10) did not exit within 45 s"; "$RUN" end; return
  fi
  "$RUN" end
  stamp="$(adb -s "$S" shell "run-as build.amphora cat '$pfx/.amphora/winver'" 2>/dev/null | tr -d '\r\n' || true)"
  if [ "$stamp" != "win10" ] ||
     ! adb -s "$S" shell "run-as build.amphora grep -q '\"CurrentBuildNumber\"=\"19045\"' '$pfx/system.reg'" 2>/dev/null; then
    report winver "$t0" fail "win10 reset not applied (stamp=$stamp)"; return
  fi
  report winver "$t0" ok "win7 (6.1/7601) -> win10 (6.3/19045) verified"
}

# One AIO back end: it must create a swapchain, draw the cube, write a result, and exit.
aio() {
  local name="$1" bits="$2" api="$3" t0 out shot result drawn=""
  local -a extra_args=(display.frameRate=game)
  if [ -n "${AIO_EXTRA_ENV:-}" ]; then extra_args+=("wine.env=${AIO_EXTRA_ENV}"); fi
  t0="$(now)"
  shot="/tmp/smoke-$name.png"
  adb -s "$S" shell "rm -rf '$AIO_RESULTS'"
  if ! out="$("$RUN" start "aio/AIO-Graphics-Test-${bits}bit.exe" "--cube $api --no-menu --bench $BENCH --autoclose 1" \
      "${extra_args[@]}" 2>&1)"; then report "$name" "$t0" fail "$out"; return; fi
  if ! "$RUN" wait-log 'wineandroid.drv: handle_create' 30; then
    report "$name" "$t0" fail "no swapchain; $("$RUN" log 3 | tail -n 1)"; "$RUN" end; return
  fi
  # The first frames come a moment after the swapchain (32-bit: FEX translates the renderer
  # first): look until the cube is there, for as long as the run lasts.
  local tries=0
  until "$RUN" shot "$shot" && drawn="$("$RUN" drawn "$shot")"; do
    tries=$((tries + 1))
    if ! adb -s "$S" shell "pidof build.amphora:wine" >/dev/null 2>&1; then
      report "$name" "$t0" fail "session exited before cube was drawn ($drawn), $shot"; "$RUN" end; return
    fi
    if [ "$tries" -ge $((BENCH * 2 + 4)) ]; then
      report "$name" "$t0" fail "cube not drawn ($drawn), $shot"; "$RUN" end; return
    fi
    sleep 0.3
  done
  if result="$("$RUN" wait-any "$AIO_RESULTS" '*.txt' $((BENCH + 20)))"; then
    # --autoclose dismisses the result box and the program exits with its render threads
    # still there: the session must end with it
    if "$RUN" wait-exit 15; then report "$name" "$t0" ok "${result##*: } fps avg|min|max, $drawn, exited by itself"
    else report "$name" "$t0" fail "${result##*: } fps, but the process did not exit within 15 s"
    fi
  else
    report "$name" "$t0" fail "no result file"
  fi
  "$RUN" end
}

crash_test() {
  local name="$1" exe="$2" extra="${3:-}" expect_target="${4:-}" args t0 out log_text armed_line
  t0="$(now)"
  args="${extra:+$extra }--log $LOG"
  adb -s "$S" shell "run-as build.amphora rm -f cache/smoke.log"
  if ! out="$("$RUN" start "$exe" "$args" 2>&1)"; then report "$name" "$t0" fail "$out"; return; fi
  if ! "$RUN" wait-line cache/smoke.log '^CRASH_ARMED' 20; then
    report "$name" "$t0" fail "did not reach CRASH_ARMED"; "$RUN" end; return
  fi
  if ! "$RUN" wait-exit 15; then
    report "$name" "$t0" fail "winedbg hung (>15s after crash)"; "$RUN" end; return
  fi
  armed_line="$("$RUN" cat cache/smoke.log 2>/dev/null | tr -d '\r' | tail -n 1)"
  # Inspect the full session log (not tail -120): 32-bit WoW64 winedbg --auto
  # prints full Modules/Threads/System information sections (~120+ lines),
  # which previously pushed "starting debugger..." past a 120-line tail window.
  log_text="$("$RUN" log all)"
  "$RUN" end
  if [ -n "$expect_target" ] && ! printf '%s\n' "$armed_line" | grep -Fq "target=$expect_target"; then
    printf '%s\n' "$log_text" > "/tmp/smoke-fail-${name}.log"
    report "$name" "$t0" fail "unexpected crash target (${armed_line:-empty}, expected target=$expect_target)"
    return
  fi
  if printf '%s\n' "$log_text" | grep -q 'err:seh:call_seh_handlers no unwind progress'; then
    printf '%s\n' "$log_text" > "/tmp/smoke-fail-${name}.log"
    report "$name" "$t0" fail "hit ARM64EC unwind guard (missing ExtraRFETable / .pdata regression)"
  elif printf '%s\n' "$log_text" | grep -q 'starting debugger\.\.\.'; then
    report "$name" "$t0" ok "logged crash + winedbg exited cleanly (${expect_target:-guest})"
  else
    printf '%s\n' "$log_text" > "/tmp/smoke-fail-${name}.log"
    report "$name" "$t0" fail "missing crash/unwind marker in default WINEDEBUG log"
  fi
}

one() {
  case "$1" in
    hello64) program hello64 x86/hello64.exe -q exits ;;
    hello32) program hello32 x86/hello32.exe -q exits ;;
    vk-arm64) program vk-arm64 vk/vktest-arm64.exe "" ;;
    vk-x64) program vk-x64 vk/vktest64.exe "" ;;
    vk-x86) program vk-x86 vk/vktest32.exe "" ;;
    presentwait64) program presentwait64 vk/presentwait64.exe "" exits ;;
    presentwait32) program presentwait32 vk/presentwait32.exe "" exits ;;
    audio64) program audio64 audio/audiotest64.exe "" exits ;;
    audio32) program audio32 audio/audiotest32.exe "" exits ;;
    media64) program media64 media/mediatest64.exe "" exits ;;
    media32) program media32 media/mediatest32.exe "" exits ;;
    tls64) program tls64 tls/tlstest64.exe "${TLS_ARGS:-}" exits ;;
    tls32) program tls32 tls/tlstest32.exe "${TLS_ARGS:-}" exits ;;
    dns64) dns64_check ;;
    dns32) program dns32 dns/dnstest32.exe "${DNS_ARGS:-}" exits ;;
    input64) input_test input64 64 ;;
    input32) input_test input32 32 ;;
    font) program font font/fonttest64.exe "--expect-acp 936" exits wine.locale=zh_CN ;;
    cow) cow ;;
    maps) maps_check ;;
    winver) winver ;;
    fsyncstress) program fsyncstress bench/sync/fsyncstress64.exe "" exits ;;
    p0test) program p0test bench/sync/p0test64.exe "" exits ;;
    keyedmutex64) program keyedmutex64 keyedmutex/keyedmutex64.exe "--rounds ${KEYEDMUTEX_ROUNDS:-20}" exits ;;
    ntdll-unwind64) winetest_one ntdll-unwind64 winetests/ntdll_unwind64.exe unwind ;;
    crash64) crash_test crash64 crash/crash64.exe ;;
    crash32) crash_test crash32 crash/crash32.exe ;;
    crash64-ec) crash_test crash64-ec crash/crash64.exe "--mode ec-av" "ntdll!RtlCreateUnicodeStringFromAsciiz" ;;
    crash64-d3d11) crash_test crash64-d3d11 crash/crash64.exe "--mode ec-d3d11" "d3d11!D3D11CreateDevice" ;;
    aio64-*) aio "$1" 64 "${1#aio64-}" ;;
    aio32-*) aio "$1" 32 "${1#aio32-}" ;;
    *) echo "smoke.sh: no test \"$1\"" >&2; failed=$((failed + 1)) ;;
  esac
}

is_batchable() {
  case "$1" in
    vk-arm64|vk-x64|vk-x86|audio64|audio32|media64|media32|tls64|tls32|dns64|dns32|fsyncstress|p0test|keyedmutex64|ntdll-unwind64) return 0 ;;
    *) return 1 ;;
  esac
}

batch_cmd_for() {
  local name="$1" log="$2"
  case "$name" in
    vk-arm64) echo "D:\\Download\\amphora-test\\vk\\vktest-arm64.exe -q --log $log" ;;
    vk-x64) echo "D:\\Download\\amphora-test\\vk\\vktest64.exe -q --log $log" ;;
    vk-x86) echo "D:\\Download\\amphora-test\\vk\\vktest32.exe -q --log $log" ;;
    audio64) echo "D:\\Download\\amphora-test\\audio\\audiotest64.exe --log $log" ;;
    audio32) echo "D:\\Download\\amphora-test\\audio\\audiotest32.exe --log $log" ;;
    media64) echo "D:\\Download\\amphora-test\\media\\mediatest64.exe --log $log" ;;
    media32) echo "D:\\Download\\amphora-test\\media\\mediatest32.exe --log $log" ;;
    tls64) echo "D:\\Download\\amphora-test\\tls\\tlstest64.exe ${TLS_ARGS:-} --log $log" ;;
    tls32) echo "D:\\Download\\amphora-test\\tls\\tlstest32.exe ${TLS_ARGS:-} --log $log" ;;
    dns64) echo "D:\\Download\\amphora-test\\dns\\dnstest64.exe --hold --seconds 2 ${DNS_ARGS:-} --log $log" ;;
    dns32) echo "D:\\Download\\amphora-test\\dns\\dnstest32.exe ${DNS_ARGS:-} --log $log" ;;
    fsyncstress) echo "D:\\Download\\amphora-test\\bench\\sync\\fsyncstress64.exe --log $log" ;;
    p0test) echo "D:\\Download\\amphora-test\\bench\\sync\\p0test64.exe --log $log" ;;
    keyedmutex64) echo "D:\\Download\\amphora-test\\keyedmutex\\keyedmutex64.exe --rounds ${KEYEDMUTEX_ROUNDS:-20} --log $log" ;;
    ntdll-unwind64) echo "D:\\Download\\amphora-test\\winetests\\ntdll_unwind64.exe unwind > $log 2>&1" ;;
    *) return 1 ;;
  esac
}

# Run a single upstream Wine test binary inside a dedicated console session.
winetest_one() {
  local name="$1" rel_exe="$2" suite="$3"
  local t0 win_cache log_win log_rel status_file script_file script status_line rc summary
  t0="$(now)"
  win_cache='Z:\data\user\0\build.amphora\cache'
  log_rel="cache/smoke-wt-${name}.log"
  log_win="${win_cache}\\smoke-wt-${name}.log"
  status_file="cache/smoke-wt-${name}.status"
  script_file="cache/smoke-wt-${name}.cmd"
  script="@echo off"$'\r\n'"set WINETEST_PLATFORM=wine"$'\r\n'"D:\\Download\\amphora-test\\${rel_exe//\//\\} ${suite} > ${log_win} 2>&1"$'\r\n'">${win_cache}\\smoke-wt-${name}.status echo DONE rc=%ERRORLEVEL%"$'\r\n'
  adb -s "$S" shell "run-as build.amphora sh -c 'rm -f $log_rel $status_file $script_file'"
  printf '%s' "$script" | adb -s "$S" shell "run-as build.amphora sh -c 'cat > $script_file'"
  if ! "$RUN" tool console "cmd /c ${win_cache}\\smoke-wt-${name}.cmd" >/dev/null 2>&1; then
    report "$name" "$t0" fail "winetest start failed"
    return
  fi
  if "$RUN" wait-line "$status_file" '^DONE rc=' 45; then
    status_line="$("$RUN" cat "$status_file" 2>/dev/null | tr -d '\r' | tail -n 1)"
    rc="${status_line##*rc=}"
    summary="$("$RUN" cat "$log_rel" 2>/dev/null | tr -d '\r' | grep -E 'tests executed' | tail -n 1)"
    "$RUN" end
    if [ "$rc" = "0" ] && [[ "$summary" == *"0 failures"* ]] && [[ "$summary" != *": 0 tests executed"* ]]; then
      report "$name" "$t0" ok "$summary"
    else
      report "$name" "$t0" fail "${summary:-no summary} (rc=${rc:-?})"
    fi
  else
    "$RUN" end
    report "$name" "$t0" fail "winetest timed out"
  fi
}

# Run stateless probes sequentially inside one shared default-prefix Wine session.
# Stateful / exit-isolation / display-capture tests (hello64/32, aio*, presentwait*,
# input*, font, cow, maps, winver, crash*) stay in dedicated sessions.
batch_probes() {
  local -a items=("$@")
  local count="${#items[@]}"
  if [ "$count" -eq 0 ]; then return; fi
  if [ "$count" -eq 1 ]; then one "${items[0]}"; return; fi

  local win_cache='Z:\data\user\0\build.amphora\cache'
  local status_file='cache/smoke-batch.status'
  local script_file='cache/smoke-batch.cmd'
  local script="@echo off"$'\r\n'"set WINETEST_PLATFORM=wine"
  local name log_win cmd_line

  adb -s "$S" shell "run-as build.amphora sh -c 'rm -f $status_file $script_file cache/smoke-batch-*.log'"
  for name in "${items[@]}"; do
    log_win="${win_cache}\\smoke-batch-${name}.log"
    cmd_line="$(batch_cmd_for "$name" "$log_win")"
    script="${script}"$'\r\n'"${cmd_line}"$'\r\n'">>${win_cache}\\smoke-batch.status echo DONE ${name} rc=%ERRORLEVEL%"
  done
  script="${script}"$'\r\n'">>${win_cache}\\smoke-batch.status echo ALL_DONE"$'\r\n'

  printf '%s' "$script" | adb -s "$S" shell "run-as build.amphora sh -c 'cat > $script_file'"

  local t_start out
  t_start="$(now)"
  if ! out="$("$RUN" tool console "cmd /c ${win_cache}\\smoke-batch.cmd" 2>&1)"; then
    for name in "${items[@]}"; do
      report "$name" "$t_start" fail "batch start failed: $out"
    done
    return
  fi

  local idx=0 t0 verdict log_rel maps_out bad tail_log status_line rc
  while [ "$idx" -lt "$count" ]; do
    name="${items[$idx]}"
    log_rel="cache/smoke-batch-${name}.log"
    t0="$(now)"

    if [ "$name" = "dns64" ]; then
      if "$RUN" wait-line "$log_rel" '^RESULT (PASS|FAIL)' 45; then
        verdict="$("$RUN" cat "$log_rel" 2>/dev/null | tr -d '\r' | grep -E '^RESULT (PASS|FAIL)' | tail -n 1)"
        maps_out="$(scan_wine_maps)"
        bad="$(printf '%s\n' "$maps_out" | grep -E '^(libandroid\.so|libandroid_runtime\.so)$' || true)"
        if ! "$RUN" wait-line "$status_file" "^DONE ${name} " 20; then
          report "$name" "$t0" fail "$verdict, but did not finish in batch"
          "$RUN" end
          if [ $((idx + 1)) -lt "$count" ]; then batch_probes "${items[@]:$((idx + 1))}"; fi
          return
        fi
        status_line="$("$RUN" cat "$status_file" 2>/dev/null | tr -d '\r' | grep -E "^DONE ${name} " | tail -n 1)"
        rc="${status_line##*rc=}"
        if [[ "$verdict" != "RESULT PASS"* ]]; then
          report "$name" "$t0" fail "$verdict (rc=${rc:-?}) [batch]"
        elif [ "$rc" != "0" ]; then
          report "$name" "$t0" fail "$verdict, but exited rc=${rc:-?} [batch]"
        elif [ -n "$bad" ]; then
          report "$name" "$t0" fail "$verdict, but forbidden libs mapped: $(echo "$bad" | tr '\n' ' ') [batch]"
        else
          report "$name" "$t0" ok "$verdict (0 libandroid.so) [batch]"
        fi
        idx=$((idx + 1))
        continue
      fi
      tail_log="$("$RUN" cat "$log_rel" 2>/dev/null | tr -d '\r' | tail -n 3 | tr '\n' '|' | sed 's/|$//')"
      report "$name" "$t0" fail "no verdict in batch; ${tail_log:-empty log}; $("$RUN" log 3 | tail -n 1)"
      "$RUN" end
      if [ $((idx + 1)) -lt "$count" ]; then batch_probes "${items[@]:$((idx + 1))}"; fi
      return
    fi

    if "$RUN" wait-line "$status_file" "^DONE ${name} " 45; then
      status_line="$("$RUN" cat "$status_file" 2>/dev/null | tr -d '\r' | grep -E "^DONE ${name} " | tail -n 1)"
      rc="${status_line##*rc=}"
      if [[ "$name" == ntdll-* || "$name" == kernel32-* || "$name" == win32u-* ]]; then
        verdict="$("$RUN" cat "$log_rel" 2>/dev/null | tr -d '\r' | grep -E 'tests executed' | tail -n 1)"
        if [ "$rc" = "0" ] && [[ "$verdict" == *"0 failures"* ]] && [[ "$verdict" != *": 0 tests executed"* ]]; then
          report "$name" "$t0" ok "$verdict [batch]"
        else
          report "$name" "$t0" fail "${verdict:-no winetest summary} (rc=${rc:-?}) [batch]"
        fi
        idx=$((idx + 1))
        continue
      fi
      verdict="$("$RUN" cat "$log_rel" 2>/dev/null | tr -d '\r' | grep -E '^(RESULT (PASS|FAIL)|PASS \(|FAIL \(|PASSED|FAILED)' | tail -n 1)"
      case "$verdict" in
        PASS*|"RESULT PASS"*)
          if [ "$rc" = "0" ]; then
            report "$name" "$t0" ok "$verdict [batch]"
          else
            report "$name" "$t0" fail "$verdict, but exited rc=${rc:-?} [batch]"
          fi
          ;;
        "") report "$name" "$t0" fail "no verdict in $log_rel (rc=${rc:-?}) [batch]" ;;
        *) report "$name" "$t0" fail "$verdict (rc=${rc:-?}) [batch]" ;;
      esac
      idx=$((idx + 1))
    else
      tail_log="$("$RUN" cat "$log_rel" 2>/dev/null | tr -d '\r' | tail -n 3 | tr '\n' '|' | sed 's/|$//')"
      adb -s "$S" logcat -d -v time 2>/dev/null \
        | grep -E 'DEBUG|FATAL|AndroidRuntime|tombstone|SIGSEGV|SIGABRT|wineandroid|wine:|Amphora|libc|FEX' \
        | grep -v -E '(dequeue|queue)Buffer_ioctl' \
        | tail -n 200 > "/tmp/smoke-fail-${name}.log" || true
      report "$name" "$t0" fail "batch timeout/crash; ${tail_log:-empty log}; $("$RUN" log 3 | tail -n 1)"
      "$RUN" end
      if [ $((idx + 1)) -lt "$count" ]; then batch_probes "${items[@]:$((idx + 1))}"; fi
      return
    fi
  done

  "$RUN" wait-line "$status_file" '^ALL_DONE' 10 || true
  "$RUN" end
}

quick=(hello64 hello32 vk-arm64 vk-x64 vk-x86 keyedmutex64 crash64-ec aio64-dx11 aio32-dx9)
case "${1:-}" in
  "") tests=("${quick[@]}") ;;
  full)
    tests=(hello64 hello32 vk-arm64 vk-x64 vk-x86)
    for bits in 64 32; do for api in vk gl dx7 dx8 dx9 dx10 dx11 dx12; do tests+=("aio$bits-$api"); done; done
    tests+=(presentwait64 presentwait32 audio64 audio32 media64 media32 tls64 tls32 dns64 dns32 input64 input32 font cow maps winver fsyncstress p0test keyedmutex64 ntdll-unwind64 crash64 crash32 crash64-ec crash64-d3d11) ;;
  -h|--help) sed -n '2,16p' "$0" >&2; exit 2 ;;
  *) tests=("$@") ;;
esac

start="$(now)"
if [ "${SMOKE_ISOLATED:-0}" = "1" ]; then
  for t in "${tests[@]}"; do one "$t"; done
else
  batch=()
  for t in "${tests[@]}"; do
    if is_batchable "$t"; then batch+=("$t"); fi
  done
  if [ "${#batch[@]}" -ge 2 ]; then
    batch_ran=0
    for t in "${tests[@]}"; do
      if is_batchable "$t"; then
        if [ "$batch_ran" -eq 0 ]; then
          batch_ran=1
          batch_probes "${batch[@]}"
        fi
      else
        one "$t"
      fi
    done
  else
    for t in "${tests[@]}"; do one "$t"; done
  fi
fi
printf '%d tests, %d failed, %.0f s\n' "${#tests[@]}" "$failed" "$(python3 -c "import time; print(time.time() - $start)")"
exit "$failed"

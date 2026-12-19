#!/usr/bin/env python3
"""Unified frame-time & SurfaceFlinger pacing analyzer shared by profile.sh and amphora_mcp.py.

Matches FramePacingTracker.kt's exact statistical contract so SDK logs, ADB
SurfaceFlinger profiling, and offline telemetry captures never disagree:
  - Non-increasing timestamps (delta <= 0) are ignored.
  - Intervals > max_gap_ns (500 ms) break steady-state continuity and jitter
    chains, so pauses/loading screens do not distort steady-state FPS/percentiles,
    while EVERY interval >= 50 ms (including >= 100 ms and >= 500 ms) is recorded
    in stutter/stall counters and timestamped events (never silently dropped).
  - Nearest-rank percentiles: sorted[clamp(ceil(p * n) - 1, 0, n - 1)].
  - 1% Low FPS: 1000.0 * worst / sum(sorted[n - worst:]) where worst = max(1, n // 100).
  - Multi-snapshot SurfaceFlinger merging detects ring-buffer overflow gaps
    between consecutive 128-frame polls and inserts a continuity break instead
    of inventing a fake stall.
"""

from __future__ import annotations

import argparse
import json
import math
import subprocess
import sys
import time
from dataclasses import asdict, dataclass
from typing import Any, Iterable, Sequence

INT64_MAX = (1 << 63) - 1
NANOS_PER_MS = 1_000_000.0
MS_PER_S = 1_000.0
DEFAULT_MAX_GAP_NS = 500_000_000
STUTTER_50MS_NS = 50_000_000
STUTTER_100MS_NS = 100_000_000
STALL_500MS_NS = 500_000_000


@dataclass(frozen=True)
class SurfaceFlingerFrame:
    desired_present_ns: int
    actual_present_ns: int
    frame_ready_ns: int


@dataclass(frozen=True)
class StutterEvent:
    timestamp_ns: int
    offset_ms: float
    delta_ms: float


def percentile_nearest_rank(sorted_values: Sequence[float], p: float) -> float:
    n = len(sorted_values)
    idx = min(n - 1, max(0, math.ceil(p * n) - 1))
    return float(sorted_values[idx])


def parse_surfaceflinger_snapshot(text: str) -> tuple[int | None, list[SurfaceFlingerFrame]]:
    """Parse one `dumpsys SurfaceFlinger --latency <layer>` snapshot."""
    refresh_ns: int | None = None
    frames: list[SurfaceFlingerFrame] = []
    for raw in text.splitlines():
        s = raw.strip()
        if not s or s.startswith("LATENCY_LAYER:"):
            continue
        if s.startswith("--- "):
            break
        if s.isdigit() and refresh_ns is None:
            val = int(s)
            if val > 0:
                refresh_ns = val
            continue
        cols = s.split()
        if len(cols) >= 3 and all(c.isdigit() for c in cols[:3]):
            desired_ns, actual_ns, ready_ns = int(cols[0]), int(cols[1]), int(cols[2])
            if 0 < actual_ns < INT64_MAX:
                frames.append(SurfaceFlingerFrame(desired_ns, actual_ns, ready_ns))
    frames.sort(key=lambda f: f.actual_present_ns)
    return refresh_ns, frames


def merge_surfaceflinger_snapshots(
    snapshots: Sequence[str],
) -> tuple[int | None, list[list[SurfaceFlingerFrame]], int]:
    """Merge periodic SurfaceFlinger snapshots into contiguous frame runs.

    When consecutive snapshots overlap (newest timestamp of snapshot k >= oldest
    timestamp of snapshot k+1), they are deduplicated into one contiguous run.
    When there is no overlap (more than ~127 frames elapsed between polls), a
    ring-buffer break is recorded and a new contiguous run begins so lost frames
    are never misreported as a game stall.
    """
    refresh_ns: int | None = None
    runs: list[list[SurfaceFlingerFrame]] = []
    ring_breaks = 0

    for snap in snapshots:
        snap_refresh, frames = parse_surfaceflinger_snapshot(snap)
        if refresh_ns is None and snap_refresh is not None:
            refresh_ns = snap_refresh
        if not frames:
            continue

        # Deduplicate within the snapshot by actual_present_ns while keeping order.
        deduped: list[SurfaceFlingerFrame] = []
        seen_snap: set[int] = set()
        for f in frames:
            if f.actual_present_ns not in seen_snap:
                seen_snap.add(f.actual_present_ns)
                deduped.append(f)

        if not runs:
            runs.append(deduped)
            continue

        cur = runs[-1]
        last_ts = cur[-1].actual_present_ns
        first_new_ts = deduped[0].actual_present_ns

        if first_new_ts <= last_ts:
            # Overlapping poll: append only strictly newer timestamps.
            for f in deduped:
                if f.actual_present_ns > last_ts:
                    cur.append(f)
                    last_ts = f.actual_present_ns
        else:
            # Non-overlapping poll: frames may have been evicted from the 128-frame ring.
            ring_breaks += 1
            runs.append(deduped)

    return refresh_ns, runs, ring_breaks


def analyze_timestamp_runs(
    runs: Sequence[Sequence[int]],
    *,
    warmup_frames: int = 0,
    max_gap_ns: int = DEFAULT_MAX_GAP_NS,
    refresh_ns: int | None = None,
    ready_to_shown_ms: Sequence[float] | None = None,
    ring_breaks: int = 0,
) -> dict[str, Any]:
    """Compute unified pacing metrics over one or more contiguous timestamp runs (ns)."""
    steady_ms: list[float] = []
    jitters_ms: list[float] = []
    stutters_50 = 0
    stutters_100 = 0
    stalls_500 = 0
    max_stall_ns = 0
    stutter_events: list[StutterEvent] = []
    total_presents = 0
    first_ts: int | None = None
    warmup_left = max(0, warmup_frames)

    for run in runs:
        has_last = False
        last_ns = 0
        prev_interval_ms: float | None = None

        for ts in run:
            if not has_last:
                last_ns = ts
                has_last = True
                total_presents += 1
                if first_ts is None:
                    first_ts = ts
                continue

            delta_ns = ts - last_ns
            if delta_ns <= 0:
                continue

            total_presents += 1
            last_ns = ts
            if delta_ns >= STUTTER_50MS_NS:
                stutters_50 += 1
                if delta_ns >= STUTTER_100MS_NS:
                    stutters_100 += 1
                if delta_ns >= STALL_500MS_NS:
                    stalls_500 += 1
                if delta_ns > max_stall_ns:
                    max_stall_ns = delta_ns
                offset_ms = (ts - first_ts) / NANOS_PER_MS if first_ts is not None else 0.0
                stutter_events.append(
                    StutterEvent(
                        timestamp_ns=ts,
                        offset_ms=round(offset_ms, 2),
                        delta_ms=round(delta_ns / NANOS_PER_MS, 2),
                    )
                )

            if delta_ns > max_gap_ns:
                prev_interval_ms = None
                continue

            ms = delta_ns / NANOS_PER_MS
            prev = prev_interval_ms
            prev_interval_ms = ms
            if warmup_left > 0:
                warmup_left -= 1
                continue

            steady_ms.append(ms)
            if prev is not None:
                jitters_ms.append(abs(ms - prev))

    n = len(steady_ms)
    out: dict[str, Any] = {
        "frames": n,
        "total_presents": total_presents,
        "display_refresh_hz": round(1e9 / refresh_ns, 2) if refresh_ns and refresh_ns > 0 else None,
        "window_s": 0.0,
        "avg_fps": None,
        "avg_frame_ms": None,
        "low_1pct_fps": None,
        "p50_ms": None,
        "p95_ms": None,
        "p99_ms": None,
        "jitter_p95_ms": None,
        "stutters_50ms": stutters_50,
        "stutters_100ms": stutters_100,
        "stalls_500ms": stalls_500,
        "max_stall_ms": round(max_stall_ns / NANOS_PER_MS, 2),
        "ring_breaks": ring_breaks,
        "ready_to_shown_p50_ms": None,
        "ready_to_shown_p95_ms": None,
        "ready_to_shown_p99_ms": None,
        "stutter_events": [asdict(e) for e in stutter_events],
    }

    if n > 0:
        sum_ms = sum(steady_ms)
        sorted_ms = sorted(steady_ms)
        worst = max(1, n // 100)
        worst_sum = sum(sorted_ms[n - worst :])
        out["window_s"] = round(sum_ms / MS_PER_S, 3)
        out["avg_frame_ms"] = round(sum_ms / n, 3)
        out["avg_fps"] = round(MS_PER_S * n / sum_ms, 2)
        out["low_1pct_fps"] = round(MS_PER_S * worst / worst_sum, 2)
        out["p50_ms"] = round(percentile_nearest_rank(sorted_ms, 0.50), 3)
        out["p95_ms"] = round(percentile_nearest_rank(sorted_ms, 0.95), 3)
        out["p99_ms"] = round(percentile_nearest_rank(sorted_ms, 0.99), 3)

    if jitters_ms:
        sorted_j = sorted(jitters_ms)
        out["jitter_p95_ms"] = round(percentile_nearest_rank(sorted_j, 0.95), 3)

    if ready_to_shown_ms:
        valid_r2s = sorted(v for v in ready_to_shown_ms if 0.0 <= v < 5000.0)
        if valid_r2s:
            out["ready_to_shown_p50_ms"] = round(percentile_nearest_rank(valid_r2s, 0.50), 2)
            out["ready_to_shown_p95_ms"] = round(percentile_nearest_rank(valid_r2s, 0.95), 2)
            out["ready_to_shown_p99_ms"] = round(percentile_nearest_rank(valid_r2s, 0.99), 2)

    return out


def analyze_surfaceflinger_snapshots(
    snapshots: Sequence[str],
    *,
    warmup_frames: int = 0,
    max_gap_ns: int = DEFAULT_MAX_GAP_NS,
) -> dict[str, Any]:
    """Parse, merge, and analyze one or more SurfaceFlinger --latency snapshots."""
    refresh_ns, frame_runs, ring_breaks = merge_surfaceflinger_snapshots(snapshots)
    ts_runs = [[f.actual_present_ns for f in run] for run in frame_runs]
    ready_to_shown: list[float] = []
    for run in frame_runs:
        for f in run:
            if 0 < f.frame_ready_ns < INT64_MAX and f.actual_present_ns >= f.frame_ready_ns:
                ready_to_shown.append((f.actual_present_ns - f.frame_ready_ns) / NANOS_PER_MS)
    return analyze_timestamp_runs(
        ts_runs,
        warmup_frames=warmup_frames,
        max_gap_ns=max_gap_ns,
        refresh_ns=refresh_ns,
        ready_to_shown_ms=ready_to_shown,
        ring_breaks=ring_breaks,
    )


def format_summary_line(stats: dict[str, Any]) -> str:
    """Format a compact single-line pacing report for terminal output."""
    refresh = f"{stats['display_refresh_hz']:.1f}Hz" if stats.get("display_refresh_hz") else "na"
    avg_fps = f"{stats['avg_fps']:.1f}" if stats.get("avg_fps") is not None else "na"
    low1 = f"{stats['low_1pct_fps']:.1f}" if stats.get("low_1pct_fps") is not None else "na"
    p50 = f"{stats['p50_ms']:.2f}ms" if stats.get("p50_ms") is not None else "na"
    p95 = f"{stats['p95_ms']:.2f}ms" if stats.get("p95_ms") is not None else "na"
    p99 = f"{stats['p99_ms']:.2f}ms" if stats.get("p99_ms") is not None else "na"
    jit = f"{stats['jitter_p95_ms']:.2f}ms" if stats.get("jitter_p95_ms") is not None else "na"
    parts = [
        f"refresh={refresh}",
        f"frames={stats['frames']}",
        f"window={stats['window_s']:.1f}s",
        f"avgFps={avg_fps}",
        f"low1Fps={low1}",
        f"p50={p50}",
        f"p95={p95}",
        f"p99={p99}",
        f"jitterP95={jit}",
        f"stutters(50/100/500ms)={stats['stutters_50ms']}/{stats['stutters_100ms']}/{stats['stalls_500ms']}",
        f"maxStall={stats['max_stall_ms']:.1f}ms",
    ]
    if stats.get("ready_to_shown_p95_ms") is not None:
        parts.append(
            f"ready->shown(p50/p95)={stats['ready_to_shown_p50_ms']:.2f}/{stats['ready_to_shown_p95_ms']:.2f}ms"
        )
    if stats.get("ring_breaks", 0) > 0:
        parts.append(f"ringBreaks={stats['ring_breaks']}")
    return " ".join(parts)


def sample_adb_surfaceflinger(
    *,
    serial: str,
    layer: str,
    seconds: float,
    poll_interval: float = 0.5,
) -> list[str]:
    """Poll SurfaceFlinger --latency periodically with overlap to exceed the 128-frame ring."""
    subprocess.run(
        ["adb", "-s", serial, "shell", f"dumpsys SurfaceFlinger --latency-clear '{layer}'"],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        timeout=5,
        check=False,
    )
    snapshots: list[str] = []
    deadline = time.monotonic() + max(0.2, seconds)
    interval = max(0.1, min(poll_interval, seconds))
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            break
        time.sleep(min(interval, remaining))
        proc = subprocess.run(
            ["adb", "-s", serial, "shell", f"dumpsys SurfaceFlinger --latency '{layer}'"],
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        if proc.stdout.strip():
            snapshots.append(proc.stdout)
    return snapshots


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Unified SurfaceFlinger frame-time analyzer")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_sample = sub.add_parser("sample", help="Poll SurfaceFlinger over ADB with overlapping snapshots")
    p_sample.add_argument("--serial", required=True)
    p_sample.add_argument("--layer", required=True)
    p_sample.add_argument("--seconds", type=float, default=5.0)
    p_sample.add_argument("--poll-interval", type=float, default=0.5)
    p_sample.add_argument("--json", action="store_true", dest="as_json")

    p_parse = sub.add_parser("parse", help="Parse one SurfaceFlinger --latency snapshot from stdin")
    p_parse.add_argument("--json", action="store_true", dest="as_json")

    args = parser.parse_args(argv)
    if args.cmd == "sample":
        snaps = sample_adb_surfaceflinger(
            serial=args.serial,
            layer=args.layer,
            seconds=args.seconds,
            poll_interval=args.poll_interval,
        )
        stats = analyze_surfaceflinger_snapshots(snaps)
    else:
        raw = sys.stdin.read()
        stats = analyze_surfaceflinger_snapshots([raw])

    if stats["frames"] < 1 and stats["stalls_500ms"] == 0:
        print("No compositor frame timestamps collected (is the game actively presenting?)", file=sys.stderr)
        return 1

    if args.as_json:
        print(json.dumps(stats, indent=2))
    else:
        print(format_summary_line(stats))
        if stats["stutter_events"]:
            shown = stats["stutter_events"][:10]
            items = ", ".join(f"+{e['offset_ms']:.0f}ms:{e['delta_ms']:.1f}ms" for e in shown)
            extra = f" (+{len(stats['stutter_events']) - len(shown)} more)" if len(stats["stutter_events"]) > 10 else ""
            print(f"stutters: {items}{extra}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

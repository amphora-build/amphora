#!/usr/bin/env python3
"""Unit tests for tools/device/frame_pacing.py against shared golden vectors."""

from __future__ import annotations

import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import frame_pacing as fp  # noqa: E402

GOLDEN_PATH = Path(__file__).resolve().parent / "frame_pacing_golden.json"


def _make_sf_snapshot(refresh_ns: int, rows: list[tuple[int, int, int]]) -> str:
    lines = [str(refresh_ns)]
    for d, a, r in rows:
        lines.append(f"{d}\t{a}\t{r}")
    return "\n".join(lines) + "\n"


class FramePacingTest(unittest.TestCase):
    def test_shared_golden_vectors(self) -> None:
        fixture = json.loads(GOLDEN_PATH.read_text(encoding="utf-8"))
        max_gap = fixture["maxGapNs"]
        for case in fixture["cases"]:
            with self.subTest(case=case["name"]):
                got = fp.analyze_timestamp_runs(case["runs"], warmup_frames=0, max_gap_ns=max_gap)
                exp = case["expected"]
                self.assertEqual(got["frames"], exp["frames"])
                self.assertAlmostEqual(got["avg_fps"], exp["avgFps"], delta=0.02)
                self.assertAlmostEqual(got["low_1pct_fps"], exp["low1Fps"], delta=0.02)
                self.assertAlmostEqual(got["p50_ms"], exp["p50Ms"], delta=0.01)
                self.assertAlmostEqual(got["p95_ms"], exp["p95Ms"], delta=0.01)
                self.assertAlmostEqual(got["p99_ms"], exp["p99Ms"], delta=0.01)
                self.assertAlmostEqual(got["jitter_p95_ms"], exp["jitterP95Ms"], delta=0.01)
                self.assertEqual(got["stutters_50ms"], exp["stutters50ms"])
                self.assertEqual(got["stutters_100ms"], exp["stutters100ms"])
                self.assertEqual(got["stalls_500ms"], exp["stalls500ms"])
                self.assertAlmostEqual(got["max_stall_ms"], exp["maxStallMs"], delta=0.01)

    def test_overlapping_snapshots_exceed_128_frames(self) -> None:
        # Simulate 200 frames at 120 FPS (8.333ms) captured in two overlapping 120-frame snapshots.
        step = 8_333_333
        base = 1_000_000_000
        all_rows = [(base + i * step - 2_000_000, base + i * step, base + i * step - 1_500_000) for i in range(200)]
        snap1 = _make_sf_snapshot(step, all_rows[:120])
        snap2 = _make_sf_snapshot(step, all_rows[80:])
        stats = fp.analyze_surfaceflinger_snapshots([snap1, snap2])
        self.assertEqual(stats["frames"], 199)
        self.assertEqual(stats["ring_breaks"], 0)
        self.assertAlmostEqual(stats["avg_fps"], 120.0, delta=0.2)
        self.assertAlmostEqual(stats["ready_to_shown_p50_ms"], 1.5, delta=0.02)
        self.assertAlmostEqual(stats["ready_to_shown_p95_ms"], 1.5, delta=0.02)

    def test_non_overlapping_snapshots_record_ring_break_not_fake_stall(self) -> None:
        step = 16_000_000
        snap1 = _make_sf_snapshot(step, [(0, 1_000_000_000 + i * step, 1_000_000_000 + i * step - 1_000_000) for i in range(5)])
        # Gap of 2 seconds with zero overlap -> ring buffer overflow, not a game stall.
        snap2 = _make_sf_snapshot(step, [(0, 3_000_000_000 + i * step, 3_000_000_000 + i * step - 1_000_000) for i in range(5)])
        stats = fp.analyze_surfaceflinger_snapshots([snap1, snap2])
        self.assertEqual(stats["frames"], 8)
        self.assertEqual(stats["ring_breaks"], 1)
        self.assertEqual(stats["stalls_500ms"], 0)
        self.assertAlmostEqual(stats["avg_fps"], 62.5, delta=0.02)

    def test_filters_int64_max_pending_frames_and_extracts_stutter_events(self) -> None:
        rows = [
            (0, 1_000_000_000, 998_000_000),
            (0, 1_016_000_000, 1_014_000_000),
            (0, 1_816_000_000, 1_810_000_000),  # 800 ms stall
            (0, 1_832_000_000, 1_830_000_000),
            (0, fp.INT64_MAX, fp.INT64_MAX),
        ]
        stats = fp.analyze_surfaceflinger_snapshots([_make_sf_snapshot(16_666_667, rows)])
        self.assertEqual(stats["frames"], 2)
        self.assertEqual(stats["stalls_500ms"], 1)
        self.assertEqual(len(stats["stutter_events"]), 1)
        self.assertAlmostEqual(stats["stutter_events"][0]["delta_ms"], 800.0, delta=0.01)
        self.assertAlmostEqual(stats["stutter_events"][0]["offset_ms"], 816.0, delta=0.01)
        line = fp.format_summary_line(stats)
        self.assertIn("stutters(50/100/500ms)=1/1/1", line)
        self.assertIn("maxStall=800.0ms", line)
        self.assertIn("ready->shown(p50/p95)=", line)


if __name__ == "__main__":
    unittest.main()

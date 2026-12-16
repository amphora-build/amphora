#!/usr/bin/env python3
"""Deterministic visual sanity gate for Firebase Test Lab (FTL) game screenshots.

Catches "false green" GPU/driver regressions where logs report `presents > 0`
or `world=true` while the rendered pixels are actually broken:
  - Solid / blank / clear-color screens (e.g. PowerVR flat white/gray/blue)
  - Frozen / stuck 2D loading splashes with ticking corner FPS HUDs (e.g. Xclipse)
  - Blank single-shot game frames (e.g. OpenRA 0-frame timeout)

Zero third-party Python dependencies: uses Pillow if installed, else `ffmpeg` if
available on PATH, else a built-in pure-Python stdlib PNG decoder.

Usage:
  tools/device/check-ftl-screenshots.py build/ftl/m337-nonqc-heaven
  tools/device/check-ftl-screenshots.py --json --strict build/ftl/m337-nonqc-heaven
"""

from __future__ import annotations

import argparse
import glob
import json
import math
import os
import shutil
import struct
import subprocess
import sys
import zlib
from collections import Counter
from dataclasses import asdict, dataclass
from typing import Sequence

GRID_W = 160
GRID_H = 90

# Center viewport ROI excluding DXVK HUD (top-left), Amphora overlay (top-right /
# edges), and Android nav/status bars.
ROI_X0 = int(GRID_W * 0.18)
ROI_X1 = int(GRID_W * 0.82)
ROI_Y0 = int(GRID_H * 0.18)
ROI_Y1 = int(GRID_H * 0.82)

# Single-shot non-Heaven game captures produced by CloudMatrix / MultiGame / Unity.
SINGLE_SHOT_GAME_NAMES = {
    "01_cavestory.png",
    "02_openra.png",
    "01_yarg.png",
    "02_osu_mono.png",
    "05_vktest_window.png",
}


@dataclass
class FrameMetrics:
    file: str
    rgb_std: float
    top_bin: float
    entropy: float
    edge: float
    dark_ratio: float
    solid_or_blank: bool
    rich_3d: bool


@dataclass
class SequenceCheck:
    axis: str
    suite: str
    status: str  # PASS | WARN | FAIL
    reasons: list[str]
    shots: list[FrameMetrics]
    max_steady_mad: float | None = None
    max_steady_changed: float | None = None
    final_pair_mad: float | None = None
    final_pair_changed: float | None = None


def decode_png_pure_rgb(path: str) -> tuple[int, int, bytes]:
    """Pure-Python stdlib PNG decoder (8-bit grayscale/RGB/RGBA, non-interlaced)."""
    with open(path, "rb") as f:
        data = f.read()
    if len(data) < 33 or data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(f"Not a valid PNG file: {path}")

    pos = 8
    w = h = bit_depth = color_type = interlace = 0
    idat = bytearray()
    while pos + 8 <= len(data):
        length, ctype = struct.unpack(">I4s", data[pos : pos + 8])
        chunk = data[pos + 8 : pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            w, h, bit_depth, color_type, _comp, _flt, interlace = struct.unpack(
                ">IIBBBBB", chunk
            )
            if bit_depth != 8 or color_type not in (0, 2, 6) or interlace != 0:
                raise ValueError(
                    f"Unsupported PNG format in {path}: "
                    f"bit_depth={bit_depth}, color_type={color_type}, interlace={interlace}"
                )
        elif ctype == b"IDAT":
            idat.extend(chunk)
        elif ctype == b"IEND":
            break

    if w <= 0 or h <= 0 or not idat:
        raise ValueError(f"Incomplete PNG data: {path}")

    bpp = {0: 1, 2: 3, 6: 4}[color_type]
    stride = w * bpp
    raw = zlib.decompress(bytes(idat))
    expected = h * (stride + 1)
    if len(raw) < expected:
        raise ValueError(f"Truncated PNG IDAT in {path}: {len(raw)} < {expected}")

    out = bytearray(h * w * 3)
    prev = bytes(stride)
    idx = 0
    for y in range(h):
        flt = raw[idx]
        idx += 1
        row = bytearray(raw[idx : idx + stride])
        idx += stride
        if flt == 0:
            pass
        elif flt == 1:
            for i in range(bpp, stride):
                row[i] = (row[i] + row[i - bpp]) & 0xFF
        elif flt == 2:
            for i in range(stride):
                row[i] = (row[i] + prev[i]) & 0xFF
        elif flt == 3:
            for i in range(bpp):
                row[i] = (row[i] + (prev[i] >> 1)) & 0xFF
            for i in range(bpp, stride):
                row[i] = (row[i] + ((row[i - bpp] + prev[i]) >> 1)) & 0xFF
        elif flt == 4:
            for i in range(bpp):
                row[i] = (row[i] + prev[i]) & 0xFF
            for i in range(bpp, stride):
                a = row[i - bpp]
                b = prev[i]
                c = prev[i - bpp]
                p = a + b - c
                pa = abs(p - a)
                pb = abs(p - b)
                pc = abs(p - c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                row[i] = (row[i] + pr) & 0xFF
        else:
            raise ValueError(f"Unknown PNG filter {flt} in {path}")

        dst_off = y * w * 3
        if bpp == 3:
            out[dst_off : dst_off + w * 3] = row
        elif bpp == 4:
            out[dst_off : dst_off + w * 3 : 3] = row[0::4]
            out[dst_off + 1 : dst_off + w * 3 : 3] = row[1::4]
            out[dst_off + 2 : dst_off + w * 3 : 3] = row[2::4]
        else:  # grayscale
            out[dst_off : dst_off + w * 3 : 3] = row
            out[dst_off + 1 : dst_off + w * 3 : 3] = row
            out[dst_off + 2 : dst_off + w * 3 : 3] = row
        prev = row

    return w, h, bytes(out)


def box_downscale_rgb(w: int, h: int, rgb: bytes, dst_w: int = GRID_W, dst_h: int = GRID_H) -> bytes:
    """Downscale an RGB24 buffer to dst_w x dst_h using box/area sampling."""
    out = bytearray(dst_w * dst_h * 3)
    for dy in range(dst_h):
        sy0 = (dy * h) // dst_h
        sy1 = max(sy0 + 1, ((dy + 1) * h) // dst_h)
        for dx in range(dst_w):
            sx0 = (dx * w) // dst_w
            sx1 = max(sx0 + 1, ((dx + 1) * w) // dst_w)
            r_sum = g_sum = b_sum = cnt = 0
            # Sample up to a 4x4 grid inside large cells for speed while preserving area mean.
            step_y = max(1, (sy1 - sy0) // 4)
            step_x = max(1, (sx1 - sx0) // 4)
            for sy in range(sy0, sy1, step_y):
                row_base = sy * w * 3
                for sx in range(sx0, sx1, step_x):
                    off = row_base + sx * 3
                    r_sum += rgb[off]
                    g_sum += rgb[off + 1]
                    b_sum += rgb[off + 2]
                    cnt += 1
            di = (dy * dst_w + dx) * 3
            out[di] = r_sum // cnt
            out[di + 1] = g_sum // cnt
            out[di + 2] = b_sum // cnt
    return bytes(out)


def load_grid_rgb(path: str, decoder: str = "auto") -> bytes:
    """Decode image to a GRID_W x GRID_H RGB24 byte buffer."""
    if decoder in ("auto", "pil"):
        try:
            from PIL import Image  # type: ignore

            with Image.open(path) as im:
                im = im.convert("RGB").resize((GRID_W, GRID_H), Image.Resampling.BOX)
                return im.tobytes()
        except ImportError:
            if decoder == "pil":
                raise

    if decoder in ("auto", "ffmpeg") and shutil.which("ffmpeg"):
        cmd = [
            "ffmpeg",
            "-v",
            "error",
            "-i",
            path,
            "-vf",
            f"scale={GRID_W}:{GRID_H}:flags=area",
            "-f",
            "rawvideo",
            "-pix_fmt",
            "rgb24",
            "-",
        ]
        raw = subprocess.check_output(cmd)
        if len(raw) == GRID_W * GRID_H * 3:
            return raw
        if decoder == "ffmpeg":
            raise RuntimeError(f"Unexpected ffmpeg output size {len(raw)} for {path}")

    w, h, rgb = decode_png_pure_rgb(path)
    return box_downscale_rgb(w, h, rgb, GRID_W, GRID_H)


def compute_roi_metrics(path: str, raw: bytes) -> tuple[FrameMetrics, list[tuple[int, int, int]]]:
    """Compute center-ROI image statistics on a GRID_W x GRID_H RGB24 buffer."""
    pixels: list[tuple[int, int, int]] = []
    bins: Counter[tuple[int, int, int]] = Counter()
    dark = 0
    edge_sum = 0.0
    edge_n = 0

    for y in range(ROI_Y0, ROI_Y1):
        row_off = y * GRID_W * 3
        for x in range(ROI_X0, ROI_X1):
            i = row_off + x * 3
            r, g, b = raw[i], raw[i + 1], raw[i + 2]
            pixels.append((r, g, b))
            if max(r, g, b) < 24:
                dark += 1
            bins[(r >> 4, g >> 4, b >> 4)] += 1
            if x + 1 < ROI_X1 and y + 1 < ROI_Y1:
                ir = i + 3
                ib = i + GRID_W * 3
                dx = abs(r - raw[ir]) + abs(g - raw[ir + 1]) + abs(b - raw[ir + 2])
                dy = abs(r - raw[ib]) + abs(g - raw[ib + 1]) + abs(b - raw[ib + 2])
                edge_sum += (dx + dy) / 6.0
                edge_n += 1

    n = len(pixels)
    stds: list[float] = []
    for c in range(3):
        mean_c = sum(p[c] for p in pixels) / n
        stds.append(math.sqrt(sum((p[c] - mean_c) ** 2 for p in pixels) / n))
    rgb_std = max(stds)
    top_bin = bins.most_common(1)[0][1] / n
    entropy = -sum((cnt / n) * math.log2(cnt / n) for cnt in bins.values())
    edge = edge_sum / max(edge_n, 1)
    dark_ratio = dark / n

    solid_or_blank = (top_bin >= 0.90) or (entropy < 1.0 and edge < 2.0)
    rich_3d = (
        not solid_or_blank
        and top_bin < 0.70
        and entropy >= 2.5
        and edge >= 2.0
        and rgb_std >= 15.0
    )
    return (
        FrameMetrics(
            file=os.path.basename(path),
            rgb_std=round(rgb_std, 2),
            top_bin=round(top_bin, 3),
            entropy=round(entropy, 2),
            edge=round(edge, 2),
            dark_ratio=round(dark_ratio, 3),
            solid_or_blank=solid_or_blank,
            rich_3d=rich_3d,
        ),
        pixels,
    )


def frame_motion(
    p1: Sequence[tuple[int, int, int]], p2: Sequence[tuple[int, int, int]]
) -> tuple[float, float]:
    """Return (mean_abs_diff, fraction_pixels_changed_gt_12) across center ROI."""
    n = len(p1)
    if n == 0 or n != len(p2):
        return 0.0, 0.0
    diff_sum = 0.0
    changed = 0
    for a, b in zip(p1, p2):
        d = (abs(a[0] - b[0]) + abs(a[1] - b[1]) + abs(a[2] - b[2])) / 3.0
        diff_sum += d
        if d > 12.0:
            changed += 1
    return diff_sum / n, changed / n


def evaluate_heaven_sequence(
    axis: str, shot_paths: Sequence[str], decoder: str = "auto"
) -> SequenceCheck:
    """Evaluate a multi-shot Unigine Heaven capture sequence for one FTL axis."""
    ordered = sorted(shot_paths, key=lambda p: os.path.basename(p))
    evaluated = [compute_roi_metrics(p, load_grid_rgb(p, decoder)) for p in ordered]
    metrics = [m for m, _ in evaluated]
    pixels = [px for _, px in evaluated]

    # Prefer steady-state (>=30s) shots for motion/3D gates; 15s is often still loading.
    steady_idx = [
        i for i, m in enumerate(metrics) if not m.file.startswith("10_heaven_15s")
    ]
    if not steady_idx:
        steady_idx = list(range(len(metrics)))

    steady_metrics = [metrics[i] for i in steady_idx]
    steady_pixels = [pixels[i] for i in steady_idx]

    reasons: list[str] = []
    warnings: list[str] = []

    rich_steady = [m for m in steady_metrics if m.rich_3d]
    solid_steady = [m for m in steady_metrics if m.solid_or_blank]

    if len(solid_steady) == len(steady_metrics):
        reasons.append(
            f"ALL_SOLID_OR_BLANK: all {len(steady_metrics)} steady shot(s) are flat/blank "
            f"(max top_bin={max(m.top_bin for m in steady_metrics):.2f}, "
            f"max edge={max(m.edge for m in steady_metrics):.1f})"
        )
    elif len(rich_steady) == 0:
        reasons.append(
            f"NO_RICH_3D_FRAMES: 0/{len(steady_metrics)} steady shots look like 3D geometry "
            f"(max entropy={max(m.entropy for m in steady_metrics):.2f}, "
            f"max edge={max(m.edge for m in steady_metrics):.1f})"
        )

    max_mad: float | None = None
    max_chg: float | None = None
    final_mad: float | None = None
    final_chg: float | None = None

    if len(steady_pixels) >= 2:
        pair_mads: list[float] = []
        pair_chgs: list[float] = []
        for i in range(len(steady_pixels)):
            for j in range(i + 1, len(steady_pixels)):
                mad, chg = frame_motion(steady_pixels[i], steady_pixels[j])
                pair_mads.append(mad)
                pair_chgs.append(chg)
        max_mad = round(max(pair_mads), 2)
        max_chg = round(max(pair_chgs), 3)

        f_mad, f_chg = frame_motion(steady_pixels[-2], steady_pixels[-1])
        final_mad = round(f_mad, 2)
        final_chg = round(f_chg, 3)

        if max_mad < 5.0 or max_chg < 0.08:
            reasons.append(
                f"FROZEN_SCENE: steady shots barely changed "
                f"(max MAD={max_mad:.1f}, changed={max_chg*100:.1f}%)"
            )
        elif (
            final_mad < 3.0
            and final_chg < 0.05
            and steady_metrics[-1].dark_ratio < 0.85
            and steady_metrics[-2].dark_ratio < 0.85
        ):
            reasons.append(
                f"FROZEN_LATE_SPLASH: final shots ({steady_metrics[-2].file} -> "
                f"{steady_metrics[-1].file}) froze on a non-dark frame "
                f"(MAD={final_mad:.1f}, changed={final_chg*100:.1f}%)"
            )

    if not reasons and len(solid_steady) > 0:
        dark_solid = [m for m in solid_steady if m.dark_ratio >= 0.85]
        if len(dark_solid) == len(solid_steady):
            warnings.append(
                f"LATE_DARK_FRAME: {len(dark_solid)}/{len(steady_metrics)} steady shot(s) "
                f"were dark/blank ({', '.join(m.file for m in dark_solid)})"
            )
        else:
            warnings.append(
                f"PARTIAL_SOLID_FRAME: {len(solid_steady)}/{len(steady_metrics)} steady "
                f"shot(s) were flat/blank ({', '.join(m.file for m in solid_steady)})"
            )

    status = "FAIL" if reasons else ("WARN" if warnings else "PASS")
    return SequenceCheck(
        axis=axis,
        suite="heaven-dx11",
        status=status,
        reasons=reasons or warnings,
        shots=metrics,
        max_steady_mad=max_mad,
        max_steady_changed=max_chg,
        final_pair_mad=final_mad,
        final_pair_changed=final_chg,
    )


def evaluate_single_game_shot(
    axis: str, shot_path: str, decoder: str = "auto"
) -> SequenceCheck:
    """Evaluate a single-frame game capture (Cave Story, OpenRA, YARG, osu!, vktest)."""
    metric, _ = compute_roi_metrics(shot_path, load_grid_rgb(shot_path, decoder))
    reasons: list[str] = []
    # Single-shot 2D games (Cave Story, OpenRA) naturally have dark margins; fail only
    # when the center viewport is genuinely flat/blank.
    if metric.top_bin >= 0.92 and metric.entropy < 0.80 and metric.edge < 1.5:
        reasons.append(
            f"SOLID_OR_BLANK_GAME: {metric.file} looks blank/solid "
            f"(top_bin={metric.top_bin:.2f}, entropy={metric.entropy:.2f}, edge={metric.edge:.1f})"
        )
    return SequenceCheck(
        axis=axis,
        suite=os.path.splitext(metric.file)[0],
        status="FAIL" if reasons else "PASS",
        reasons=reasons,
        shots=[metric],
    )


def discover_axis_groups(root: str) -> dict[str, list[str]]:
    """Group PNG files under `root` by FTL device axis directory."""
    pngs = sorted(glob.glob(os.path.join(root, "**", "*.png"), recursive=True))
    groups: dict[str, list[str]] = {}
    root_abs = os.path.abspath(root)
    for p in pngs:
        rel = os.path.relpath(os.path.abspath(p), root_abs)
        parts = rel.split(os.sep)
        # Layout: <run>/<axis>/artifacts/.../ftl-out/<file.png>
        # If invoked directly on <axis> or <ftl-out>, use root basename.
        if "artifacts" in parts:
            idx = parts.index("artifacts")
            axis = parts[idx - 1] if idx > 0 else os.path.basename(root_abs)
        elif len(parts) >= 2:
            axis = parts[0]
        else:
            axis = os.path.basename(root_abs)
        groups.setdefault(axis, []).append(p)
    return groups


def check_directory(
    root: str, decoder: str = "auto", include_single: bool = True
) -> list[SequenceCheck]:
    """Run deterministic screenshot checks across all discovered FTL axes."""
    results: list[SequenceCheck] = []
    for axis, pngs in sorted(discover_axis_groups(root).items()):
        heaven = [p for p in pngs if "heaven" in os.path.basename(p).lower()]
        if heaven:
            results.append(evaluate_heaven_sequence(axis, heaven, decoder=decoder))
        if include_single:
            for p in pngs:
                if os.path.basename(p) in SINGLE_SHOT_GAME_NAMES:
                    results.append(evaluate_single_game_shot(axis, p, decoder=decoder))
    return results


def format_report(results: Sequence[SequenceCheck]) -> str:
    lines: list[str] = []
    passes = sum(1 for r in results if r.status == "PASS")
    warns = sum(1 for r in results if r.status == "WARN")
    fails = sum(1 for r in results if r.status == "FAIL")
    lines.append(
        f"=== FTL Screenshot Visual Gate ({len(results)} check(s): "
        f"{passes} PASS, {warns} WARN, {fails} FAIL) ==="
    )
    for r in results:
        extra = ""
        if r.max_steady_mad is not None:
            extra = (
                f" | steadyMAD={r.max_steady_mad:.1f} chg={r.max_steady_changed*100:.0f}%"
                f" finalMAD={r.final_pair_mad:.1f}"
            )
        reason_str = f" -> {'; '.join(r.reasons)}" if r.reasons else ""
        lines.append(f"  [{r.status:4s}] {r.axis:<26s} {r.suite:<16s} ({len(r.shots)} shot(s)){extra}{reason_str}")
    return "\n".join(lines)


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Deterministic visual sanity gate for FTL game screenshots."
    )
    parser.add_argument(
        "paths",
        nargs="+",
        help="FTL run directory, device axis directory, or explicit Heaven PNG files.",
    )
    parser.add_argument(
        "--decoder",
        choices=("auto", "pil", "ffmpeg", "pure"),
        default="auto",
        help="Image decode backend (default: auto).",
    )
    parser.add_argument(
        "--heaven-only",
        action="store_true",
        help="Only evaluate multi-shot Heaven sequences (skip single-shot game captures).",
    )
    parser.add_argument(
        "--strict",
        action="store_true",
        help="Treat WARN outcomes (e.g. late dark frame on a slow GPU) as failure.",
    )
    parser.add_argument(
        "--json",
        action="store_true",
        help="Print machine-readable JSON output.",
    )
    args = parser.parse_args(argv)

    results: list[SequenceCheck] = []
    explicit_files = [p for p in args.paths if os.path.isfile(p)]
    dirs = [p for p in args.paths if os.path.isdir(p)]
    missing = [p for p in args.paths if not os.path.exists(p)]
    if missing:
        print(f"ERROR: path(s) not found: {', '.join(missing)}", file=sys.stderr)
        return 2

    for d in dirs:
        results.extend(
            check_directory(d, decoder=args.decoder, include_single=not args.heaven_only)
        )
    if explicit_files:
        heaven = [p for p in explicit_files if "heaven" in os.path.basename(p).lower()]
        others = [p for p in explicit_files if p not in heaven]
        if heaven:
            results.append(evaluate_heaven_sequence("files", heaven, decoder=args.decoder))
        for p in others:
            results.append(evaluate_single_game_shot("files", p, decoder=args.decoder))

    if args.json:
        print(json.dumps([asdict(r) for r in results], indent=2))
    else:
        print(format_report(results))

    if not results:
        return 0
    if any(r.status == "FAIL" for r in results):
        return 1
    if args.strict and any(r.status == "WARN" for r in results):
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

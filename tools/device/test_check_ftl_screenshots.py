#!/usr/bin/env python3
"""Unit tests for tools/device/check-ftl-screenshots.py."""

from __future__ import annotations

import importlib.util
import os
import struct
import tempfile
import unittest
import zlib

SCRIPT_PATH = os.path.join(os.path.dirname(__file__), "check-ftl-screenshots.py")
SPEC = importlib.util.spec_from_file_location("check_ftl_screenshots", SCRIPT_PATH)
assert SPEC and SPEC.loader
MOD = importlib.util.module_from_spec(SPEC)
import sys

sys.modules["check_ftl_screenshots"] = MOD
SPEC.loader.exec_module(MOD)


def _png_chunk(ctype: bytes, data: bytes) -> bytes:
    crc = zlib.crc32(ctype + data) & 0xFFFFFFFF
    return struct.pack(">I4s", len(data), ctype) + data + struct.pack(">I", crc)


def write_png(
    path: str,
    w: int,
    h: int,
    rgb_fn,
    *,
    color_type: int = 2,
    filter_type: int = 0,
) -> None:
    """Write a valid 8-bit PNG using only stdlib, supporting filter types 0..4."""
    bpp = {0: 1, 2: 3, 6: 4}[color_type]
    stride = w * bpp
    raw_rows: list[bytes] = []
    for y in range(h):
        row = bytearray(stride)
        for x in range(w):
            r, g, b = rgb_fn(x, y)
            off = x * bpp
            if bpp == 1:
                row[off] = r
            elif bpp == 3:
                row[off : off + 3] = bytes((r, g, b))
            else:
                row[off : off + 4] = bytes((r, g, b, 255))
        raw_rows.append(bytes(row))

    encoded = bytearray()
    prev = bytes(stride)
    for row in raw_rows:
        encoded.append(filter_type)
        if filter_type == 0:
            encoded.extend(row)
        elif filter_type == 1:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                encoded.append((row[i] - a) & 0xFF)
        elif filter_type == 2:
            for i in range(stride):
                encoded.append((row[i] - prev[i]) & 0xFF)
        elif filter_type == 3:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                b = prev[i]
                encoded.append((row[i] - ((a + b) >> 1)) & 0xFF)
        elif filter_type == 4:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                encoded.append((row[i] - pr) & 0xFF)
        else:
            raise ValueError(filter_type)
        prev = row

    ihdr = struct.pack(">IIBBBBB", w, h, 8, color_type, 0, 0, 0)
    png = (
        b"\x89PNG\r\n\x1a\n"
        + _png_chunk(b"IHDR", ihdr)
        + _png_chunk(b"IDAT", zlib.compress(bytes(encoded)))
        + _png_chunk(b"IEND", b"")
    )
    with open(path, "wb") as f:
        f.write(png)


def rich_scene_fn(phase: int):
    """Generate a textured, multi-hue synthetic 3D-like scene that moves with `phase`."""
    def pixel(x: int, y: int) -> tuple[int, int, int]:
        r = ((x * 7 + y * 3 + phase * 67) ^ (y * 11)) & 0xFF
        g = ((x * 5 - y * 9 + phase * 113) ^ (x * 13)) & 0xFF
        b = ((x * 11 + y * 5 + phase * 179) ^ ((x + y) * 7)) & 0xFF
        return r, g, b
    return pixel


class CheckFtlScreenshotsTest(unittest.TestCase):
    def test_pure_png_decoder_all_filters_and_color_types(self) -> None:
        w, h = 24, 16
        fn = rich_scene_fn(2)
        with tempfile.TemporaryDirectory() as tmp:
            for ct in (0, 2, 6):
                for flt in range(5):
                    p = os.path.join(tmp, f"ct{ct}_f{flt}.png")
                    write_png(p, w, h, fn, color_type=ct, filter_type=flt)
                    dw, dh, rgb = MOD.decode_png_pure_rgb(p)
                    self.assertEqual((dw, dh), (w, h))
                    for y in range(h):
                        for x in range(w):
                            r, g, b = fn(x, y)
                            off = (y * w + x) * 3
                            if ct == 0:
                                self.assertEqual(rgb[off : off + 3], bytes((r, r, r)))
                            else:
                                self.assertEqual(rgb[off : off + 3], bytes((r, g, b)))

    def test_catches_solid_color_blank_sequence_like_powervr_cubs(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            colors = [(245, 245, 245), (40, 42, 46), (70, 120, 190)]
            paths = []
            for idx, (name, rgb) in enumerate(
                zip(["11_heaven_30s.png", "12_heaven_45s.png", "13_heaven_85s.png"], colors)
            ):
                p = os.path.join(tmp, name)
                # Include a tiny bright corner HUD so only center ROI stays solid.
                write_png(
                    p,
                    80,
                    45,
                    lambda x, y, c=rgb, k=idx: (255, 255, 0) if (x < 8 and y < 5 and (x + k) % 2 == 0) else c,
                    filter_type=1,
                )
                paths.append(p)
            res = MOD.evaluate_heaven_sequence("cubs-37", paths, decoder="pure")
            self.assertEqual(res.status, "FAIL")
            self.assertTrue(any("ALL_SOLID_OR_BLANK" in r for r in res.reasons), res.reasons)

    def test_catches_frozen_2d_loading_splash_with_ticking_fps_hud_like_e1s(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = rich_scene_fn(0)
            paths = []
            for idx, name in enumerate(
                ["10_heaven_15s.png", "11_heaven_30s.png", "12_heaven_45s.png", "13_heaven_85s.png"]
            ):
                p = os.path.join(tmp, name)
                # Static rich splash in the center, changing FPS HUD in top-right corner!
                write_png(
                    p,
                    80,
                    45,
                    lambda x, y, k=idx: (255, k * 60, 0) if (x >= 70 and y < 6) else base(x, y),
                    filter_type=4,
                )
                paths.append(p)
            res = MOD.evaluate_heaven_sequence("e1s-36", paths, decoder="pure")
            self.assertEqual(res.status, "FAIL")
            self.assertTrue(any("FROZEN_SCENE" in r for r in res.reasons), res.reasons)

    def test_catches_frozen_late_splash_after_loading_bar_transition(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            s0 = rich_scene_fn(0)
            s1 = rich_scene_fn(1)
            paths = []
            for name, fn in [
                ("11_heaven_30s.png", s0),
                ("12_heaven_45s.png", s1),
                ("13_heaven_85s.png", s1),  # frozen on late splash
            ]:
                p = os.path.join(tmp, name)
                write_png(p, 80, 45, fn)
                paths.append(p)
            res = MOD.evaluate_heaven_sequence("e1s-m336", paths, decoder="pure")
            self.assertEqual(res.status, "FAIL")
            self.assertTrue(any("FROZEN_LATE_SPLASH" in r for r in res.reasons), res.reasons)

    def test_passes_genuine_moving_3d_sequence(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            paths = []
            for idx, name in enumerate(
                ["10_heaven_15s.png", "11_heaven_30s.png", "12_heaven_45s.png", "13_heaven_85s.png"]
            ):
                p = os.path.join(tmp, name)
                write_png(p, 80, 45, rich_scene_fn(idx), filter_type=2)
                paths.append(p)
            res = MOD.evaluate_heaven_sequence("tokay-36", paths, decoder="pure")
            self.assertEqual(res.status, "PASS", res.reasons)
            self.assertGreater(res.max_steady_mad or 0.0, 40.0)

    def test_single_shot_game_distinguishes_blank_from_rendered(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            blank = os.path.join(tmp, "02_openra.png")
            write_png(blank, 80, 45, lambda x, y: (12, 12, 12))
            res_bad = MOD.evaluate_single_game_shot("tokay-m330", blank, decoder="pure")
            self.assertEqual(res_bad.status, "FAIL")

            good = os.path.join(tmp, "01_cavestory.png")
            write_png(
                good,
                80,
                45,
                lambda x, y: (200, 120, 40) if (25 <= x <= 55 and 15 <= y <= 30 and (x + y) % 2 == 0) else (0, 0, 0),
            )
            res_good = MOD.evaluate_single_game_shot("tokay-m335", good, decoder="pure")
            self.assertEqual(res_good.status, "PASS", res_good.reasons)


if __name__ == "__main__":
    unittest.main()

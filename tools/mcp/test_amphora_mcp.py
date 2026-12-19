#!/usr/bin/env python3
"""Unit and stdio protocol tests for tools/mcp/amphora_mcp.py."""

from __future__ import annotations

import json
import struct
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import amphora_mcp as mcp  # noqa: E402


def _build_synthetic_pe(*, is_64: bool, imports: list[str]) -> bytes:
    """Build a minimal valid PE32/PE32+ image with an import table for CI-safe unit tests."""
    pe_off = 0x80
    opt_size = 0xF0 if is_64 else 0xE0
    sec_off = pe_off + 24 + opt_size
    idata_raw = 0x200
    idata_rva = 0x2000

    # Build .idata: (len(imports) + 1) 20-byte descriptors followed by NUL-terminated DLL names.
    name_offset = (len(imports) + 1) * 20
    descs = bytearray()
    names = bytearray()
    for dll in imports:
        name_rva = idata_rva + name_offset + len(names)
        descs += struct.pack("<IIIII", 0, 0, 0, name_rva, 0)
        names += dll.encode("ascii") + b"\x00"
    descs += b"\x00" * 20
    idata = bytes(descs + names)

    buf = bytearray(idata_raw + len(idata))
    buf[0:2] = b"MZ"
    struct.pack_into("<I", buf, 0x3C, pe_off)
    buf[pe_off : pe_off + 4] = b"PE\x00\x00"
    machine = 0x8664 if is_64 else 0x014C
    struct.pack_into("<HHIIIHH", buf, pe_off + 4, machine, 1, 0, 0, 0, opt_size, 0x0002)

    opt_off = pe_off + 24
    struct.pack_into("<H", buf, opt_off, 0x20B if is_64 else 0x10B)
    struct.pack_into("<H", buf, opt_off + 68, 3)  # IMAGE_SUBSYSTEM_WINDOWS_CUI
    if is_64:
        struct.pack_into("<I", buf, opt_off + 108, 16)
        struct.pack_into("<II", buf, opt_off + 120, idata_rva, len(idata))
    else:
        struct.pack_into("<I", buf, opt_off + 92, 16)
        struct.pack_into("<II", buf, opt_off + 104, idata_rva, len(idata))

    buf[sec_off : sec_off + 8] = b".idata\x00\x00"
    struct.pack_into("<IIII", buf, sec_off + 8, len(idata), idata_rva, len(idata), idata_raw)
    buf[idata_raw : idata_raw + len(idata)] = idata
    return bytes(buf)


SAMPLE_TELEMETRY = """=== TELEMETRY: sample_vulkan_test ===
WINE_VULKAN_LAYER=wine-vulkan#1001
--- SURFACEFLINGER HWC & FORMAT ---
 wine-vulkan#1001
           8 |            0 |            0 |     DEVICE |     ROT_90 |   97    0 1807 3040 |    0.0    0.0 1280.0  720.0 | 120.00
      forceClientComposition=false clearClientTarget=true
layer: 1 name: AHardwareBuffer pid [42] z: 0 composition: 2/2 format: RGBA_8888_UBWC
|   0 |           SDE | Rot-inl-1 |  133 | 1280 x  720 |           RGBA_8888_UBWC |
+ name:AHardwareBuffer pid [42], id:1, size:3624.00KiB, w/h:1280x720, compressed: true
--- SURFACEFLINGER LATENCY ---
LATENCY_LAYER: wine-vulkan#1001
8333333
1000000000	1000000000	1000000000
1008333333	1008333333	1008333333
1016666666	1016666666	1016666666
1025000000	1025000000	1025000000
1033333333	1033333333	1033333333
--- ADRENO 830 KGSL GPU (read-only su) ---
kgsl/gpuclk=832000000
kgsl/max_gpuclk=1100000000
kgsl/gpu_busy_percentage=56 %
kgsl/temp=71800
--- THERMAL ZONES (read-only su) ---
  cpu-1-1-0=82000
  quiet-therm=37100
  battery=30700
--- PROC STATUS & SMAPS_ROLLUP PSS (read-only su) ---
Name:\tsamplegame.exe
VmRSS:\t  446492 kB
Pss:              414360 kB
--- AUDIOFLINGER ---
            608    yes   42/  10377   20889    2599 A  0x000 00000005 00000003  48000  3   e  2   -41     0     0     0          -41      false 001E9D80   2886    2886 A         0        0      false        false  122.71 t
"""


class AmphoraMcpTest(unittest.TestCase):
    def test_audit_recipe_catalog_passes_on_repo(self) -> None:
        res = mcp.tool_audit_recipe_catalog({})
        self.assertEqual(res["status"], "PASS", msg=f"Unexpected issues: {res['issues']}")
        self.assertTrue(res["fex_default_elision_intact"])
        self.assertGreaterEqual(res["catalog_setting_count"], 25)
        self.assertEqual(res["banned_pattern_hits"], [])
        self.assertEqual(res["i18n_parity"]["sdk"]["missing_in_zh"], [])

    def test_inspect_pe_binary_on_fextest_fixtures(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            p64 = Path(tmp) / "sample64.exe"
            p32 = Path(tmp) / "sample32.exe"
            p64.write_bytes(_build_synthetic_pe(is_64=True, imports=["KERNEL32.dll", "d3d11.dll"]))
            p32.write_bytes(_build_synthetic_pe(is_64=False, imports=["KERNEL32.dll"]))

            res64 = mcp.tool_inspect_pe_binary({"path": str(p64)})
            self.assertEqual(res64["pe_format"], "PE32+")
            self.assertIn("x86_64", res64["architecture"])
            self.assertEqual(len(res64["sha256"]), 64)
            self.assertIn("KERNEL32.dll", res64["imported_dlls"])

            res32 = mcp.tool_inspect_pe_binary({"path": str(p32)})
            self.assertEqual(res32["pe_format"], "PE32")
            self.assertIn("32-bit", res32["architecture"])
            self.assertIn("KERNEL32.dll", res32["imported_dlls"])

    def test_analyze_telemetry_capture(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "capture.txt"
            p.write_text(SAMPLE_TELEMETRY, encoding="utf-8")
            res = mcp.tool_analyze_telemetry_capture({"path": str(p)})
        self.assertEqual(res["verdict"], "HEALTHY")
        self.assertEqual(res["hwc"]["composition_type"], "DEVICE")
        self.assertTrue(res["hwc"]["ubwc_compressed"])
        self.assertTrue(res["hwc"]["inline_sde_rotator"])
        self.assertAlmostEqual(res["frame_pacing"]["avg_fps"], 120.0, delta=0.2)
        self.assertEqual(res["frame_pacing"]["stalls_500ms"], 0)
        self.assertEqual(res["gpu_kgsl"]["busy_pct"], 56)
        self.assertEqual(res["audio_active_tracks"][0]["underruns"], 0)

    def test_analyze_telemetry_reports_800ms_stall_without_distorting_steady_fps(self) -> None:
        stall_latency = "\n".join(
            [
                "LATENCY_LAYER: wine-vulkan#1001",
                "16666667",
                "1000000000\t1000000000\t998000000",
                "1016000000\t1016000000\t1014000000",
                "1032000000\t1032000000\t1030000000",
                "1832000000\t1832000000\t1830000000",
                "1848000000\t1848000000\t1846000000",
                "1864000000\t1864000000\t1862000000",
            ]
        )
        start = SAMPLE_TELEMETRY.index("--- SURFACEFLINGER LATENCY ---\n")
        end = SAMPLE_TELEMETRY.index("--- ADRENO 830 KGSL GPU")
        capture = (
            SAMPLE_TELEMETRY[:start]
            + "--- SURFACEFLINGER LATENCY ---\n"
            + stall_latency
            + "\n"
            + SAMPLE_TELEMETRY[end:]
        )
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "stall.txt"
            p.write_text(capture, encoding="utf-8")
            res = mcp.tool_analyze_telemetry_capture({"path": str(p)})
        fp = res["frame_pacing"]
        self.assertEqual(fp["frame_samples"], 4)
        self.assertAlmostEqual(fp["avg_fps"], 62.5, delta=0.1)
        self.assertEqual(fp["stutters_50ms"], 1)
        self.assertEqual(fp["stutters_100ms"], 1)
        self.assertEqual(fp["stalls_500ms"], 1)
        self.assertAlmostEqual(fp["max_stall_ms"], 800.0, delta=0.1)
        self.assertAlmostEqual(fp["ready_to_shown_p50_ms"], 2.0, delta=0.05)

    def test_analyze_telemetry_flags_thermal_spike(self) -> None:
        hot_capture = SAMPLE_TELEMETRY.replace("cpu-1-1-0=82000", "cpu-1-1-0=104600")
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "hot_capture.txt"
            p.write_text(hot_capture, encoding="utf-8")
            res = mcp.tool_analyze_telemetry_capture({"path": str(p)})
        self.assertEqual(res["verdict"], "ATTENTION")
        self.assertAlmostEqual(res["thermals"]["max_cpu_c"], 104.6, delta=0.05)
        self.assertTrue(any("104.6" in a and "thermal" in a.lower() for a in res["anomalies"]))

    def test_inspect_tracking_evidence(self) -> None:
        res = mcp.tool_inspect_tracking_evidence({})
        self.assertTrue(res["pinned_recipe_id"].startswith("2026."))
        self.assertGreater(res["runtime"]["files"], 1000)

    def test_stdio_jsonrpc_roundtrip(self) -> None:
        script = str(Path(__file__).resolve().parent / "amphora_mcp.py")
        with tempfile.TemporaryDirectory() as tmp:
            pe_path = Path(tmp) / "roundtrip64.exe"
            pe_path.write_bytes(_build_synthetic_pe(is_64=True, imports=["KERNEL32.dll"]))
            requests = [
                {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2024-11-05"}},
                {"jsonrpc": "2.0", "method": "notifications/initialized"},
                {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
                {
                    "jsonrpc": "2.0",
                    "id": 3,
                    "method": "tools/call",
                    "params": {"name": "inspect_pe_binary", "arguments": {"path": str(pe_path)}},
                },
            ]
            stdin_payload = "\n".join(json.dumps(r) for r in requests) + "\n"
            proc = subprocess.run(
                [sys.executable, script],
                input=stdin_payload,
                capture_output=True,
                text=True,
                timeout=10,
                check=True,
            )
        responses = [json.loads(line) for line in proc.stdout.splitlines() if line.strip()]
        self.assertEqual(len(responses), 3)
        self.assertEqual(responses[0]["result"]["serverInfo"]["name"], "amphora-inspector")
        tool_names = [t["name"] for t in responses[1]["result"]["tools"]]
        self.assertIn("audit_recipe_catalog", tool_names)
        self.assertIn("inspect_pe_binary", tool_names)
        self.assertIn("analyze_telemetry_capture", tool_names)
        call_data = json.loads(responses[2]["result"]["content"][0]["text"])
        self.assertEqual(call_data["pe_format"], "PE32+")


if __name__ == "__main__":
    unittest.main()

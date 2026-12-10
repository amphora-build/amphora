#!/usr/bin/env python3
"""Extract high-confidence per-game fixes from Valve Proton and umu-protonfixes.

Scans:
  1. ValveSoftware/Proton (`proton` launcher script): official per-SteamAppId
     workarounds in `default_compat_config()` and `Session.init_session()` that
     Amphora does not inherit automatically because Amphora invokes Wine
     directly instead of running Valve's Python `proton` wrapper.
  2. Open-Wine-Components/umu-protonfixes (`gamefixes-steam/<appid>.py`):
     unconditional, deterministic settings calls that map cleanly onto
     Amphora's SettingsCatalog without requiring winetricks DLL downloads or
     x86 desktop GPU hacks.

Usage:
  python3 tools/import-protonfixes.py \\
    --proton-script /tmp/valve-proton/proton \\
    --umu-dir /tmp/umu-protonfixes/gamefixes-steam \\
    --summary

  python3 tools/import-protonfixes.py \\
    --proton-script /tmp/valve-proton/proton \\
    --umu-dir /tmp/umu-protonfixes/gamefixes-steam \\
    --categories catalog,valve-env,dll-override \\
    --out-dir fixes
"""

from __future__ import annotations

import argparse
import ast
import collections
import json
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

# Categories for selective import.
ALL_CATEGORIES = ("catalog", "valve-env", "dll-override", "args", "exe-rewrite", "registry", "ini", "addons", "cpu-limit")
DEFAULT_CATEGORIES = ("catalog", "valve-env", "dll-override", "args", "exe-rewrite", "registry", "ini", "addons")

# Supported Microsoft redistributable protontricks verbs -> RedistCatalog addon slugs.
PROTONTRICKS_TO_ADDON: dict[str, str] = {
    "vcrun2022": "vcrun2022",
    "vcrun2019": "vcrun2022",
    "vcrun2017": "vcrun2022",
    "vcrun2015": "vcrun2022",
    "ucrtbase2019": "vcrun2022",
    "mfc140": "vcrun2022",
    "vcrun2013": "vcrun2013",
    "vcrun2010": "vcrun2010",
    "d3dx9": "directx_jun2010",
    "d3dx9_43": "directx_jun2010",
    "d3dx9_42": "directx_jun2010",
    "d3dx9_36": "directx_jun2010",
    "d3dx10": "directx_jun2010",
    "d3dx10_43": "directx_jun2010",
    "d3dx11_43": "directx_jun2010",
    "d3dcompiler_43": "directx_jun2010",
    "d3dcompiler_42": "directx_jun2010",
    "xact": "directx_jun2010",
    "xact_x64": "directx_jun2010",
}
DRIVE_PREFIX_RE = re.compile(r"^[A-Za-z]:")
EXCLUDED_REG_VENDORS = frozenset({"wine", "classes", "policies", "clients", "odbc", "mono", "khronos"})

# DLLs owned by Amphora's runtime / DXVK / vkd3d / Zink — never override from
# community scripts without manual device verification.
PROTECTED_DLLS = frozenset(
    {
        "d3d8",
        "d3d9",
        "d3d10",
        "d3d10_1",
        "d3d10core",
        "d3d11",
        "d3d12",
        "d3d12core",
        "dxgi",
        "vulkan-1",
        "opengl32",
        "wined3d",
        "nvapi",
        "nvapi64",
        "nvcuda",
        "steam",
        "steam.exe",
    }
)

# Valid values for constrained SettingsCatalog choices.
VALID_FEATURE_LEVELS = frozenset({"11_0", "12_0", "12_1", "12_2"})
VALID_SHADER_MODELS = frozenset({f"6_{i}" for i in range(10)})
DLL_NAME_RE = re.compile(r"^[A-Za-z0-9_.\-*]+$")
ENV_NAME_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")

OVERRIDE_ENUM_TO_MODE = {
    "DISABLED": "",
    "BUILTIN": "b",
    "NATIVE": "n",
    "NATIVE_BUILTIN": "n,b",
    "BUILTIN_NATIVE": "b,n",
}

PROTON_COMPAT_FLAG_MAP: dict[str, tuple[str, str, str, str]] = {
    # flag -> (category, setting_id, setting_value, short_reason)
    "heapdelayfree": (
        "catalog",
        "wine.heapDelayFree",
        "on",
        "Proton heapdelayfree: delay heap frees for memory-management bugs",
    ),
    "heapzeromemory": (
        "catalog",
        "wine.heapZeroMemory",
        "on",
        "Proton heapzeromemory: zero freed heap memory",
    ),
    "heaptopdown": (
        "catalog",
        "wine.heapTopDown",
        "on",
        "Proton heaptopdown: allocate heap top-down",
    ),
    "nofsync": (
        "catalog",
        "wine.sync",
        "wineserver",
        "Proton nofsync: fall back to wineserver synchronization",
    ),
    "noesync": (
        "catalog",
        "wine.sync",
        "wineserver",
        "Proton noesync: fall back to wineserver synchronization",
    ),
    "nod3d11": (
        "catalog",
        "wine.hideD3d11",
        "on",
        "Proton nod3d11: hide D3D11 so the game falls back to an older API",
    ),
    "nod3d10": (
        "catalog",
        "wine.hideD3d10",
        "on",
        "Proton nod3d10: hide D3D10",
    ),
    "wined3d": (
        "catalog",
        "d3d.d3d11",
        "wined3d",
        "Proton wined3d: use WineD3D instead of DXVK",
    ),
    "wined3d11": (
        "catalog",
        "d3d.d3d11",
        "wined3d",
        "Proton wined3d11: use WineD3D instead of DXVK",
    ),
    "oldglstr": (
        "catalog",
        "gl.oldExtensions",
        "on",
        "Proton oldglstr: truncate OpenGL extension string to pre-2003",
    ),
    "vkd3dfl12": (
        "catalog",
        "d3d12.featureLevel",
        "12_0",
        "Proton vkd3dfl12: cap vkd3d-proton feature level to 12_0",
    ),
    "noforcelgadd": (
        "catalog",
        "wine.largeAddressAware",
        "off",
        "Proton noforcelgadd: disable forced 4 GB Large Address Aware for 32-bit pointer compatibility",
    ),
    "nomfdxgiman": (
        "valve-env",
        "wine.env",
        "WINE_DO_NOT_CREATE_DXGI_DEVICE_MANAGER=1",
        "Proton nomfdxgiman: disable Media Foundation DXGI device manager",
    ),
    # Note: `nohardwarescheduling` (NVIDIA-only in d3dkmt.c:745) and `nowritewatch`
    # (removed in Proton 11; Android already uses software write watches) are intentionally
    # omitted because they are no-ops on Android.
    "fnad3d11": (
        "valve-env",
        "wine.env",
        "FNA3D_FORCE_DRIVER=D3D11",
        "Proton fnad3d11: force FNA3D to use the D3D11 backend",
    ),
}

# VR-only Steam AppIDs and title patterns that cannot run on Android phones/tablets.
EXCLUDED_VR_APPIDS = frozenset({522020, 546560, 876340, 963930})
VR_TITLE_RE = re.compile(r"(?:^|[^a-z0-9])vr(?:$|[^a-z0-9])|half-life:\s*alyx|virtual reality", re.IGNORECASE)

# Desktop-only or dead env keys that are confirmed no-ops on Amphora's Android/Proton-11 stack:
# - PROTON_SPOOF_STEAMINPUT_VIDPID: only read in winebus.sys/bus_udev.c (Android uses bus_android.c)
# - WINE_DISABLE_HARDWARE_SCHEDULING: win32u/d3dkmt.c:745 only enables HwSch on NVIDIA proprietary GPUs
# - WINE_DISABLE_WRITE_WATCH: removed in Proton 11; Android compiles out USE_UFFD_WRITEWATCH
ANDROID_NOOP_ENV_KEYS = frozenset(
    {
        "PROTON_SPOOF_STEAMINPUT_VIDPID",
        "WINE_DISABLE_HARDWARE_SCHEDULING",
        "WINE_DISABLE_WRITE_WATCH",
    }
)

PORTABLE_STEAMPLAY_ENV_PREFIXES = ("DXVK_", "VKD3D_", "PROTON_", "WINE_", "FNA3D_")


@dataclass
class ExtractedEntry:
    appid: int
    category: str
    setting_id: str
    value: Any
    reason: str
    source: str
    title: str | None = None


@dataclass
class MergedFix:
    appid: int
    title: str | None = None
    values: dict[str, str] = field(default_factory=dict)
    env_lines: list[str] = field(default_factory=list)
    dll_entries: list[str] = field(default_factory=list)
    arg_tokens: list[str] = field(default_factory=list)
    registry: list[dict[str, Any]] = field(default_factory=list)
    ini_patches: list[dict[str, Any]] = field(default_factory=list)
    exe_rewrite: dict[str, str] | None = None
    addons: list[str] = field(default_factory=list)
    reasons: list[str] = field(default_factory=list)
    sources: list[str] = field(default_factory=list)
    categories: set[str] = field(default_factory=set)

    def add(self, entry: ExtractedEntry) -> None:
        if entry.title and not self.title:
            self.title = entry.title
        self.categories.add(entry.category)
        if entry.source not in self.sources:
            self.sources.append(entry.source)
        if entry.reason not in self.reasons:
            self.reasons.append(entry.reason)

        if entry.setting_id == "wine.env":
            key = entry.value.split("=", 1)[0]
            if not any(line.split("=", 1)[0] == key for line in self.env_lines):
                self.env_lines.append(entry.value)
        elif entry.setting_id == "wine.dllOverrides":
            dll = entry.value.split("=", 1)[0].lower()
            if not any(item.split("=", 1)[0].lower() == dll for item in self.dll_entries):
                self.dll_entries.append(entry.value)
        elif entry.setting_id == "wine.args":
            arg = str(entry.value).strip()
            if arg and arg not in self.arg_tokens:
                self.arg_tokens.append(arg)
        elif entry.setting_id == "@registry":
            if entry.value not in self.registry:
                self.registry.append(entry.value)
        elif entry.setting_id == "@iniPatches":
            if entry.value not in self.ini_patches:
                self.ini_patches.append(entry.value)
        elif entry.setting_id == "@exeRewrite":
            if self.exe_rewrite is None:
                self.exe_rewrite = entry.value
        elif entry.setting_id == "@addons":
            slug = str(entry.value).strip()
            if slug and slug not in self.addons:
                self.addons.append(slug)
        else:
            # First source wins (Valve Proton is added before umu-protonfixes).
            self.values.setdefault(entry.setting_id, str(entry.value))

    def to_fix_json(self) -> dict[str, Any]:
        vals = dict(self.values)
        if self.dll_entries:
            vals["wine.dllOverrides"] = ";".join(self.dll_entries)
        if self.env_lines:
            vals["wine.env"] = "\n".join(self.env_lines)
        if self.arg_tokens:
            vals["wine.args"] = " ".join(self.arg_tokens)
        prefix = f"{self.title}: " if self.title else ""
        reason = prefix + "; ".join(self.reasons)
        out: dict[str, Any] = {
            "match": {"steamAppId": self.appid},
            "values": vals,
        }
        if self.registry:
            out["registry"] = self.registry
        if self.ini_patches:
            out["iniPatches"] = self.ini_patches
        if self.exe_rewrite:
            out["exeRewrite"] = self.exe_rewrite
        if self.addons:
            out["addons"] = self.addons
        out["reason"] = reason
        out["source"] = "; ".join(self.sources)
        return out


def _line_comment(lines: list[str], lineno: int) -> str | None:
    if lineno < 1 or lineno > len(lines):
        return None
    raw = lines[lineno - 1]
    if "#" not in raw:
        return None
    comment = raw.split("#", 1)[1].strip()
    # Clean trailing bug IDs or parenthetical appid repeats.
    comment = re.sub(r"\s*-\s*CW\s+bug\s+\d+.*$", "", comment, flags=re.I)
    comment = re.sub(r"\s*\(\d+\)\s*$", "", comment)
    return comment.strip() or None


def _extract_appid_list(node: ast.AST, lines: list[str]) -> list[tuple[int, str | None]]:
    """Extract (appid, inline_comment_title) from a string literal or list/tuple/set of string literals."""
    items: list[tuple[int, str | None]] = []
    if isinstance(node, ast.Constant) and isinstance(node.value, str) and node.value.isdigit():
        items.append((int(node.value), _line_comment(lines, node.lineno)))
    elif isinstance(node, (ast.List, ast.Tuple, ast.Set)):
        for elt in node.elts:
            if isinstance(elt, ast.Constant) and isinstance(elt.value, str) and elt.value.isdigit():
                items.append((int(elt.value), _line_comment(lines, elt.lineno)))
    return items


def _find_appid_guard(test: ast.AST, lines: list[str]) -> list[tuple[int, str | None]]:
    """Return appids matched by an `appid in [...]` or `os.environ.get('SteamGameId', 0) == '...'` condition."""
    if isinstance(test, ast.Compare) and len(test.ops) == 1 and len(test.comparators) == 1:
        left_src = ast.unparse(test.left)
        op = test.ops[0]
        right = test.comparators[0]
        if any(tok in left_src for tok in ("appid", "SteamGameId", "SteamAppId")):
            if isinstance(op, (ast.In, ast.Eq)):
                return _extract_appid_list(right, lines)
    elif isinstance(test, ast.BoolOp) and isinstance(test.op, ast.And):
        # e.g. `"PROTON_..." not in self.env and appid in [...]`
        # Skip conditions that require SteamDeck == "1"
        full = ast.unparse(test)
        if "SteamDeck" in full:
            return []
        for v in test.values:
            found = _find_appid_guard(v, lines)
            if found:
                return found
    return []


def extract_from_proton(proton_path: Path, proton_ref: str) -> list[ExtractedEntry]:
    src = proton_path.read_text(encoding="utf-8")
    lines = src.splitlines()
    tree = ast.parse(src, filename=str(proton_path))
    entries: list[ExtractedEntry] = []
    source_tag = f"ValveSoftware/Proton ({proton_ref})"

    def walk_proton_if(node: ast.If) -> None:
        appids = _find_appid_guard(node.test, lines)
        if appids:
            for stmt in node.body:
                # Pattern A: ret.add("flag")
                if isinstance(stmt, ast.Expr) and isinstance(stmt.value, ast.Call):
                    fn = ast.unparse(stmt.value.func)
                    if fn == "ret.add" and stmt.value.args and isinstance(stmt.value.args[0], ast.Constant):
                        flag = str(stmt.value.args[0].value)
                        mapping = PROTON_COMPAT_FLAG_MAP.get(flag)
                        if mapping:
                            cat, sid, sval, reason = mapping
                            for aid, title in appids:
                                entries.append(ExtractedEntry(aid, cat, sid, sval, reason, source_tag, title))
                # Pattern B: self.env["KEY"] = "VAL" or self.env.setdefault("KEY", "VAL")
                elif isinstance(stmt, ast.Assign) and len(stmt.targets) == 1:
                    tgt = stmt.targets[0]
                    if (
                        isinstance(tgt, ast.Subscript)
                        and isinstance(tgt.slice, ast.Constant)
                        and isinstance(stmt.value, ast.Constant)
                    ):
                        obj = ast.unparse(tgt.value)
                        key = str(tgt.slice.value)
                        val = str(stmt.value.value)
                        if obj == "self.env":
                            if key == "OPENSSL_ia32cap":
                                for aid, title in appids:
                                    entries.append(
                                        ExtractedEntry(
                                            aid,
                                            "valve-env",
                                            "wine.env",
                                            f"OPENSSL_ia32cap={val}",
                                            "Proton: disable OpenSSL SHA-NI crash workaround",
                                            source_tag,
                                            title,
                                        )
                                    )
                            elif key == "PROTON_LIMIT_RESOLUTIONS":
                                for aid, title in appids:
                                    entries.append(
                                        ExtractedEntry(
                                            aid,
                                            "valve-env",
                                            "wine.env",
                                            f"PROTON_LIMIT_RESOLUTIONS={val}",
                                            f"Proton: limit enumerated display modes to {val}",
                                            source_tag,
                                            title,
                                        )
                                    )
                            # PROTON_SPOOF_STEAMINPUT_VIDPID is intentionally skipped: only read in
                            # winebus.sys/bus_udev.c (Linux desktop), whereas Amphora uses bus_android.c.
                            elif key == "MIMALLOC_DISABLE_REDIRECT":
                                for aid, title in appids:
                                    entries.append(
                                        ExtractedEntry(
                                            aid,
                                            "valve-env",
                                            "wine.env",
                                            f"MIMALLOC_DISABLE_REDIRECT={val}",
                                            "Proton (ARM64/FEX): disable mimalloc redirect (mimalloc#958)",
                                            source_tag,
                                            title,
                                        )
                                    )
                        elif obj in ("self.dlloverrides", "g_session.dlloverrides"):
                            dll_l = key.lower()
                            if dll_l not in PROTECTED_DLLS:
                                mode = "" if val == "d" else val
                                for aid, title in appids:
                                    entries.append(
                                        ExtractedEntry(
                                            aid,
                                            "dll-override",
                                            "wine.dllOverrides",
                                            f"{key}={mode}",
                                            f"Proton: DLL override {key}={val}",
                                            source_tag,
                                            title,
                                        )
                                    )
        # Recurse into nested if/elif/else (e.g. `if "PROTON_LIMIT_RESOLUTIONS" not in self.env: if appid in ...: ... elif ...:`)
        for child in node.body + node.orelse:
            if isinstance(child, ast.If):
                walk_proton_if(child)

    for top in tree.body:
        # 1. default_cpu_limit dict
        if isinstance(top, ast.Assign) and len(top.targets) == 1 and ast.unparse(top.targets[0]) == "default_cpu_limit":
            if isinstance(top.value, ast.Dict):
                for k, v in zip(top.value.keys, top.value.values):
                    if isinstance(k, ast.Constant) and isinstance(v, ast.Constant):
                        ks, vs = str(k.value), str(v.value)
                        if ks.isdigit() and vs.isdigit() and int(vs) <= 8:
                            title = _line_comment(lines, k.lineno)
                            entries.append(
                                ExtractedEntry(
                                    int(ks),
                                    "cpu-limit",
                                    "wine.env",
                                    f"WINE_CPU_TOPOLOGY={vs}",
                                    f"Proton default_cpu_limit: cap visible CPUs to {vs}",
                                    source_tag,
                                    title,
                                )
                            )
        # 2. default_compat_config()
        elif isinstance(top, ast.FunctionDef) and top.name == "default_compat_config":
            for stmt in top.body:
                if isinstance(stmt, ast.If):
                    walk_proton_if(stmt)
        # 3. Session methods
        elif isinstance(top, ast.ClassDef) and top.name == "Session":
            for method in top.body:
                if isinstance(method, ast.FunctionDef) and method.name in ("__init__", "init_session"):
                    for stmt in method.body:
                        if isinstance(stmt, ast.If):
                            walk_proton_if(stmt)

    return entries


def _parse_locale(raw: str) -> str | None:
    s = raw.strip()
    for prefix in ("ja_JP", "zh_CN", "zh_TW", "en_US"):
        if s.startswith(prefix):
            return prefix
    return None


def _parse_override_mode(node: ast.AST) -> str | None:
    if isinstance(node, ast.Constant) and isinstance(node.value, str):
        v = node.value.strip().lower()
        if v in ("", "d", "disabled"):
            return ""
        if v in ("b", "n", "n,b", "b,n"):
            return v
        return None
    src = ast.unparse(node)
    for enum_name, mode in OVERRIDE_ENUM_TO_MODE.items():
        if src.endswith(f".{enum_name}") or src == enum_name:
            return mode
    return None


def _is_safe_rel_path(raw: str) -> bool:
    s = raw.strip()
    if not s or s.startswith("/") or s.startswith("\\") or DRIVE_PREFIX_RE.match(s):
        return False
    if any(ch in s for ch in ("\x00", "\n", "\r", "$", "^", "*", "?")):
        return False
    parts = s.replace("\\", "/").split("/")
    return all(part and part not in (".", "..") for part in parts)


def _is_eligible_registry_path(key_path: str) -> bool:
    parts = [p for p in key_path.strip("\\").split("\\") if p]
    if not parts or parts[0].lower() != "software":
        return False
    rest = parts[2:] if len(parts) > 1 and parts[1].lower() == "wow6432node" else parts[1:]
    if not rest:
        return False
    vendor = rest[0].lower()
    if vendor == "microsoft":
        return len(rest) > 1 and rest[1].lower() == "microsoft games"
    return vendor not in EXCLUDED_REG_VENDORS


def _parse_reg_dword(raw: str) -> int | None:
    s = raw.strip()
    try:
        val = int(s, 16) if s.lower().startswith("0x") else int(s, 10)
    except ValueError:
        return None
    if -(2**31) <= val <= (2**32 - 1):
        return val if val < 2**31 else val - 2**32
    return None


def _parse_static_ini(text: str) -> list[tuple[str, str, str]]:
    section: str | None = None
    out: list[tuple[str, str, str]] = []
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith(";") or line.startswith("#"):
            continue
        if line.startswith("[") and line.endswith("]") and len(line) > 2:
            section = line[1:-1].strip()
            continue
        if section and "=" in line:
            k, v = line.split("=", 1)
            k = k.strip()
            v = v.strip()
            if k:
                out.append((section, k, v))
    return out


def _extract_umu_title(tree: ast.Module, src: str) -> str | None:
    doc = ast.get_docstring(tree)
    if doc:
        first = doc.strip().splitlines()[0].strip()
        m = re.match(r"^(?:Game\s+fix\s+for\s+)(.+)$", first, re.I)
        if m:
            t = re.sub(r"\s*\(\d+\)\s*$", "", m.group(1)).strip()
            if t:
                return t
        if len(first) <= 80:
            return first
    for line in src.splitlines()[:5]:
        s = line.strip()
        if s.startswith("#"):
            t = s.lstrip("#").strip()
            if t and not t.startswith("!"):
                return t[:80]
    return None


def extract_from_umu(umu_dir: Path) -> list[ExtractedEntry]:
    entries: list[ExtractedEntry] = []
    for path in sorted(umu_dir.glob("*.py")):
        if not path.stem.isdigit():
            continue
        appid = int(path.stem)
        target = path.resolve()
        try:
            src = target.read_text(encoding="utf-8", errors="replace")
            tree = ast.parse(src, filename=str(path))
        except (OSError, SyntaxError):
            continue

        title = _extract_umu_title(tree, src)
        source_tag = f"umu-protonfixes#{appid}"
        if path.is_symlink() and target.stem.isdigit() and target.stem != path.stem:
            source_tag = f"umu-protonfixes#{appid} (->{target.stem})"

        entry_fns = [
            n
            for n in tree.body
            if isinstance(n, ast.FunctionDef) and n.name in ("early", "main")
        ]
        if not entry_fns:
            continue

        # Detect whether this fix installs DLLs via protontricks or creates a custom dosbox conf
        # or relies on an unsupported replace_command (e.g. `../` or `./` paths).
        has_dll_protontricks = False
        has_dosbox_conf = False
        has_unsafe_replace = False
        for fn_node in entry_fns:
            for n in ast.walk(fn_node):
                if isinstance(n, ast.Call):
                    cfn = ast.unparse(n.func)
                    if cfn == "util.protontricks":
                        if n.args and isinstance(n.args[0], ast.Constant):
                            verb = str(n.args[0].value).strip().lower()
                            if verb not in ("win10", "win7", "winxp", "win8", "win81", "vista"):
                                has_dll_protontricks = True
                    elif cfn == "util.create_dosbox_conf":
                        has_dosbox_conf = True
                    elif cfn == "util.replace_command" and len(n.args) >= 2:
                        if not (
                            isinstance(n.args[0], ast.Constant)
                            and isinstance(n.args[1], ast.Constant)
                            and _is_safe_rel_path(str(n.args[0].value))
                            and _is_safe_rel_path(str(n.args[1].value))
                            and str(n.args[0].value).lower().endswith(".exe")
                            and str(n.args[1].value).lower().endswith(".exe")
                        ):
                            has_unsafe_replace = True

        # Only inspect unconditional direct statements inside early()/main() so we never
        # import SteamDeck-only, Gamescope-only, or NOSTEAM conditional hacks.
        for stmt in [s for fn_node in entry_fns for s in fn_node.body]:
            if not (isinstance(stmt, ast.Expr) and isinstance(stmt.value, ast.Call)):
                continue
            call = stmt.value
            fn = ast.unparse(call.func)

            if fn in ("util.disable_esync", "util.disable_fsync"):
                entries.append(
                    ExtractedEntry(
                        appid,
                        "catalog",
                        "wine.sync",
                        "wineserver",
                        f"umu-protonfixes: {fn}() -> fall back to wineserver sync",
                        source_tag,
                        title,
                    )
                )
            elif fn == "util.protontricks" and call.args and isinstance(call.args[0], ast.Constant):
                verb = str(call.args[0].value).strip().lower()
                if verb in ("win7", "winxp"):
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "wine.windowsVersion",
                            verb,
                            f"umu-protonfixes: requires Windows version {verb}",
                            source_tag,
                            title,
                        )
                    )
                else:
                    addon_slug = PROTONTRICKS_TO_ADDON.get(verb)
                    if addon_slug:
                        entries.append(
                            ExtractedEntry(
                                appid,
                                "addons",
                                "@addons",
                                addon_slug,
                                f"umu-protonfixes: recommend Windows runtime {addon_slug} ({verb})",
                                source_tag,
                                title,
                            )
                        )
            elif (
                fn == "util.set_environment"
                and len(call.args) >= 2
                and isinstance(call.args[0], ast.Constant)
                and isinstance(call.args[1], ast.Constant)
            ):
                k = str(call.args[0].value)
                v = str(call.args[1].value)
                if k == "PROTON_OLD_GL_STRING" and v == "1":
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "gl.oldExtensions",
                            "on",
                            "umu-protonfixes: PROTON_OLD_GL_STRING=1",
                            source_tag,
                            title,
                        )
                    )
                elif k == "PROTON_NO_D3D10" and v == "1":
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "wine.hideD3d10",
                            "on",
                            "umu-protonfixes: PROTON_NO_D3D10=1",
                            source_tag,
                            title,
                        )
                    )
                elif k == "PROTON_NO_D3D11" and v == "1":
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "wine.hideD3d11",
                            "on",
                            "umu-protonfixes: PROTON_NO_D3D11=1",
                            source_tag,
                            title,
                        )
                    )
                elif k in ("PROTON_USE_WINED3D", "PROTON_USE_WINED3D11") and v == "1":
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "d3d.d3d11",
                            "wined3d",
                            f"umu-protonfixes: {k}=1",
                            source_tag,
                            title,
                        )
                    )
                elif k in ("PROTON_FORCE_LARGE_ADDRESS_AWARE", "WINE_LARGE_ADDRESS_AWARE") and v == "1":
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "wine.largeAddressAware",
                            "force",
                            f"umu-protonfixes: {k}=1",
                            source_tag,
                            title,
                        )
                    )
                elif k in ("PROTON_HEAP_DELAY_FREE", "WINE_HEAP_DELAY_FREE") and v == "1":
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "wine.heapDelayFree",
                            "on",
                            f"umu-protonfixes: {k}=1",
                            source_tag,
                            title,
                        )
                    )
                elif k in ("PROTON_HEAP_ZERO_MEMORY", "WINE_HEAP_ZERO_MEMORY") and v == "1":
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "wine.heapZeroMemory",
                            "on",
                            f"umu-protonfixes: {k}=1",
                            source_tag,
                            title,
                        )
                    )
                elif k == "WINE_HEAP_TOP_DOWN" and v == "1":
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "wine.heapTopDown",
                            "on",
                            "umu-protonfixes: WINE_HEAP_TOP_DOWN=1",
                            source_tag,
                            title,
                        )
                    )
                elif k in ("PROTON_NO_FSYNC", "PROTON_NO_ESYNC") and v == "1":
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "wine.sync",
                            "wineserver",
                            f"umu-protonfixes: {k}=1",
                            source_tag,
                            title,
                        )
                    )
                elif k in ("LC_ALL", "LANG"):
                    loc = _parse_locale(v)
                    if loc:
                        entries.append(
                            ExtractedEntry(
                                appid,
                                "catalog",
                                "wine.locale",
                                loc,
                                f"umu-protonfixes: {k}={v}",
                                source_tag,
                                title,
                            )
                        )
                elif k == "VKD3D_FEATURE_LEVEL" and v in VALID_FEATURE_LEVELS:
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "d3d12.featureLevel",
                            v,
                            f"umu-protonfixes: VKD3D_FEATURE_LEVEL={v}",
                            source_tag,
                            title,
                        )
                    )
                elif k == "VKD3D_SHADER_MODEL" and v in VALID_SHADER_MODELS:
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "catalog",
                            "d3d12.shaderModel",
                            v,
                            f"umu-protonfixes: VKD3D_SHADER_MODEL={v}",
                            source_tag,
                            title,
                        )
                    )
                elif k == "OPENSSL_ia32cap":
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "valve-env",
                            "wine.env",
                            f"OPENSSL_ia32cap={v}",
                            "umu-protonfixes: disable OpenSSL SHA-NI crash workaround",
                            source_tag,
                            title,
                        )
                    )
            elif fn == "util.winedll_override" and len(call.args) >= 2 and isinstance(call.args[0], ast.Constant):
                dll = str(call.args[0].value).strip()
                dll_clean = dll.lstrip("*").lower()
                mode = _parse_override_mode(call.args[1])
                if not dll or mode is None or dll_clean in PROTECTED_DLLS or not DLL_NAME_RE.match(dll):
                    continue
                # Skip native overrides if this script expects protontricks to install the DLL.
                if "n" in mode and has_dll_protontricks:
                    continue
                # Also skip pure `n` (without fallback) unless explicitly disabled/builtin.
                if mode == "n":
                    continue
                entries.append(
                    ExtractedEntry(
                        appid,
                        "dll-override",
                        "wine.dllOverrides",
                        f"{dll}={mode}",
                        f"umu-protonfixes: DLL override {dll}={mode or 'disabled'}",
                        source_tag,
                        title,
                    )
                )
            elif (
                fn == "util.append_argument"
                and call.args
                and isinstance(call.args[0], ast.Constant)
                and isinstance(call.args[0].value, str)
            ):
                arg_val = call.args[0].value.strip()
                # Skip args tied to missing dosbox conf, skipped ../ launcher rewrites, or unbalanced quotes.
                if (
                    not arg_val
                    or has_dosbox_conf
                    or has_unsafe_replace
                    or ".." in arg_val
                    or "\n" in arg_val
                    or "\r" in arg_val
                ):
                    continue
                entries.append(
                    ExtractedEntry(
                        appid,
                        "args",
                        "wine.args",
                        arg_val,
                        f"umu-protonfixes: launch argument {arg_val}",
                        source_tag,
                        title,
                    )
                )
            elif (
                fn == "util.replace_command"
                and len(call.args) >= 2
                and isinstance(call.args[0], ast.Constant)
                and isinstance(call.args[1], ast.Constant)
                and isinstance(call.args[0].value, str)
                and isinstance(call.args[1].value, str)
            ):
                src_exe = call.args[0].value.strip()
                dst_exe = call.args[1].value.strip()
                if (
                    _is_safe_rel_path(src_exe)
                    and _is_safe_rel_path(dst_exe)
                    and src_exe.lower().endswith(".exe")
                    and dst_exe.lower().endswith(".exe")
                    and src_exe.lower() != dst_exe.lower()
                ):
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "exe-rewrite",
                            "@exeRewrite",
                            {"from": src_exe, "to": dst_exe},
                            f"umu-protonfixes: bypass launcher {src_exe} -> {dst_exe}",
                            source_tag,
                            title,
                        )
                    )
            elif fn == "util.regedit_add" and call.args and isinstance(call.args[0], ast.Constant):
                full_path = str(call.args[0].value).strip()
                if "\\" not in full_path:
                    continue
                hive_raw, key_path = full_path.split("\\", 1)
                hive = hive_raw.upper()
                if hive == "HKEY_CURRENT_USER":
                    hive = "HKCU"
                elif hive == "HKEY_LOCAL_MACHINE":
                    hive = "HKLM"
                if hive not in ("HKCU", "HKLM") or not _is_eligible_registry_path(key_path):
                    continue
                if len(call.args) == 1:
                    continue
                if len(call.args) < 4 or not all(isinstance(a, ast.Constant) for a in call.args[:4]):
                    continue
                vname = str(call.args[1].value)
                vtype = str(call.args[2].value).upper()
                vdata = str(call.args[3].value)
                if vtype == "REG_SZ":
                    reg_item: dict[str, Any] = {
                        "hive": hive,
                        "keyPath": key_path,
                        "valueName": vname,
                        "stringValue": vdata,
                    }
                elif vtype == "REG_DWORD":
                    dword = _parse_reg_dword(vdata)
                    if dword is None:
                        continue
                    reg_item = {
                        "hive": hive,
                        "keyPath": key_path,
                        "valueName": vname,
                        "dwordValue": dword,
                    }
                else:
                    continue
                entries.append(
                    ExtractedEntry(
                        appid,
                        "registry",
                        "@registry",
                        reg_item,
                        f"umu-protonfixes: set registry {hive}\\{key_path}\\{vname}",
                        source_tag,
                        title,
                    )
                )
            elif (
                fn == "util.set_ini_options"
                and len(call.args) >= 2
                and isinstance(call.args[0], ast.Constant)
                and isinstance(call.args[1], ast.Constant)
                and isinstance(call.args[0].value, str)
                and isinstance(call.args[1].value, str)
            ):
                ini_text = call.args[0].value
                rel_path = call.args[1].value.strip().replace("\\", "/")
                if not _is_safe_rel_path(rel_path):
                    continue
                scope_prefix = "game:"
                for kw in call.keywords:
                    if kw.arg == "base_path":
                        bp = ast.unparse(kw.value)
                        if bp.endswith("APPDATA_LOCAL"):
                            scope_prefix = "users:AppData/Local/"
                        elif bp.endswith("APPDATA_ROAMING"):
                            scope_prefix = "users:AppData/Roaming/"
                        elif bp.endswith("DOCUMENTS"):
                            scope_prefix = "users:Documents/"
                        elif bp.endswith("GAME"):
                            scope_prefix = "game:"
                        else:
                            scope_prefix = ""
                if not scope_prefix:
                    continue
                parsed_ini = _parse_static_ini(ini_text)
                for sec, k, v in parsed_ini:
                    entries.append(
                        ExtractedEntry(
                            appid,
                            "ini",
                            "@iniPatches",
                            {
                                "path": f"{scope_prefix}{rel_path}",
                                "section": sec,
                                "key": k,
                                "value": v,
                            },
                            f"umu-protonfixes: INI patch [{sec}] {k}={v}",
                            source_tag,
                            title,
                        )
                    )
    return entries


def _is_vr_only(appid: int, title: str | None) -> bool:
    if appid in EXCLUDED_VR_APPIDS:
        return True
    return bool(title and VR_TITLE_RE.search(title))


def merge_entries(entries: list[ExtractedEntry], allowed_categories: set[str]) -> dict[int, MergedFix]:
    merged: dict[int, MergedFix] = {}
    vr_appids: set[int] = set()
    for e in entries:
        if _is_vr_only(e.appid, e.title):
            vr_appids.add(e.appid)
    for e in entries:
        if e.category not in allowed_categories or e.appid in vr_appids:
            continue
        if e.appid not in merged:
            merged[e.appid] = MergedFix(appid=e.appid)
        merged[e.appid].add(e)
    return merged


def print_summary(entries: list[ExtractedEntry], allowed_categories: set[str]) -> None:
    filtered = [e for e in entries if e.category in allowed_categories]
    merged = merge_entries(filtered, allowed_categories)

    by_source = collections.Counter()
    by_category = collections.Counter()
    by_setting = collections.Counter()
    by_env_key = collections.Counter()
    appids_by_source: dict[str, set[int]] = collections.defaultdict(set)
    appids_by_cat: dict[str, set[int]] = collections.defaultdict(set)

    seen_targets: set[tuple[int, str, str]] = set()
    for e in filtered:
        src_group = "ValveSoftware/Proton" if e.source.startswith("ValveSoftware/Proton") else "umu-protonfixes"
        by_source[src_group] += 1
        appids_by_source[src_group].add(e.appid)
        by_category[e.category] += 1
        appids_by_cat[e.category].add(e.appid)
        if e.setting_id == "wine.env":
            env_k = e.value.split("=", 1)[0]
            target_label = f"wine.env ({env_k})"
            by_env_key[env_k] += 1
        elif e.setting_id in ("wine.dllOverrides", "wine.args"):
            target_label = e.setting_id
        elif e.setting_id.startswith("@"):
            target_label = e.setting_id.lstrip("@")
        else:
            target_label = f"{e.setting_id}={e.value}"
        dedup_key = (e.appid, e.setting_id, target_label)
        if dedup_key not in seen_targets:
            seen_targets.add(dedup_key)
            by_setting[target_label] += 1

    print(f"Categories included: {', '.join(sorted(allowed_categories))}")
    print(f"Total unique Steam AppIDs: {len(merged)} (from {len(filtered)} extracted rules)")
    print("\nBy upstream source:")
    for src_group, cnt in by_source.most_common():
        print(f"  {src_group:24s} {len(appids_by_source[src_group]):4d} games ({cnt} rules)")

    print("\nBy category:")
    for cat in ALL_CATEGORIES:
        if cat in appids_by_cat:
            print(f"  {cat:16s} {len(appids_by_cat[cat]):4d} games ({by_category[cat]} rules)")

    print("\nBy SettingsCatalog target:")
    for key, cnt in by_setting.most_common():
        print(f"  {key:48s} {cnt:4d}")

    print("\nRepresentative examples:")
    # Show up to 3 samples per category.
    shown_ids: set[int] = set()
    for cat in ALL_CATEGORIES:
        if cat not in allowed_categories:
            continue
        samples = [
            m for m in sorted(merged.values(), key=lambda x: (x.title is None, x.appid))
            if cat in m.categories and m.appid not in shown_ids
        ][:5]
        if not samples:
            continue
        print(f"\n  [{cat}]")
        for m in samples:
            shown_ids.add(m.appid)
            obj = m.to_fix_json()
            parts = [f"{k}={v!r}" for k, v in obj["values"].items()]
            if "exeRewrite" in obj:
                parts.append(f"exeRewrite={obj['exeRewrite']['from']}->{obj['exeRewrite']['to']}")
            if "registry" in obj:
                parts.append(f"registry({len(obj['registry'])})")
            if "iniPatches" in obj:
                parts.append(f"iniPatches({len(obj['iniPatches'])})")
            vals_str = ", ".join(parts)
            label = m.title or f"AppID {m.appid}"
            print(f"    {m.appid:>7d}  {label:<42s} -> {vals_str}  [{obj['source']}]")


def write_fixes(merged: dict[int, MergedFix], out_dir: Path, overwrite: bool) -> tuple[int, int]:
    out_dir.mkdir(parents=True, exist_ok=True)
    # Build set of steamAppIds already defined in out_dir so we never duplicate a match target.
    existing_appids: dict[int, Path] = {}
    for p in out_dir.glob("*.json"):
        try:
            raw = json.loads(p.read_text(encoding="utf-8"))
            aid = raw.get("match", {}).get("steamAppId")
            if isinstance(aid, int):
                existing_appids[aid] = p
        except (OSError, json.JSONDecodeError):
            continue

    written = 0
    skipped = 0
    for appid, fix in sorted(merged.items()):
        target = out_dir / f"steam-{appid}.json"
        if appid in existing_appids and not overwrite:
            skipped += 1
            continue
        if target.exists() and not overwrite:
            skipped += 1
            continue
        payload = json.dumps(fix.to_fix_json(), indent=2, ensure_ascii=False) + "\n"
        target.write_text(payload, encoding="utf-8")
        written += 1
    return written, skipped


def _parse_vdf_text(text: str) -> dict[str, Any]:
    """Minimal Valve KeyValues text parser for Steam PICS VDF dumps (e.g. 891390.vdf)."""
    tokens: list[str] = []
    i, n = 0, len(text)
    while i < n:
        ch = text[i]
        if ch.isspace():
            i += 1
        elif ch == "/" and i + 1 < n and text[i + 1] == "/":
            nl = text.find("\n", i + 2)
            i = n if nl < 0 else nl + 1
        elif ch in "{}":
            tokens.append(ch)
            i += 1
        elif ch == '"':
            i += 1
            buf: list[str] = []
            while i < n and text[i] != '"':
                if text[i] == "\\" and i + 1 < n and text[i + 1] in ('"', "\\"):
                    buf.append(text[i + 1])
                    i += 2
                else:
                    buf.append(text[i])
                    i += 1
            i += 1
            tokens.append("".join(buf))
        else:
            start = i
            while i < n and not text[i].isspace() and text[i] not in '{}"':
                i += 1
            tokens.append(text[start:i])

    pos = 0

    def parse_block() -> dict[str, Any]:
        nonlocal pos
        out: dict[str, Any] = {}
        while pos < len(tokens):
            tok = tokens[pos]
            if tok == "}":
                pos += 1
                return out
            if tok == "{":
                pos += 1
                parse_block()
                continue
            pos += 1
            if pos >= len(tokens):
                break
            nxt = tokens[pos]
            if nxt == "{":
                pos += 1
                out[tok] = parse_block()
            elif nxt == "}":
                continue
            else:
                pos += 1
                out[tok] = nxt
        return out

    return parse_block()


def extract_from_steamplay_vdf(vdf_path: Path) -> list[ExtractedEntry]:
    """Extract portable per-game compat rules from Valve's SteamPlay 2.0 Manifests (891390.vdf)."""
    text = vdf_path.read_text(encoding="utf-8", errors="replace")
    parsed = _parse_vdf_text(text)
    root = parsed.get("appinfo") if isinstance(parsed.get("appinfo"), dict) else parsed
    extended = root.get("extended") if isinstance(root.get("extended"), dict) else {}
    configs = extended.get("app_compat_configs")
    if not isinstance(configs, dict):
        configs = root.get("app_compat_configs")
    if not isinstance(configs, dict):
        return []

    source_tag = "Valve SteamPlay 2.0 Manifests (891390)"
    entries: list[ExtractedEntry] = []
    for key, block in configs.items():
        if not isinstance(block, dict):
            continue
        raw_id = str(block.get("appid") or key).strip()
        if not raw_id.isdigit():
            continue
        appid = int(raw_id)
        comment = str(block.get("comment") or "").strip() or None
        cfg_raw = str(block.get("config") or "").strip()
        if cfg_raw and cfg_raw.lower() != "none":
            for token in re.split(r"[,;]", cfg_raw):
                t = token.strip()
                if not t:
                    continue
                tl = t.lower()
                if tl.startswith("cmdlineappend:"):
                    arg = t[len("cmdlineappend:") :].strip()
                    if arg and "\n" not in arg and "\r" not in arg:
                        entries.append(
                            ExtractedEntry(
                                appid,
                                "args",
                                "wine.args",
                                arg,
                                f"SteamPlay 891390: launch argument {arg}",
                                source_tag,
                                comment,
                            )
                        )
                    continue
                mapped = PROTON_COMPAT_FLAG_MAP.get(tl)
                if mapped:
                    cat, sid, sval, reason = mapped
                    entries.append(ExtractedEntry(appid, cat, sid, sval, reason, source_tag, comment))

        env_raw = str(block.get("environment") or "").strip()
        if env_raw:
            for part in env_raw.split(":"):
                part = part.strip()
                if "=" not in part:
                    continue
                ek, ev = part.split("=", 1)
                ek, ev = ek.strip(), ev.strip()
                if (
                    not ek
                    or not ev
                    or not ENV_NAME_RE.match(ek)
                    or "$" in ev
                    or "\n" in ev
                    or "\r" in ev
                    or ek in ANDROID_NOOP_ENV_KEYS
                    or (ek == "DXVK_HDR" and ev == "0")
                    or not ek.startswith(PORTABLE_STEAMPLAY_ENV_PREFIXES)
                ):
                    continue
                entries.append(
                    ExtractedEntry(
                        appid,
                        "valve-env",
                        "wine.env",
                        f"{ek}={ev}",
                        f"SteamPlay 891390: {ek}={ev}",
                        source_tag,
                        comment,
                    )
                )
    return entries


def main() -> int:
    parser = argparse.ArgumentParser(description="Extract Amphora per-game fixes from Valve Proton & umu-protonfixes.")
    parser.add_argument("--proton-script", type=Path, help="Path to ValveSoftware/Proton `proton` script.")
    parser.add_argument("--proton-ref", default="proton_11.0", help="Provenance label for Proton branch/tag.")
    parser.add_argument("--umu-dir", type=Path, help="Path to umu-protonfixes `gamefixes-steam` directory.")
    parser.add_argument(
        "--steamplay-vdf",
        type=Path,
        help="Optional path to a local SteamPlay 2.0 Manifests (891390.vdf) dump.",
    )
    parser.add_argument(
        "--categories",
        default=",".join(DEFAULT_CATEGORIES),
        help=f"Comma-separated categories to include (choices: {','.join(ALL_CATEGORIES)}; default: {','.join(DEFAULT_CATEGORIES)}).",
    )
    parser.add_argument("--summary", action="store_true", help="Print breakdown and representative examples.")
    parser.add_argument("--out-dir", type=Path, help="Write candidate `steam-<appid>.json` files into this directory.")
    parser.add_argument("--overwrite", action="store_true", help="Overwrite existing steam-<appid>.json files.")
    args = parser.parse_args()

    if not args.proton_script and not args.umu_dir and not args.steamplay_vdf:
        parser.error("Provide at least one of --proton-script, --umu-dir, or --steamplay-vdf")

    cats = {c.strip() for c in args.categories.split(",") if c.strip()}
    unknown = cats - set(ALL_CATEGORIES)
    if unknown:
        parser.error(f"Unknown categories: {sorted(unknown)}")

    entries: list[ExtractedEntry] = []
    if args.proton_script:
        entries.extend(extract_from_proton(args.proton_script, args.proton_ref))
    if args.steamplay_vdf:
        entries.extend(extract_from_steamplay_vdf(args.steamplay_vdf))
    if args.umu_dir:
        entries.extend(extract_from_umu(args.umu_dir))

    if args.summary or not args.out_dir:
        print_summary(entries, cats)

    if args.out_dir:
        merged = merge_entries(entries, cats)
        written, skipped = write_fixes(merged, args.out_dir, args.overwrite)
        print(f"\nWrote {written} fix file(s) to {args.out_dir} (skipped {skipped} existing)")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())

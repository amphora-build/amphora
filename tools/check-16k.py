#!/usr/bin/env python3
"""16 KB page-size gate for native libraries in APKs, AARs or loose .so files.

What Android requires: every 64-bit ELF has PT_LOAD segments aligned to
>= 16 KB, and inside an APK stored .so entries start at a 16 KB file offset so
they can be mapped in place. --relro also requires PT_GNU_RELRO to end on a
16 KB boundary, which lld only does with -z common-page-size=16384; use it for
libraries we link ourselves.

  tools/check-16k.py [--relro] app-release.apk core-release.aar lib.so ...
"""
import struct
import sys
import zipfile

PAGE = 16384
PT_LOAD, PT_GNU_RELRO = 1, 0x6474E552


def elf_problems(data: bytes, relro: bool) -> list[str]:
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        return ["not a little-endian ELF64 file"]
    phoff, = struct.unpack_from("<Q", data, 0x20)
    phentsize, phnum = struct.unpack_from("<HH", data, 0x36)
    problems = []
    for i in range(phnum):
        p_type, _, p_offset, p_vaddr, _, p_filesz, p_memsz, p_align = struct.unpack_from(
            "<IIQQQQQQ", data, phoff + i * phentsize)
        if p_type == PT_LOAD and p_align < PAGE:
            problems.append(f"LOAD at {p_vaddr:#x} aligned to {p_align:#x}")
        if relro and p_type == PT_GNU_RELRO and (p_vaddr + p_memsz) % PAGE:
            problems.append(f"GNU_RELRO ends at {p_vaddr + p_memsz:#x}")
    return problems


def check(path: str, relro: bool) -> list[str]:
    if path.endswith(".so"):
        with open(path, "rb") as f:
            return [f"{path}: {p}" for p in elf_problems(f.read(), relro)]
    problems, seen = [], 0
    with zipfile.ZipFile(path) as z, open(path, "rb") as raw:
        for info in z.infolist():
            if not info.filename.endswith(".so") or "64" not in info.filename.split("/")[-2]:
                continue
            seen += 1
            name = f"{path}!{info.filename}"
            problems += [f"{name}: {p}" for p in elf_problems(z.read(info), relro)]
            if path.endswith(".apk") and info.compress_type == zipfile.ZIP_STORED:
                raw.seek(info.header_offset + 26)
                name_len, extra_len = struct.unpack("<HH", raw.read(4))
                offset = info.header_offset + 30 + name_len + extra_len
                if offset % PAGE:
                    problems.append(f"{name}: stored at offset {offset:#x}")
    if not seen:
        problems.append(f"{path}: no 64-bit native libraries")
    return problems


def main() -> int:
    args = sys.argv[1:]
    relro = "--relro" in args
    paths = [a for a in args if a != "--relro"]
    if not paths:
        print(__doc__.strip(), file=sys.stderr)
        return 2
    problems = [p for path in paths for p in check(path, relro)]
    for p in problems:
        print(p, file=sys.stderr)
    if not problems:
        print(f"16 KB aligned{' (incl. RELRO)' if relro else ''}: {', '.join(paths)}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())

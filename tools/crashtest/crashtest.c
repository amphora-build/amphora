/*
 * Unhandled-exception crash probe for Wine + FEX (ARM64EC / WoW64). Build twice:
 *   x86_64-w64-mingw32-gcc -O2 -Wall -Werror -o out/crash64.exe crashtest.c
 *   i686-w64-mingw32-gcc   -O2 -Wall -Werror -o out/crash32.exe crashtest.c
 * (or run ./build.sh)
 *
 * Modes:
 *   --mode av        (default) Direct unhandled STATUS_ACCESS_VIOLATION in guest
 *                    x64/x86 code (`*(volatile int *)0x10 = 0x42`).
 *   --mode ec-av     Cross-architecture unhandled AV inside Wine ARM64EC system
 *                    DLL code (`ntdll!RtlCreateUnicodeStringFromAsciiz` with
 *                    invalid destination pointer `0x10`, non-leaf ARM64EC frame
 *                    without SEH catch) to verify bounded exit without SEH unwind
 *                    spin across the x64 <-> ARM64EC boundary.
 *   --mode ec-d3d11  Cross-architecture unhandled AV inside ARM64EC DXVK/Wine
 *                    `d3d11!D3D11CreateDevice` via invalid `IDXGIAdapter *`
 *                    pointer `0x10` (falls back to `ntdll` if d3d11 unavailable).
 *
 * Writes `CRASH_ARMED ...` to `--log <path>` (if given), then triggers the
 * unhandled access violation so device tests can verify both that Wine logs the
 * crash under default WINEDEBUG and that `winedbg --auto` exits cleanly without
 * hanging the session.
 */
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <windows.h>

typedef BOOLEAN (WINAPI *PFN_RtlCreateUnicodeStringFromAsciiz)(void *dst, const char *src);
typedef HRESULT (WINAPI *PFN_D3D11CreateDevice)(
    void *adapter,
    int driver_type,
    HMODULE software,
    UINT flags,
    const UINT *feature_levels,
    UINT num_feature_levels,
    UINT sdk_version,
    void **device,
    UINT *feature_level,
    void **context);

static volatile uintptr_t bad_addr = 0x10;

static void write_armed_log(const char *log_path, const char *mode, const char *target)
{
    if (!log_path) return;
    FILE *f = fopen(log_path, "wb");
    if (!f) return;
    if (target) {
        fprintf(f, "CRASH_ARMED arch=%s mode=%s target=%s pid=%lu\n",
                sizeof(void *) == 8 ? "x64" : "x86",
                mode,
                target,
                (unsigned long)GetCurrentProcessId());
    } else {
        fprintf(f, "CRASH_ARMED arch=%s mode=%s pid=%lu\n",
                sizeof(void *) == 8 ? "x64" : "x86",
                mode,
                (unsigned long)GetCurrentProcessId());
    }
    fflush(f);
    fclose(f);
}

static void trigger_ec_ntdll_av(const char *log_path, const char *mode)
{
    HMODULE ntdll = GetModuleHandleA("ntdll.dll");
    PFN_RtlCreateUnicodeStringFromAsciiz pfn = ntdll
        ? (PFN_RtlCreateUnicodeStringFromAsciiz)(void *)GetProcAddress(
              ntdll, "RtlCreateUnicodeStringFromAsciiz")
        : NULL;

    if (pfn) {
        write_armed_log(log_path, mode, "ntdll!RtlCreateUnicodeStringFromAsciiz");
        /*
         * Calls from x64/x86 guest code across the ARM64EC exit thunk into
         * non-leaf ARM64EC ntdll code, which dereferences bad_addr (0x10)
         * without catching SEH.
         */
        pfn((void *)(uintptr_t)bad_addr, "amphora-ec-av");
    }

    /* Fallback if export unexpectedly unavailable or returned without faulting. */
    write_armed_log(log_path, mode, "fallback-guest-av");
    *(volatile int *)bad_addr = 0x42;
}

static void trigger_ec_d3d11_av(const char *log_path)
{
    HMODULE d3d11 = LoadLibraryA("d3d11.dll");
    PFN_D3D11CreateDevice pfn = d3d11
        ? (PFN_D3D11CreateDevice)(void *)GetProcAddress(d3d11, "D3D11CreateDevice")
        : NULL;

    if (pfn) {
        void *dev = NULL;
        write_armed_log(log_path, "ec-d3d11", "d3d11!D3D11CreateDevice");
        /* D3D_DRIVER_TYPE_UNKNOWN = 0, D3D11_SDK_VERSION = 7. */
        pfn((void *)(uintptr_t)bad_addr, 0, NULL, 0, NULL, 0, 7, &dev, NULL, NULL);
    }

    /* Fallback to ntdll ARM64EC AV if d3d11.dll could not be loaded or rejected early. */
    trigger_ec_ntdll_av(log_path, "ec-d3d11");
}

int main(int argc, char **argv)
{
    const char *log_path = NULL;
    const char *mode = "av";

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--log") == 0 && i + 1 < argc) {
            log_path = argv[++i];
        } else if (strcmp(argv[i], "--mode") == 0 && i + 1 < argc) {
            mode = argv[++i];
        }
    }

    /* Bypass MinGW CRT's default SIGSEGV handler so Wine's UnhandledExceptionFilter runs. */
    SetUnhandledExceptionFilter(NULL);

    if (strcmp(mode, "ec-av") == 0) {
        trigger_ec_ntdll_av(log_path, "ec-av");
        return 0;
    }
    if (strcmp(mode, "ec-d3d11") == 0) {
        trigger_ec_d3d11_av(log_path);
        return 0;
    }

    write_armed_log(log_path, "av", NULL);

    /* Deliberate unhandled access violation: must not be caught by SEH/VEH. */
    *(volatile int *)bad_addr = 0x42;
    return 0;
}

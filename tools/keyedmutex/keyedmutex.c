/*
 * DX11 Dual-Device Shared KeyedMutex Pixel Probe (64-bit).
 *
 * Tests IDXGIKeyedMutex correctness across two independent ID3D11Devices on
 * the same DXGI adapter (targeting DXVK + Wine ARM64EC / Android):
 *   1. Create Device A & Device B on adapter 0 (D3D11, FL 11_0)
 *   2. Create 64x64 R8G8B8A8_UNORM SHARED_KEYEDMUTEX texture on A, open on B
 *   3. Clear-only handoff WITHOUT explicit app Flush (catches deferred-clear bug)
 *   4. Multi-round A->B->A ping-pong (explicit 2-round check + --rounds N,
 *      default 200) alternating ClearRenderTargetView & UpdateSubresource
 *      without explicit Flush (catches Frame-2 deadlock & stale-frame reads)
 *   5. API edge semantics: wrong key -> WAIT_TIMEOUT, 0ms non-blocking,
 *      duplicate AcquireSync, unowned ReleaseSync -> error / DXGI_ERROR_INVALID_CALL
 *   6. NT shared handle guard (SHARED_NTHANDLE | SHARED_KEYEDMUTEX via
 *      ID3D11Device1 / IDXGIResource1::CreateSharedHandle): clean success or
 *      clean error HRESULT with zero crash/AV
 *
 * Usage:
 *   keyedmutex64.exe [--log <path>] [--rounds N] [--watchdog-ms M]
 */
#define COBJMACROS
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <d3d11_1.h>
#include <dxgi1_2.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define TEX_W 64u
#define TEX_H 64u
#define DEFAULT_ROUNDS 200
#define DEFAULT_WATCHDOG_MS 20000u

static FILE *g_log = NULL;
static CRITICAL_SECTION g_log_cs;
static int g_cs_init = 0;
static volatile LONG g_fails = 0;
static HANDLE g_done_event = NULL;
static DWORD g_watchdog_ms = DEFAULT_WATCHDOG_MS;
static volatile const char *g_step = "init";

static void log_line(const char *fmt, ...)
{
    char buf[512];
    va_list ap;

    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);

    if (g_cs_init) EnterCriticalSection(&g_log_cs);
    printf("%s\n", buf);
    fflush(stdout);
    if (g_log) {
        fprintf(g_log, "%s\n", buf);
        fflush(g_log);
    }
    if (g_cs_init) LeaveCriticalSection(&g_log_cs);
}

static void record_step(int ok, const char *name, const char *fmt, ...)
{
    char detail[384];
    va_list ap;

    va_start(ap, fmt);
    vsnprintf(detail, sizeof(detail), fmt, ap);
    va_end(ap);

    if (!ok) InterlockedIncrement(&g_fails);
    log_line("%s %s: %s", ok ? "PASS" : "FAIL", name, detail);
}

static DWORD WINAPI watchdog_proc(LPVOID arg)
{
    (void)arg;
    if (WaitForSingleObject(g_done_event, g_watchdog_ms) == WAIT_TIMEOUT) {
        const char *step = (const char *)g_step;
        if (g_cs_init) TryEnterCriticalSection(&g_log_cs);
        printf("FAIL watchdog: timeout after %lu ms at step=%s\n",
               (unsigned long)g_watchdog_ms, step ? step : "unknown");
        printf("RESULT FAIL watchdog timeout\n");
        fflush(stdout);
        if (g_log) {
            fprintf(g_log, "FAIL watchdog: timeout after %lu ms at step=%s\n",
                    (unsigned long)g_watchdog_ms, step ? step : "unknown");
            fprintf(g_log, "RESULT FAIL watchdog timeout\n");
            fflush(g_log);
            fclose(g_log);
            g_log = NULL;
        }
        ExitProcess(2);
    }
    return 0;
}

static void make_solid_pattern(uint32_t *buf, uint8_t r, uint8_t g, uint8_t b, uint8_t a)
{
    uint32_t px = (uint32_t)r | ((uint32_t)g << 8) | ((uint32_t)b << 16) | ((uint32_t)a << 24);
    for (unsigned i = 0; i < TEX_W * TEX_H; i++) {
        buf[i] = px;
    }
}

static void make_marker_pattern(uint32_t *buf, unsigned round, int from_b)
{
    for (unsigned y = 0; y < TEX_H; y++) {
        for (unsigned x = 0; x < TEX_W; x++) {
            uint8_t r, g, b, a = 0xFF;
            if (!from_b) {
                r = (uint8_t)((round * 13u + x * 3u + 17u) & 0xFFu);
                g = (uint8_t)((round * 29u + y * 5u + 41u) & 0xFFu);
                b = (uint8_t)((round * 7u + (x ^ y) + 0xA5u) & 0xFFu);
            } else {
                r = (uint8_t)((round * 19u + y * 3u + 0x5Au) & 0xFFu);
                g = (uint8_t)((round * 43u + x * 5u + 0x23u) & 0xFFu);
                b = (uint8_t)((round * 11u + ((x + y) & 0xFFu) + 0x3Cu) & 0xFFu);
            }
            buf[y * TEX_W + x] = (uint32_t)r | ((uint32_t)g << 8) |
                                 ((uint32_t)b << 16) | ((uint32_t)a << 24);
        }
    }
}

static int readback_and_verify(
    ID3D11DeviceContext *ctx,
    ID3D11Texture2D *src_tex,
    ID3D11Texture2D *staging_tex,
    const uint32_t *expected,
    char *err_buf,
    size_t err_cap)
{
    D3D11_MAPPED_SUBRESOURCE mapped;
    HRESULT hr;

    ID3D11DeviceContext_CopyResource(ctx, (ID3D11Resource *)staging_tex, (ID3D11Resource *)src_tex);
    memset(&mapped, 0, sizeof(mapped));
    hr = ID3D11DeviceContext_Map(ctx, (ID3D11Resource *)staging_tex, 0, D3D11_MAP_READ, 0, &mapped);
    if (FAILED(hr)) {
        snprintf(err_buf, err_cap, "Map failed hr=0x%08lx", (unsigned long)hr);
        return 0;
    }

    int ok = 1;
    for (unsigned y = 0; y < TEX_H && ok; y++) {
        const uint8_t *row = (const uint8_t *)mapped.pData + (size_t)y * mapped.RowPitch;
        for (unsigned x = 0; x < TEX_W; x++) {
            uint32_t exp = expected[y * TEX_W + x];
            uint32_t got = (uint32_t)row[x * 4 + 0] |
                           ((uint32_t)row[x * 4 + 1] << 8) |
                           ((uint32_t)row[x * 4 + 2] << 16) |
                           ((uint32_t)row[x * 4 + 3] << 24);
            if (got != exp) {
                snprintf(err_buf, err_cap,
                         "pixel(%u,%u) got=(%02x,%02x,%02x,%02x) exp=(%02x,%02x,%02x,%02x)",
                         x, y,
                         (unsigned)(got & 0xFFu), (unsigned)((got >> 8) & 0xFFu),
                         (unsigned)((got >> 16) & 0xFFu), (unsigned)((got >> 24) & 0xFFu),
                         (unsigned)(exp & 0xFFu), (unsigned)((exp >> 8) & 0xFFu),
                         (unsigned)((exp >> 16) & 0xFFu), (unsigned)((exp >> 24) & 0xFFu));
                ok = 0;
                break;
            }
        }
    }

    ID3D11DeviceContext_Unmap(ctx, (ID3D11Resource *)staging_tex, 0);
    return ok;
}

static void test_nt_shared_handle_guard(
    ID3D11Device *devA,
    ID3D11DeviceContext *ctxA,
    ID3D11Device *devB,
    ID3D11DeviceContext *ctxB,
    ID3D11Texture2D *stagingB)
{
    ID3D11Device1 *devA1 = NULL, *devB1 = NULL;
    ID3D11Texture2D *ntTexA = NULL, *ntTexB = NULL;
    IDXGIResource1 *resA1 = NULL;
    IDXGIKeyedMutex *kmA = NULL, *kmB = NULL;
    ID3D11RenderTargetView *rtvA = NULL;
    HANDLE ntHandle = NULL;
    HRESULT hr;

    g_step = "nt_handle_qi";
    hr = ID3D11Device_QueryInterface(devA, &IID_ID3D11Device1, (void **)&devA1);
    if (FAILED(hr)) {
        record_step(1, "nt_shared_handle_guard",
                    "QI ID3D11Device1 on A returned hr=0x%08lx (clean unsupported)", (unsigned long)hr);
        return;
    }
    hr = ID3D11Device_QueryInterface(devB, &IID_ID3D11Device1, (void **)&devB1);
    if (FAILED(hr)) {
        record_step(1, "nt_shared_handle_guard",
                    "QI ID3D11Device1 on B returned hr=0x%08lx (clean unsupported)", (unsigned long)hr);
        goto cleanup;
    }

    D3D11_TEXTURE2D_DESC desc;
    memset(&desc, 0, sizeof(desc));
    desc.Width = TEX_W;
    desc.Height = TEX_H;
    desc.MipLevels = 1;
    desc.ArraySize = 1;
    desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    desc.SampleDesc.Count = 1;
    desc.Usage = D3D11_USAGE_DEFAULT;
    desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    desc.MiscFlags = D3D11_RESOURCE_MISC_SHARED_NTHANDLE | D3D11_RESOURCE_MISC_SHARED_KEYEDMUTEX;

    g_step = "nt_handle_create_tex";
    hr = ID3D11Device_CreateTexture2D(devA, &desc, NULL, &ntTexA);
    if (FAILED(hr)) {
        record_step(1, "nt_shared_handle_guard",
                    "CreateTexture2D(NTHANDLE|KEYEDMUTEX) returned clean error hr=0x%08lx", (unsigned long)hr);
        goto cleanup;
    }

    g_step = "nt_handle_qi_res1";
    hr = ID3D11Texture2D_QueryInterface(ntTexA, &IID_IDXGIResource1, (void **)&resA1);
    if (FAILED(hr)) {
        record_step(1, "nt_shared_handle_guard",
                    "QI IDXGIResource1 returned clean error hr=0x%08lx", (unsigned long)hr);
        goto cleanup;
    }

    g_step = "nt_handle_create_shared";
    hr = IDXGIResource1_CreateSharedHandle(
        resA1, NULL, DXGI_SHARED_RESOURCE_READ | DXGI_SHARED_RESOURCE_WRITE, NULL, &ntHandle);
    if (FAILED(hr) || !ntHandle) {
        record_step(1, "nt_shared_handle_guard",
                    "CreateSharedHandle returned clean error hr=0x%08lx handle=%p",
                    (unsigned long)hr, ntHandle);
        goto cleanup;
    }

    g_step = "nt_handle_open";
    hr = ID3D11Device1_OpenSharedResource1(devB1, ntHandle, &IID_ID3D11Texture2D, (void **)&ntTexB);
    if (FAILED(hr) || !ntTexB) {
        record_step(1, "nt_shared_handle_guard",
                    "OpenSharedResource1 returned clean error hr=0x%08lx", (unsigned long)hr);
        goto cleanup;
    }

    /* Full NT handle path succeeded: verify a basic keyed-mutex pixel handoff too. */
    hr = ID3D11Texture2D_QueryInterface(ntTexA, &IID_IDXGIKeyedMutex, (void **)&kmA);
    if (SUCCEEDED(hr)) hr = ID3D11Texture2D_QueryInterface(ntTexB, &IID_IDXGIKeyedMutex, (void **)&kmB);
    if (SUCCEEDED(hr)) hr = ID3D11Device_CreateRenderTargetView(devA, (ID3D11Resource *)ntTexA, NULL, &rtvA);
    if (FAILED(hr)) {
        record_step(1, "nt_shared_handle_guard",
                    "NT handle setup returned clean error hr=0x%08lx", (unsigned long)hr);
        goto cleanup;
    }

    g_step = "nt_handle_handoff";
    hr = IDXGIKeyedMutex_AcquireSync(kmA, 0, 5000);
    if (hr != S_OK) {
        record_step(0, "nt_shared_handle_guard", "NT AcquireSync(A,0) failed hr=0x%08lx", (unsigned long)hr);
        goto cleanup;
    }
    const float clear_rgba[4] = { 0x44 / 255.0f, 0xCC / 255.0f, 0x88 / 255.0f, 1.0f };
    ID3D11DeviceContext_ClearRenderTargetView(ctxA, rtvA, clear_rgba);
    hr = IDXGIKeyedMutex_ReleaseSync(kmA, 1);
    if (hr != S_OK) {
        record_step(0, "nt_shared_handle_guard", "NT ReleaseSync(A,1) failed hr=0x%08lx", (unsigned long)hr);
        goto cleanup;
    }

    hr = IDXGIKeyedMutex_AcquireSync(kmB, 1, 5000);
    if (hr != S_OK) {
        record_step(0, "nt_shared_handle_guard", "NT AcquireSync(B,1) failed hr=0x%08lx", (unsigned long)hr);
        goto cleanup;
    }
    uint32_t expected[TEX_W * TEX_H];
    char err_buf[160];
    make_solid_pattern(expected, 0x44, 0xCC, 0x88, 0xFF);
    int px_ok = readback_and_verify(ctxB, ntTexB, stagingB, expected, err_buf, sizeof(err_buf));
    HRESULT rel_hr = IDXGIKeyedMutex_ReleaseSync(kmB, 0);
    if (px_ok) {
        record_step(rel_hr == S_OK, "nt_shared_handle_guard",
                    "NT handle Create+Open+Clear handoff succeeded (rel=0x%08lx)",
                    (unsigned long)rel_hr);
    } else {
        record_step(0, "nt_shared_handle_guard",
                    "NT handle pixel mismatch: %s (rel=0x%08lx)",
                    err_buf, (unsigned long)rel_hr);
    }

cleanup:
    if (rtvA) ID3D11RenderTargetView_Release(rtvA);
    if (kmB) IDXGIKeyedMutex_Release(kmB);
    if (kmA) IDXGIKeyedMutex_Release(kmA);
    if (ntTexB) ID3D11Texture2D_Release(ntTexB);
    if (ntHandle) CloseHandle(ntHandle);
    if (resA1) IDXGIResource1_Release(resA1);
    if (ntTexA) ID3D11Texture2D_Release(ntTexA);
    if (devB1) ID3D11Device1_Release(devB1);
    if (devA1) ID3D11Device1_Release(devA1);
}

int main(int argc, char **argv)
{
    const char *log_path = NULL;
    int rounds = DEFAULT_ROUNDS;

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--log") == 0 && i + 1 < argc) {
            log_path = argv[++i];
        } else if (strcmp(argv[i], "--rounds") == 0 && i + 1 < argc) {
            rounds = atoi(argv[++i]);
            if (rounds < 2) rounds = 2;
        } else if (strcmp(argv[i], "--watchdog-ms") == 0 && i + 1 < argc) {
            long ms = atol(argv[++i]);
            if (ms >= 1000) g_watchdog_ms = (DWORD)ms;
        }
    }

    InitializeCriticalSection(&g_log_cs);
    g_cs_init = 1;

    if (log_path) {
        g_log = fopen(log_path, "wb");
    }

    g_done_event = CreateEventA(NULL, TRUE, FALSE, NULL);
    HANDLE watchdog_thread = CreateThread(NULL, 0, watchdog_proc, NULL, 0, NULL);

    log_line("keyedmutex probe start (rounds=%d watchdog_ms=%lu)",
             rounds, (unsigned long)g_watchdog_ms);

    IDXGIFactory1 *factory = NULL;
    IDXGIAdapter1 *adapter = NULL;
    ID3D11Device *devA = NULL, *devB = NULL;
    ID3D11DeviceContext *ctxA = NULL, *ctxB = NULL;
    ID3D11Texture2D *texA = NULL, *texB = NULL;
    ID3D11Texture2D *stagingA = NULL, *stagingB = NULL;
    ID3D11RenderTargetView *rtvA = NULL, *rtvB = NULL;
    IDXGIResource *resA = NULL;
    IDXGIKeyedMutex *kmA = NULL, *kmB = NULL;
    HANDLE sharedHandle = NULL;
    uint32_t *expected = NULL;
    uint32_t *upload_buf = NULL;
    HRESULT hr;

    /* 1. Create Device A & Device B on the same DXGI adapter (D3D11, FL 11_0). */
    g_step = "create_factory";
    hr = CreateDXGIFactory1(&IID_IDXGIFactory1, (void **)&factory);
    if (FAILED(hr) || !factory) {
        record_step(0, "create_devices", "CreateDXGIFactory1 failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }

    g_step = "enum_adapter";
    hr = IDXGIFactory1_EnumAdapters1(factory, 0, &adapter);
    if (FAILED(hr) || !adapter) {
        record_step(0, "create_devices", "EnumAdapters1(0) failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }

    DXGI_ADAPTER_DESC1 adesc;
    memset(&adesc, 0, sizeof(adesc));
    IDXGIAdapter1_GetDesc1(adapter, &adesc);
    char adapter_name[128];
    WideCharToMultiByte(CP_UTF8, 0, adesc.Description, -1, adapter_name, sizeof(adapter_name), NULL, NULL);

    const D3D_FEATURE_LEVEL req_fl = D3D_FEATURE_LEVEL_11_0;
    D3D_FEATURE_LEVEL flA = 0, flB = 0;

    g_step = "create_device_a";
    hr = D3D11CreateDevice(
        (IDXGIAdapter *)adapter, D3D_DRIVER_TYPE_UNKNOWN, NULL, 0,
        &req_fl, 1, D3D11_SDK_VERSION, &devA, &flA, &ctxA);
    if (FAILED(hr) || !devA || !ctxA) {
        record_step(0, "create_devices", "D3D11CreateDevice(A) failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }

    g_step = "create_device_b";
    hr = D3D11CreateDevice(
        (IDXGIAdapter *)adapter, D3D_DRIVER_TYPE_UNKNOWN, NULL, 0,
        &req_fl, 1, D3D11_SDK_VERSION, &devB, &flB, &ctxB);
    if (FAILED(hr) || !devB || !ctxB) {
        record_step(0, "create_devices", "D3D11CreateDevice(B) failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }
    record_step(flA >= D3D_FEATURE_LEVEL_11_0 && flB >= D3D_FEATURE_LEVEL_11_0,
                "create_devices",
                "adapter=\"%s\" flA=0x%x flB=0x%x",
                adapter_name, (unsigned)flA, (unsigned)flB);

    /* 2. Create 64x64 R8G8B8A8_UNORM SHARED_KEYEDMUTEX texture on A, open on B. */
    D3D11_TEXTURE2D_DESC tdesc;
    memset(&tdesc, 0, sizeof(tdesc));
    tdesc.Width = TEX_W;
    tdesc.Height = TEX_H;
    tdesc.MipLevels = 1;
    tdesc.ArraySize = 1;
    tdesc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    tdesc.SampleDesc.Count = 1;
    tdesc.Usage = D3D11_USAGE_DEFAULT;
    tdesc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    tdesc.MiscFlags = D3D11_RESOURCE_MISC_SHARED_KEYEDMUTEX;

    g_step = "create_shared_tex";
    hr = ID3D11Device_CreateTexture2D(devA, &tdesc, NULL, &texA);
    if (FAILED(hr) || !texA) {
        record_step(0, "open_shared_keyedmutex", "CreateTexture2D(A) failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }

    hr = ID3D11Texture2D_QueryInterface(texA, &IID_IDXGIResource, (void **)&resA);
    if (FAILED(hr) || !resA) {
        record_step(0, "open_shared_keyedmutex", "QI IDXGIResource failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }

    hr = IDXGIResource_GetSharedHandle(resA, &sharedHandle);
    if (FAILED(hr) || !sharedHandle) {
        record_step(0, "open_shared_keyedmutex", "GetSharedHandle failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }

    hr = ID3D11Texture2D_QueryInterface(texA, &IID_IDXGIKeyedMutex, (void **)&kmA);
    if (FAILED(hr) || !kmA) {
        record_step(0, "open_shared_keyedmutex", "QI IDXGIKeyedMutex(A) failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }

    g_step = "open_shared_tex";
    hr = ID3D11Device_OpenSharedResource(devB, sharedHandle, &IID_ID3D11Texture2D, (void **)&texB);
    if (FAILED(hr) || !texB) {
        record_step(0, "open_shared_keyedmutex", "OpenSharedResource(B) failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }

    hr = ID3D11Texture2D_QueryInterface(texB, &IID_IDXGIKeyedMutex, (void **)&kmB);
    if (FAILED(hr) || !kmB) {
        record_step(0, "open_shared_keyedmutex", "QI IDXGIKeyedMutex(B) failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }

    hr = ID3D11Device_CreateRenderTargetView(devA, (ID3D11Resource *)texA, NULL, &rtvA);
    if (SUCCEEDED(hr)) hr = ID3D11Device_CreateRenderTargetView(devB, (ID3D11Resource *)texB, NULL, &rtvB);
    if (FAILED(hr)) {
        record_step(0, "open_shared_keyedmutex", "CreateRenderTargetView failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }

    D3D11_TEXTURE2D_DESC sdesc;
    memset(&sdesc, 0, sizeof(sdesc));
    sdesc.Width = TEX_W;
    sdesc.Height = TEX_H;
    sdesc.MipLevels = 1;
    sdesc.ArraySize = 1;
    sdesc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    sdesc.SampleDesc.Count = 1;
    sdesc.Usage = D3D11_USAGE_STAGING;
    sdesc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;

    hr = ID3D11Device_CreateTexture2D(devA, &sdesc, NULL, &stagingA);
    if (SUCCEEDED(hr)) hr = ID3D11Device_CreateTexture2D(devB, &sdesc, NULL, &stagingB);
    if (FAILED(hr)) {
        record_step(0, "open_shared_keyedmutex", "CreateTexture2D(staging) failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }
    record_step(1, "open_shared_keyedmutex", "handle=%p %ux%u R8G8B8A8_UNORM", sharedHandle, TEX_W, TEX_H);

    expected = (uint32_t *)malloc(TEX_W * TEX_H * sizeof(uint32_t));
    upload_buf = (uint32_t *)malloc(TEX_W * TEX_H * sizeof(uint32_t));
    if (!expected || !upload_buf) {
        record_step(0, "alloc_buffers", "out of memory");
        goto done;
    }

    /* 3. Clear-only handoff WITHOUT explicit app Flush (catches deferred-clear bug). */
    g_step = "clear_handoff_acquire_a";
    hr = IDXGIKeyedMutex_AcquireSync(kmA, 0, 5000);
    if (hr != S_OK) {
        record_step(0, "clear_handoff_no_flush", "AcquireSync(A,0) failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }
    const float clear0[4] = { 0x20 / 255.0f, 0x80 / 255.0f, 0xE0 / 255.0f, 1.0f };
    ID3D11DeviceContext_ClearRenderTargetView(ctxA, rtvA, clear0);
    /* Deliberately NO ctxA->Flush() before ReleaseSync! */
    g_step = "clear_handoff_release_a";
    hr = IDXGIKeyedMutex_ReleaseSync(kmA, 1);
    if (hr != S_OK) {
        record_step(0, "clear_handoff_no_flush", "ReleaseSync(A,1) failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }

    g_step = "clear_handoff_acquire_b";
    hr = IDXGIKeyedMutex_AcquireSync(kmB, 1, 5000);
    if (hr != S_OK) {
        record_step(0, "clear_handoff_no_flush", "AcquireSync(B,1) failed hr=0x%08lx", (unsigned long)hr);
        goto done;
    }
    char err_buf[160];
    make_solid_pattern(expected, 0x20, 0x80, 0xE0, 0xFF);
    int clear_ok = readback_and_verify(ctxB, texB, stagingB, expected, err_buf, sizeof(err_buf));
    g_step = "clear_handoff_release_b";
    hr = IDXGIKeyedMutex_ReleaseSync(kmB, 0);
    if (!clear_ok) {
        record_step(0, "clear_handoff_no_flush", "mismatch: %s (rel=0x%08lx)", err_buf, (unsigned long)hr);
    } else if (hr != S_OK) {
        record_step(0, "clear_handoff_no_flush", "ReleaseSync(B,0) failed hr=0x%08lx", (unsigned long)hr);
    } else {
        record_step(1, "clear_handoff_no_flush", "64x64 exact RGBA=(0x20,0x80,0xE0,0xFF) without app Flush");
    }

    /* 4. Multi-round A->B->A ping-pong (2-round check + full --rounds N). */
    UINT64 cur_key = 0;
    DWORD t0 = GetTickCount();
    int round_ok = 1;
    char round_err[256];
    round_err[0] = '\0';

    for (int r = 0; r < rounds; r++) {
        /* Phase A -> B */
        g_step = (r == 1) ? "round2_acquire_a" : "pingpong_acquire_a";
        hr = IDXGIKeyedMutex_AcquireSync(kmA, cur_key, 5000);
        if (hr != S_OK) {
            snprintf(round_err, sizeof(round_err),
                     "round=%d A->B AcquireSync(A,%llu) hr=0x%08lx",
                     r, (unsigned long long)cur_key, (unsigned long)hr);
            round_ok = 0;
            break;
        }

        if ((r & 1) == 0) {
            uint8_t cr = (uint8_t)((r * 37 + 17) & 0xFF);
            uint8_t cg = (uint8_t)((r * 73 + 53) & 0xFF);
            uint8_t cb = (uint8_t)((r * 113 + 91) & 0xFF);
            const float rgba[4] = { cr / 255.0f, cg / 255.0f, cb / 255.0f, 1.0f };
            ID3D11DeviceContext_ClearRenderTargetView(ctxA, rtvA, rgba);
            make_solid_pattern(expected, cr, cg, cb, 0xFF);
        } else {
            make_marker_pattern(upload_buf, (unsigned)r, 0);
            ID3D11DeviceContext_UpdateSubresource(
                ctxA, (ID3D11Resource *)texA, 0, NULL, upload_buf, TEX_W * 4u, 0);
            memcpy(expected, upload_buf, TEX_W * TEX_H * sizeof(uint32_t));
        }

        g_step = "pingpong_release_a";
        hr = IDXGIKeyedMutex_ReleaseSync(kmA, cur_key + 1);
        if (hr != S_OK) {
            snprintf(round_err, sizeof(round_err),
                     "round=%d A->B ReleaseSync(A,%llu) hr=0x%08lx",
                     r, (unsigned long long)(cur_key + 1), (unsigned long)hr);
            round_ok = 0;
            break;
        }

        g_step = "pingpong_acquire_b";
        hr = IDXGIKeyedMutex_AcquireSync(kmB, cur_key + 1, 5000);
        if (hr != S_OK) {
            snprintf(round_err, sizeof(round_err),
                     "round=%d A->B AcquireSync(B,%llu) hr=0x%08lx",
                     r, (unsigned long long)(cur_key + 1), (unsigned long)hr);
            round_ok = 0;
            break;
        }

        if (!readback_and_verify(ctxB, texB, stagingB, expected, err_buf, sizeof(err_buf))) {
            snprintf(round_err, sizeof(round_err), "round=%d A->B (%s) %s",
                     r, (r & 1) == 0 ? "Clear" : "UpdateSubresource", err_buf);
            IDXGIKeyedMutex_ReleaseSync(kmB, cur_key + 2);
            cur_key += 2;
            round_ok = 0;
            break;
        }

        /* Phase B -> A (opposite write method to A->B) */
        if ((r & 1) == 0) {
            make_marker_pattern(upload_buf, (unsigned)r, 1);
            ID3D11DeviceContext_UpdateSubresource(
                ctxB, (ID3D11Resource *)texB, 0, NULL, upload_buf, TEX_W * 4u, 0);
            memcpy(expected, upload_buf, TEX_W * TEX_H * sizeof(uint32_t));
        } else {
            uint8_t cr = (uint8_t)((r * 59 + 0xA1) & 0xFF);
            uint8_t cg = (uint8_t)((r * 89 + 0x37) & 0xFF);
            uint8_t cb = (uint8_t)((r * 131 + 0x6D) & 0xFF);
            const float rgba[4] = { cr / 255.0f, cg / 255.0f, cb / 255.0f, 1.0f };
            ID3D11DeviceContext_ClearRenderTargetView(ctxB, rtvB, rgba);
            make_solid_pattern(expected, cr, cg, cb, 0xFF);
        }

        g_step = "pingpong_release_b";
        hr = IDXGIKeyedMutex_ReleaseSync(kmB, cur_key + 2);
        if (hr != S_OK) {
            snprintf(round_err, sizeof(round_err),
                     "round=%d B->A ReleaseSync(B,%llu) hr=0x%08lx",
                     r, (unsigned long long)(cur_key + 2), (unsigned long)hr);
            round_ok = 0;
            break;
        }

        g_step = "pingpong_acquire_a_verify";
        hr = IDXGIKeyedMutex_AcquireSync(kmA, cur_key + 2, 5000);
        if (hr != S_OK) {
            snprintf(round_err, sizeof(round_err),
                     "round=%d B->A AcquireSync(A,%llu) hr=0x%08lx",
                     r, (unsigned long long)(cur_key + 2), (unsigned long)hr);
            round_ok = 0;
            break;
        }

        if (!readback_and_verify(ctxA, texA, stagingA, expected, err_buf, sizeof(err_buf))) {
            snprintf(round_err, sizeof(round_err), "round=%d B->A (%s) %s",
                     r, (r & 1) == 0 ? "UpdateSubresource" : "Clear", err_buf);
            IDXGIKeyedMutex_ReleaseSync(kmA, cur_key + 3);
            cur_key += 3;
            round_ok = 0;
            break;
        }

        g_step = "pingpong_release_a_end";
        hr = IDXGIKeyedMutex_ReleaseSync(kmA, cur_key + 3);
        if (hr != S_OK) {
            snprintf(round_err, sizeof(round_err),
                     "round=%d end ReleaseSync(A,%llu) hr=0x%08lx",
                     r, (unsigned long long)(cur_key + 3), (unsigned long)hr);
            round_ok = 0;
            break;
        }

        cur_key += 3;
        if (r == 1) {
            record_step(1, "multi_round_2", "2 full A->B->A rounds verified (Clear + UpdateSubresource)");
        }
    }

    DWORD dt = GetTickCount() - t0;
    if (round_ok) {
        record_step(1, "multi_round_pingpong",
                    "%d full A->B->A rounds (%d handoffs) verified in %lu ms",
                    rounds, rounds * 2, (unsigned long)dt);
    } else {
        record_step(0, "multi_round_pingpong", "%s", round_err);
    }

    /* 5. API edge semantics. */
    g_step = "edge_wrong_key";
    hr = IDXGIKeyedMutex_AcquireSync(kmB, cur_key + 999, 50);
    record_step(hr == (HRESULT)WAIT_TIMEOUT, "edge_wrong_key_timeout",
                "AcquireSync(wrong_key, 50ms) hr=0x%08lx (exp WAIT_TIMEOUT=0x00000102)",
                (unsigned long)hr);

    g_step = "edge_zero_timeout";
    DWORD zt0 = GetTickCount();
    HRESULT hr_z_wrong = IDXGIKeyedMutex_AcquireSync(kmB, cur_key + 999, 0);
    DWORD zdt1 = GetTickCount() - zt0;
    HRESULT hr_z_ok = IDXGIKeyedMutex_AcquireSync(kmA, cur_key, 0);
    DWORD zt1 = GetTickCount();
    HRESULT hr_z_busy = IDXGIKeyedMutex_AcquireSync(kmB, cur_key, 0);
    DWORD zdt2 = GetTickCount() - zt1;
    record_step(hr_z_wrong == (HRESULT)WAIT_TIMEOUT && hr_z_ok == S_OK &&
                    hr_z_busy == (HRESULT)WAIT_TIMEOUT && zdt1 < 500 && zdt2 < 500,
                "edge_zero_timeout_nonblocking",
                "wrong=0x%08lx(%lums) acquire=0x%08lx busy=0x%08lx(%lums)",
                (unsigned long)hr_z_wrong, (unsigned long)zdt1,
                (unsigned long)hr_z_ok,
                (unsigned long)hr_z_busy, (unsigned long)zdt2);

    if (hr_z_ok == S_OK) {
        g_step = "edge_dup_acquire";
        HRESULT hr_dup = IDXGIKeyedMutex_AcquireSync(kmA, cur_key, 0);
        int dup_rejected = FAILED(hr_dup) || hr_dup == (HRESULT)WAIT_TIMEOUT;
        record_step(dup_rejected, "edge_duplicate_acquire",
                    "AcquireSync(A while owned by A, 0ms) hr=0x%08lx (must not be S_OK)",
                    (unsigned long)hr_dup);

        g_step = "edge_unowned_release_b";
        HRESULT hr_unowned_b = IDXGIKeyedMutex_ReleaseSync(kmB, cur_key + 1);
        record_step(FAILED(hr_unowned_b), "edge_unowned_release_other",
                    "ReleaseSync(B while owned by A) hr=0x%08lx (exp FAILED/DXGI_ERROR_INVALID_CALL)",
                    (unsigned long)hr_unowned_b);

        g_step = "edge_release_a";
        HRESULT hr_rel_a = IDXGIKeyedMutex_ReleaseSync(kmA, cur_key + 1);
        cur_key += 1;

        g_step = "edge_unowned_release_a";
        HRESULT hr_unowned_a = IDXGIKeyedMutex_ReleaseSync(kmA, cur_key + 1);
        record_step(hr_rel_a == S_OK && FAILED(hr_unowned_a), "edge_unowned_release_idle",
                    "ReleaseSync(A valid)=0x%08lx ReleaseSync(A idle)=0x%08lx",
                    (unsigned long)hr_rel_a, (unsigned long)hr_unowned_a);
    }

    /* 6. NT shared handle guard (SHARED_NTHANDLE | SHARED_KEYEDMUTEX). */
    test_nt_shared_handle_guard(devA, ctxA, devB, ctxB, stagingB);

done:
    g_step = "cleanup";
    free(upload_buf);
    free(expected);
    if (stagingB) ID3D11Texture2D_Release(stagingB);
    if (stagingA) ID3D11Texture2D_Release(stagingA);
    if (rtvB) ID3D11RenderTargetView_Release(rtvB);
    if (rtvA) ID3D11RenderTargetView_Release(rtvA);
    if (kmB) IDXGIKeyedMutex_Release(kmB);
    if (kmA) IDXGIKeyedMutex_Release(kmA);
    if (resA) IDXGIResource_Release(resA);
    if (texB) ID3D11Texture2D_Release(texB);
    if (texA) ID3D11Texture2D_Release(texA);
    if (ctxB) ID3D11DeviceContext_Release(ctxB);
    if (devB) ID3D11Device_Release(devB);
    if (ctxA) ID3D11DeviceContext_Release(ctxA);
    if (devA) ID3D11Device_Release(devA);
    if (adapter) IDXGIAdapter1_Release(adapter);
    if (factory) IDXGIFactory1_Release(factory);

    log_line("RESULT %s (fails=%ld)", g_fails == 0 ? "PASS" : "FAIL", (long)g_fails);
    if (g_done_event) SetEvent(g_done_event);
    if (watchdog_thread) {
        WaitForSingleObject(watchdog_thread, 1000);
        CloseHandle(watchdog_thread);
    }
    if (g_done_event) CloseHandle(g_done_event);
    if (g_log) {
        fclose(g_log);
        g_log = NULL;
    }
    if (g_cs_init) {
        DeleteCriticalSection(&g_log_cs);
        g_cs_init = 0;
    }
    return g_fails == 0 ? 0 : 1;
}

package build.amphora.sdk.internal.session

import android.app.ApplicationExitInfo
import build.amphora.sdk.session.SessionProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionProblemDetectorTest {
    @Test
    fun `maps only deterministic OS exit reasons and ignores normal or SDK-driven exits`() {
        assertEquals(
            SessionProblem.OutOfMemory,
            SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_LOW_MEMORY),
        )
        assertEquals(
            SessionProblem.OutOfMemory,
            SessionProblemDetector.detectFromExitReason(SessionProblemDetector.REASON_MEMORY_LIMITER),
        )
        assertEquals(
            SessionProblem.OutOfMemory,
            SessionProblemDetector.detectFromExitReason(
                ApplicationExitInfo.REASON_OTHER,
                "killed by MemoryLimiter (per-app budget)",
            ),
        )
        assertEquals("MEMORY_LIMITER", SessionProblemDetector.reasonName(SessionProblemDetector.REASON_MEMORY_LIMITER))
        assertEquals(
            SessionProblem.ProcessLimit,
            SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE),
        )
        assertEquals(
            SessionProblem.NativeCrash,
            SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_CRASH_NATIVE),
        )
        assertEquals(
            SessionProblem.Anr,
            SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_ANR),
        )
        assertNull(SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_OTHER, "unrelated"))
        assertNull(SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_OTHER, null))
        assertNull(SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_EXIT_SELF))
        assertNull(SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_SIGNALED))
        assertNull(SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_USER_REQUESTED))
    }

    @Test
    fun `detects closed-set Wine fatal literals without guessing on clean logs`() {
        assertNull(
            SessionProblemDetector.detectFromLog(
                "amphora: wine started\nfsync: up and running.\namphora: desktop 1280x720\n",
            ),
        )
        assertEquals(
            SessionProblem.AppCrash,
            SessionProblemDetector.detectFromLog(
                "wine: Unhandled page fault on write access to 00000010 at address 00401000 " +
                    "(thread 00ec), starting debugger...\n",
            ),
        )
        assertEquals(
            SessionProblem.AppCrash,
            SessionProblemDetector.detectFromLog(
                "00ec:err:seh:call_seh_handlers no unwind progress at pc 5ffcfafbc0 sp 21fd70\n" +
                    "00ec:err:seh:NtRaiseException Exception frame is not in stack limits => unable to dispatch exception.\n",
            ),
        )
        assertEquals(
            SessionProblem.MissingDll,
            SessionProblemDetector.detectFromLog(
                "0100:err:module:import_dll Library d3dx9_43.dll " +
                    "(which is needed by L\"D:\\\\game.exe\") not found\n",
            ),
        )
        assertEquals(
            SessionProblem.MissingDll,
            SessionProblemDetector.detectFromLog(
                "014c:err:module:find_forwarded_export module not found for forward " +
                    "'icuuc68.u_charsToUChars_68'\n",
            ),
        )
        assertEquals(
            SessionProblem.MissingMono,
            SessionProblemDetector.detectFromLog(
                "00f0:err:mscoree:CLRRuntimeInfo_GetRuntimeHost Wine Mono is not installed\n",
            ),
        )
        assertEquals(
            SessionProblem.VulkanFailed,
            SessionProblemDetector.detectFromLog(
                "00a0:err:vulkan:load_vulkan failed to load libvulkan_freedreno.so\n",
            ),
        )
    }

    @Test
    fun `ignores dbgcore forwarded-export crash-dump noise while keeping real missing DLLs`() {
        val dbgcoreForward =
            "02a4:err:module:find_forwarded_export module not found for forward " +
                "'dbgcore.MiniDumpWriteDump' used by L\"D:\\\\UEGame\\\\Engine\\\\Binaries\\\\ThirdParty\\\\DbgHelp\\\\dbghelp.dll\"\n"
        assertNull(SessionProblemDetector.detectFromLog(dbgcoreForward))

        val dbgcoreWide =
            "02a4:err:module:find_forwarded_export module not found for L\"dbgcore.dll\"\n"
        assertNull(SessionProblemDetector.detectFromLog(dbgcoreWide))

        val dbgcoreShort =
            "02a4:err:module:find_forwarded_export module not found for L\"dbgcore\"\n"
        assertNull(SessionProblemDetector.detectFromLog(dbgcoreShort))

        val ueCrashWithDbgcore = """
            $dbgcoreForward
            wine: Unhandled exception 0xc0000005 at address 0000000140123456 (thread 02a4), starting debugger...
        """.trimIndent()
        assertEquals(SessionProblem.AppCrash, SessionProblemDetector.detectFromLog(ueCrashWithDbgcore))

        val realForwardedWithDbgcoreInPath =
            "014c:err:module:find_forwarded_export module not found for forward " +
                "'icuuc68.u_charsToUChars_68' used by L\"D:\\\\dbgcore_test\\\\icu.dll\"\n"
        assertEquals(SessionProblem.MissingDll, SessionProblemDetector.detectFromLog(realForwardedWithDbgcoreInPath))

        val realImport =
            "0100:err:module:import_dll Library vcruntime140.dll " +
                "(which is needed by L\"D:\\\\game.exe\") not found\n"
        assertEquals(SessionProblem.MissingDll, SessionProblemDetector.detectFromLog(realImport))
    }

    @Test
    fun `prefers root-cause missing runtime over downstream crash`() {
        val log = """
            00f0:err:mscoree:CLRRuntimeInfo_GetRuntimeHost Wine Mono is not installed
            wine: Unhandled exception 0xe0434352 at address 00401000 (thread 00f0), starting debugger...
        """.trimIndent()
        assertEquals(SessionProblem.MissingMono, SessionProblemDetector.detectFromLog(log))
    }

    @Test
    fun `formats ApplicationExitInfo metadata and flags notable non-fatal OS kills`() {
        assertEquals(
            "pid 4242, pss=4508MiB, rss=4600MiB, status=9, desc=lmkd",
            SessionProblemDetector.formatExitDetail(
                pid = 4242,
                pssKb = 4508L * 1024L,
                rssKb = 4600L * 1024L,
                status = 9,
                description = "lmkd",
            ),
        )
        assertEquals(
            "pid 4242",
            SessionProblemDetector.formatExitDetail(pid = 4242, pssKb = 0L, rssKb = 0L, status = 0, description = null),
        )
        assertEquals(
            true,
            SessionProblemDetector.isNotableNonFatalExit(ApplicationExitInfo.REASON_SIGNALED, "phantom process"),
        )
        assertEquals(
            false,
            SessionProblemDetector.isNotableNonFatalExit(ApplicationExitInfo.REASON_SIGNALED, null),
        )
        assertEquals(
            false,
            SessionProblemDetector.isNotableNonFatalExit(ApplicationExitInfo.REASON_EXIT_SELF, "normal"),
        )
    }
}

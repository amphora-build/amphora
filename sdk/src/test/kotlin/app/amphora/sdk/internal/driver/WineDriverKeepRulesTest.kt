package app.amphora.sdk.internal.driver

import android.view.Surface
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards `sdk/consumer-rules.pro` against the JNI surface of `wineandroid.so`
 * (`dlls/wineandroid.drv` in the `wine-arm64ec` tree). Two bindings must survive
 * R8 minification of the host app:
 *
 * - `JNI_OnLoad` (`init.c`) finds the class by name and `RegisterNatives` binds
 *   every `wine_*` method by name and signature → the class and
 *   `native <methods>` must be kept.
 * - `wine_init` keeps a reference to the driver object; the ioctls then call its
 *   callbacks through `GetMethodID` by name and signature (`load_java_method` in
 *   `device.c`) → every callback needs its exact `public void` keep entry.
 *
 * The tables below mirror `methods[]` / `optional_methods[]` in `init.c` and the
 * `load_java_method` call sites in `device.c`; update them together.
 */
class WineDriverKeepRulesTest {
    private data class NativeEntry(
        val name: String,
        val jniSignature: String,
        val parameters: List<Class<*>>,
        val returns: Class<*>,
    )

    private data class JavaCallback(val name: String, val jniSignature: String, val parameters: List<Class<*>>)

    @Test
    fun `every native registered by JNI_OnLoad exists and all native methods are kept`() {
        val block = wineDriverKeepBlock()
        assertTrue(
            "consumer-rules.pro must keep `native <methods>` on WineDriver for RegisterNatives",
            block.contains("native <methods>"),
        )
        for (entry in REGISTERED_NATIVES) {
            val method = declared(entry.name, entry.parameters)
            assertNotNull("WineDriver is missing ${entry.name} (JNI ${entry.jniSignature})", method)
            assertTrue("${entry.name} must be a native method", Modifier.isNative(method!!.modifiers))
            assertEquals("${entry.name} return type (JNI ${entry.jniSignature})", entry.returns, method.returnType)
        }
    }

    @Test
    fun `every driver callback exists with the exact signature and is kept`() {
        val block = wineDriverKeepBlock()
        for (callback in DRIVER_CALLBACKS) {
            val method = declared(callback.name, callback.parameters)
            assertNotNull("WineDriver is missing ${callback.name} (JNI ${callback.jniSignature})", method)
            assertTrue("${callback.name} must be public for GetMethodID", Modifier.isPublic(method!!.modifiers))
            assertEquals("${callback.name} must return void (JNI ${callback.jniSignature})", VOID, method.returnType)
            val rule = "public void ${callback.name}(${callback.parameters.joinToString(", ") { it.proguardName }});"
            assertTrue("consumer-rules.pro is missing '$rule' (JNI ${callback.jniSignature})", block.contains(rule))
        }
    }

    private fun declared(name: String, parameters: List<Class<*>>): Method? =
        runCatching { DRIVER.getDeclaredMethod(name, *parameters.toTypedArray()) }.getOrNull()

    /** The member block of the `WineDriver` keep rule in `sdk/consumer-rules.pro`. */
    private fun wineDriverKeepBlock(): String {
        val rules = consumerRules()
        val head = "-keep class ${DRIVER.name} {"
        val start = rules.indexOf(head)
        assertTrue("consumer-rules.pro must keep ${DRIVER.name}", start >= 0)
        val end = rules.indexOf('}', start + head.length)
        assertTrue("the WineDriver keep must list kept members", end > start)
        return rules.substring(start, end)
    }

    private fun consumerRules(): String {
        // Unit tests run with the module dir as working dir; the second candidate
        // covers a repo-root invocation and the walk covers anything else.
        listOf(File("consumer-rules.pro"), File("sdk/consumer-rules.pro"))
            .firstOrNull(File::isFile)
            ?.let { return it.readText() }
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val file = File(dir, "sdk/consumer-rules.pro")
            if (file.isFile) return file.readText()
            dir = dir.parentFile
        }
        error("sdk/consumer-rules.pro not found under ${System.getProperty("user.dir")}")
    }

    private companion object {
        val DRIVER: Class<*> = WineDriver::class.java

        val INT: Class<*> = Int::class.java
        val BOOLEAN: Class<*> = Boolean::class.java
        val INT_ARRAY: Class<*> = IntArray::class.java
        val LONG_ARRAY: Class<*> = LongArray::class.java
        val STRING: Class<*> = String::class.java
        val SURFACE: Class<*> = Surface::class.java
        val VOID: Class<*> = Void.TYPE

        fun ints(count: Int): List<Class<*>> = List(count) { INT }

        /** `methods[]` then `optional_methods[]` registered on WineDriver in `init.c`'s `JNI_OnLoad`. */
        val REGISTERED_NATIVES = listOf(
            NativeEntry("wine_desktop_changed", "(II)V", ints(2), VOID),
            NativeEntry("wine_config_changed", "(I)V", ints(1), VOID),
            NativeEntry("wine_surface_changed", "(ILandroid/view/Surface;Z)V", listOf(INT, SURFACE, BOOLEAN), VOID),
            NativeEntry("wine_motion_event", "(IIIIII)Z", ints(6), BOOLEAN),
            NativeEntry("wine_relative_motion_event", "(IIIIII)Z", ints(6), BOOLEAN),
            NativeEntry("wine_keyboard_event", "(IIII)Z", ints(4), BOOLEAN),
            NativeEntry("wine_gamepad_connect", "(IIIIIILjava/lang/String;)Z", ints(6) + STRING, BOOLEAN),
            NativeEntry("wine_gamepad_disconnect", "(I)V", ints(1), VOID),
            NativeEntry("wine_gamepad_update", "(IIIIIIIIII)V", ints(10), VOID),
            NativeEntry("wine_init", "()V", emptyList(), VOID),
            // Optional in JNI_OnLoad: registration failure is cleared, but the
            // method must still survive R8 so a runtime that has it can bind it.
            NativeEntry("wine_drain_presents", "([J)I", listOf(LONG_ARRAY), INT),
        )

        /** Every `load_java_method` call site in `device.c`. */
        val DRIVER_CALLBACKS = listOf(
            JavaCallback("createDesktopView", "()V", emptyList()),
            JavaCallback("createWindow", "(IZZI)V", listOf(INT, BOOLEAN, BOOLEAN, INT)),
            JavaCallback("destroyWindow", "(I)V", ints(1)),
            JavaCallback("windowPosChanged", "(IIIIIIIIIIIIIIIII)V", ints(17)),
            JavaCallback("setParent", "(II)V", ints(2)),
            JavaCallback("setCursor", "(IIIII[I)V", ints(5) + INT_ARRAY),
            JavaCallback("setPointerCapture", "(Z)V", listOf(BOOLEAN)),
            JavaCallback("gamepadRumble", "(IIII)V", ints(4)),
            JavaCallback("framePresented", "()V", emptyList()),
        )

        val Class<*>.proguardName: String
            get() =
                when (this) {
                    INT -> "int"
                    BOOLEAN -> "boolean"
                    INT_ARRAY -> "int[]"
                    LONG_ARRAY -> "long[]"
                    else -> name
                }
    }
}

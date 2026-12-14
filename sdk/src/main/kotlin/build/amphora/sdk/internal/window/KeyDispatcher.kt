package build.amphora.sdk.internal.window

/**
 * Three-state modifier latch (`OFF -> ONCE -> LOCKED -> OFF`) modeled on desktop/tablet
 * ergonomic keyboards (e.g. DroidDeck PcKeyboard):
 * - [Off]: not held by latch.
 * - [Once]: held until the next non-modifier key press or pointer click completes, then auto-released.
 * - [Locked]: held until tapped again or cleared by [KeyDispatcher.releaseAll].
 */
internal enum class ModifierLatch {
    Off,
    Once,
    Locked,
}

/**
 * Single source of truth for synthetic Windows keyboard state across the KBM overlay,
 * radial menus, shortcut buttons, and physical gamepad-to-KBM mapping.
 *
 * Guarantees:
 * - **Reference-counted multi-source keys**: two sources holding `VK_LSHIFT` simultaneously
 *   never cut each other off when one releases; `KEY_UP` fires only when ref-count reaches 0.
 * - **Modifier-first combos with LIFO release**: simultaneous chords (`Ctrl+C`, `Shift+R`)
 *   always press modifiers before primary keys and release primary keys before modifiers.
 * - **Three-state modifier latch**: single-tap `Shift` enters [ModifierLatch.Once] and
 *   automatically releases after the next game action (click or key), double-tap locks it.
 * - **Guaranteed cleanup**: [releaseSource] and [releaseAll] cancel every pending pulse timer,
 *   clear latched modifiers, and emit `KEY_UP` for every held key on pause/focus-loss/menu-open.
 */
internal class KeyDispatcher(
    private val port: DriverPort,
    private val scheduler: PointerScheduler,
    private val tapHoldMs: Long = DEFAULT_TAP_HOLD_MS,
    private val onLatchesChanged: (Map<Int, ModifierLatch>) -> Unit = {},
) {
    private val sourceHeld = LinkedHashMap<String, MutableSet<Int>>()
    private val refCounts = HashMap<Int, Int>()
    private val latches = LinkedHashMap<Int, ModifierLatch>()
    private val pendingPulses = LinkedHashMap<Int, PendingPulse>()
    private var nextPulseId = 1

    private data class PendingPulse(
        val id: Int,
        val hwnd: Int,
        val source: String,
        val orderedRelease: List<Int>,
        var task: DelayedTask? = null,
    )

    val hasHeldKeys: Boolean get() = refCounts.isNotEmpty()

    fun isKeyHeld(vkey: Int): Boolean = (refCounts[WinVKey.normalize(vkey)] ?: 0) > 0

    fun modifierLatch(vkey: Int): ModifierLatch = latches[WinVKey.normalize(vkey)] ?: ModifierLatch.Off

    fun modifierLatchesSnapshot(): Map<Int, ModifierLatch> = latches.toMap()

    /** Presses [vkey] under [source]. Emits native `KEY_DOWN` only on `0 -> 1` ref-count transition. */
    fun keyDown(hwnd: Int, vkey: Int, source: String): Boolean {
        val vk = WinVKey.normalize(vkey)
        if (vk <= 0) return false
        val held = sourceHeld.getOrPut(source) { LinkedHashSet() }
        if (!held.add(vk)) return true
        val prev = refCounts[vk] ?: 0
        refCounts[vk] = prev + 1
        return if (prev == 0) port.vkey(hwnd, vk, down = true) else true
    }

    /** Releases [vkey] held under [source]. Emits native `KEY_UP` only when ref-count drops to 0. */
    fun keyUp(hwnd: Int, vkey: Int, source: String): Boolean {
        val vk = WinVKey.normalize(vkey)
        if (vk <= 0) return false
        val held = sourceHeld[source] ?: return true
        if (!held.remove(vk)) return true
        if (held.isEmpty()) sourceHeld.remove(source)
        val next = (refCounts[vk] ?: 1) - 1
        val ok =
            if (next <= 0) {
                refCounts.remove(vk)
                port.vkey(hwnd, vk, down = false)
            } else {
                refCounts[vk] = next
                true
            }
        if (!WinVKey.isModifier(vk)) {
            consumeOneShotModifiers(hwnd)
        }
        return ok
    }

    /** Presses a simultaneous key combo (modifiers ordered first) under [source]. */
    fun comboDown(hwnd: Int, vkeys: List<Int>, source: String): Boolean {
        val ordered = orderModifiersFirst(vkeys)
        if (ordered.isEmpty()) return false
        var ok = true
        for (vk in ordered) {
            if (!keyDown(hwnd, vk, source)) ok = false
        }
        return ok
    }

    /** Releases a simultaneous key combo in LIFO order (primary keys before modifiers) under [source]. */
    fun comboUp(hwnd: Int, vkeys: List<Int>, source: String): Boolean {
        val ordered = orderModifiersFirst(vkeys).asReversed()
        if (ordered.isEmpty()) return false
        var ok = true
        for (vk in ordered) {
            if (!keyUp(hwnd, vk, source)) ok = false
        }
        return ok
    }

    /**
     * Sends a pulse tap for one or more simultaneous keys (modifiers pressed first, primary
     * keys released before modifiers after [holdMs]). Safe across overlapping pulses and
     * cancelled cleanly by [releaseAll].
     */
    fun tapCombo(hwnd: Int, vkeys: List<Int>, holdMs: Long = tapHoldMs): Boolean {
        val ordered = orderModifiersFirst(vkeys)
        if (ordered.isEmpty()) return false
        val id = nextPulseId++
        val source = "$PULSE_SOURCE_PREFIX$id"
        var ok = true
        for (vk in ordered) {
            if (!keyDown(hwnd, vk, source)) ok = false
        }
        val releaseOrder = ordered.asReversed()
        if (holdMs <= 0L) {
            for (vk in releaseOrder) keyUp(hwnd, vk, source)
            return ok
        }
        val pulse = PendingPulse(id = id, hwnd = hwnd, source = source, orderedRelease = releaseOrder)
        pendingPulses[id] = pulse
        pulse.task =
            scheduler.schedule(holdMs) {
                val removed = pendingPulses.remove(id) ?: return@schedule
                for (vk in removed.orderedRelease) {
                    keyUp(removed.hwnd, vk, removed.source)
                }
            }
        return ok
    }

    /** Convenience single-key pulse tap. */
    fun tapKey(hwnd: Int, vkey: Int, holdMs: Long = tapHoldMs): Boolean = tapCombo(hwnd, listOf(vkey), holdMs)

    /**
     * Cycles a modifier key through [ModifierLatch.Off] -> [ModifierLatch.Once] ->
     * [ModifierLatch.Locked] -> [ModifierLatch.Off].
     */
    fun cycleModifierLatch(hwnd: Int, vkey: Int): ModifierLatch {
        val vk = WinVKey.normalize(vkey)
        val source = latchSource(vk)
        val next =
            when (latches[vk] ?: ModifierLatch.Off) {
                ModifierLatch.Off -> ModifierLatch.Once
                ModifierLatch.Once -> ModifierLatch.Locked
                ModifierLatch.Locked -> ModifierLatch.Off
            }
        if (next == ModifierLatch.Off) {
            latches.remove(vk)
            keyUp(hwnd, vk, source)
        } else {
            latches[vk] = next
            keyDown(hwnd, vk, source)
        }
        onLatchesChanged(latches.toMap())
        return next
    }

    /** Releases all [ModifierLatch.Once] modifiers while keeping [ModifierLatch.Locked] active. */
    fun consumeOneShotModifiers(hwnd: Int) {
        val toRelease = latches.entries.filter { it.value == ModifierLatch.Once }.map { it.key }
        if (toRelease.isEmpty()) return
        for (vk in toRelease) {
            latches.remove(vk)
            keyUp(hwnd, vk, latchSource(vk))
        }
        onLatchesChanged(latches.toMap())
    }

    /** Releases all [ModifierLatch.Once] and [ModifierLatch.Locked] modifiers without touching non-latch keys. */
    fun clearModifierLatches(hwnd: Int) {
        if (latches.isEmpty()) return
        val toRelease = latches.keys.toList()
        latches.clear()
        for (vk in toRelease) {
            keyUp(hwnd, vk, latchSource(vk))
        }
        onLatchesChanged(emptyMap())
    }

    /** Releases every key currently held by [source], primary keys before modifiers. */
    fun releaseSource(hwnd: Int, source: String) {
        val held = sourceHeld[source]?.toList() ?: return
        val ordered = orderModifiersFirst(held).asReversed()
        for (vk in ordered) {
            keyUp(hwnd, vk, source)
        }
    }

    /**
     * Unconditionally cancels every pending pulse timer, clears all latched modifiers, and
     * emits `KEY_UP` for every held key (primary keys first, modifiers last).
     */
    fun releaseAll(hwnd: Int) {
        for (pulse in pendingPulses.values) {
            pulse.task?.cancel()
        }
        pendingPulses.clear()

        val hadLatches = latches.isNotEmpty()
        latches.clear()
        sourceHeld.clear()

        val remaining = orderModifiersFirst(refCounts.keys.toList()).asReversed()
        refCounts.clear()
        for (vk in remaining) {
            port.vkey(hwnd, vk, down = false)
        }
        if (hadLatches) {
            onLatchesChanged(emptyMap())
        }
    }

    private fun latchSource(vk: Int): String = "$LATCH_SOURCE_PREFIX$vk"

    companion object {
        const val DEFAULT_TAP_HOLD_MS: Long = 55L
        private const val PULSE_SOURCE_PREFIX = "pulse:"
        private const val LATCH_SOURCE_PREFIX = "latch:"

        /** Deduplicates, normalizes, and sorts modifiers before non-modifier keys. */
        fun orderModifiersFirst(vkeys: List<Int>): List<Int> {
            val mods = ArrayList<Int>(2)
            val keys = ArrayList<Int>(vkeys.size)
            val seen = HashSet<Int>(vkeys.size * 2)
            for (raw in vkeys) {
                val vk = WinVKey.normalize(raw)
                if (vk <= 0 || !seen.add(vk)) continue
                if (WinVKey.isModifier(vk)) mods += vk else keys += vk
            }
            return mods + keys
        }
    }
}

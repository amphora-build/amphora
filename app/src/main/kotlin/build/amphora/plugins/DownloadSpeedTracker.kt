package build.amphora.plugins

import build.amphora.plugin.host.ActiveInstall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Live aggregate download speed curve and totals shared across Library and Catalog screens. */
data class DownloadTelemetry(
    val samplesBps: List<Long> = emptyList(),
    val currentBps: Long = 0L,
    val peakBps: Long = 0L,
    val bytesDone: Long = 0L,
    val bytesTotal: Long = 0L,
    val activeCount: Int = 0,
    /** How fast the games volume is filling (Steam's "disk" line), one entry per [samplesBps] slot. */
    val diskSamplesBps: List<Long> = emptyList(),
    val diskBps: Long = 0L,
    /** Free space on the games volume, or -1 when it could not be read. */
    val freeBytes: Long = -1L,
)

/**
 * Samples aggregate plugin install throughput at 2 Hz only while at least one install is active,
 * keeping a Steam-style rolling speed history that persists across screen navigation and drawer toggles.
 *
 * Plugins write through file descriptors the host never sees, so the disk line is read from the
 * games volume itself: the drop of its free space per second, averaged over [DISK_WINDOW] samples
 * (block allocation is bursty), never negative (a delete elsewhere frees space).
 */
class DownloadSpeedTracker(
    private val installsFlow: StateFlow<List<ActiveInstall>>,
    private val scope: CoroutineScope,
    private val freeBytes: () -> Long = { -1L },
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val _telemetry = MutableStateFlow(DownloadTelemetry())
    val telemetry: StateFlow<DownloadTelemetry> = _telemetry.asStateFlow()

    private val ring = ArrayDeque<Long>(MAX_SAMPLES)
    private val diskRing = ArrayDeque<Long>(MAX_SAMPLES)
    private val diskWindow = ArrayDeque<Long>(DISK_WINDOW)
    private var peakBps = 0L
    private var lastFree = -1L
    private var lastFreeAtMs = 0L
    private var started = false
    private var watchJob: Job? = null

    fun start() {
        if (started) return
        started = true
        watchJob =
            scope.launch {
                installsFlow
                    .map { list ->
                        val active = list.any { !it.isTerminal }
                        active to list.isEmpty()
                    }.distinctUntilChanged()
                    .collectLatest { (hasActive, isEmpty) ->
                        if (isEmpty) {
                            ring.clear()
                            diskRing.clear()
                            diskWindow.clear()
                            peakBps = 0L
                            lastFree = -1L
                            _telemetry.value = DownloadTelemetry()
                            return@collectLatest
                        }
                        if (!hasActive) {
                            recordSample(installsFlow.value, appendSpeed = false)
                            return@collectLatest
                        }
                        while (isActive) {
                            recordSample(installsFlow.value, appendSpeed = true)
                            delay(SAMPLE_INTERVAL_MS)
                        }
                    }
            }
    }

    internal fun recordSample(list: List<ActiveInstall>, appendSpeed: Boolean) {
        val active = list.filter { !it.isTerminal }
        val currentBps = active.sumOf { it.speedBps.coerceAtLeast(0L) }
        val bytesDone = active.sumOf { it.bytesDone.coerceAtLeast(0L) }
        val bytesTotal = active.sumOf { it.bytesTotal.coerceAtLeast(0L) }
        if (currentBps > peakBps) peakBps = currentBps
        val free = runCatching(freeBytes).getOrDefault(-1L)
        val now = nowMs()
        var diskBps = _telemetry.value.diskBps
        if (appendSpeed) {
            if (free >= 0L && lastFree >= 0L && now > lastFreeAtMs) {
                val written = (lastFree - free).coerceAtLeast(0L)
                if (diskWindow.size >= DISK_WINDOW) diskWindow.removeFirst()
                diskWindow.addLast(written * 1000L / (now - lastFreeAtMs))
                diskBps = diskWindow.average().toLong()
            }
            if (ring.size >= MAX_SAMPLES) ring.removeFirst()
            ring.addLast(currentBps)
            if (diskRing.size >= MAX_SAMPLES) diskRing.removeFirst()
            diskRing.addLast(diskBps)
        } else {
            diskBps = 0L
            diskWindow.clear()
        }
        if (free >= 0L) {
            lastFree = free
            lastFreeAtMs = now
        }
        _telemetry.value =
            DownloadTelemetry(
                samplesBps = ring.toList(),
                currentBps = currentBps,
                peakBps = peakBps,
                bytesDone = bytesDone,
                bytesTotal = bytesTotal,
                activeCount = active.size,
                diskSamplesBps = diskRing.toList(),
                diskBps = diskBps,
                freeBytes = free,
            )
    }

    private companion object {
        const val MAX_SAMPLES = 60
        const val SAMPLE_INTERVAL_MS = 500L
        const val DISK_WINDOW = 4
    }
}

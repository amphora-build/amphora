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
)

/**
 * Samples aggregate plugin install throughput at 2 Hz only while at least one install is active,
 * keeping a Steam-style rolling speed history that persists across screen navigation and drawer toggles.
 */
class DownloadSpeedTracker(
    private val installsFlow: StateFlow<List<ActiveInstall>>,
    private val scope: CoroutineScope,
) {
    private val _telemetry = MutableStateFlow(DownloadTelemetry())
    val telemetry: StateFlow<DownloadTelemetry> = _telemetry.asStateFlow()

    private val ring = ArrayDeque<Long>(MAX_SAMPLES)
    private var peakBps = 0L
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
                            peakBps = 0L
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

    private fun recordSample(list: List<ActiveInstall>, appendSpeed: Boolean) {
        val active = list.filter { !it.isTerminal }
        val currentBps = active.sumOf { it.speedBps.coerceAtLeast(0L) }
        val bytesDone = active.sumOf { it.bytesDone.coerceAtLeast(0L) }
        val bytesTotal = active.sumOf { it.bytesTotal.coerceAtLeast(0L) }
        if (currentBps > peakBps) peakBps = currentBps
        if (appendSpeed) {
            if (ring.size >= MAX_SAMPLES) ring.removeFirst()
            ring.addLast(currentBps)
        }
        _telemetry.value =
            DownloadTelemetry(
                samplesBps = ring.toList(),
                currentBps = currentBps,
                peakBps = peakBps,
                bytesDone = bytesDone,
                bytesTotal = bytesTotal,
                activeCount = active.size,
            )
    }

    private companion object {
        const val MAX_SAMPLES = 60
        const val SAMPLE_INTERVAL_MS = 500L
    }
}

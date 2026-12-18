package vyme.ai.agent.feature.settings.presentation

import androidx.lifecycle.ViewModel
import vyme.ai.agent.core.perf.PerfFilesInfo
import vyme.ai.agent.core.perf.PerfMonitor
import vyme.ai.agent.core.perf.PerfSample
import vyme.ai.agent.core.perf.PerfSystem
import vyme.ai.agent.core.perf.PerfTotals
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import javax.inject.Inject

/**
 * Performance panel: Directly forward the status flow of [PerfMonitor], and all operations are delegated.
 * The aggregation (module mean/peak value) is deliberately placed on the UI layer for real-time calculation - the sampling stream only changes once per second, and the calculation amount is negligible.
 * In exchange, changing the aggregation caliber does not require changing the ViewModel.
 */
@HiltViewModel
class PerfPanelViewModel @Inject constructor(
    private val perf: PerfMonitor
) : ViewModel() {

    val enabled: StateFlow<Boolean> = perf.enabled
    val module: StateFlow<String> = perf.module
    val samples: StateFlow<List<PerfSample>> = perf.samples
    val totals: StateFlow<PerfTotals> = perf.totals
    val system: StateFlow<PerfSystem> = perf.system
    val filesInfo: StateFlow<PerfFilesInfo> = perf.filesInfo

    fun setEnabled(on: Boolean) = perf.setEnabled(on)

    suspend fun exportRaw(): File = perf.exportRawFile()

    suspend fun exportCsv(): File = perf.exportSummaryCsv()

    fun clearHistory() = perf.clearHistory()
}

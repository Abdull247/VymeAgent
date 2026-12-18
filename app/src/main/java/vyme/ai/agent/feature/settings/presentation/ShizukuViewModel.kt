package vyme.ai.agent.feature.settings.presentation

import androidx.lifecycle.ViewModel
import vyme.ai.agent.feature.agent.domain.shizuku.ShizukuManager
import vyme.ai.agent.feature.agent.domain.shizuku.ShizukuState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Shizuku execution backend settings page status and operation entry. */
@HiltViewModel
class ShizukuViewModel @Inject constructor(
    private val shizukuManager: ShizukuManager
) : ViewModel() {

    val state: StateFlow<ShizukuState> = shizukuManager.state

    /** Re-detection status (such as after returning from the Shizuku app). */
    fun refresh() = shizukuManager.refreshState()

    fun requestPermission() = shizukuManager.requestPermission()

    fun openShizukuApp() = shizukuManager.openShizukuApp()
}

package vyme.ai.agent.feature.browser.presentation

import androidx.lifecycle.ViewModel
import vyme.ai.agent.feature.agent.domain.tool.browser.BrowserManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class BrowserViewModel @Inject constructor(
    val browserManager: BrowserManager
) : ViewModel()

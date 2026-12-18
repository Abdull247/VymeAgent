package vyme.ai.agent.feature.settings.presentation.component

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection

/**
 * Backward compatibility aliasing: implementation moved to [vyme.ai.agent.core.ui.rememberSheetFlingFix],
 * and automatically integrated in [vyme.ai.agent.core.ui.AdaptiveModalBottomSheet].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberSheetFlingFix(sheetState: SheetState): NestedScrollConnection =
    vyme.ai.agent.core.ui.rememberSheetFlingFix(sheetState)

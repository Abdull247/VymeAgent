package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.ui.mascot.VymeMascot
import vyme.ai.agent.core.ui.mascot.rememberMascotAnimator
import vyme.ai.agent.feature.agent.domain.memory.personal.PersonalOnboardingQuestion
import vyme.ai.agent.feature.agent.domain.memory.personal.PersonalOnboardingState

/**
 * Empty chat screen while the profile onboarding runs: the same centred mascot as [WelcomeState],
 * with the question in place of the tagline. Each question fades/slides in and the mascot reacts
 * once, so the sequence reads as a conversation and never as a form.
 */
@Composable
internal fun PersonalOnboardingWelcome(
    state: PersonalOnboardingState.Active,
    bottomReserve: Dp,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val animator = rememberMascotAnimator()
    val question = state.question

    // A small greeting on every answer: the mascot acknowledges, the screen does not jump.
    LaunchedEffect(question) {
        animator.greet()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = Spacing.xl),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            modifier = Modifier.offset(y = -(bottomReserve / 2))
        ) {
            VymeMascot(
                modifier = Modifier.size(148.dp),
                animator = animator
            )

            AnimatedContent(
                targetState = question,
                transitionSpec = {
                    (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 8 }) togetherWith
                        (fadeOut(tween(130)) + slideOutVertically(tween(130)) { -it / 8 })
                },
                label = "personal-onboarding-question"
            ) { target ->
                Text(
                    text = questionText(target, state.displayName),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = AppFonts.Display,
                        fontWeight = FontWeight.Bold,
                        fontSize = 21.sp,
                        letterSpacing = 0.4.sp
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center
                )
            }

            if (question.skippable) {
                TextButton(onClick = onSkip) {
                    Text(
                        text = stringResource(R.string.memory_onboarding_skip),
                        style = MaterialTheme.typography.labelLarge.copy(fontFamily = AppFonts.Interface),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun questionText(question: PersonalOnboardingQuestion, name: String?): String {
    if (!question.usesName) return stringResource(question.promptRes)
    val fallback = stringResource(R.string.memory_onboarding_name_fallback)
    return stringResource(question.promptRes, name?.takeIf { it.isNotBlank() } ?: fallback)
}

/**
 * Chip grid that replaces the text field inside the composer for choice questions. Lives in the
 * input bar (not on a separate page), so the send button keeps its usual place.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PersonalOnboardingChoices(
    question: PersonalOnboardingQuestion,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        question.choices.forEach { choice ->
            val isSelected = choice.value in selected
            FilterChip(
                selected = isSelected,
                onClick = { onToggle(choice.value) },
                label = {
                    Text(
                        text = stringResource(choice.labelRes),
                        style = MaterialTheme.typography.labelLarge.copy(fontFamily = AppFonts.Interface)
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                    selectedLabelColor = MaterialTheme.colorScheme.primary
                )
            )
        }
    }
}

package vyme.ai.agent.feature.onboarding.domain

import androidx.annotation.StringRes
import vyme.ai.agent.R

/**
 * The complete simulation demonstration process of starting full-link boot for the first time:
 *
 * 1. [OPEN_SIDEBAR]: The homepage focuses on the hamburger button in the upper left corner, prompting to open the sidebar.
 * 2. [ENTER_SETTINGS]: When the sidebar is expanded, focus on the "Settings" item at the bottom, prompting to enter the system settings.
 * 3. [CONFIG_PROVIDER]: The settings page focuses on the "AI Provider" management row, prompting to enter the provider list.
 * 4. [PROVIDER_ADD]: The provider list focuses on the "+" add button in the top bar, prompting to add a service provider.
 * 5. [PROVIDER_CONFIG_INFO]: The provider editing page focuses on the API Key / configuration information input area.
 * 6. [PROVIDER_FETCH_MODELS]: The provider model tab page focuses on the "Pull Model" button.
 * 7. [SIMULATE_FETCH_DIALOG]: Simulate a model pull pop-up window on the mask, display the obtained model and guide the addition.
 * 8. [OPEN_MODEL_PICKER]: Return to the homepage, focus on the model selection button, and prompt to open the panel.
 * 9. [SIMULATE_CHOOSE_MODEL]: Simulate the homepage model selection panel on the mask to demonstrate the selection of models.
 * 10. [SEND_MESSAGE]: The home page focuses on the input box at the bottom, prompting you to enter the content to send the first message to start the conversation.
 */
enum class OnboardingStep(
    val route: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val descRes: Int
) {
    OPEN_SIDEBAR(
        route = "chat",
        titleRes = R.string.onboarding_open_sidebar_title,
        descRes = R.string.onboarding_open_sidebar_desc
    ),
    ENTER_SETTINGS(
        route = "chat",
        titleRes = R.string.onboarding_enter_settings_title,
        descRes = R.string.onboarding_enter_settings_desc
    ),
    CONFIG_PROVIDER(
        route = "settings",
        titleRes = R.string.onboarding_config_provider_title,
        descRes = R.string.onboarding_config_provider_desc
    ),
    PROVIDER_ADD(
        route = "settings",
        titleRes = R.string.onboarding_provider_add_title,
        descRes = R.string.onboarding_provider_add_desc
    ),
    PROVIDER_CONFIG_INFO(
        route = "settings",
        titleRes = R.string.onboarding_provider_config_info_title,
        descRes = R.string.onboarding_provider_config_info_desc
    ),
    PROVIDER_FETCH_MODELS(
        route = "settings",
        titleRes = R.string.onboarding_provider_fetch_models_title,
        descRes = R.string.onboarding_provider_fetch_models_desc
    ),
    SIMULATE_FETCH_DIALOG(
        route = "settings",
        titleRes = R.string.onboarding_provider_select_fetched_model_title,
        descRes = R.string.onboarding_provider_select_fetched_model_desc
    ),
    OPEN_MODEL_PICKER(
        route = "chat",
        titleRes = R.string.onboarding_open_model_picker_title,
        descRes = R.string.onboarding_open_model_picker_desc
    ),
    SIMULATE_CHOOSE_MODEL(
        route = "chat",
        titleRes = R.string.onboarding_choose_model_in_sheet_title,
        descRes = R.string.onboarding_choose_model_in_sheet_desc
    ),
    SEND_MESSAGE(
        route = "chat",
        titleRes = R.string.onboarding_send_message_title,
        descRes = R.string.onboarding_send_message_desc
    );

    /** The sequence number of the current step (1-based). */
    val stepIndex: Int get() = ordinal + 1

    /** Is this the last step? */
    val isLastStep: Boolean get() = this == entries.last()

    companion object {
        val totalSteps: Int get() = entries.size
        val all: List<OnboardingStep> = entries
    }
}

package vyme.ai.agent.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.toolSafetyDataStore by preferencesDataStore(name = "tool_safety_prefs")

/**
 * Command execution authorization level (applicable to the evaluation of shell tools in BUILD mode; PLAN/ASK read-only sandbox is physically intercepted and is not affected by the level).
 * - [AUTONOMOUS]: Autonomous execution - each command is independently reviewed by the "AI command reviewer" and released directly after review;
 *   Review rejection/uncertainty/failure will all be transferred to manual review and approval (when rejecting, a danger statement given by the reviewer will be attached).
 * - [RULE_BASED]: Rule interception - command bombs that hit high-risk interception rules are manually confirmed, and other commands are automatically executed (default).
 * - [FULL_ACCESS]: Full access - all commands are executed directly, only catastrophic deletion protection is retained.
 */
enum class CommandAuthLevel { AUTONOMOUS, RULE_BASED, FULL_ACCESS }

/**
 * The persistent "Disable Security Interception" switch is turned off by default. After
 *
 * is turned on, catastrophic `rm` will occur in all modes (delete root directory, system key directory, workspace root directory, etc.)
 * will no longer intercept, all commands will be allowed, and `Shizuku` tools will no longer pop up windows one after another. Write operation of PLAN/ASK
 * The physical sandbox is not affected (that is a mode-level hard deny, not an option for this switch).
 */
@Singleton
class ToolSafetySettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val DISABLED_KEY = booleanPreferencesKey("disable_safety_interception")
        val AUTH_LEVEL_KEY = stringPreferencesKey("command_auth_level")
    }

    /** Current switch flow; falls back to false when not set (security interception is retained by default). */
    val disableSafetyInterceptionFlow: Flow<Boolean> =
        context.toolSafetyDataStore.data.map { it[DISABLED_KEY] ?: false }

    suspend fun setDisableSafetyInterception(disabled: Boolean) {
        context.toolSafetyDataStore.edit { it[DISABLED_KEY] = disabled }
    }

    /** Read the current value once (used for permission evaluation). */
    suspend fun isSafetyInterceptionDisabled(): Boolean = disableSafetyInterceptionFlow.first()

    /** Current command authorization level flow; fallback to [CommandAuthLevel.RULE_BASED] (rule interception) when not set. */
    val commandAuthLevelFlow: Flow<CommandAuthLevel> =
        context.toolSafetyDataStore.data.map { prefs ->
            prefs[AUTH_LEVEL_KEY]?.let { runCatching { CommandAuthLevel.valueOf(it) }.getOrNull() }
                ?: CommandAuthLevel.RULE_BASED
        }

    suspend fun setCommandAuthLevel(level: CommandAuthLevel) {
        context.toolSafetyDataStore.edit { it[AUTH_LEVEL_KEY] = level.name }
    }

    /** Read the current gear once (used for permission evaluation). */
    suspend fun getCommandAuthLevel(): CommandAuthLevel = commandAuthLevelFlow.first()
}
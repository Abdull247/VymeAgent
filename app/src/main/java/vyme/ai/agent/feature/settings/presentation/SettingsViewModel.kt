package vyme.ai.agent.feature.settings.presentation

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import vyme.ai.agent.core.net.AppProxy
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.core.util.LogLevel
import vyme.ai.agent.feature.agent.data.local.dao.LlmCallRecordDao
import vyme.ai.agent.feature.agent.data.local.dao.RecentCallRecord
import vyme.ai.agent.feature.agent.data.local.entity.LlmCallRecordEntity
import vyme.ai.agent.feature.agent.domain.container.ConnectionState
import vyme.ai.agent.feature.agent.domain.container.ContainerImageCatalog
import vyme.ai.agent.feature.agent.domain.container.ContainerImageEntry
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.agent.domain.container.ContainerOsDetector
import vyme.ai.agent.feature.agent.domain.container.ContainerProfile
import vyme.ai.agent.feature.agent.domain.container.RemoteSshConnection
import vyme.ai.agent.feature.agent.domain.container.RootfsSource
import vyme.ai.agent.feature.agent.domain.device.DeviceRootEngine
import vyme.ai.agent.feature.agent.domain.mcp.McpConfigRepository
import vyme.ai.agent.feature.agent.domain.mcp.McpManager
import vyme.ai.agent.feature.agent.domain.mcp.McpScope
import vyme.ai.agent.feature.agent.domain.mcp.McpServerConfig
import vyme.ai.agent.feature.agent.domain.mcp.McpServerEntry
import vyme.ai.agent.feature.agent.domain.mcp.McpServerStatus
import vyme.ai.agent.feature.agent.domain.mcp.McpToolDescriptor
import vyme.ai.agent.feature.agent.domain.model.AgentMode
import vyme.ai.agent.feature.agent.domain.permission.HighRiskRule
import vyme.ai.agent.feature.agent.domain.permission.HighRiskRulesRepository
import vyme.ai.agent.feature.agent.domain.permission.PermissionRule
import vyme.ai.agent.feature.agent.domain.permission.PermissionRulesRepository
import vyme.ai.agent.feature.agent.domain.skill.SkillConfigRepository
import vyme.ai.agent.feature.agent.domain.skill.SkillForm
import vyme.ai.agent.feature.agent.domain.skill.SkillImportError
import vyme.ai.agent.feature.agent.domain.skill.SkillImportReport
import vyme.ai.agent.feature.agent.domain.skill.SkillRepository
import vyme.ai.agent.feature.agent.domain.skill.SkillSaveError
import vyme.ai.agent.feature.agent.domain.skill.SkillScope
import vyme.ai.agent.feature.agent.domain.subagent.AgentDefinitionConfigRepository
import vyme.ai.agent.feature.agent.domain.subagent.AgentDefinitionForm
import vyme.ai.agent.feature.agent.domain.subagent.AgentDefinitionRepository
import vyme.ai.agent.feature.agent.domain.subagent.AgentDefinitionScope
import vyme.ai.agent.feature.agent.domain.subagent.AgentSaveError
import vyme.ai.agent.feature.agent.domain.subagent.InjectPart
import vyme.ai.agent.feature.agent.domain.tool.ToolRegistry
import vyme.ai.agent.feature.settings.data.remote.ModelApiService
import vyme.ai.agent.feature.settings.data.remote.ContainerImageDownloader
import vyme.ai.agent.feature.settings.data.remote.ModelMetadataService
import vyme.ai.agent.feature.settings.data.remote.ModelTestResult
import vyme.ai.agent.feature.settings.data.remote.UpdateCheckResult
import vyme.ai.agent.feature.settings.data.remote.UpdateCheckService
import vyme.ai.agent.feature.settings.data.repository.UpdateCheckSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.UpdateChannel
import dagger.hilt.android.qualifiers.ApplicationContext
import vyme.ai.agent.feature.settings.data.repository.AppThemeMode
import vyme.ai.agent.feature.settings.data.repository.ContainerSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.DownloadedImageRecord
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.CommandAuthLevel
import vyme.ai.agent.feature.settings.data.repository.CompactionModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.DefaultModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.TitleModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeRepository
import vyme.ai.agent.feature.settings.data.repository.GeneralSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.AgentSoundSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.KeepaliveSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.LanguageSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.LogSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.ReviewerModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.ContextWindowOverrideRepository
import vyme.ai.agent.feature.settings.data.repository.ProxyConfig
import vyme.ai.agent.feature.settings.data.repository.ProxySettingsRepository
import vyme.ai.agent.feature.settings.data.repository.ScreenOnSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.StartupSessionMode
import vyme.ai.agent.feature.settings.data.repository.TodoDisplayPosition
import vyme.ai.agent.feature.settings.data.repository.ThemeSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.ToolSafetySettingsRepository
import vyme.ai.agent.feature.settings.data.repository.BackgroundSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.ImageGenModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.VisionModelSettingsRepository
import vyme.ai.agent.feature.workspace.domain.model.RemoteConnection
import vyme.ai.agent.feature.workspace.domain.repository.RemoteRepository
import vyme.ai.agent.feature.settings.domain.model.AIProviderConfig
import vyme.ai.agent.feature.settings.domain.model.DashboardContext
import vyme.ai.agent.feature.settings.domain.model.ModelMetadata
import vyme.ai.agent.feature.settings.domain.model.modelMetadataKey
import vyme.ai.agent.feature.settings.domain.model.ProviderDashboardResult
import vyme.ai.agent.feature.settings.domain.model.ProviderDashboardState
import vyme.ai.agent.feature.settings.domain.service.ModelCostCalculator
import vyme.ai.agent.feature.settings.domain.service.ProviderDashboardRunner
import vyme.ai.agent.feature.settings.domain.model.ProviderType
import vyme.ai.agent.feature.settings.domain.model.ProxyType
import vyme.ai.agent.R
import vyme.ai.agent.feature.settings.domain.repository.AIProviderRepository
import vyme.ai.agent.feature.terminal.data.repository.TerminalSettings
import vyme.ai.agent.feature.terminal.data.repository.TerminalSettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed class FetchState {
    object Idle : FetchState()
    object Loading : FetchState()
    data class Success(val models: List<String>, val debugInfo: ModelTestResult? = null) : FetchState()
    data class Error(val message: String, val debugInfo: ModelTestResult? = null) : FetchState()
}

/** Complete UI status of the image download page: Idle / Downloading (progress) / Download completed (installable) / Failed. */
sealed interface ContainerImageDownloadUiState {
    data object Idle : ContainerImageDownloadUiState
    data class Downloading(
        val entryId: String,
        val name: String,
        val version: String,
        val sourceId: String,
        val bytesRead: Long,
        val totalBytes: Long
    ) : ContainerImageDownloadUiState
    data class Done(
        val entryId: String,
        val name: String,
        val version: String,
        val fileUri: String
    ) : ContainerImageDownloadUiState
    data class Error(val entryId: String, val message: String) : ContainerImageDownloadUiState
}

/** Reset the status of the container: the value is only available during reset, [deleted] is the number of deleted files and directories. */
data class ContainerResetUiState(val name: String, val deleted: Int)

/** Real machine ROOT (su) detection status: The "Command Execution Channel" page displays the status based on this and decides whether to allow switching. */
enum class RootProbeState { UNKNOWN, PROBING, AVAILABLE, UNAVAILABLE }

data class LogViewerUiState(
    val files: List<String> = emptyList(),
    val selectedFileName: String? = null,
    val filterServerName: String? = null,
    val content: String = "",
    val totalLines: Int = 0,
    val shownLines: Int = 0,
    val loading: Boolean = false,
    val error: String? = null
)

/** Check the update pop-up window status (the global pop-up window host is rendered in the AppNavigation layer of the home page, shared automatically/manually). */
sealed interface UpdateCheckUiState {
    data object Idle : UpdateCheckUiState
    data object Checking : UpdateCheckUiState
    data object UpToDate : UpdateCheckUiState
    data class NewVersion(val latestTag: String, val changelog: String) : UpdateCheckUiState
    data class Error(val message: String) : UpdateCheckUiState
}

/** Token statistical period: Determine the statistical start time and trend granularity (today = hourly granularity, the rest = day granularity). */
enum class TokenStatsPeriod(val labelRes: Int, val startMillis: (Long) -> Long) {
    TODAY(R.string.settings_token_stats_period_today, { now ->
        java.util.Calendar.getInstance().apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
    }),
    LAST_7_DAYS(R.string.settings_token_stats_period_7d, { now -> now - 7 * 86_400_000L }),
    LAST_30_DAYS(R.string.settings_token_stats_period_30d, { now -> now - 30 * 86_400_000L }),
    ALL(R.string.settings_token_stats_period_all, { 0L })
}

/** The complete UI status of the Token statistics page, which is composed of period + 5 aggregate flows. */
data class TokenStatsUiState(
    val period: TokenStatsPeriod = TokenStatsPeriod.LAST_7_DAYS,
    val summary: vyme.ai.agent.feature.agent.data.local.dao.CallSummary? = null,
    val trend: List<vyme.ai.agent.feature.agent.data.local.dao.DayCallStats> = emptyList(),
    val providers: List<vyme.ai.agent.feature.agent.data.local.dao.ProviderCallStats> = emptyList(),
    val models: List<vyme.ai.agent.feature.agent.data.local.dao.ModelCallStats> = emptyList(),
    val recentCalls: List<RecentCallRecord> = emptyList(),
    /** Call the current page of details (from 0). */
    val callsPage: Int = 0,
    /** The total number of calls in the current cycle, used to display the total number of pages in paging. */
    val callsTotal: Int = 0,
    /** Channel current page (from 0). */
    val providersPage: Int = 0,
    /** Total number of channels. */
    val providersTotal: Int = 0,
    /** Current page of the model (from 0). */
    val modelsPage: Int = 0,
    /** Total number of models. */
    val modelsTotal: Int = 0,
    /** Total cost of the current cycle (USD, channel custom unit price takes precedence, otherwise models.dev unit price estimate will fall back). */
    val totalCostUsd: Double = 0.0,
    /** Call the cost of each record in the detailed page (key=record id, null=model has no unit price). */
    val recentCallCosts: Map<Long, Double?> = emptyMap(),
    /** Filter: Specify supplier ID (null means no limit). */
    val filterProviderId: String? = null,
    /** Filter: Specify the model name (null means no limit). */
    val filterModel: String? = null,
    /** List of suppliers available for filtering (id to name). */
    val availableProviders: List<Pair<String, String>> = emptyList(),
    /** List of models available for filtering. */
    val availableModels: List<String> = emptyList(),
    /** The number of keys/credentials corresponding to each vendor ID. */
    val providerKeyCounts: Map<String, Int> = emptyMap()
)

private data class ModelStatsPaging(
    val paged: List<vyme.ai.agent.feature.agent.data.local.dao.ModelCallStats>,
    val page: Int,
    val total: Int
)

/** UI status of skill list page: skill + source scope + start/stop status. */
data class SkillUiEntry(
    val name: String,
    val description: String,
    val scope: SkillScope,
    val disabled: Boolean,
    val instructions: String,
    /** In the handwriting skill `required_tools`, the editing page is not displayed and is written back as it is when saving. */
    val requiredTools: List<String> = emptyList()
)

/** UI status of sub-agent list page: definition content + source scope + start and stop status. */
data class SubAgentUiEntry(
    val name: String,
    val description: String,
    val scope: AgentDefinitionScope,
    val disabled: Boolean,
    val providerId: String?,
    val model: String?,
    val reasoningEffort: String?,
    val mode: AgentMode?,
    val allowedTools: List<String>,
    val disallowedTools: List<String>,
    val inject: Set<InjectPart>,
    val prompt: String,
    val filePath: String?
)

/** The saved result of the skill editing page: the UI decides whether to return to the list or report an error on the spot based on this. */
sealed interface SkillSaveState {
    data object Idle : SkillSaveState
    data object Saving : SkillSaveState
    data object Saved : SkillSaveState
    data class Failed(val error: SkillSaveError) : SkillSaveState
}

/** UI status of skill import: idle/importing/completed (including result report). */
sealed interface SkillImportState {
    data object Idle : SkillImportState
    data object Running : SkillImportState
    data class Done(val report: SkillImportReport) : SkillImportState
}

/** The saved result of the sub-agent editing page: the UI decides whether to return to the list or report an error on the spot based on this. */
sealed interface SubAgentSaveState {
    data object Idle : SubAgentSaveState
    data object Saving : SubAgentSaveState
    data object Saved : SubAgentSaveState
    data class Failed(val error: AgentSaveError) : SubAgentSaveState
}

/**
 * Complete the trend aggregation into a complete timeline within the period: add 0 for unrecorded days/hours to avoid calls within the period being concentrated on the same day.
 * The trend only has a single point and cannot draw a line chart. The "all" period is supplemented from the earliest recorded day to the current day.
 */
private fun padTrend(
    period: TokenStatsPeriod,
    trend: List<vyme.ai.agent.feature.agent.data.local.dao.DayCallStats>,
    tzOffsetMillis: Long
): List<vyme.ai.agent.feature.agent.data.local.dao.DayCallStats> {
    if (trend.isEmpty()) return emptyList()
    val now = System.currentTimeMillis()
    val byDay = trend.associateBy { it.day }
    val isHourly = period == TokenStatsPeriod.TODAY
    val bucketMillis = if (isHourly) 3_600_000L else 86_400_000L
    val endIndex = (now + tzOffsetMillis) / bucketMillis
    val startIndex = when (period) {
        TokenStatsPeriod.TODAY -> (period.startMillis(now) + tzOffsetMillis) / bucketMillis
        TokenStatsPeriod.ALL -> trend.first().day
        else -> (period.startMillis(now) + tzOffsetMillis) / bucketMillis
    }
    if (startIndex > endIndex) return trend
    return (startIndex..endIndex).map { index ->
        byDay[index] ?: vyme.ai.agent.feature.agent.data.local.dao.DayCallStats(index, 0, 0, 0, 0, 0, null, null)
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
class SettingsViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val repository: AIProviderRepository,
    private val modelApiService: ModelApiService,
    private val modelMetadataService: ModelMetadataService,
    private val logSettingsRepository: LogSettingsRepository,
    private val themeSettingsRepository: ThemeSettingsRepository,
    private val backgroundSettingsRepository: BackgroundSettingsRepository,
    private val keepaliveSettingsRepository: KeepaliveSettingsRepository,
    private val screenOnSettingsRepository: ScreenOnSettingsRepository,
    private val agentSoundSettingsRepository: AgentSoundSettingsRepository,
    private val generalSettingsRepository: GeneralSettingsRepository,
    private val languageSettingsRepository: LanguageSettingsRepository,
    private val mcpConfigRepository: McpConfigRepository,
    private val mcpManager: McpManager,
    private val permissionRulesRepository: PermissionRulesRepository,
    private val highRiskRulesRepository: HighRiskRulesRepository,
    private val toolSafetySettingsRepository: ToolSafetySettingsRepository,
    private val skillRepository: SkillRepository,
    private val agentDefinitionRepository: AgentDefinitionRepository,
    private val agentDefinitionConfigRepository: AgentDefinitionConfigRepository,
    private val toolRegistry: ToolRegistry,
    private val skillConfigRepository: SkillConfigRepository,
    private val visionModelSettingsRepository: VisionModelSettingsRepository,
    private val imageGenModelSettingsRepository: ImageGenModelSettingsRepository,
    private val compactionModelSettingsRepository: CompactionModelSettingsRepository,
    private val titleModelSettingsRepository: TitleModelSettingsRepository,
    private val reviewerModelSettingsRepository: ReviewerModelSettingsRepository,
    private val contextWindowOverrideRepository: ContextWindowOverrideRepository,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val containerSettingsRepository: ContainerSettingsRepository,
    private val containerImageCatalog: ContainerImageCatalog,
    private val containerImageDownloader: ContainerImageDownloader,
    private val containerInstaller: ContainerInstaller,
    private val containerOsDetector: ContainerOsDetector,
    private val executionModeRepository: ExecutionModeRepository,
    private val executionModeHolder: ExecutionModeHolder,
    private val deviceRootEngine: DeviceRootEngine,
    private val remoteSshConnection: RemoteSshConnection,
    private val remoteRepository: RemoteRepository,
    private val llmCallRecordDao: LlmCallRecordDao,
    private val modelCostCalculator: ModelCostCalculator,
    private val updateCheckSettingsRepository: UpdateCheckSettingsRepository,
    private val updateCheckService: UpdateCheckService,
    private val providerDashboardRunner: ProviderDashboardRunner,
    private val terminalSettingsRepository: TerminalSettingsRepository,
    private val proxySettingsRepository: ProxySettingsRepository
) : ViewModel() {
    private companion object {
        const val MAX_LOG_LINES = 1200
        const val CALLS_PAGE_SIZE = 10
        const val STATS_PAGE_SIZE = 5
        /** The background transparency is delayed after dragging is stopped. */
        const val BACKGROUND_ALPHA_WRITE_DEBOUNCE_MS = 80L

        /** Extensions accepted for skill file import (lowercase, without dot). */
        val MARKDOWN_EXTENSIONS = setOf("md", "markdown", "txt")

        /** Extensions accepted by the skill compressed package import (lowercase, excluding dots). */
        val ZIP_EXTENSIONS = setOf("zip")
    }

    /** Personalized terminal configuration. */
    val terminalSettings: StateFlow<TerminalSettings> = terminalSettingsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, TerminalSettings())

    fun setTerminalTheme(themeId: String) {
        viewModelScope.launch { terminalSettingsRepository.setThemeId(themeId) }
    }

    fun setTerminalFontSize(sizeSp: Int) {
        viewModelScope.launch { terminalSettingsRepository.setFontSizeSp(sizeSp) }
    }

    fun setTerminalCursorStyle(style: Int) {
        viewModelScope.launch { terminalSettingsRepository.setCursorStyle(style) }
    }

    fun setTerminalFontPath(path: String) {
        viewModelScope.launch { terminalSettingsRepository.setFontPath(path) }
    }

    // ── Global Agent ──

    /** Global proxy configuration snapshot (SharedPreferences is read and written immediately, and changes will take effect on new connections). */
    val proxyConfig: StateFlow<ProxyConfig> = proxySettingsRepository.config

    /** Agent connectivity test status. */
    sealed interface ProxyTestUiState {
        data object Idle : ProxyTestUiState
        data object Testing : ProxyTestUiState
        data class Success(val message: String) : ProxyTestUiState
        data class Error(val message: String) : ProxyTestUiState
    }

    private val _proxyTestState = MutableStateFlow<ProxyTestUiState>(ProxyTestUiState.Idle)
    val proxyTestState: StateFlow<ProxyTestUiState> = _proxyTestState.asStateFlow()

    fun setProxyEnabled(enabled: Boolean) = proxySettingsRepository.setEnabled(enabled)
    fun setProxyType(type: ProxyType) = proxySettingsRepository.setType(type)
    fun setProxyHost(host: String) = proxySettingsRepository.setHost(host)
    fun setProxyPort(port: Int) = proxySettingsRepository.setPort(port)
    fun setProxyUsername(username: String) = proxySettingsRepository.setUsername(username)
    fun setProxyPassword(password: String) = proxySettingsRepository.setPassword(password)
    fun setProxyNoProxy(noProxy: String) = proxySettingsRepository.setNoProxy(noProxy)

    fun testProxy(probeUrl: String) = testProxy(proxySettingsRepository.config.value, probeUrl)

    /** Test any proxy configuration (for provider proxy independent page reuse form configuration). */
    fun testProxy(cfg: ProxyConfig, probeUrl: String) {
        if (_proxyTestState.value is ProxyTestUiState.Testing) return
        _proxyTestState.value = ProxyTestUiState.Testing
        viewModelScope.launch {
            val result = AppProxy.testProxy(context, cfg, probeUrl)
            _proxyTestState.value = if (result.ok) {
                ProxyTestUiState.Success(result.message)
            } else {
                ProxyTestUiState.Error(result.message)
            }
        }
    }

    private val _providers = MutableStateFlow<List<AIProviderConfig>>(emptyList())
    val providers: StateFlow<List<AIProviderConfig>> = _providers.asStateFlow()

    /** The default model for new sessions (memorized after selection in an empty session on the homepage) for fallback for unbound sessions. */
    val defaultModelProviderId: StateFlow<String> = defaultModelSettingsRepository.providerIdFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val defaultModel: StateFlow<String> = defaultModelSettingsRepository.modelFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    /** Graph recognition model selection: If providerId is empty, it means "Follow the current chat model". */
    private val _visionProviderId = MutableStateFlow("")
    val visionProviderId: StateFlow<String> = _visionProviderId.asStateFlow()

    private val _visionModel = MutableStateFlow("")
    val visionModel: StateFlow<String> = _visionModel.asStateFlow()

    /** Compression-specific model selection: If providerId is empty, it means "Follow the current chat model". */
    private val _compactionProviderId = MutableStateFlow("")
    val compactionProviderId: StateFlow<String> = _compactionProviderId.asStateFlow()

    private val _compactionModel = MutableStateFlow("")
    val compactionModel: StateFlow<String> = _compactionModel.asStateFlow()

    /** Title summary special model selection: if providerId is empty, it means "Follow the current chat model". */
    private val _titleProviderId = MutableStateFlow("")
    val titleProviderId: StateFlow<String> = _titleProviderId.asStateFlow()

    private val _titleModel = MutableStateFlow("")
    val titleModel: StateFlow<String> = _titleModel.asStateFlow()

    /** Special model selection for generated graphs: if providerId is empty, it is not configured (generated graphs do not follow the chat model). */
    private val _imageGenProviderId = MutableStateFlow("")
    val imageGenProviderId: StateFlow<String> = _imageGenProviderId.asStateFlow()

    private val _imageGenModel = MutableStateFlow("")
    val imageGenModel: StateFlow<String> = _imageGenModel.asStateFlow()

    /** AI command inspector-specific model (null = follow chat model). */
    private val _reviewerProviderId = MutableStateFlow("")
    val reviewerProviderId: StateFlow<String> = _reviewerProviderId.asStateFlow()

    private val _reviewerModel = MutableStateFlow("")
    val reviewerModel: StateFlow<String> = _reviewerModel.asStateFlow()

    /** Context window unified advanced settings: [ContextWindowOverrideUiState.enabled] is the actual effective state. */
    private val _contextWindowOverride = MutableStateFlow(ContextWindowOverrideUiState())
    val contextWindowOverride: StateFlow<ContextWindowOverrideUiState> = _contextWindowOverride.asStateFlow()

    private val _logLevel = MutableStateFlow(LogLevel.VERBOSE)
    val logLevel: StateFlow<LogLevel> = _logLevel.asStateFlow()

    private val _logViewerState = MutableStateFlow(LogViewerUiState())
    val logViewerState: StateFlow<LogViewerUiState> = _logViewerState.asStateFlow()

    private val _updateCheckState = MutableStateFlow<UpdateCheckUiState>(UpdateCheckUiState.Idle)
    val updateCheckState: StateFlow<UpdateCheckUiState> = _updateCheckState.asStateFlow()

    private val _updateCheckEnabled = MutableStateFlow(updateCheckSettingsRepository.autoCheckEnabled)
    val updateCheckEnabled: StateFlow<Boolean> = _updateCheckEnabled.asStateFlow()

    private val _updateCheckChannel = MutableStateFlow(updateCheckSettingsRepository.channel)
    val updateCheckChannel: StateFlow<UpdateChannel> = _updateCheckChannel.asStateFlow()

    private val _keepaliveEnabled = MutableStateFlow(false)
    val keepaliveEnabled: StateFlow<Boolean> = _keepaliveEnabled.asStateFlow()

    private val _screenOnEnabled = MutableStateFlow(false)
    val screenOnEnabled: StateFlow<Boolean> = _screenOnEnabled.asStateFlow()

    private val _agentSoundEnabled = MutableStateFlow(false)
    val agentSoundEnabled: StateFlow<Boolean> = _agentSoundEnabled.asStateFlow()

    private val _autoRemoveStaleModels = MutableStateFlow(true)
    val autoRemoveStaleModels: StateFlow<Boolean> = _autoRemoveStaleModels.asStateFlow()

    private val _startupSessionMode = MutableStateFlow(StartupSessionMode.NEW_SESSION)
    val startupSessionMode: StateFlow<StartupSessionMode> = _startupSessionMode.asStateFlow()

    private val _firstByteTimeoutSec = MutableStateFlow(300)
    val firstByteTimeoutSec: StateFlow<Int> = _firstByteTimeoutSec.asStateFlow()

    private val _streamIdleTimeoutSec = MutableStateFlow(0)
    val streamIdleTimeoutSec: StateFlow<Int> = _streamIdleTimeoutSec.asStateFlow()

    private val _maxNetworkRetries = MutableStateFlow(6)
    val maxNetworkRetries: StateFlow<Int> = _maxNetworkRetries.asStateFlow()

    private val _enterToSend = MutableStateFlow(false)
    val enterToSend: StateFlow<Boolean> = _enterToSend.asStateFlow()

    private val _compactionThresholdPercent = MutableStateFlow(90)
    val compactionThresholdPercent: StateFlow<Int> = _compactionThresholdPercent.asStateFlow()

    private val _sendFileMaxSizeMb = MutableStateFlow(100)
    val sendFileMaxSizeMb: StateFlow<Int> = _sendFileMaxSizeMb.asStateFlow()

    private val _deleteExternalWorkspaceSessions = MutableStateFlow(false)
    val deleteExternalWorkspaceSessions: StateFlow<Boolean> = _deleteExternalWorkspaceSessions.asStateFlow()

    private val _todoDisplayPosition = MutableStateFlow(TodoDisplayPosition.ABOVE_INPUT_BAR)
    val todoDisplayPosition: StateFlow<TodoDisplayPosition> = _todoDisplayPosition.asStateFlow()

    private val _themeMode = MutableStateFlow(AppThemeMode.AUTO)
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    private val _themePresetId = MutableStateFlow<String?>(null)
    val themePresetId: StateFlow<String?> = _themePresetId.asStateFlow()

    private val _dynamicColorEnabled = MutableStateFlow(false)
    val dynamicColorEnabled: StateFlow<Boolean> = _dynamicColorEnabled.asStateFlow()

    /** Global custom background image file path (null=not set) for setting pop-up window display and preview. */
    private val _backgroundImagePath = MutableStateFlow<String?>(null)
    val backgroundImagePath: StateFlow<String?> = _backgroundImagePath.asStateFlow()

    /** Background image opacity (0~0.2, the actual range is determined by the MIN/MAX of BackgroundSettingsRepository), written to DataStore in real time, and the global background changes synchronously. */
    private val _backgroundAlpha = MutableStateFlow(BackgroundSettingsRepository.DEFAULT_ALPHA)
    val backgroundAlpha: StateFlow<Float> = _backgroundAlpha.asStateFlow()

    /** For the throttling job of transparency placement, see [setBackgroundAlpha]. */
    private var backgroundAlphaWriteJob: Job? = null

    /** The application language tag selected by the user (null means following the system). */
    private val _languageTag = MutableStateFlow<String?>(null)
    val languageTag: StateFlow<String?> = _languageTag.asStateFlow()

    private val _mcpEntries = MutableStateFlow<List<McpServerEntry>>(emptyList())
    val mcpEntries: StateFlow<List<McpServerEntry>> = _mcpEntries.asStateFlow()

    private val _skills = MutableStateFlow<List<SkillUiEntry>>(emptyList())
    val skills: StateFlow<List<SkillUiEntry>> = _skills.asStateFlow()

    private val _skillSaveState = MutableStateFlow<SkillSaveState>(SkillSaveState.Idle)
    val skillSaveState: StateFlow<SkillSaveState> = _skillSaveState.asStateFlow()

    private val _skillImportState = MutableStateFlow<SkillImportState>(SkillImportState.Idle)
    val skillImportState: StateFlow<SkillImportState> = _skillImportState.asStateFlow()

    /** The name of the skill being deleted (non-null means deletion is in progress, used for pop-up windows and disabled buttons). */
    private val _skillDeleting = MutableStateFlow<String?>(null)
    val skillDeleting: StateFlow<String?> = _skillDeleting.asStateFlow()

    private val _subAgents = MutableStateFlow<List<SubAgentUiEntry>>(emptyList())
    val subAgents: StateFlow<List<SubAgentUiEntry>> = _subAgents.asStateFlow()

    private val _subAgentSaveState = MutableStateFlow<SubAgentSaveState>(SubAgentSaveState.Idle)
    val subAgentSaveState: StateFlow<SubAgentSaveState> = _subAgentSaveState.asStateFlow()

    /** The name of the subagent being deleted (non-null means deletion is in progress, used for pop-up windows and disable buttons). */
    private val _subAgentDeleting = MutableStateFlow<String?>(null)
    val subAgentDeleting: StateFlow<String?> = _subAgentDeleting.asStateFlow()

    val mcpStatuses: StateFlow<List<McpServerStatus>> = mcpManager.statuses

    private val _mcpReloading = MutableStateFlow(false)
    val mcpReloading: StateFlow<Boolean> = _mcpReloading.asStateFlow()

    private val _fetchState = MutableStateFlow<FetchState>(FetchState.Idle)
    val fetchState: StateFlow<FetchState> = _fetchState.asStateFlow()

    private val _testResults = MutableStateFlow<Map<String, ModelTestResult>>(emptyMap())
    val testResults: StateFlow<Map<String, ModelTestResult>> = _testResults.asStateFlow()

    /** Model metadata cache, key is [modelMetadataKey] (channel + model) - both unit price and capabilities may vary by channel. */
    private val _modelMetadata = MutableStateFlow<Map<String, ModelMetadata>>(emptyMap())
    val modelMetadata: StateFlow<Map<String, ModelMetadata>> = _modelMetadata.asStateFlow()

    private val _testing = MutableStateFlow<Set<String>>(emptySet())
    val testing: StateFlow<Set<String>> = _testing.asStateFlow()

    private val _dashboardTestState = MutableStateFlow<ProviderDashboardState>(ProviderDashboardState.Idle)
    val dashboardTestState: StateFlow<ProviderDashboardState> = _dashboardTestState.asStateFlow()

    private val _dashboardScripts = MutableStateFlow<List<String>>(emptyList())
    /** Available panel script file names (loaded asynchronously via [loadDashboardScripts] when opening the script selector). */
    val dashboardScripts: StateFlow<List<String>> = _dashboardScripts.asStateFlow()

    private val _providerDashboards = MutableStateFlow<Map<String, ProviderDashboardState>>(emptyMap())
    val providerDashboards: StateFlow<Map<String, ProviderDashboardState>> = _providerDashboards.asStateFlow()

    private val _globalRules = MutableStateFlow<List<PermissionRule>>(emptyList())
    val globalRules: StateFlow<List<PermissionRule>> = _globalRules.asStateFlow()

    private val _projectRules = MutableStateFlow<List<PermissionRule>>(emptyList())
    val projectRules: StateFlow<List<PermissionRule>> = _projectRules.asStateFlow()

    val currentProjectName: StateFlow<String?> = permissionRulesRepository.currentProjectNameFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _disableSafetyInterception = MutableStateFlow(false)
    val disableSafetyInterception: StateFlow<Boolean> = _disableSafetyInterception.asStateFlow()

    /** Command execution authorization level (autonomous execution/rule interception/full authority). */
    private val _commandAuthLevel = MutableStateFlow(CommandAuthLevel.RULE_BASED)
    val commandAuthLevel: StateFlow<CommandAuthLevel> = _commandAuthLevel.asStateFlow()

    /** High-risk interception rules (including built-in defaults and user-created). */
    private val _highRiskRules = MutableStateFlow<List<HighRiskRule>>(emptyList())
    val highRiskRules: StateFlow<List<HighRiskRule>> = _highRiskRules.asStateFlow()

    private val _activeProfileId = MutableStateFlow(ContainerProfile.BUILTIN_ID)
    val activeProfileId: StateFlow<String> = _activeProfileId.asStateFlow()

    private val _defaultContainerId = MutableStateFlow(ContainerProfile.BUILTIN_ID)
    val defaultContainerId: StateFlow<String> = _defaultContainerId.asStateFlow()

    private val _customProfiles = MutableStateFlow<List<ContainerProfile>>(emptyList())
    val customProfiles: StateFlow<List<ContainerProfile>> = _customProfiles.asStateFlow()

    /** All profiles (the built-in Alpine is also persisted in the list as a normal item, and automatic writing is started for the first time). */
    val profiles: StateFlow<List<ContainerProfile>> = customProfiles
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, listOf(ContainerProfile.BUILTIN_ALPINE))

    /** The system type recognized by each container (profile id → os id), and the UI displays the corresponding system icon accordingly. */
    val containerOsMap: StateFlow<Map<String, String>> = containerOsDetector.osMap

    /** Announcement content (following the interface language), matched with [containerAnnouncementOutdated] for pop-up window rendering. */
    private val _containerAnnouncementText = MutableStateFlow("")
    val containerAnnouncementText: StateFlow<String> = _containerAnnouncementText.asStateFlow()

    /** Whether the announcement needs to pop up: true when the hash is not stored locally or is inconsistent with the current content hash (the content has been updated). */
    private val _containerAnnouncementOutdated = MutableStateFlow(false)
    val containerAnnouncementOutdated: StateFlow<Boolean> = _containerAnnouncementOutdated.asStateFlow()

    /** The announcement content of the "Prompt Words" page (following the interface language) is matched with [promptsAnnouncementOutdated] for pop-up window rendering. */
    private val _promptsAnnouncementText = MutableStateFlow("")
    val promptsAnnouncementText: StateFlow<String> = _promptsAnnouncementText.asStateFlow()

    /** Whether the "Prompt Word" page announcement needs to pop up: true when the hash is not stored locally or is inconsistent with the current content hash (the content has been updated). */
    private val _promptsAnnouncementOutdated = MutableStateFlow(false)
    val promptsAnnouncementOutdated: StateFlow<Boolean> = _promptsAnnouncementOutdated.asStateFlow()

    private val _imageCatalog = MutableStateFlow<List<ContainerImageEntry>>(emptyList())
    val imageCatalog: StateFlow<List<ContainerImageEntry>> = _imageCatalog.asStateFlow()

    /** Global download source id list (sources keys from directory JSON, keeping order) for switching in the upper right corner. */
    private val _imageSourceOptions = MutableStateFlow<List<String>>(emptyList())
    val imageSourceOptions: StateFlow<List<String>> = _imageSourceOptions.asStateFlow()

    /** The currently selected download source (default official). */
    private val _selectedImageSource = MutableStateFlow("official")
    val selectedImageSource: StateFlow<String> = _selectedImageSource.asStateFlow()

    /** Downloaded/installed image records (entryId → record), retained across reboots. */
    private val _downloadedImages = MutableStateFlow<Map<String, DownloadedImageRecord>>(emptyMap())
    val downloadedImages: StateFlow<Map<String, DownloadedImageRecord>> = _downloadedImages.asStateFlow()

    /** There is no image ID with download URL under the currently selected source (for example, Tencent Cloud does not provide Ubuntu), and the UI disables the download button accordingly. */
    private val _sourceUnavailableIds = MutableStateFlow<Set<String>>(emptySet())
    val sourceUnavailableIds: StateFlow<Set<String>> = _sourceUnavailableIds.asStateFlow()

    private val _containerImageDownload = MutableStateFlow<ContainerImageDownloadUiState>(ContainerImageDownloadUiState.Idle)
    val containerImageDownload: StateFlow<ContainerImageDownloadUiState> = _containerImageDownload.asStateFlow()

    /** The container being reset (including the number of deleted entries). If it is null, it means it is not being reset. The UI pops up a progress box accordingly. */
    private val _containerReset = MutableStateFlow<ContainerResetUiState?>(null)
    val containerReset: StateFlow<ContainerResetUiState?> = _containerReset.asStateFlow()

    /** Current download task handle, cancel it when canceling the download (the underlying OkHttp call is interrupted synchronously). */
    private var downloadJob: kotlinx.coroutines.Job? = null

    /** Current execution mode (local PRoot / remote SSH) for the UI to determine whether to display the remote connection indicator. */
    val executionMode: StateFlow<ExecutionMode> = executionModeHolder.mode

    /** Remote SSH connection status for UI display indicator. */
    val connectionState: StateFlow<ConnectionState> = remoteSshConnection.connectionState

    /** Token statistics: currently selected statistical period. */
    private val _tokenStatsPeriod = MutableStateFlow(TokenStatsPeriod.LAST_7_DAYS)
    val tokenStatsPeriod: StateFlow<TokenStatsPeriod> = _tokenStatsPeriod.asStateFlow()

    /** Token statistics: summary, trends, channels, models, and detailed combination status within the cycle. */
    private val _tokenStats = MutableStateFlow(TokenStatsUiState())
    val tokenStats: StateFlow<TokenStatsUiState> = _tokenStats.asStateFlow()

    /** Token statistics: page number of call details (starting from 0). */
    private val _tokenStatsPage = MutableStateFlow(0)

    /** Token statistics: channel pagination page number (starting from 0). */
    private val _providerStatsPage = MutableStateFlow(0)

    /** Token statistics: model paging page number (starting from 0). */
    private val _modelStatsPage = MutableStateFlow(0)

    /** Token statistics: supplier filtering (null means all). */
    private val _filterProviderId = MutableStateFlow<String?>(null)
    val filterProviderId: StateFlow<String?> = _filterProviderId.asStateFlow()

    /** Token statistics: model screening (null means all). */
    private val _filterModel = MutableStateFlow<String?>(null)
    val filterModel: StateFlow<String?> = _filterModel.asStateFlow()

    /** The remote connection channel configured in the workspace is used for pull-down and reuse of container images in SSH mode. */
    val remoteConnections: StateFlow<List<RemoteConnection>> = remoteRepository.getConnections()
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyList())

    init {
        _imageCatalog.value = containerImageCatalog.load()
        _imageSourceOptions.value = containerImageCatalog.sourceIds
        _selectedImageSource.value = containerImageCatalog.sourceIds.firstOrNull { it == "official" }
            ?: containerImageCatalog.sourceIds.firstOrNull() ?: "official"
        // Downloaded/installed records retained across reboots
        viewModelScope.launch {
            containerSettingsRepository.downloadedImagesFlow.collect { records ->
                _downloadedImages.value = records.associateBy { it.entryId }
            }
        }
        // Mirror collection that is unavailable under the current source (automatically updated after source switching)
        viewModelScope.launch {
            combine(_imageCatalog, _selectedImageSource) { entries, sourceId ->
                entries.filter { containerImageCatalog.urlFor(it, sourceId, ContainerImageCatalog.CURRENT_ABI) == null }
                    .map { it.id }.toSet()
            }.collect { _sourceUnavailableIds.value = it }
        }
        // Press "Content Hash Comparison" to determine whether the announcement will pop up: it will pop up for the first time (no hash) or when the content is updated (hash is inconsistent).
        viewModelScope.launch {
            combine(_languageTag, containerSettingsRepository.announcementShownHashFlow) { tag, storedHash ->
                val text = loadContainerAnnouncement(context, tag)
                _containerAnnouncementText.value = text
                _containerAnnouncementOutdated.value = storedHash != sha256(text)
            }.collect {}
        }
        // The "Prompt Word" page announcement also uses "Content Hash Comparison" to determine whether it will pop up.
        viewModelScope.launch {
            combine(_languageTag, generalSettingsRepository.promptsAnnouncementShownHashFlow) { tag, storedHash ->
                val text = loadPromptsAnnouncement(context, tag)
                _promptsAnnouncementText.value = text
                _promptsAnnouncementOutdated.value = storedHash != sha256(text)
            }.collect {}
        }
        viewModelScope.launch {
            launch {
                repository.getAllProviders().collectLatest {
                    _providers.value = it
                }
            }

            launch {
                visionModelSettingsRepository.providerIdFlow.collectLatest {
                    _visionProviderId.value = it
                }
            }

            launch {
                visionModelSettingsRepository.modelFlow.collectLatest {
                    _visionModel.value = it
                }
            }

            launch {
                compactionModelSettingsRepository.providerIdFlow.collectLatest {
                    _compactionProviderId.value = it
                }
            }

            launch {
                compactionModelSettingsRepository.modelFlow.collectLatest {
                    _compactionModel.value = it
                }
            }

            launch {
                titleModelSettingsRepository.providerIdFlow.collectLatest {
                    _titleProviderId.value = it
                }
            }

            launch {
                titleModelSettingsRepository.modelFlow.collectLatest {
                    _titleModel.value = it
                }
            }

            launch {
                imageGenModelSettingsRepository.providerIdFlow.collectLatest {
                    _imageGenProviderId.value = it
                }
            }

            launch {
                imageGenModelSettingsRepository.modelFlow.collectLatest {
                    _imageGenModel.value = it
                }
            }

            launch {
                reviewerModelSettingsRepository.providerIdFlow.collectLatest {
                    _reviewerProviderId.value = it
                }
            }

            launch {
                reviewerModelSettingsRepository.modelFlow.collectLatest {
                    _reviewerModel.value = it
                }
            }

            launch {
                contextWindowOverrideRepository.overrideFlow.collectLatest { o ->
                    _contextWindowOverride.value = ContextWindowOverrideUiState(
                        enabled = o.enabled,
                        contextTokens = o.contextTokens,
                        inputTokens = o.inputTokens,
                        outputTokens = o.outputTokens
                    )
                }
            }

            launch {
                logSettingsRepository.levelFlow.collectLatest {
                    _logLevel.value = it
                }
            }

            launch {
                keepaliveSettingsRepository.enabledFlow.collectLatest {
                    _keepaliveEnabled.value = it
                }
            }

            launch {
                screenOnSettingsRepository.enabledFlow.collectLatest {
                    _screenOnEnabled.value = it
                }
            }

            launch {
                agentSoundSettingsRepository.enabledFlow.collectLatest {
                    _agentSoundEnabled.value = it
                }
            }

            launch {
                generalSettingsRepository.autoRemoveStaleModelsFlow.collectLatest {
                    _autoRemoveStaleModels.value = it
                }
            }

            launch {
                generalSettingsRepository.startupSessionModeFlow.collectLatest {
                    _startupSessionMode.value = it
                }
            }

            launch {
                generalSettingsRepository.firstByteTimeoutSecFlow.collectLatest {
                    _firstByteTimeoutSec.value = it
                }
            }

            launch {
                generalSettingsRepository.streamIdleTimeoutSecFlow.collectLatest {
                    _streamIdleTimeoutSec.value = it
                }
            }

            launch {
                generalSettingsRepository.maxNetworkRetriesFlow.collectLatest {
                    _maxNetworkRetries.value = it
                }
            }

            launch {
                generalSettingsRepository.enterToSendFlow.collectLatest {
                    _enterToSend.value = it
                }
            }

            launch {
                generalSettingsRepository.compactionThresholdPercentFlow.collectLatest {
                    _compactionThresholdPercent.value = it
                }
            }

            launch {
                generalSettingsRepository.sendFileMaxSizeMbFlow.collectLatest {
                    _sendFileMaxSizeMb.value = it
                }
            }

            launch {
                generalSettingsRepository.deleteExternalWorkspaceSessionsFlow.collectLatest {
                    _deleteExternalWorkspaceSessions.value = it
                }
            }

            launch {
                generalSettingsRepository.todoDisplayPositionFlow.collectLatest {
                    _todoDisplayPosition.value = it
                }
            }

            launch {
                themeSettingsRepository.themeModeFlow.collectLatest {
                    _themeMode.value = it
                }
            }

            launch {
                themeSettingsRepository.themePresetIdFlow.collectLatest {
                    _themePresetId.value = it
                }
            }

            launch {
                themeSettingsRepository.dynamicColorFlow.collectLatest {
                    _dynamicColorEnabled.value = it
                }
            }

            launch {
                backgroundSettingsRepository.imagePathFlow.collectLatest {
                    _backgroundImagePath.value = it
                }
            }

            launch {
                backgroundSettingsRepository.alphaFlow.collectLatest {
                    _backgroundAlpha.value = it
                }
            }

            launch {
                languageSettingsRepository.languageFlow.collectLatest {
                    _languageTag.value = it
                }
            }

            launch {
                containerSettingsRepository.activeProfileIdFlow.collectLatest {
                    _activeProfileId.value = it
                }
            }

            launch {
                containerSettingsRepository.defaultContainerIdFlow.collectLatest {
                    _defaultContainerId.value = it
                }
            }

            launch {
                // Write the built-in Alpine default items when starting for the first time (it will no longer be automatically compensated after the flag is set)
                containerSettingsRepository.ensureBuiltinDefault()
            }

            launch {
                containerSettingsRepository.customProfilesFlow.collectLatest {
                    // Sort by adding time in descending order (newest first); when old data createdAt is both 0, the storage order is maintained
                    _customProfiles.value = it.sortedByDescending { profile -> profile.createdAt }
                }
            }

            launch {
                mcpConfigRepository.effectiveEntriesFlow.collectLatest {
                    _mcpEntries.value = it
                }
            }

            launch {
                skillConfigRepository.changes.collectLatest {
                    refreshSkills()
                }
            }

            launch {
                agentDefinitionConfigRepository.changes.collectLatest {
                    refreshSubAgents()
                }
            }

            launch {
                refreshSkills()
            }

            // Global skills/subagents use the remote as the source in remote mode, and the local directory listening (skills.changes) will not be triggered;
            // It is necessary to rescan after execution mode switching or remote connection is ready, otherwise the list will remain in the old environment.
            launch {
                executionMode.collectLatest {
                    refreshSkills()
                    refreshSubAgents()
                }
            }

            launch {
                connectionState.collectLatest { state ->
                    if (state == ConnectionState.CONNECTED) {
                        refreshSkills()
                        refreshSubAgents()
                    }
                }
            }

            launch {
                permissionRulesRepository.globalRulesFlow.collectLatest {
                    _globalRules.value = it
                }
            }

            launch {
                permissionRulesRepository.currentProjectRulesFlow.collectLatest {
                    _projectRules.value = it
                }
            }

            launch {
                toolSafetySettingsRepository.disableSafetyInterceptionFlow.collectLatest {
                    _disableSafetyInterception.value = it
                }
            }

            launch {
                toolSafetySettingsRepository.commandAuthLevelFlow.collectLatest {
                    _commandAuthLevel.value = it
                }
            }

            launch {
                highRiskRulesRepository.rulesFlow.collectLatest {
                    _highRiskRules.value = it
                }
            }

            launch {
                combine(
                    _tokenStatsPeriod,
                    _filterProviderId,
                    _filterModel
                ) { period, filterProviderId, filterModel ->
                    Triple(period, filterProviderId, filterModel)
                }.flatMapLatest { (period, filterProviderId, filterModel) ->
                    val start = period.startMillis(System.currentTimeMillis())
                    val tz = java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong()
                    combine(
                        combine(
                            if (period == TokenStatsPeriod.TODAY) {
                                llmCallRecordDao.getHourStats(start, tz, filterProviderId, filterModel)
                            } else {
                                llmCallRecordDao.getDayStats(start, tz, filterProviderId, filterModel)
                            },
                            llmCallRecordDao.getSummary(start, filterProviderId, filterModel)
                        ) { rawTrend, summary -> rawTrend to summary },
                        combine(
                            llmCallRecordDao.getProviderStats(start, filterProviderId, filterModel),
                            _providerStatsPage
                        ) { list, page ->
                            val total = list.size
                            val lastPage = if (total == 0) 0 else (total - 1) / STATS_PAGE_SIZE
                            val safePage = page.coerceIn(0, lastPage)
                            val paged = list.drop(safePage * STATS_PAGE_SIZE).take(STATS_PAGE_SIZE)
                            Triple(paged, safePage, total)
                        },
                        combine(
                            combine(
                                llmCallRecordDao.getModelStats(start, filterProviderId, filterModel),
                                _modelStatsPage
                            ) { list, page ->
                                val total = list.size
                                val lastPage = if (total == 0) 0 else (total - 1) / STATS_PAGE_SIZE
                                val safePage = page.coerceIn(0, lastPage)
                                val paged = list.drop(safePage * STATS_PAGE_SIZE).take(STATS_PAGE_SIZE)
                                ModelStatsPaging(paged, safePage, total)
                            },
                            // The total cost must be aggregated by channel: the customized unit price is stored by channel. If the channel is lost, the wrong price will be obtained.
                            llmCallRecordDao.getModelProviderCostStats(start, filterProviderId, filterModel)
                        ) { modelPaging, costStats -> modelPaging to costStats },
                        // Detailed paging: recheck the current page when the page number or total number changes, and other aggregations will not be recalculated
                        combine(_tokenStatsPage, llmCallRecordDao.getCallsCount(start, filterProviderId, filterModel)) { page, total -> page to total }
                            .flatMapLatest { (page, total) ->
                                llmCallRecordDao.getRecentCalls(start, CALLS_PAGE_SIZE, page * CALLS_PAGE_SIZE, filterProviderId, filterModel)
                                    .map { calls -> Triple(calls, total, page) }
                            },
                        // Optional filter option list (channel and model list when global filter conditions are not limited)
                        combine(
                            llmCallRecordDao.getProviderStats(start),
                            llmCallRecordDao.getModelStats(start),
                            _providers
                        ) { allProviders, allModels, configuredProviders ->
                            val providerList = (allProviders.mapNotNull { p ->
                                val id = p.providerId ?: return@mapNotNull null
                                id to (p.providerName ?: id)
                            } + configuredProviders.map { it.id to it.name }).distinctBy { it.first }
                            val modelList = allModels.mapNotNull { it.model }.distinct()
                            val keyCounts = configuredProviders.associate { it.id to it.apiKeys.size }
                            Triple(providerList, modelList, keyCounts)
                        }
                    ) { (rawTrend, summary), (pProviders, pPage, pTotal), (modelPaging, costStats), (calls, total, page), (availableProviders, availableModels, keyCounts) ->
                        val trend = padTrend(period, rawTrend, tz)
                        val costs = withContext(Dispatchers.Default) {
                            val perCall = calls.associate {
                                it.record.id to callCostUsd(it.record.providerId, it.record.model, it.record.inputTokens.toLong(), it.record.cachedInputTokens.toLong(), it.record.outputTokens.toLong(), it.record.cacheCreationTokens.toLong())
                            }
                            val periodTotal = costStats.sumOf { s ->
                                callCostUsd(s.providerId, s.model, s.inputTokens, s.cachedInputTokens, s.outputTokens, s.cacheCreationTokens) ?: 0.0
                            }
                            perCall to periodTotal
                        }
                        TokenStatsUiState(
                            period = period,
                            summary = summary,
                            trend = trend,
                            providers = pProviders,
                            models = modelPaging.paged,
                            recentCalls = calls,
                            callsPage = page,
                            callsTotal = total,
                            providersPage = pPage,
                            providersTotal = pTotal,
                            modelsPage = modelPaging.page,
                            modelsTotal = modelPaging.total,
                            totalCostUsd = costs.second,
                            recentCallCosts = costs.first,
                            filterProviderId = filterProviderId,
                            filterModel = filterModel,
                            availableProviders = availableProviders,
                            availableModels = availableModels,
                            providerKeyCounts = keyCounts
                        )
                    }
                }.collectLatest { _tokenStats.value = it }
            }
        }
    }

    fun upsertMcpServer(originalName: String?, initialScope: McpScope?, config: McpServerConfig, scope: McpScope) {
        viewModelScope.launch {
            // Scope migration: Only when the saving scope is different from the original, remove the old entries from the original scope,
            // Prevent residual entries from continuing to overwrite the configuration of the new scope when merging (project priority).
            if (originalName != null && initialScope != null && initialScope != scope) {
                val oldBase = if (initialScope == McpScope.GLOBAL) mcpConfigRepository.getGlobalServers() else mcpConfigRepository.getProjectServers()
                val oldUpdated = oldBase.filterNot { it.name == originalName }
                if (initialScope == McpScope.GLOBAL) mcpConfigRepository.setGlobalServers(oldUpdated) else mcpConfigRepository.setProjectServers(oldUpdated)
            }
            val base = if (scope == McpScope.GLOBAL) mcpConfigRepository.getGlobalServers() else mcpConfigRepository.getProjectServers()
            val ordered = LinkedHashMap<String, McpServerConfig>()
            base.forEach { ordered[it.name] = it }
            if (originalName != null && originalName != config.name) {
                ordered.remove(originalName)
            }
            ordered[config.name] = config
            val updated = ordered.values.toList()
            if (scope == McpScope.GLOBAL) mcpConfigRepository.setGlobalServers(updated) else mcpConfigRepository.setProjectServers(updated)
            _mcpReloading.value = true
            try {
                // Only the changed server will be reconnected, other servers will not be affected; when renaming, disconnect the old name first.
                if (originalName != null && originalName != config.name) {
                    mcpManager.removeServer(originalName)
                }
                mcpManager.reloadServer(config.name)
            } finally {
                _mcpReloading.value = false
            }
        }
    }

    fun deleteMcpServer(name: String, scope: McpScope) {
        viewModelScope.launch {
            val base = if (scope == McpScope.GLOBAL) mcpConfigRepository.getGlobalServers() else mcpConfigRepository.getProjectServers()
            val updated = base.filterNot { it.name == name }
            if (scope == McpScope.GLOBAL) mcpConfigRepository.setGlobalServers(updated) else mcpConfigRepository.setProjectServers(updated)
            _mcpReloading.value = true
            try {
                mcpManager.removeServer(name)
            } finally {
                _mcpReloading.value = false
            }
        }
    }

    fun setMcpServerEnabled(name: String, enabled: Boolean, scope: McpScope) {
        viewModelScope.launch {
            val base = if (scope == McpScope.GLOBAL) mcpConfigRepository.getGlobalServers() else mcpConfigRepository.getProjectServers()
            val updated = base.map { if (it.name == name) it.copy(enabled = enabled) else it }
            if (scope == McpScope.GLOBAL) mcpConfigRepository.setGlobalServers(updated) else mcpConfigRepository.setProjectServers(updated)
            _mcpReloading.value = true
            try {
                mcpManager.reloadServer(name)
            } finally {
                _mcpReloading.value = false
            }
        }
    }

    fun reloadMcp() {
        viewModelScope.launch {
            _mcpReloading.value = true
            try {
                mcpManager.reload()
            } finally {
                _mcpReloading.value = false
            }
        }
    }

    /** Only reconnect to the specified server (for the refresh tool in the upper right corner of the editing pop-up window). */
    fun reloadMcpServer(name: String) {
        viewModelScope.launch {
            _mcpReloading.value = true
            try {
                mcpManager.reloadServer(name)
            } finally {
                _mcpReloading.value = false
            }
        }
    }

    /** Rescan skill (called after entering the settings page / switching between start and stop to reflect additions, deletions and modifications on the disk). */
    fun refreshSkills() {
        viewModelScope.launch {
            _skills.value = withContext(Dispatchers.IO) {
                skillRepository.listAllSkills().map { entry ->
                    SkillUiEntry(
                        name = entry.skill.name,
                        description = entry.skill.description,
                        scope = entry.scope,
                        disabled = skillRepository.isSkillDisabled(entry.skill.name),
                        instructions = entry.skill.instructions,
                        requiredTools = entry.skill.requiredTools
                    )
                }
            }
        }
    }

    /** Switch the enabled/disabled status of skills (write to skills.json of the corresponding scope). */
    fun setSkillEnabled(name: String, enabled: Boolean, scope: SkillScope) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { skillRepository.setSkillDisabled(name, !enabled, scope) }
            refreshSkills()
        }
    }

    /**
     * Delete the skills in the specified scope (the directory is deleted and cannot be recovered), and refreshes the list after completion.
     * Deletion of the ontology runs in the IO thread (remote mode is recursively deleted via SFTP and cannot be in the main thread); during [skillDeleting], a name is set for the UI to rotate.
     */
    fun deleteSkill(name: String, scope: SkillScope) {
        if (_skillDeleting.value != null) return
        _skillDeleting.value = name
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { skillRepository.deleteSkill(name, scope) }
                refreshSkills()
            } finally {
                _skillDeleting.value = null
            }
        }
    }

    /**
     * Save skills. [originalName] is the name before editing, and is null when creating a new one;
     * The result is converted to [skillSaveState], and the editing page returns to the list or reports an error on the spot accordingly.
     */
    fun saveSkill(form: SkillForm, scope: SkillScope, originalName: String? = null) {
        if (_skillSaveState.value is SkillSaveState.Saving) return
        _skillSaveState.value = SkillSaveState.Saving
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                skillRepository.save(form, scope, originalName)
            }
            _skillSaveState.value = if (error == null) {
                SkillSaveState.Saved
            } else {
                SkillSaveState.Failed(error)
            }
            if (error == null) refreshSkills()
        }
    }

    fun clearSkillSaveState() {
        _skillSaveState.value = SkillSaveState.Idle
    }

    /**
     * Import skill from selected Markdown file: Read text and write to specified scope.
     * If the extension is not in the whitelist, it will directly report "type not supported" and will not be placed.
     */
    fun importSkillFromMarkdown(uri: Uri, scope: SkillScope) {
        if (_skillImportState.value is SkillImportState.Running) return
        _skillImportState.value = SkillImportState.Running
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                val name = queryDisplayName(uri)
                if (!name.hasExtension(MARKDOWN_EXTENSIONS)) {
                    SkillImportReport(emptyList(), fatal = SkillImportError.UNSUPPORTED_FILE)
                } else {
                    runCatching {
                        val text = context.contentResolver.openInputStream(uri)
                            ?.bufferedReader()?.use { it.readText() }
                            ?: throw java.io.IOException("openInputStream returned null")
                        skillRepository.importMarkdown(text, name.substringBeforeLast('.'), scope)
                    }.getOrElse { SkillImportReport(emptyList(), fatal = SkillImportError.IO_FAILED) }
                }
            }
            finishSkillImport(report)
        }
    }

    /** Import skills (can contain multiple skills) from the selected zip archive and write them into the specified scope. */
    fun importSkillsFromZip(uri: Uri, scope: SkillScope) {
        if (_skillImportState.value is SkillImportState.Running) return
        _skillImportState.value = SkillImportState.Running
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                val name = queryDisplayName(uri)
                if (!name.hasExtension(ZIP_EXTENSIONS)) {
                    SkillImportReport(emptyList(), fatal = SkillImportError.UNSUPPORTED_FILE)
                } else {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            skillRepository.importZip(input, name.substringBeforeLast('.'), scope)
                        } ?: throw java.io.IOException("openInputStream returned null")
                    }.getOrElse { SkillImportReport(emptyList(), fatal = SkillImportError.INVALID_ARCHIVE) }
                }
            }
            finishSkillImport(report)
        }
    }

    private suspend fun finishSkillImport(report: SkillImportReport) {
        _skillImportState.value = SkillImportState.Done(report)
        if (report.imported.isNotEmpty()) refreshSkills()
    }

    fun clearSkillImportState() {
        _skillImportState.value = SkillImportState.Idle
    }

    /** Query the display name (including extension) of the selected file; fall back to the end of the URI if it cannot be retrieved. */
    private fun queryDisplayName(uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        return queried ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()
    }

    /** Rescan subagent definitions (called after entering the settings page/deletion to reflect additions, deletions and modifications on the disk). */
    fun refreshSubAgents() {
        viewModelScope.launch {
            _subAgents.value = withContext(Dispatchers.IO) {
                agentDefinitionRepository.listAll().map { entry ->
                    SubAgentUiEntry(
                        name = entry.definition.name,
                        description = entry.definition.description,
                        scope = entry.scope,
                        disabled = agentDefinitionRepository.isDisabled(entry.definition.name),
                        providerId = entry.definition.providerId,
                        model = entry.definition.model,
                        reasoningEffort = entry.definition.reasoningEffort,
                        mode = entry.definition.mode,
                        allowedTools = entry.definition.allowedTools,
                        disallowedTools = entry.definition.disallowedTools,
                        inject = entry.definition.inject,
                        prompt = entry.definition.prompt,
                        filePath = entry.definition.filePath
                    )
                }
            }
        }
    }

    /** Delete the subagent definition file of the specified scope (unrecoverable), then refresh the list immediately. */
    /** Switch the sub-agent to enable/disable (write to agents.json of the corresponding scope); after being disabled, it will no longer be included in the dispatchable list of the main agent. */
    fun setSubAgentEnabled(name: String, enabled: Boolean, scope: AgentDefinitionScope) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { agentDefinitionRepository.setDisabled(name, !enabled, scope) }
            refreshSubAgents()
        }
    }

    /**
     * Save the subagent definition. [originalName] is the name before editing, and is null when creating a new one;
     * The result is converted to [subAgentSaveState], and the editing page returns to the list accordingly or reports an error on the spot.
     */
    fun saveSubAgent(
        form: AgentDefinitionForm,
        scope: AgentDefinitionScope,
        originalName: String? = null
    ) {
        if (_subAgentSaveState.value is SubAgentSaveState.Saving) return
        _subAgentSaveState.value = SubAgentSaveState.Saving
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                agentDefinitionRepository.save(form, scope, originalName)
            }
            _subAgentSaveState.value = if (error == null) {
                SubAgentSaveState.Saved
            } else {
                SubAgentSaveState.Failed(error)
            }
            if (error == null) refreshSubAgents()
        }
    }

    fun clearSubAgentSaveState() {
        _subAgentSaveState.value = SubAgentSaveState.Idle
    }

    /** Names of all currently registered tools (including MCP dynamic tools), for the editing page to check the tool whitelist and blacklist. */
    fun availableToolNames(): List<String> = toolRegistry.getAvailableTools().map { it.name }

    fun deleteSubAgent(name: String, scope: AgentDefinitionScope) {
        if (_subAgentDeleting.value != null) return
        _subAgentDeleting.value = name
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { agentDefinitionRepository.delete(name, scope) }
                refreshSubAgents()
            } finally {
                _subAgentDeleting.value = null
            }
        }
    }

    fun getMcpServerTools(serverName: String?): List<McpToolDescriptor> {
        if (serverName.isNullOrBlank()) return emptyList()
        return mcpManager.getServerTools(serverName)
    }

    fun setLogLevel(level: LogLevel) {
        viewModelScope.launch {
            logSettingsRepository.setLevel(level)
        }
    }

    // ── Check for updates──

    /**
     * Check for updates. Manual mode (click on the about page) is not subject to switches and daily restrictions; automatic mode (start on the homepage)
     * The switch needs to be turned on and it has not been tested that day. It will be silent when it fails (no error window pops up). Regardless of the result, it will be recorded that it has been tested that day.
     */
    fun checkUpdate(manual: Boolean) {
        if (!manual) {
            if (!updateCheckSettingsRepository.autoCheckEnabled) return
            if (updateCheckSettingsRepository.hasCheckedToday()) return
        }
        if (_updateCheckState.value == UpdateCheckUiState.Checking) return
        viewModelScope.launch {
            // Manual check displays "Detecting" feedback; automatic check is seamless and only pops up when a new version is detected.
            if (manual) {
                _updateCheckState.value = UpdateCheckUiState.Checking
            }
            val result = updateCheckService.checkForUpdate(
                currentVersion = currentVersionName(),
                channel = updateCheckSettingsRepository.channel
            )
            _updateCheckState.value = when (result) {
                is UpdateCheckResult.UpToDate -> {
                    if (manual) UpdateCheckUiState.UpToDate else UpdateCheckUiState.Idle
                }
                is UpdateCheckResult.NewVersion -> UpdateCheckUiState.NewVersion(
                    latestTag = result.info.latestTag,
                    changelog = result.info.changelog
                )
                is UpdateCheckResult.Error -> {
                    if (manual) UpdateCheckUiState.Error(result.message) else UpdateCheckUiState.Idle
                }
            }
            // Regardless of the result, refresh ~/.vyme/update-info.json for AI to read
            updateCheckSettingsRepository.writeUpdateInfo(
                currentVersion = currentVersionName(),
                channel = updateCheckSettingsRepository.channel,
                result = result
            )
            if (!manual) {
                updateCheckSettingsRepository.markCheckedToday()
            }
        }
    }

    /** Close the update pop-up window. */
    fun dismissUpdateCheck() {
        _updateCheckState.value = UpdateCheckUiState.Idle
    }

    /** Automatically check for updates switch (enabled by default). */
    fun setUpdateCheckEnabled(enabled: Boolean) {
        updateCheckSettingsRepository.autoCheckEnabled = enabled
        _updateCheckEnabled.value = enabled
    }

    /** Update channel: stable version / latest version. */
    fun setUpdateCheckChannel(channel: UpdateChannel) {
        updateCheckSettingsRepository.channel = channel
        _updateCheckChannel.value = channel
    }

    private fun currentVersionName(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
    }.getOrDefault("unknown")

    /**
     * Determine whether the log line belongs to a certain MCP server: only logs written by the MCP component are recognized (tag starts with `Mcp`,
     * Such as McpManager/McpClient/McpStdioTransport/McpTool), and the server is quoted in the message——
     * Either the message prefix `[name]` or the namespace tool name `mcp__name__`.
     * You can't just do a substring match by server name: that would pull in any irrelevant logs that happen to mention that name.
     */
    private fun isMcpServerLogLine(line: String, serverName: String): Boolean {
        if (!line.contains("[Mcp")) return false
        return line.contains("[$serverName]") || line.contains("mcp__${serverName}__")
    }

    fun refreshLogs(filterServerName: String? = _logViewerState.value.filterServerName, silent: Boolean = false) {
        loadLogs(
            filterServerName = filterServerName?.takeIf { it.isNotBlank() },
            preferredFileName = _logViewerState.value.selectedFileName,
            silent = silent
        )
    }

    fun selectLogFile(fileName: String) {
        loadLogs(
            filterServerName = _logViewerState.value.filterServerName,
            preferredFileName = fileName
        )
    }

    private fun loadLogs(filterServerName: String?, preferredFileName: String?, silent: Boolean = false) {
        viewModelScope.launch {
            if (!silent) {
                _logViewerState.update {
                    it.copy(
                        loading = true,
                        filterServerName = filterServerName,
                        error = null
                    )
                }
            }
            val state = withContext(Dispatchers.IO) {
                runCatching {
                    val files = FileLogger.listLogFiles()
                    val todayName = "log-${java.time.LocalDate.now()}.txt"
                    val selected = files.firstOrNull { it.name == preferredFileName }
                        ?: files.firstOrNull { it.name == todayName }
                        ?: files.lastOrNull()
                    if (selected == null) {
                        return@runCatching LogViewerUiState(
                            filterServerName = filterServerName,
                            error = context.getString(R.string.settings_log_no_files)
                        )
                    }

                    val rawLines = selected.readLines(Charsets.UTF_8)
                    val filteredLines = if (filterServerName.isNullOrBlank()) {
                        rawLines
                    } else {
                        rawLines.filter { line -> isMcpServerLogLine(line, filterServerName) }
                    }
                    val visibleLines = filteredLines.takeLast(MAX_LOG_LINES)

                    LogViewerUiState(
                        files = files.map { it.name },
                        selectedFileName = selected.name,
                        filterServerName = filterServerName,
                        content = visibleLines.joinToString("\n"),
                        totalLines = filteredLines.size,
                        shownLines = visibleLines.size
                    )
                }.getOrElse { e ->
                    LogViewerUiState(
                        filterServerName = filterServerName,
                        error = context.getString(R.string.settings_log_read_failed, e.message ?: "")
                    )
                }
            }
            _logViewerState.value = state
        }
    }

    // Only the persistence flag - starting and stopping the Service is uniformly completed by AIEditorApp monitoring enabledFlow.
    fun setKeepaliveEnabled(enabled: Boolean) {
        viewModelScope.launch {
            keepaliveSettingsRepository.setEnabled(enabled)
        }
    }

    // Only the persistence flag bit - the addition and deletion of window FLAG_KEEP_SCREEN_ON is completed uniformly by MainActivity monitoring enabledFlow.
    fun setScreenOnEnabled(enabled: Boolean) {
        viewModelScope.launch {
            screenOnSettingsRepository.setEnabled(enabled)
        }
    }

    fun setAgentSoundEnabled(enabled: Boolean) {
        viewModelScope.launch {
            agentSoundSettingsRepository.setEnabled(enabled)
        }
    }

    /** Whether to automatically remove the local model that no longer exists on the remote end after successfully pulling the model. */
    fun setAutoRemoveStaleModels(enabled: Boolean) {
        viewModelScope.launch {
            generalSettingsRepository.setAutoRemoveStaleModels(enabled)
        }
    }

    /** The display position of the task to-do area on the chat page (below the title bar/above the message bar/closed). */
    fun setTodoDisplayPosition(position: TodoDisplayPosition) {
        viewModelScope.launch {
            generalSettingsRepository.setTodoDisplayPosition(position)
        }
    }

    /** Whether to enter a new session or the latest session when starting (including switching workspaces). */
    fun setStartupSessionMode(mode: StartupSessionMode) {
        viewModelScope.launch {
            generalSettingsRepository.setStartupSessionMode(mode)
        }
    }

    /** Streaming request first word timeout (seconds); 0 means no limit. */
    fun setFirstByteTimeoutSec(sec: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setFirstByteTimeoutSec(sec)
        }
    }

    /** Streaming response adjacent data block interval timeout (seconds); 0 means no limit. */
    fun setStreamIdleTimeoutSec(sec: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setStreamIdleTimeoutSec(sec)
        }
    }

    /** Maximum number of retries for network requests; 0 means no retries. */
    fun setMaxNetworkRetries(count: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setMaxNetworkRetries(count)
        }
    }

    /** Whether the Enter key sends a message directly. */
    fun setEnterToSend(enabled: Boolean) {
        viewModelScope.launch {
            generalSettingsRepository.setEnterToSend(enabled)
        }
    }

    /** Autocompression trigger threshold (context window percentage, 1..100). */
    fun setCompactionThresholdPercent(percent: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setCompactionThresholdPercent(percent)
        }
    }

    /** sendFile The upper limit of single file size (MB, not less than 1). */
    fun setSendFileMaxSizeMb(mb: Int) {
        viewModelScope.launch {
            generalSettingsRepository.setSendFileMaxSizeMb(mb)
        }
    }

    /** Whether to delete the chat history of the external local workspace when removing it. */
    fun setDeleteExternalWorkspaceSessions(enabled: Boolean) {
        viewModelScope.launch {
            generalSettingsRepository.setDeleteExternalWorkspaceSessions(enabled)
        }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            themeSettingsRepository.setThemeMode(mode)
        }
    }

    fun setThemePreset(id: String) {
        viewModelScope.launch {
            themeSettingsRepository.setThemePresetId(id)
        }
    }

    fun setDynamicColorEnabled(enabled: Boolean) {
        viewModelScope.launch {
            themeSettingsRepository.setDynamicColorEnabled(enabled)
        }
    }

    /** Select a new background image (copy it to a private directory and replace it). */
    fun setBackgroundImage(uri: Uri) {
        viewModelScope.launch {
            backgroundSettingsRepository.setBackgroundImage(uri)
        }
    }

    /** Remove background image. */
    fun clearBackgroundImage() {
        viewModelScope.launch {
            backgroundSettingsRepository.clearBackground()
        }
    }

    /**
     * Adjust the background image transparency (0~0.2, the actual range is determined by MIN_ALPHA/MAX_ALPHA of BackgroundSettingsRepository).
     *
     * Dragging the slider will continuously enter dozens of values. DataStore is written serially, and placing the disks one by one will cause a backlog that is visible to the naked eye.
     * Reading back will reorganize the entire settings page. Only the last value is retained here, and it is written once after stopping for about 80ms.
     */
    fun setBackgroundAlpha(alpha: Float) {
        backgroundAlphaWriteJob?.cancel()
        backgroundAlphaWriteJob = viewModelScope.launch {
            delay(BACKGROUND_ALPHA_WRITE_DEBOUNCE_MS)
            backgroundSettingsRepository.setBackgroundAlpha(alpha)
        }
    }

    /** Set the application language; tag is an empty string or null to follow the system. */
    fun setLanguage(tag: String?) {
        viewModelScope.launch {
            languageSettingsRepository.setLanguage(tag?.takeIf { it.isNotBlank() })
        }
    }

    /**
     * Switch the currently selected container profile and press its [ContainerProfile.mode] to switch to the global execution mode simultaneously.
     *
     * Local mirror → [ExecutionMode.LOCAL_PROOT]; Remote SSH mirror → [ExecutionMode.REMOTE_SSH],
     * The connection parameters are parsed in real time by ActiveRemoteConnectionResolver according to the activation profile, and the resident subscription of AIEditorApp is reconnected accordingly.
     * Every time the delegation layer calls the read holder, the switch takes effect immediately without restarting.
     */
    fun setActiveContainerProfile(id: String) {
        viewModelScope.launch {
            applyProfile(id)
        }
    }

    /** Set the default container in remote workspace mode (optional only for local PRoot containers). */
    fun setDefaultContainerId(id: String) {
        viewModelScope.launch {
            containerSettingsRepository.setDefaultContainerId(id)
        }
    }

    /** Real machine ROOT detection status ("Command Execution Channel" page). */
    private val _rootProbeState = MutableStateFlow(RootProbeState.UNKNOWN)
    val rootProbeState: StateFlow<RootProbeState> = _rootProbeState.asStateFlow()

    /** Detect whether su is available (forced redetection, bypassing engine 30s cache; IO thread execution, su authorization pop-up window may be triggered for the first time). */
    fun probeDeviceRoot() {
        if (_rootProbeState.value == RootProbeState.PROBING) return
        _rootProbeState.value = RootProbeState.PROBING
        viewModelScope.launch(Dispatchers.IO) {
            val ok = deviceRootEngine.reprobeRoot()
            _rootProbeState.value = if (ok) RootProbeState.AVAILABLE else RootProbeState.UNAVAILABLE
        }
    }

    /**
     * Switch the command execution channel ("Command Execution Channel" setting page).
     *
     * The real machine ROOT is decoupled from the container profile and directly switches to ExecutionMode; sandbox/remote via container profile system
     * ([applyProfile] internal synchronization ExecutionMode): When cutting the sandbox, restore the currently activated local image first.
     * Otherwise, use the default container, and then use the built-in Alpine; when switching to remote, use the currently activated remote image, otherwise the first remote image,
     * Does not work when there is no remote mirror (the entrance is disabled on the UI side).
     */
    fun switchExecutionChannel(target: ExecutionMode) {
        if (target == executionModeHolder.currentMode()) return
        viewModelScope.launch {
            when (target) {
                ExecutionMode.DEVICE_ROOT -> {
                    executionModeRepository.setExecutionMode(ExecutionMode.DEVICE_ROOT)
                    executionModeHolder.setMode(ExecutionMode.DEVICE_ROOT)
                }
                ExecutionMode.LOCAL_PROOT -> {
                    val local = _customProfiles.value.firstOrNull {
                        it.id == _activeProfileId.value && it.mode == ExecutionMode.LOCAL_PROOT
                    } ?: _customProfiles.value.firstOrNull {
                        it.id == _defaultContainerId.value && it.mode == ExecutionMode.LOCAL_PROOT
                    } ?: _customProfiles.value.firstOrNull { it.mode == ExecutionMode.LOCAL_PROOT }
                        ?: ContainerProfile.BUILTIN_ALPINE
                    applyProfile(local.id)
                    // Switch to the sandbox channel and start preparing the container (decompress rootfs, idempotent: when ready, it is the fast path).
                    // This makes "switching channel" itself the initialization entrance - in the past, only entering the terminal page would trigger decompression.
                    // In the real machine ROOT mode, the terminal page uses the su detection branch (TerminalSessionManager).
                    // never decompresses, causing the container to permanently stop at "Uninitialized".
                    runCatching { containerInstaller.installRootfsIfNeed(local) }
                        .onFailure {
                            FileLogger.w("SettingsViewModel", "Failed to prepare container after switching to sandbox channel: ${it.message}")
                        }
                }
                ExecutionMode.REMOTE_SSH -> {
                    val remote = _customProfiles.value.firstOrNull {
                        it.id == _activeProfileId.value && it.mode == ExecutionMode.REMOTE_SSH
                    } ?: _customProfiles.value.firstOrNull { it.mode == ExecutionMode.REMOTE_SSH }
                        ?: return@launch
                    applyProfile(remote.id)
                }
            }
        }
    }

    /** Apply [id] as the currently active profile: persistence + press mode to switch execution mode. If it cannot be found, it will fall back to the first one in the list, and then it will be built in. */
    private suspend fun applyProfile(id: String) {
        val profile = _customProfiles.value.firstOrNull { it.id == id }
            ?: ContainerProfile.BUILTIN_ALPINE.takeIf { it.id == id }
            ?: _customProfiles.value.firstOrNull()
            ?: return
        containerSettingsRepository.setActiveProfile(profile.id)
        when (profile.mode) {
            ExecutionMode.LOCAL_PROOT -> {
                executionModeRepository.setExecutionMode(ExecutionMode.LOCAL_PROOT)
                executionModeHolder.setMode(ExecutionMode.LOCAL_PROOT)
            }

            ExecutionMode.REMOTE_SSH -> {
                if (profile.rootfsSource !is RootfsSource.RemoteSsh) return
                // The connection parameters are parsed in real time by ActiveRemoteConnectionResolver according to the activation profile, and the resident subscription of AIEditorApp is reconnected accordingly.
                executionModeRepository.setExecutionMode(ExecutionMode.REMOTE_SSH)
                executionModeHolder.setMode(ExecutionMode.REMOTE_SSH)
            }

            // profile can only be local/remote mirroring; the real machine ROOT channel can be directly switched to ExecutionMode from the "Command Execution Channel" setting page
            ExecutionMode.DEVICE_ROOT -> Unit
        }
    }

    /** Reset container: Built-in factory reset (clear overwrite configuration + delete rootfs), customize local image to delete rootfs and re-decompress next time. Remote SSH has no local data and the UI does not provide entry. */
    fun resetContainer(profile: ContainerProfile) {
        if (_containerReset.value != null) return
        viewModelScope.launch {
            if (profile.isBuiltin) {
                containerSettingsRepository.upsertCustomProfile(ContainerProfile.BUILTIN_ALPINE)
            }
            withResetProgress(profile) { onProgress ->
                containerInstaller.resetRootfs(profile, onProgress)
            }
        }
    }

    /** Delete the rootfs that comes with the profile and clean it with progress; built-in and remote SSH do not have local rootfs to delete, and the progress box does not pop up. */
    private suspend fun cleanRootfsWithProgress(profile: ContainerProfile) {
        if (profile.isBuiltin || profile.rootfsSource is RootfsSource.RemoteSsh) {
            containerInstaller.deleteCustomRootfs(profile)
            return
        }
        withResetProgress(profile) { onProgress ->
            containerInstaller.deleteCustomRootfs(profile, onProgress)
        }
    }

    /**
     * Cover the rootfs deletion once: during this period, write the number of deleted entries into the [_containerReset] driver progress box, and clear it after completion.
     * It takes tens of seconds to delete a large container. The deletion itself runs on the IO thread, and the interface only waits without lag.
     */
    private suspend fun withResetProgress(
        profile: ContainerProfile,
        block: suspend ((Int) -> Unit) -> Unit
    ) {
        _containerReset.value = ContainerResetUiState(profile.name, 0)
        try {
            block { deleted -> _containerReset.value = ContainerResetUiState(profile.name, deleted) }
        } finally {
            _containerReset.value = null
        }
    }

    /** Empty recovery: Add the built-in Alpine default configuration back to the list. */
    fun restoreBuiltinAlpine() {
        viewModelScope.launch {
            containerSettingsRepository.upsertCustomProfile(ContainerProfile.BUILTIN_ALPINE)
        }
    }

    /** Save (add/overwrite) the custom container profile. */
    fun saveCustomContainerProfile(profile: ContainerProfile) {
        viewModelScope.launch {
            containerSettingsRepository.upsertCustomProfile(profile)
        }
    }

    /** Edit custom profile: overwrite configuration; if the image source changes, delete the old rootfs and trigger re-decompression. */
    fun editCustomContainerProfile(profile: ContainerProfile) {
        viewModelScope.launch {
            val old = _customProfiles.value.firstOrNull { it.id == profile.id }
            val oldUri = (old?.rootfsSource as? RootfsSource.LocalFile)?.uri
            val newUri = (profile.rootfsSource as? RootfsSource.LocalFile)?.uri
            if (old != null && oldUri != newUri) {
                cleanRootfsWithProgress(profile)
            }
            containerSettingsRepository.upsertCustomProfile(profile)
        }
    }

    /** Delete the container profile (the built-in Alpine can also be deleted, and it will be restored from an empty state after deletion), and clean up the local rootfs. */
    fun deleteContainerProfile(profile: ContainerProfile) {
        viewModelScope.launch {
            containerSettingsRepository.deleteCustomProfile(profile.id)
            cleanRootfsWithProgress(profile)
            if (_activeProfileId.value == profile.id) {
                // What is deleted is the currently activated item: switch to the first remaining one; if the list is empty, fall back to the built-in id (the engine Alpine takes care of it)
                val remaining = _customProfiles.value.filterNot { it.id == profile.id }
                applyProfile(remaining.firstOrNull()?.id ?: ContainerProfile.BUILTIN_ID)
            }
        }
    }

    /** Mark announcement has been shown: the current content hash is written into the storage, and the next time the content remains unchanged, it will not be played again; the content will be updated and the hash will be changed naturally. */
    fun markContainerAnnouncementShown() {
        viewModelScope.launch {
            containerSettingsRepository.markAnnouncementShown(sha256(_containerAnnouncementText.value))
        }
    }

    /** The announcement on the page marked "Prompt Word" has been displayed; the same as the container announcement, it will be automatically re-populated after the content is updated (hash change). */
    fun markPromptsAnnouncementShown() {
        viewModelScope.launch {
            generalSettingsRepository.markPromptsAnnouncementShown(sha256(_promptsAnnouncementText.value))
        }
    }

    /** Switch global download source (official/Huawei Cloud/Alibaba Cloud/Tencent Cloud, etc.). */
    fun setImageSource(sourceId: String) {
        _selectedImageSource.value = sourceId
    }

    /** Source display name: According to the interface language, take the name defined in the directory JSON. When following the system language, press the system language. */
    fun sourceDisplayName(sourceId: String, languageTag: String?): String {
        val lang = languageTag?.takeIf { it.isNotBlank() } ?: java.util.Locale.getDefault().language
        val key = if (lang.startsWith("zh", ignoreCase = true)) "zh" else "en"
        return containerImageCatalog.sourceName(sourceId, key) ?: sourceId
    }

    /** Start downloading the image: combine the URL according to the current architecture and the global source, and write the progress to [_containerImageDownload] in real time. */
    fun startContainerImageDownload(entry: ContainerImageEntry, sourceId: String) {
        if (_containerImageDownload.value is ContainerImageDownloadUiState.Downloading) return
        val url = containerImageCatalog.urlFor(entry, sourceId, ContainerImageCatalog.CURRENT_ABI) ?: return
        val suffix = when {
            url.endsWith(".tar.gz") -> "tar.gz"
            url.endsWith(".tar.xz") || url.endsWith(".txz") -> "tar.xz"
            url.endsWith(".tgz") -> "tgz"
            else -> "tar.gz"
        }
        val fileName = "download_${entry.id}_${entry.version}_${System.currentTimeMillis()}.$suffix"
        downloadJob = viewModelScope.launch {
            _containerImageDownload.value =
                ContainerImageDownloadUiState.Downloading(entry.id, entry.name, entry.version, sourceId, 0, 0)
            try {
                val uri = containerImageDownloader.download(url, fileName) { read, total ->
                    _containerImageDownload.value = ContainerImageDownloadUiState.Downloading(
                        entry.id, entry.name, entry.version, sourceId, read, total
                    )
                }
                // After the download is completed, the record is persisted, whether it is installed or not, and is visible across restarts.
                containerSettingsRepository.upsertDownloadedImage(DownloadedImageRecord(entry.id, uri))
                _containerImageDownload.value =
                    ContainerImageDownloadUiState.Done(entry.id, entry.name, entry.version, uri)
            } catch (e: kotlinx.coroutines.CancellationException) {
                _containerImageDownload.value = ContainerImageDownloadUiState.Idle
                throw e
            } catch (e: Exception) {
                _containerImageDownload.value =
                    ContainerImageDownloadUiState.Error(entry.id, e.message ?: context.getString(R.string.container_download_failed, ""))
            }
        }
    }

    /** Cancel ongoing downloads (half-finished files are cleaned up by the downloader). */
    fun cancelContainerImageDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    /**
     * Import the downloaded image into the container list as a custom profile (the import can be repeated and a new profile will be created each time). The subsequent process is the same as manual import.
     */
    fun importDownloadedImage(entryId: String, fileUri: String) {
        val entry = _imageCatalog.value.firstOrNull { it.id == entryId } ?: return
        viewModelScope.launch {
            val profile = ContainerProfile(
                id = "custom-${System.currentTimeMillis()}",
                name = "${entry.name} ${entry.version}",
                rootfsSource = RootfsSource.LocalFile(fileUri),
                shellPath = null,
                extraArgs = ContainerProfile.DEFAULT_PROOT_ARGS,
                isBuiltin = false
            )
            containerSettingsRepository.upsertCustomProfile(profile)
            // Keep the downloaded record and only mark it as imported; the UI status does not disappear.
            containerSettingsRepository.upsertDownloadedImage(DownloadedImageRecord(entryId, fileUri, installed = true))
            _containerImageDownload.value = ContainerImageDownloadUiState.Idle
        }
    }

    /** Delete the downloaded image: clear the record + delete the downloaded file (only for the rootfs_images directory to prevent accidental deletion); if the entry is being downloaded, cancel it first. */
    fun deleteDownloadedImage(entryId: String) {
        val record = _downloadedImages.value[entryId] ?: return
        if ((_containerImageDownload.value as? ContainerImageDownloadUiState.Downloading)?.entryId == entryId) {
            cancelContainerImageDownload()
        }
        viewModelScope.launch {
            runCatching {
                val file = java.io.File(Uri.parse(record.fileUri).path ?: return@runCatching)
                if (file.parentFile?.name == "rootfs_images") file.delete()
            }
            containerSettingsRepository.removeDownloadedImage(entryId)
        }
    }

    /** Set the image recognition model; leaving providerId blank is equivalent to [clearVisionModel] (follow the chat model). */
    fun setVisionModel(providerId: String, model: String) {
        viewModelScope.launch {
            visionModelSettingsRepository.setVisionModel(providerId, model)
        }
    }

    /** Clear the image recognition model - fall back to following the current chat model. */
    fun clearVisionModel() {
        viewModelScope.launch {
            visionModelSettingsRepository.clear()
        }
    }

    /** Set the compression-specific model; leaving providerId blank is equivalent to [clearCompactionModel] (follow the chat model). */
    fun setCompactionModel(providerId: String, model: String) {
        viewModelScope.launch {
            compactionModelSettingsRepository.setCompactionModel(providerId, model)
        }
    }

    /** Clear the compressed special model - fall back to following the current chat model. */
    fun clearCompactionModel() {
        viewModelScope.launch {
            compactionModelSettingsRepository.clear()
        }
    }

    /** Set a special model for title summary; leave providerId blank and equivalent to [clearTitleModel] (follow the chat model). */
    fun setTitleModel(providerId: String, model: String) {
        viewModelScope.launch {
            titleModelSettingsRepository.setTitleModel(providerId, model)
        }
    }

    /** Clear the title summary special model - fall back to following the current chat model. */
    fun clearTitleModel() {
        viewModelScope.launch {
            titleModelSettingsRepository.clear()
        }
    }

    /** Set up a special model for image generation; leaving providerId blank is equivalent to [clearImageGenModel] (not configured). */
    fun setImageGenModel(providerId: String, model: String) {
        viewModelScope.launch {
            imageGenModelSettingsRepository.setImageGenModel(providerId, model)
        }
    }

    /** Clear the special model for drawing-return to the unconfigured state (the drawing tool will prompt to configure it first). */
    fun clearImageGenModel() {
        viewModelScope.launch {
            imageGenModelSettingsRepository.clear()
        }
    }

    /** Set up the AI ​​command reviewer-specific model; leaving providerId blank is equivalent to [clearReviewerModel] (follow the chat model). */
    fun setReviewerModel(providerId: String, model: String) {
        viewModelScope.launch {
            reviewerModelSettingsRepository.setReviewerModel(providerId, model)
        }
    }

    fun clearReviewerModel() {
        viewModelScope.launch {
            reviewerModelSettingsRepository.clear()
        }
    }

    /**
     * Save "Context Window Unified Value". When the required items (total context window, output window) are missing, the storage layer will automatically
     * When the switch is turned back to off, [ContextWindowOverrideUiState] is refreshed - the UI does not have to decide by itself.
     */
    fun saveContextWindowOverride(contextTokens: Int, inputTokens: Int?, outputTokens: Int?) {
        viewModelScope.launch {
            contextWindowOverrideRepository.save(contextTokens, inputTokens, outputTokens)
        }
    }

    /** Directly switch "Context Window Unified Value" on and off; it cannot be opened if the required fields are not complete. */
    fun setContextWindowOverrideEnabled(enabled: Boolean) {
        viewModelScope.launch {
            contextWindowOverrideRepository.setEnabled(enabled)
        }
    }

    fun setTokenStatsPeriod(period: TokenStatsPeriod) {
        _tokenStatsPeriod.value = period
        // After cutting the period, the details and statistical slicing return to the first page
        _tokenStatsPage.value = 0
        _providerStatsPage.value = 0
        _modelStatsPage.value = 0
    }

    /** Set supplier filtering (null means all). */
    fun setFilterProviderId(providerId: String?) {
        if (_filterProviderId.value == providerId) return
        _filterProviderId.value = providerId
        _tokenStatsPage.value = 0
        _providerStatsPage.value = 0
        _modelStatsPage.value = 0
    }

    /** Set model filtering (null means all). */
    fun setFilterModel(model: String?) {
        if (_filterModel.value == model) return
        _filterModel.value = model
        _tokenStatsPage.value = 0
        _providerStatsPage.value = 0
        _modelStatsPage.value = 0
    }

    /** Clear all filters. */
    fun clearTokenStatsFilters() {
        if (_filterProviderId.value == null && _filterModel.value == null) return
        _filterProviderId.value = null
        _filterModel.value = null
        _tokenStatsPage.value = 0
        _providerStatsPage.value = 0
        _modelStatsPage.value = 0
    }

    /**
     * Estimated cost for a single call (USD); null is returned if the model has no unit price.
     * Unit price analysis and cache price fallback are unified in [ModelCostCalculator].
     */
    private suspend fun callCostUsd(
        providerId: String?,
        model: String?,
        inputTokens: Long,
        cachedInputTokens: Long,
        outputTokens: Long,
        cacheCreationTokens: Long = 0
    ): Double? {
        val modelId = model ?: return null
        val provider = _providers.value.firstOrNull { it.id == providerId }
        return modelCostCalculator.costUsd(
            providerId = providerId.orEmpty(),
            providerType = provider?.type ?: ProviderType.OPENAI,
            model = modelId,
            inputTokens = inputTokens,
            cachedInputTokens = cachedInputTokens,
            outputTokens = outputTokens,
            cacheCreationTokens = cacheCreationTokens
        )
    }

    /** Turn the page of call details; clamp to the legal range when out of bounds. */
    fun setTokenStatsPage(page: Int) {
        val total = _tokenStats.value.callsTotal
        val lastPage = if (total == 0) 0 else (total - 1) / CALLS_PAGE_SIZE
        _tokenStatsPage.value = page.coerceIn(0, lastPage)
    }

    /** Channel statistics page turning; when crossing the boundary, it is clamped to the legal range. */
    fun setProviderStatsPage(page: Int) {
        val total = _tokenStats.value.providersTotal
        val lastPage = if (total == 0) 0 else (total - 1) / STATS_PAGE_SIZE
        _providerStatsPage.value = page.coerceIn(0, lastPage)
    }

    /** Model statistics page turning; when out of bounds, it is clamped to the legal range. */
    fun setModelStatsPage(page: Int) {
        val total = _tokenStats.value.modelsTotal
        val lastPage = if (total == 0) 0 else (total - 1) / STATS_PAGE_SIZE
        _modelStatsPage.value = page.coerceIn(0, lastPage)
    }

    /** Clear all call records (reset in the upper right corner of the Token statistics page); Room Flow automatically refreshes each aggregation to empty. */
    fun resetTokenStats() {
        viewModelScope.launch {
            llmCallRecordDao.deleteAll()
            _filterProviderId.value = null
            _filterModel.value = null
            _tokenStatsPage.value = 0
            _providerStatsPage.value = 0
            _modelStatsPage.value = 0
        }
    }

    fun setProviderEnabled(id: String, isEnabled: Boolean) {
        viewModelScope.launch {
            repository.setProviderEnabled(id, isEnabled)
        }
    }

    fun saveProvider(provider: AIProviderConfig) {
        viewModelScope.launch {
            val removedModels = (repository.getProviderById(provider.id)?.models ?: emptyList())
                .toSet() - provider.models.toSet()
            repository.saveProvider(provider)
            if (removedModels.isNotEmpty()) cleanupRemovedModels(provider, removedModels)
            // Reset the provider's panel state in memory after saving so that the home page is instantly reloaded with the latest scripts and configurations
            _providerDashboards.update { it - provider.id }
        }
    }

    /**
     * After the model is removed from the list, clear all selected states that still point to it, otherwise the homepage and each dedicated model will still send requests for the deleted model.
     * The session binding model is not cleaned here. It is verified and rolled back when read by resolveProviderConfig / AIChatPanel to avoid traversing all historical sessions.
     */
    private suspend fun cleanupRemovedModels(provider: AIProviderConfig, removed: Set<String>) {
        if (provider.selectedModel in removed) {
            repository.setSelectedModel(provider.id, provider.models.firstOrNull() ?: "")
        }
        if (defaultModelSettingsRepository.getDefaultProviderId() == provider.id &&
            defaultModelSettingsRepository.getDefaultModel() in removed
        ) {
            defaultModelSettingsRepository.clear()
        }
        if (visionModelSettingsRepository.getVisionProviderId() == provider.id &&
            visionModelSettingsRepository.getVisionModel() in removed
        ) {
            visionModelSettingsRepository.clear()
        }
        if (imageGenModelSettingsRepository.getImageGenProviderId() == provider.id &&
            imageGenModelSettingsRepository.getImageGenModel() in removed
        ) {
            imageGenModelSettingsRepository.clear()
        }
        if (compactionModelSettingsRepository.getCompactionProviderId() == provider.id &&
            compactionModelSettingsRepository.getCompactionModel() in removed
        ) {
            compactionModelSettingsRepository.clear()
        }
        if (titleModelSettingsRepository.getTitleProviderId() == provider.id &&
            titleModelSettingsRepository.getTitleModel() in removed
        ) {
            titleModelSettingsRepository.clear()
        }
        if (reviewerModelSettingsRepository.getReviewerProviderId() == provider.id &&
            reviewerModelSettingsRepository.getReviewerModel() in removed
        ) {
            reviewerModelSettingsRepository.clear()
        }
    }

    fun deleteProvider(id: String) {
        viewModelScope.launch {
            repository.deleteProvider(id)
        }
    }

    /** Long press and drag sorting of the provider list: synchronously update the memory order (the reorderable library requires that the list has been updated before onMove returns, otherwise the drag items flash), and then asynchronously persists the sortOrder. */
    fun reorderProviders(fromIndex: Int, toIndex: Int) {
        if (fromIndex == toIndex) return
        val current = _providers.value
        if (fromIndex !in current.indices || toIndex !in current.indices) return
        val reordered = current.toMutableList().apply {
            add(toIndex, removeAt(fromIndex))
        }
        _providers.value = reordered
        viewModelScope.launch {
            repository.reorderProviders(reordered)
        }
    }

    fun fetchModels(provider: AIProviderConfig) {
        viewModelScope.launch {
            _fetchState.value = FetchState.Loading
            modelApiService.fetchModels(provider.baseUrl, provider.firstUsableApiKey, provider.type, provider.useFullUrl, provider.customHeaders)
                .onSuccess { result ->
                    _fetchState.value = FetchState.Success(result.models, result.debugInfo)
                    resolveModelMetadata(provider.id, provider.type, result.models)
                }
                .onFailure { error ->
                    val debug = (error as? vyme.ai.agent.feature.settings.data.remote.FetchModelsException)?.debugInfo
                    _fetchState.value = FetchState.Error(
                        error.message ?: context.getString(R.string.settings_models_fetch_failed),
                        debug
                    )
                }
        }
    }

    fun resolveModelMetadata(providerId: String, type: ProviderType, modelIds: List<String>) {
        val normalizedIds = modelIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (normalizedIds.isEmpty()) return
        viewModelScope.launch {
            val metadata = modelMetadataService.resolveAll(providerId, type, normalizedIds)
            _modelMetadata.update { current ->
                current + metadata.mapKeys { (model, _) -> modelMetadataKey(providerId, model) }
            }
        }
    }

    /**
     * Loads all model metadata of all enabled providers and merges them into [modelMetadata].
     * Called when entering --
     * These pages do not resolve when editing a single provider like ProviderEditor.
     * If it is not actively loaded, the map will be empty and all models will be misjudged as not supporting images.
     *
     * Implementation points (to avoid setting page lag):
     * - A single coroutine processes each provider sequentially: the first resolveAll triggers catalog loading (memory/disk 24h cache/built-in assets) and writes to the memory cache,
     *   Subsequent providers hit the cache. The resolve link does not send network requests, and models.dev refresh is triggered asynchronously when the app starts.
     * - One-time update after all parsing to avoid repeated reorganization of the settings page caused by multiple emits.
     */
    fun loadAllModelMetadata() {
        val enabled = _providers.value.filter { it.isEnabled }
        if (enabled.isEmpty()) return
        viewModelScope.launch {
            val resolved = mutableMapOf<String, ModelMetadata>()
            for (provider in enabled) {
                val ids = provider.models.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                if (ids.isEmpty()) continue
                modelMetadataService.resolveAll(provider.id, provider.type, ids)
                    .forEach { (model, meta) -> resolved[modelMetadataKey(provider.id, model)] = meta }
            }
            if (resolved.isNotEmpty()) {
                _modelMetadata.update { it + resolved }
            }
        }
    }

    fun resetFetchState() {
        _fetchState.value = FetchState.Idle
    }

    fun testModel(provider: AIProviderConfig, model: String) {
        viewModelScope.launch {
            _testing.update { it + model }
            val result = modelApiService.testModel(provider.baseUrl, provider.firstUsableApiKey, provider.type, provider.useFullUrl, provider.useResponseApi, model, provider.customHeaders)
            _testResults.update { it + (model to result) }
            _testing.update { it - model }
        }
    }

    fun clearTestResults() {
        _testResults.value = emptyMap()
        _testing.value = emptySet()
    }

    /**
     * Loads the list of available panel scripts (called when the script selector is opened). After the engine enumerates the IO thread,
     * In remote mode, it is the remote `~/.vyme/scripts` to avoid doing SFTP enumeration on the main thread.
     */
    fun loadDashboardScripts() {
        viewModelScope.launch {
            _dashboardScripts.value = withContext(Dispatchers.IO) {
                providerDashboardRunner.listAvailableScripts()
            }
        }
    }

    fun testDashboardScript(provider: AIProviderConfig, scriptPath: String) {
        viewModelScope.launch {
            _dashboardTestState.value = ProviderDashboardState.Loading
            providerDashboardRunner.runScript(provider, scriptPath)
                .onSuccess { result ->
                    _dashboardTestState.value = ProviderDashboardState.Success(result)
                }
                .onFailure { error ->
                    _dashboardTestState.value = ProviderDashboardState.Error(
                        error.message ?: context.getString(R.string.dashboard_exec_failed),
                        error.localizedMessage ?: ""
                    )
                }
        }
    }

    fun clearDashboardTestState() {
        _dashboardTestState.value = ProviderDashboardState.Idle
    }

    fun refreshProviderDashboard(
        provider: AIProviderConfig,
        context: DashboardContext? = null,
        force: Boolean = false
    ) {
        if (provider.dashboardScriptPath.isBlank()) {
            _providerDashboards.update { it - provider.id }
            return
        }
        val current = _providerDashboards.value[provider.id]
        if (!force && current is ProviderDashboardState.Success) return
        if (current is ProviderDashboardState.Loading) return

        // Do not switch to Loading when there is Success to avoid high UI collapse and then recovery (fold → expand and flash)
        val showLoading = current !is ProviderDashboardState.Success
        viewModelScope.launch {
            if (showLoading) {
                _providerDashboards.update { it + (provider.id to ProviderDashboardState.Loading) }
            }
            providerDashboardRunner.runScript(provider, context = context)
                .onSuccess { result ->
                    _providerDashboards.update { it + (provider.id to ProviderDashboardState.Success(result)) }
                }
                .onFailure { error ->
                    // Function parameter context: DashboardContext masks the ApplicationContext of the class;
                    // And this is within launch{}, this has become CoroutineScope and must be qualified with a class label
                    _providerDashboards.update { it + (provider.id to ProviderDashboardState.Error(error.message ?: this@SettingsViewModel.context.getString(R.string.dashboard_query_failed))) }
                }
        }
    }

    fun selectModel(providerId: String, model: String) {
        viewModelScope.launch {
            repository.setSelectedModel(providerId, model)
        }
    }

    fun deleteGlobalRule(rule: PermissionRule) {
        viewModelScope.launch { permissionRulesRepository.removeGlobalRule(rule) }
    }

    fun deleteProjectRule(rule: PermissionRule) {
        val name = currentProjectName.value ?: return
        viewModelScope.launch { permissionRulesRepository.removeProjectRule(name, rule) }
    }

    fun promoteRuleToGlobal(rule: PermissionRule) {
        val name = currentProjectName.value ?: return
        viewModelScope.launch { permissionRulesRepository.promoteToGlobal(name, rule) }
    }

    fun setDisableSafetyInterception(disabled: Boolean) {
        viewModelScope.launch { toolSafetySettingsRepository.setDisableSafetyInterception(disabled) }
    }

    /** Switch command authorization gear. */
    fun setCommandAuthLevel(level: CommandAuthLevel) {
        viewModelScope.launch { toolSafetySettingsRepository.setCommandAuthLevel(level) }
    }

    /** Added user-created high-risk interception rules. */
    fun addHighRiskRule(rule: HighRiskRule) {
        viewModelScope.launch { highRiskRulesRepository.addRule(rule) }
    }

    /** Update high-risk interception rules (edit content or switch). */
    fun updateHighRiskRule(rule: HighRiskRule) {
        viewModelScope.launch { highRiskRulesRepository.updateRule(rule) }
    }

    fun removeHighRiskRule(id: String) {
        viewModelScope.launch { highRiskRulesRepository.removeRule(id) }
    }

    /** Restore high-risk rule defaults (user-created rules are retained). */
    fun resetHighRiskRules() {
        viewModelScope.launch { highRiskRulesRepository.resetToPresets() }
    }
}

/** Read the announcement md (zh uses the Chinese version, the rest are in English); when following the system language, judge according to the system language. If the reading fails, an empty string will be returned (empty content will not pop up). */
private fun loadContainerAnnouncement(context: Context, languageTag: String?): String {
    val lang = languageTag?.takeIf { it.isNotBlank() } ?: java.util.Locale.getDefault().language
    val zh = lang.startsWith("zh", ignoreCase = true)
    return runCatching {
        context.assets.open("announcements/container-guide.${if (zh) "zh" else "en"}.md")
            .bufferedReader().use { it.readText() }
    }.getOrDefault("")
}

/** Read the announcement md of the "Prompt Words" page (zh uses the Chinese version, the rest are English versions); if the reading fails, an empty string will be returned (empty content will not pop up). */
private fun loadPromptsAnnouncement(context: Context, languageTag: String?): String {
    val lang = languageTag?.takeIf { it.isNotBlank() } ?: java.util.Locale.getDefault().language
    val zh = lang.startsWith("zh", ignoreCase = true)
    return runCatching {
        context.assets.open("announcements/prompts-guide.${if (zh) "zh" else "en"}.md")
            .bufferedReader().use { it.readText() }
    }.getOrDefault("")
}

/** SHA-256 hexadecimal digest, used for announcement content comparison: when the content is updated, the hash will change and it will pop up again automatically. */
private fun sha256(text: String): String =
    java.security.MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }

/** Whether the extension of the file name (lowercase, without dot) is in the [exts] whitelist. */
private fun String.hasExtension(exts: Set<String>): Boolean {
    val dot = lastIndexOf('.')
    if (dot < 0 || dot == length - 1) return false
    return substring(dot + 1).lowercase() in exts
}

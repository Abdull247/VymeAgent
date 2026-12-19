package vyme.ai.agent.di

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import vyme.ai.agent.feature.agent.data.local.dao.AgentMessageDao
import vyme.ai.agent.feature.agent.data.local.dao.ChatSessionDao
import vyme.ai.agent.feature.agent.data.local.dao.CheckpointDao
import vyme.ai.agent.feature.agent.data.local.dao.LlmCallRecordDao
import vyme.ai.agent.feature.agent.data.local.dao.PersonalMemoryDao
import vyme.ai.agent.feature.agent.domain.memory.personal.PersonalMemoryRepository
import vyme.ai.agent.feature.agent.data.local.dao.TodoItemDao
import vyme.ai.agent.feature.settings.data.local.dao.AIProviderDao
import vyme.ai.agent.feature.settings.domain.repository.AIProviderRepository
import vyme.ai.agent.feature.agent.data.local.database.AgentDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import vyme.ai.agent.feature.agent.data.remote.anthropic.AnthropicApi
import vyme.ai.agent.feature.agent.data.remote.gemini.GeminiApi
import vyme.ai.agent.feature.agent.data.remote.openai.OpenAIApi
import vyme.ai.agent.feature.agent.domain.container.CommandEngine
import vyme.ai.agent.feature.agent.domain.container.DelegatingCommandEngine
import vyme.ai.agent.feature.agent.domain.container.LinuxContainerEngine
import vyme.ai.agent.feature.agent.domain.container.RemoteSshConnection
import vyme.ai.agent.feature.agent.domain.container.RemoteSshEngine
import vyme.ai.agent.feature.agent.domain.container.SharedPrefsSshHostKeyStore
import vyme.ai.agent.feature.agent.domain.container.SharedPrefsSshLoginKeyStore
import vyme.ai.agent.feature.agent.domain.container.SshHostKeyStore
import vyme.ai.agent.feature.agent.domain.container.SshLoginKeyStore
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import vyme.ai.agent.feature.agent.domain.tool.file.ReadFileTool
import vyme.ai.agent.feature.agent.domain.tool.file.SendFileTool
import vyme.ai.agent.feature.agent.domain.tool.file.GenerateImageTool
import vyme.ai.agent.feature.agent.domain.tool.file.ViewImageTool
import vyme.ai.agent.feature.agent.domain.tool.file.WriteFileTool
import vyme.ai.agent.feature.agent.domain.tool.editor.EditFileTool
import vyme.ai.agent.feature.agent.domain.tool.container.ExecuteCommandTool
import vyme.ai.agent.feature.agent.domain.tool.container.TerminalSessionTool
import vyme.ai.agent.feature.agent.domain.tool.explorer.ListFilesTool
import vyme.ai.agent.feature.agent.domain.tool.explorer.SearchCodeTool
import vyme.ai.agent.feature.agent.domain.tool.shizuku.ShizukuTool
import vyme.ai.agent.feature.agent.domain.tool.skill.LoadSkillTool
import vyme.ai.agent.feature.agent.domain.tool.question.AskUserQuestionTool
import vyme.ai.agent.feature.agent.domain.tool.todo.TodoTool
import vyme.ai.agent.feature.agent.domain.tool.subagent.TaskTool
import vyme.ai.agent.feature.agent.domain.tool.subagent.MessageParentTool
import vyme.ai.agent.feature.agent.domain.subagent.SubAgentEventBus
import vyme.ai.agent.feature.agent.domain.prompt.SystemPromptProvider
import vyme.ai.agent.feature.agent.domain.workflow.AgentWorkflow
import vyme.ai.agent.feature.agent.domain.tool.ToolPermissionManager
import vyme.ai.agent.feature.agent.domain.permission.ToolPermissionPolicyEngine
import vyme.ai.agent.feature.agent.domain.tool.ToolRegistry
import vyme.ai.agent.feature.agent.domain.tool.ToolInvoker
import vyme.ai.agent.feature.settings.data.remote.ModelMetadataService
import vyme.ai.agent.feature.terminal.domain.DelegatingTerminalSessionProvider
import vyme.ai.agent.feature.terminal.domain.RemoteTerminalSessionManager
import vyme.ai.agent.feature.terminal.domain.TerminalSessionManager
import vyme.ai.agent.feature.terminal.domain.TerminalSessionProvider
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import vyme.ai.agent.feature.workspace.domain.DelegatingFileAccess
import vyme.ai.agent.feature.workspace.domain.LocalFileAccess
import vyme.ai.agent.feature.workspace.domain.RemoteSftpFileAccess
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

import vyme.ai.agent.core.db.MigrationLoader
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.checkpoint.CheckpointManager
import vyme.ai.agent.feature.agent.domain.notification.AgentEventInjector
import vyme.ai.agent.feature.agent.domain.notification.AgentNotificationCenter
import vyme.ai.agent.feature.agent.domain.notification.DefaultAgentEventInjector
import vyme.ai.agent.feature.agent.domain.session.MessagePersistenceUseCase
import vyme.ai.agent.feature.agent.domain.session.SessionUseCase
import vyme.ai.agent.feature.agent.domain.tool.mcp.ManageMcpTool
import vyme.ai.agent.feature.agent.domain.tool.memory.MemoryTool
import vyme.ai.agent.feature.agent.domain.tool.mode.PlanApprovalManager
import vyme.ai.agent.feature.agent.domain.tool.mode.PlanModeTool
import vyme.ai.agent.feature.agent.domain.tool.search.WebFetchTool
import vyme.ai.agent.feature.agent.domain.tool.search.WebSearchTool
import vyme.ai.agent.feature.agent.domain.tool.browser.BrowserTool
import vyme.ai.agent.feature.agent.domain.tool.github.GitHubTool
import vyme.ai.agent.feature.agent.domain.tool.github.GitHubWriteTool
import vyme.ai.agent.feature.agent.domain.tool.e2b.E2bTool
import vyme.ai.agent.feature.agent.domain.tool.instabox.InstaboxTool
import vyme.ai.agent.feature.agent.domain.tool.renderlayout.RenderLayoutTool
import vyme.ai.agent.feature.agent.domain.workflow.ContextCompactor
import vyme.ai.agent.feature.agent.domain.workflow.StatefulAgentWorkflow
import vyme.ai.agent.feature.settings.data.repository.CompactionModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.DefaultModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.GeneralSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.LanguageSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.ProviderKeyRotator
import vyme.ai.agent.feature.settings.data.repository.ReviewerModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.TitleModelSettingsRepository
import vyme.ai.agent.feature.workspace.data.local.dao.RemoteConnectionDao
import vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository

@Module
@InstallIn(SingletonComponent::class)
object AgentModule {

    @Provides
    @Singleton
    fun provideAgentDatabase(@ApplicationContext context: Context): AgentDatabase {
        return Room.databaseBuilder(
            context,
            AgentDatabase::class.java,
            AgentDatabase.DATABASE_NAME
        ).addMigrations(*MigrationLoader.loadMigrations(context))
            .build()
    }

    @Provides
    @Singleton
    fun provideCheckpointDao(database: AgentDatabase): CheckpointDao {
        return database.checkpointDao()
    }

    @Provides
    @Singleton
    fun provideAgentMessageDao(database: AgentDatabase): AgentMessageDao {
        return database.agentMessageDao()
    }

    @Provides
    @Singleton
    fun provideChatSessionDao(database: AgentDatabase): ChatSessionDao {
        return database.chatSessionDao()
    }

    @Provides
    @Singleton
    fun provideAIProviderDao(database: AgentDatabase): AIProviderDao {
        return database.aiProviderDao()
    }

    @Provides
    @Singleton
    fun provideRemoteConnectionDao(database: AgentDatabase): RemoteConnectionDao {
        return database.remoteConnectionDao()
    }

    @Provides
    @Singleton
    fun provideLlmCallRecordDao(database: AgentDatabase): LlmCallRecordDao {
        return database.llmCallRecordDao()
    }

    @Provides
    @Singleton
    fun provideTodoItemDao(database: AgentDatabase): TodoItemDao {
        return database.todoItemDao()
    }

    @Provides
    @Singleton
    fun providePersonalMemoryDao(database: AgentDatabase): PersonalMemoryDao {
        return database.personalMemoryDao()
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(@ApplicationContext context: Context): OkHttpClient {
        // Unify the UA to vyme/<version> (Android); it will not be overwritten when the request has an explicit UA (such as a user-defined header).
        // The version number goes to PackageManager (BuildConfig is not enabled for the project), and the dev build is 1.x.y-dev.N+hash, which is naturally traceable.
        val userAgent = runCatching {
            val name = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
            "vyme/$name (Android)"
        }.getOrDefault("vyme (Android)")
        // The streaming SSE read timeout is the upper limit of waiting "between adjacent data blocks" and is set to 0 (no limit).
        // Slow generation will not be interrupted due to block interval timeout; stuck before the first byte is taken care of by the upper-layer watchdog (RetryPolicy).
        return OkHttpClient.Builder()
            .connectTimeout(120, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .eventListenerFactory(EventListener.Factory { call ->
                object : EventListener() {
                    private val callId = Integer.toHexString(System.identityHashCode(call))
                    private val host = call.request().url.host
                    private var callStartNanos = 0L
                    private var connectStartNanos = 0L
                    private var connectionId = "none"
                    private var protocol = "unknown"

                    private fun logStage(stage: String, details: String = "") {
                        val totalMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - callStartNanos)
                        FileLogger.i(
                            "OkHttp",
                            "call=$callId host=$host connection=$connectionId protocol=$protocol " +
                                "stage=$stage totalMs=$totalMs$details"
                        )
                    }

                    override fun callStart(call: Call) {
                        callStartNanos = System.nanoTime()
                        logStage("callStart")
                    }

                    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                        connectStartNanos = System.nanoTime()
                        connectionId = "none"
                        protocol = "unknown"
                    }

                    override fun connectEnd(
                        call: Call,
                        inetSocketAddress: InetSocketAddress,
                        proxy: Proxy,
                        protocol: Protocol?
                    ) {
                        this.protocol = protocol?.toString() ?: "unknown"
                        val connectMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - connectStartNanos)
                        logStage("connectEnd", " connectMs=$connectMs")
                    }

                    override fun connectFailed(
                        call: Call,
                        inetSocketAddress: InetSocketAddress,
                        proxy: Proxy,
                        protocol: Protocol?,
                        ioe: IOException
                    ) {
                        this.protocol = protocol?.toString() ?: "unknown"
                        val connectMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - connectStartNanos)
                        logStage("connectFailed", " connectMs=$connectMs exception=${ioe.javaClass.name}")
                    }

                    override fun connectionAcquired(call: Call, connection: Connection) {
                        connectionId = Integer.toHexString(System.identityHashCode(connection))
                        protocol = connection.protocol().toString()
                        logStage("connectionAcquired")
                    }

                    override fun requestHeadersEnd(call: Call, request: Request) {
                        logStage("requestHeadersEnd")
                    }

                    override fun responseHeadersEnd(call: Call, response: Response) {
                        logStage("responseHeadersEnd")
                    }

                    override fun callFailed(call: Call, ioe: IOException) {
                        logStage("callFailed", " exception=${ioe.javaClass.name}")
                    }

                    override fun callEnd(call: Call) {
                        logStage("callEnd")
                    }
                }
            })
            .addInterceptor { chain ->
                val request = chain.request()
                val finalRequest = if (request.header("User-Agent") != null) {
                    request
                } else {
                    request.newBuilder().header("User-Agent", userAgent).build()
                }
                chain.proceed(finalRequest)
            }
            .build()
    }

    @Provides
    @Singleton
    @Named("OpenAI")
    fun provideOpenAIRetrofit(client: OkHttpClient): Retrofit {
        return Retrofit.Builder()
            .baseUrl("https://api.openai.com/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
    }

    @Provides
    @Singleton
    @Named("Anthropic")
    fun provideAnthropicRetrofit(client: OkHttpClient): Retrofit {
        return Retrofit.Builder()
            .baseUrl("https://api.anthropic.com/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
    }

    @Provides
    @Singleton
    fun provideOpenAIApi(@Named("OpenAI") retrofit: Retrofit): OpenAIApi {
        return retrofit.create(OpenAIApi::class.java)
    }

    @Provides
    @Singleton
    fun provideAnthropicApi(@Named("Anthropic") retrofit: Retrofit): AnthropicApi {
        return retrofit.create(AnthropicApi::class.java)
    }

    @Provides
    @Singleton
    @Named("Gemini")
    fun provideGeminiRetrofit(client: OkHttpClient): Retrofit {
        return Retrofit.Builder()
            .baseUrl("https://generativelanguage.googleapis.com/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
    }

    @Provides
    @Singleton
    fun provideGeminiApi(@Named("Gemini") retrofit: Retrofit): GeminiApi {
        return retrofit.create(GeminiApi::class.java)
    }

    @Provides
    @Singleton
    fun provideCommandEngine(delegate: DelegatingCommandEngine): CommandEngine = delegate

    @Provides
    @Singleton
    fun provideFileAccess(delegate: DelegatingFileAccess): FileAccessProvider = delegate

    @Provides
    @Singleton
    fun provideTerminalSessionProvider(delegate: DelegatingTerminalSessionProvider): TerminalSessionProvider = delegate

    @Provides
    @Singleton
    fun provideDelegatingTerminalSessionProvider(
        modeHolder: ExecutionModeHolder,
        local: TerminalSessionManager,
        remote: RemoteTerminalSessionManager
    ): DelegatingTerminalSessionProvider = DelegatingTerminalSessionProvider(modeHolder, local, remote)

    @Provides
    @Singleton
    fun provideRemoteSftpFileAccess(
        connection: RemoteSshConnection,
        workspaceRepository: WorkspaceRepository
    ): RemoteSftpFileAccess = RemoteSftpFileAccess(connection, workspaceRepository)

    @Provides
    @Singleton
    fun provideSshHostKeyStore(impl: SharedPrefsSshHostKeyStore): SshHostKeyStore = impl

    @Provides
    @Singleton
    fun provideSshLoginKeyStore(impl: SharedPrefsSshLoginKeyStore): SshLoginKeyStore = impl

    @Provides
    @Singleton
    fun provideToolRegistry(
        readFileTool: ReadFileTool,
        sendFileTool: SendFileTool,
        viewImageTool: ViewImageTool,
        writeFileTool: WriteFileTool,
        editFileTool: EditFileTool,
        generateImageTool: GenerateImageTool,
        executeCommandTool: ExecuteCommandTool,
        shizukuTool: ShizukuTool,
        terminalSessionTool: TerminalSessionTool,
        listFilesTool: ListFilesTool,
        searchCodeTool: SearchCodeTool,
        loadSkillTool: LoadSkillTool,
        askUserQuestionTool: AskUserQuestionTool,
        manageMcpTool: ManageMcpTool,
        webSearchTool: WebSearchTool,
        webFetchTool: WebFetchTool,
        planModeTool: PlanModeTool,
        todoTool: TodoTool,
        memoryTool: MemoryTool,
        taskTool: TaskTool,
        messageParentTool: MessageParentTool,
        browserTool: BrowserTool,
        githubTool: GitHubTool,
        githubWriteTool: GitHubWriteTool,
        instaboxTool: InstaboxTool,
        e2bTool: E2bTool,
        renderLayoutTool: RenderLayoutTool
    ): ToolRegistry {
        return ToolRegistry().apply {
            register("readFile", readFileTool)
            register("sendFile", sendFileTool)
            register("viewImage", viewImageTool)
            register("writeFile", writeFileTool)
            register("editFile", editFileTool)
            // loadSkill is advanced to after the file tool group and before Bash: the registration order is the tool schema order. The
            // model is more sensitive to tools in the early part of the list (loadSkill measured on this machine was originally in the 12th position, with 0 hits in 239 calls).
            register("loadSkill", loadSkillTool)
            register("generateImage", generateImageTool)
            register("Bash", executeCommandTool)
            register("Shizuku", shizukuTool)
            register("terminal", terminalSessionTool)
            register("list", listFilesTool)
            register("search", searchCodeTool)
            register("askUserQuestion", askUserQuestionTool)
            register("manageMcp", manageMcpTool)
            register("websearch", webSearchTool)
            register("webfetch", webFetchTool)
            register("planMode", planModeTool)
            register("todo", todoTool)
            register("memory", memoryTool)
            register("task", taskTool)
            register("messageParent", messageParentTool)
            register("browser", browserTool)
            // GitHub tools go last: lower call frequency than built-ins, and registration
            // order is schema order, so they do not crowd the front of the tool list.
            register("github", githubTool)
            register("githubWrite", githubWriteTool)
            register("linux_machine", instaboxTool)
            register("e2b_sandbox", e2bTool)
            // renderLayout goes last: niche preview tool, keep it out of the hot schema zone.
            register("renderLayout", renderLayoutTool)
        }
    }

    @Provides
    @Singleton
    fun provideAgentEventInjector(): AgentEventInjector = DefaultAgentEventInjector()

    @Provides
    @Singleton
    fun provideAgentWorkflow(
        toolRegistry: ToolRegistry,
        toolInvoker: ToolInvoker,
        aiProviderRepository: AIProviderRepository,
        openAIApi: OpenAIApi,
        anthropicApi: AnthropicApi,
        geminiApi: GeminiApi,
        promptProvider: SystemPromptProvider,
        permissionManager: ToolPermissionManager,
        policyEngine: ToolPermissionPolicyEngine,
        contextCompactor: ContextCompactor,
        planApprovalManager: PlanApprovalManager,
        modelMetadataService: ModelMetadataService,
        compactionModelSettingsRepository: CompactionModelSettingsRepository,
        titleModelSettingsRepository: TitleModelSettingsRepository,
        reviewerModelSettingsRepository: ReviewerModelSettingsRepository,
        languageSettingsRepository: LanguageSettingsRepository,
        defaultModelSettingsRepository: DefaultModelSettingsRepository,
        generalSettingsRepository: GeneralSettingsRepository,
        sessionUseCase: SessionUseCase,
        messagePersistenceUseCase: MessagePersistenceUseCase,
        checkpointManager: CheckpointManager,
        llmCallRecordDao: LlmCallRecordDao,
        keyRotator: ProviderKeyRotator,
        agentNotificationCenter: AgentNotificationCenter,
        eventInjector: AgentEventInjector,
        fileAccess: FileAccessProvider,
        personalMemoryRepository: PersonalMemoryRepository
    ): AgentWorkflow {
        return StatefulAgentWorkflow(
            toolRegistry,
            toolInvoker,
            aiProviderRepository,
            openAIApi,
            anthropicApi,
            geminiApi,
            promptProvider,
            permissionManager,
            policyEngine,
            contextCompactor,
            planApprovalManager,
            modelMetadataService,
            compactionModelSettingsRepository,
            titleModelSettingsRepository,
            reviewerModelSettingsRepository,
            languageSettingsRepository,
            defaultModelSettingsRepository,
            generalSettingsRepository,
            sessionUseCase,
            messagePersistenceUseCase,
            checkpointManager,
            llmCallRecordDao,
            keyRotator,
            agentNotificationCenter,
            eventInjector,
            fileAccess,
            personalMemoryRepository
        )
    }
}

package vyme.ai.agent.feature.agent.domain.tool

import vyme.ai.agent.feature.agent.domain.model.AgentContext
import vyme.ai.agent.feature.agent.domain.workflow.AgentEvent
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * [ToolInvoker] Unit test. Focus on ensuring that "tool execution does not occupy the caller thread" online crash repair semantics: The collector of
 * workflow is the Main single thread of `viewModelScope.launch`. If the tool execution does not cut IO,
 * Parallel batch blocking IO (su fork + waitFor / runCommandSync) will occupy the main thread serially.
 */
class ToolInvokerTest {

    private val toolOutputStore: ToolOutputStore = mockk<ToolOutputStore>(relaxed = true).also { store ->
        // process returns the input as it is (cropping/dropping is the responsibility of ToolOutputStore itself, here we focus on threading and packaging semantics)
        every { store.process(any(), any(), any()) } answers { thirdArg() }
    }
    private val invoker = ToolInvoker(toolOutputStore)

    private val context = AgentContext(
        currentFile = null,
        selectedCode = null,
        projectRoot = "/tmp/ws",
        language = "zh-CN"
    )

    private fun call(name: String = "Bash") = ToolCall(id = "call-1", name = name, arguments = emptyMap())

    private class FakeTool(
        override val name: String,
        private val body: suspend () -> ToolResult
    ) : AgentTool() {
        override val description = "fake"
        override val parameters: Map<String, ToolParameter> = emptyMap()
        override suspend fun execute(args: Map<String, JsonElement>): ToolResult = body()
    }

    private class FakeStreamTool(
        override val name: String,
        private val events: List<ToolStreamEvent>
    ) : AgentTool(), StreamingAgentTool {
        override val description = "fake"
        override val parameters: Map<String, ToolParameter> = emptyMap()
        override suspend fun execute(args: Map<String, JsonElement>): ToolResult =
            ToolResult.Error("unused")
        override fun executeStream(
            args: Map<String, JsonElement>,
            context: vyme.ai.agent.feature.agent.domain.model.AgentContext
        ) = events.asFlow()
    }

    /**
     * Simulate online calling environment: the caller is the single-threaded "main" scheduler (corresponding to Dispatchers.Main.immediate).
     * Before the repair, tool execution occupied this thread (=ANR/crash); after the repair, it all fell to the IO pool thread.
     */
    @Test
    fun runSync_Also falls on the singlethreaded main schedulerIOthread() = runBlocking {
        val mainSim = Executors.newSingleThreadExecutor { r -> Thread(r, "main-sim") }
        val dispatcher = mainSim.asCoroutineDispatcher()
        val execThreads = CopyOnWriteArrayList<String>()
        try {
            runBlocking(dispatcher) {
                coroutineScope {
                    (1..4).map { i ->
                        async {
                            invoker.runSync(FakeTool("Bash") {
                                execThreads.add(Thread.currentThread().name)
                                ToolResult.Success(JsonPrimitive("ok$i"))
                            }, call(), context)
                        }
                    }.awaitAll()
                }
            }
        } finally {
            mainSim.shutdownNow()
        }
        assertEquals("should be executed 4 times", 4, execThreads.size)
        assertTrue(
            "Any tool execution must not occupy the caller thread, actual: $execThreads",
            execThreads.none { it.contains("main-sim") }
        )
    }

    /**
     * Parallelism regression: 4 tools blocking for 300ms each should be much less than the serial 1200ms on the IO pool.
     * Under the old behavior (Main single-thread serial), the total time consumption must be >= 1200ms, and the test fails.
     */
    @Test
    fun runSync_Parallel batches inIOTrue concurrency on the pool() = runBlocking {
        val startedAt = System.currentTimeMillis()
        runBlocking(Executors.newSingleThreadExecutor { r -> Thread(r, "main-sim") }.asCoroutineDispatcher()) {
            coroutineScope {
                (1..4).map {
                    async {
                        invoker.runSync(FakeTool("Bash") {
                            Thread.sleep(300)
                            ToolResult.Success(JsonPrimitive("ok"))
                        }, call(), context)
                    }
                }.awaitAll()
            }
        }
        val elapsed = System.currentTimeMillis() - startedAt
        assertTrue("Parallel 4×300ms should be much faster than serial 1200ms, actual ${elapsed}ms", elapsed < 900)
    }

    @Test
    fun runSync_When the tool throws an exception it is packaged as execution failure() = runBlocking {
        val result = invoker.runSync(FakeTool("Bash") {
            throw IllegalStateException("boom")
        }, call(), context)
        assertTrue(result.isError)
        assertTrue("Should contain error code, actual: ${result.raw}", result.raw.contains("TOOL_EXECUTION_FAILED"))
        assertTrue(result.raw.contains("boom"))
    }

    @Test
    fun runSync_CancellationExceptions are penetrated as is without packaging() {
        val tool = FakeTool("Bash") { throw CancellationException("cancelled") }
        var caught: Throwable? = null
        runBlocking {
            try {
                invoker.runSync(tool, call(), context)
            } catch (e: CancellationException) {
                caught = e
            }
        }
        assertTrue("CancellationException must be rethrown", caught is CancellationException)
    }

    @Test
    fun runSync_Returns a not found error when the tool does not exist() = runBlocking {
        val result = invoker.runSync(null, call(name = "Non-existent tool"), context)
        assertTrue(result.isError)
        assertTrue(result.raw.contains("TOOL_NOT_FOUND"))
    }

    /** sendFile result: attachments with host local path, feed the model’s transport string with local_path stripped off. */
    @Test
    fun runSync_Extract attachments and strip local paths() = runBlocking {
        val files = JsonArray(listOf(JsonObject(mapOf(
            "path" to JsonPrimitive("/root/workspace/a.txt"),
            "local_path" to JsonPrimitive("/data/user/0/vyme.ai.agent/files/ws/a.txt"),
            "name" to JsonPrimitive("a.txt"),
            "mime_type" to JsonPrimitive("text/plain"),
            "size_bytes" to JsonPrimitive(12),
            "is_image" to JsonPrimitive(false)
        ))))
        val result = invoker.runSync(
            FakeTool("sendFile") {
                ToolResult.Success(JsonObject(mapOf("files" to files)))
            },
            call(name = "sendFile"),
            context
        )
        assertFalse(result.isError)
        assertEquals(1, result.attachments.size)
        assertEquals("/data/user/0/vyme.ai.agent/files/ws/a.txt", result.attachments[0].localPath)
        assertTrue("Local_path must not be visible on the model side", !result.raw.contains("local_path"))
        assertTrue("Should contain container path", result.raw.contains("/root/workspace/a.txt"))
        assertTrue("Files should be marked as attached", result.raw.contains("files_attached"))
    }

    @Test
    fun runStream_Progress events are returned and the final result is not an error() = runBlocking {
        val progressThreads = CopyOnWriteArrayList<String>()
        val events = listOf(
            ToolStreamEvent.Progress(JsonPrimitive("line-1").toString()),
            ToolStreamEvent.Progress(JsonPrimitive("line-2").toString()),
            ToolStreamEvent.Completed(ToolResult.Success(JsonPrimitive("done")))
        )
        val result = invoker.runStream(
            FakeStreamTool("Bash", events),
            call(),
            context
        ) { event ->
            if (event is AgentEvent.ToolCallProgress) {
                progressThreads.add(Thread.currentThread().name)
            }
        }
        assertFalse(result.isError)
        assertTrue(result.raw.contains("done"))
        assertTrue("Progress events should be returned at least once", progressThreads.isNotEmpty())
    }

    @Test
    fun runStream_It also does not occupy the single thread of the caller() = runBlocking {
        val mainSim = Executors.newSingleThreadExecutor { r -> Thread(r, "main-sim") }
        val eventThreads = CopyOnWriteArrayList<String>()
        try {
            runBlocking(mainSim.asCoroutineDispatcher()) {
                invoker.runStream(
                    FakeStreamTool("Bash", listOf(
                        ToolStreamEvent.Progress(JsonPrimitive("x").toString()),
                        ToolStreamEvent.Completed(ToolResult.Success(JsonPrimitive("done")))
                    )),
                    call(),
                    context
                ) { event ->
                    eventThreads.add(Thread.currentThread().name)
                }
            }
        } finally {
            mainSim.shutdownNow()
        }
        assertTrue(eventThreads.isNotEmpty())
        assertTrue(
            "Neither streaming execution nor event postback shall occupy the caller thread. Actual: $eventThreads",
            eventThreads.none { it.contains("main-sim") }
        )
    }

    @Test
    fun runStream_Streaming tool did not returnCompletedThe result is missing error() = runBlocking {
        val result = invoker.runStream(
            FakeStreamTool("Bash", listOf(ToolStreamEvent.Progress(JsonPrimitive("x").toString()))),
            call(),
            context
        ) { }
        assertTrue(result.isError)
        assertTrue(result.raw.contains("MISSING_STREAM_RESULT"))
    }
}

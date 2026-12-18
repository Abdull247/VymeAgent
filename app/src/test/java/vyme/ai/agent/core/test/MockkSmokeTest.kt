package vyme.ai.agent.core.test

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Test infrastructure smoke: Verify that MockK + kotlinx-coroutines-test is available in the current JVM environment
 * (Dependency pull, bytecode agent, and coroutine virtual time can all work normally).
 */
class MockkSmokeTest {

    private interface Greeter {
        suspend fun greet(name: String): String
    }

    @Test
    fun mockkAndRunTest_workTogether() = runTest {
        val greeter = mockk<Greeter>()
        coEvery { greeter.greet(any()) } returns "hello"

        assertEquals("hello", greeter.greet("world"))
    }
}
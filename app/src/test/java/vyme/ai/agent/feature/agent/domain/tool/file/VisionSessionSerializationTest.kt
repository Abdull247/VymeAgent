package vyme.ai.agent.feature.agent.domain.tool.file

import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.model.AgentMessage
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Verify that the image recognition session history ([AgentMessage] polymorphic sealed class, including images) can be completely restored after being written to JSON.
 * VisionSessionStore relies on this serialization; if the sealed class base class is missing @Serializable, it will be thrown at runtime
 * "Serializer for class 'AgentMessage' is not found", here the same Json configuration as the storage is used for round-trip verification.
 */
class VisionSessionSerializationTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun messageHistory_roundTripsWithImages() {
        val messages = listOf(
            AgentMessage.UserMessage(
                content = "Please compare the differences between these two pictures",
                images = listOf(
                    AgentImage(mimeType = "image/jpeg", base64Data = "AAAA", path = "/a.jpg"),
                    AgentImage(mimeType = "image/png", base64Data = "BBBB", path = "/b.png")
                )
            ),
            AgentMessage.AssistantMessage(content = "The picture on the left is A, and the picture on the right is B. The main difference is in the color matching."),
            AgentMessage.UserMessage(content = "What’s in the upper right corner of the picture on the left?"),
            AgentMessage.AssistantMessage(content = "is a red button.")
        )

        val restored = json.decodeFromString<List<AgentMessage>>(json.encodeToString(messages))

        assertEquals(messages.size, restored.size)
        assertEquals(messages, restored)
    }
}

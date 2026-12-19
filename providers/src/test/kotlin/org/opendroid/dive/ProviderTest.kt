package org.opendroid.dive

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.opendroid.dive.providers.*
import org.opendroid.dive.core.*
import java.util.concurrent.atomic.AtomicBoolean

class ProviderTest {
    private val target = UiNode(0,null,"Button","Blue", Box(0,0,50,80), clickable = true)
    private val screen = ScreenState("org.opendroid.practice",1,300,500,listOf(target))
    private val turn = Turn("Tap Blue", Mode.EXECUTE, screen)
    private val key = "device-test-token-only"
    private fun withServer(test: suspend (MockWebServer, Edge) -> Unit) = runBlocking {
        MockWebServer().use { s ->
            s.start()
            test(s, Edge(s.url("/").toString(), key))
        }
    }
    @Test fun responseImageAndUsage() = withServer { server, edge ->
        server.enqueue(MockResponse().setBody("""{"status":"completed","output":[{"type":"reasoning"},{"type":"message","content":[{"type":"output_text","text":"{\"action\":{\"type\":\"tap\",\"node\":0}}"}]}],"usage":{"input_tokens":17,"output_tokens":11}}"""))
        val reply = OpenAiResponsesAdapter(edge, "planner").propose(turn.copy(screen = screen.copy(
            opaqueContent = true, frame = CompressedFrame(byteArrayOf(1,2,3),2,1))))
        assertEquals(AgentAction.Tap(0), reply.action)
        assertEquals(Usage(17,11,true), reply.usage)
        val request = server.takeRequest()
        assertEquals("/v1/responses", request.path)
        assertEquals("Bearer " + key, request.getHeader("Authorization"))
        val json = Wire.read(request.body.readUtf8())
        assertFalse(json["store"].asBoolean)
        assertEquals(ActionSchema.json(),json.getAsJsonObject("text").getAsJsonObject("format")["schema"])
        assertTrue(json["input"].toString().contains("data:image/jpeg;base64,AQID"))
    }
    @Test fun compatibleChatRedactsLabels() = withServer { server, edge ->
        server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"stop","message":{"content":"{\"action\":{\"type\":\"back\"}}"}}]}"""))
        val result = OpenAiCompatibleOssAdapter(edge, "test").propose(turn.copy(screen = screen.copy(
            nodes = listOf(target.copy(editable = true, label = "private content")))))
        assertEquals(AgentAction.Back, result.action)
        val request = server.takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        val body = request.body.readUtf8()
        assertFalse(body.contains("private content"))
        assertTrue(body.contains("[hidden]"))
        assertFalse(body.contains("data:image"))
    }
    @Test fun refusalFailsClosed() = withServer { server, edge ->
        server.enqueue(MockResponse().setBody("""{"status":"completed","output":[{"type":"message","content":[{"type":"refusal"}]}]}"""))
        try { OpenAiResponsesAdapter(edge, "fake").propose(turn); fail() }
        catch (expected: Refusal) { assertEquals(1,server.requestCount) }
    }
    @Test fun voiceStreamCommitsOnce() = withServer { server, edge ->
        val audio = AtomicBoolean()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                when (Wire.read(text)["type"].asString) {
                    "session.update" -> webSocket.send("""{"type":"session.updated"}""")
                    "input_audio_buffer.append" -> audio.set(true)
                    "input_audio_buffer.commit" -> webSocket.send("""{"type":"conversation.item.input_audio_transcription.completed","transcript":"Blue"}""")
                }
            }
        }))
        val events = withTimeout(4000) { OpenAiRealtimeAudio(edge, flowOf(ByteArray(4800))).events().toList() }
        assertTrue(audio.get())
        assertEquals(Speech.Started, events.first())
        assertEquals(Speech.Final("Blue"), events.last())
        assertEquals("/v1/realtime?intent=transcription", server.takeRequest().path)
    }
    @Test fun noPublicHttpOrApiKeys() {
        assertThrows(IllegalArgumentException::class.java) { Edge("http://example.org",key) }
        assertThrows(IllegalArgumentException::class.java) { Edge("https://example.org","sk-" + key) }
    }
    @Test fun offlineAndReplay() = runBlocking {
        val local = LocalAdapter()
        assertEquals(AgentAction.Tap(0), local.propose(turn).action)
        assertEquals(local.propose(turn),local.propose(turn))
        assertTrue(local.propose(turn.copy(screen = screen.copy(nodes = listOf(target,target.copy(id = 1)))))
            .action is AgentAction.AskConfirmation)
        val replay = MockReplayAdapter(listOf("""{"action":{"type":"home"}}"""))
        assertEquals(AgentAction.Home, replay.propose(turn).action)
    }
}

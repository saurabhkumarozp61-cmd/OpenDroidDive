package org.opendroid.dive.providers

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import okhttp3.*
import org.opendroid.dive.core.*
import java.util.Base64

/** Input is a finite turn of little-endian signed 16-bit, mono PCM at 24 kHz. */
class OpenAiRealtimeAudio(
    private val edge: Edge,
    private val pcm: Flow<ByteArray>,
    private val transcriptionModel: String = "gpt-live-transcribe"
) : VoicePipeline {
    override fun events(): Flow<Speech> = callbackFlow {
        // VERIFY WebSocket path, session fields, event names, commit and model before deployment.
        val req = edge.request("/v1/realtime?intent=transcription").build()
        val ready = CompletableDeferred<Unit>()
        val caption = StringBuilder()
        val ws = edge.http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val input = obj("format" to obj("type" to "audio/pcm", "rate" to 24000),
                    "transcription" to obj("model" to transcriptionModel), "turn_detection" to null)
                if (!webSocket.send(obj("type" to "session.update", "session" to
                        obj("type" to "transcription", "audio" to obj("input" to input))).toString()))
                    close(Unavailable("Audio configuration failed"))
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val e = Wire.read(text)
                    when (e["type"].asString) {
                        "session.updated" -> ready.complete(Unit)
                        "input_audio_buffer.speech_started" -> trySend(Speech.Started)
                        "conversation.item.input_audio_transcription.delta" -> {
                            caption.append(e["delta"].asString)
                            require(caption.length < 2048)
                            trySend(Speech.Partial(caption.toString()))
                        }
                        "conversation.item.input_audio_transcription.completed" -> {
                            trySend(Speech.Final(e["transcript"].asString))
                            close()
                        }
                        "error" -> close(Unavailable("Transcription rejected"))
                    }
                } catch (e: Exception) {
                    close(e)
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                close(Unavailable("Transcription connection failed"))
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                close(Unavailable("Audio connection closed"))
            }
        })
        val writer = launch {
            ready.await()
            var started = false
            var total = 0
            pcm.collect { chunk ->
                require(chunk.size in 2..9600 && chunk.size % 2 == 0)
                total += chunk.size
                require(total <= 48000 * 15)
                if (!started) {
                    send(Speech.Started)
                    started = true
                }
                check(ws.send(obj("type" to "input_audio_buffer.append", "audio" to
                    Base64.getEncoder().encodeToString(chunk)).toString()))
            }
            require(total >= 4800)
            check(ws.send(obj("type" to "input_audio_buffer.commit").toString()))
        }
        awaitClose {
            writer.cancel()
            ws.cancel()
        }
    }.buffer(64)
}

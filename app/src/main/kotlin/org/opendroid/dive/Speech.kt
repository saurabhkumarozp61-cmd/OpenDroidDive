package org.opendroid.dive

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.*
import android.os.Bundle
import android.speech.*
import android.speech.tts.TextToSpeech
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import org.opendroid.dive.core.*
import kotlin.math.abs

internal class DeviceSpeech(private val context: Context) : VoicePipeline {
    override fun events(): Flow<Speech> = callbackFlow {
        check(SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) { "Offline ASR unavailable" }
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        fun result(data: Bundle?) = data?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull().orEmpty()
        try {
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onBeginningOfSpeech() { trySend(Speech.Started) }
                override fun onResults(results: Bundle?) {
                    trySend(Speech.Final(result(results)))
                    close()
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    trySend(Speech.Partial(result(partialResults)))
                }
                override fun onError(error: Int) { close(IllegalStateException("Speech error " + error)) }
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            })
            awaitClose()
        } finally {
            cleanup("speech recognition") { recognizer.cancel() }
            cleanup("speech recognizer") { recognizer.destroy() }
        }
    }.flowOn(Dispatchers.Main.immediate)
}

/** Audio exists only while the editor Activity is visible and its job is active. */
internal fun microphone(context: Context): Flow<ByteArray> = flow {
    check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    val min = AudioRecord.getMinBufferSize(24000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    check(min > 0)
    val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 24000,
        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(9600, min * 2))
    try {
        check(recorder.state == AudioRecord.STATE_INITIALIZED)
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        val buffer = ByteArray(2400)
        var heard = false
        var silence = 0
        var total = 0
        while (total < 480000 && (!heard || silence < 43200)) {
            currentCoroutineContext().ensureActive()
            val size = recorder.read(buffer, 0, buffer.size)
            check(size > 0 && size % 2 == 0)
            total += size
            var loud = false
            for (i in 0 until size step 2) {
                val sample = (buffer[i].toInt() and 255) or (buffer[i + 1].toInt() shl 8)
                if (abs(sample) > 1200) { loud = true; break }
            }
            if (loud) { heard = true; silence = 0 } else silence += size
            emit(buffer.copyOf(size))
        }
    } finally {
        cleanup("microphone stop") { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
        cleanup("microphone release") { recorder.release() }
    }
}.flowOn(Dispatchers.IO).buffer(4)

internal class OfflineSpeaker(context: Context) : SpeechOutput, AutoCloseable {
    private var ready = false
    private var engine: TextToSpeech? = null
    init {
        engine = TextToSpeech(context.applicationContext) { status ->
            val tts = engine ?: return@TextToSpeech
            if (status == TextToSpeech.SUCCESS) {
                val voice = tts.voices?.firstOrNull { !it.isNetworkConnectionRequired &&
                    it.locale.language == java.util.Locale.getDefault().language }
                ready = voice != null && tts.setVoice(voice) == TextToSpeech.SUCCESS
            }
            if (!ready) Log.w("Dive", "No offline voice available")
        }
    }
    override fun say(text: String) {
        if (ready && engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "guide") != TextToSpeech.SUCCESS)
            Log.w("Dive", "Speech synthesis failed")
    }
    fun quiet() { cleanup("speaker stop") { engine?.stop() } }
    override fun close() {
        quiet()
        engine?.shutdown()
        engine = null
        ready = false
    }
}

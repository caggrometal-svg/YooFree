package br.yoofree.app.ai

import android.content.Context
import android.media.AudioFormat
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import br.yoofree.app.rtsp.YooseeTalkback
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/** Sends Android TTS PCM to the camera speaker; it does not play on the phone. */
class YooseeVoiceAnnouncer(
    context: Context,
    private val host: String,
    private val port: Int = 554,
    private val onStatus: (String) -> Unit = {},
) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor()
    private val output = ByteArrayOutputStream()
    @Volatile private var sampleRate = 0
    @Volatile private var channelCount = 0
    @Volatile private var encoding = AudioFormat.ENCODING_INVALID
    @Volatile private var ready = false
    private var talkback: YooseeTalkback? = null
    private val tts: TextToSpeech

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts.language = Locale("es", "CL")
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String) {
                        synchronized(output) { output.reset() }
                    }
                    override fun onBeginSynthesis(utteranceId: String, sampleRateInHz: Int, audioFormat: Int, channelCount: Int) {
                        sampleRate = sampleRateInHz
                        encoding = audioFormat
                        this@YooseeVoiceAnnouncer.channelCount = channelCount
                    }
                    override fun onAudioAvailable(utteranceId: String, audio: ByteArray) {
                        synchronized(output) { output.write(audio) }
                    }
                    override fun onDone(utteranceId: String) {
                        val bytes = synchronized(output) { output.toByteArray() }
                        executor.execute { transmit(bytes) }
                    }
                    override fun onError(utteranceId: String) {
                        onStatus("No se pudo sintetizar la frase")
                        talkback?.close()
                    }
                })
            } else onStatus("Motor de voz Android no disponible")
        }
    }

    fun announce(phrase: String) {
        if (phrase.isBlank()) return
        executor.execute {
            if (!ready) {
                onStatus("Motor de voz aún no está listo")
                return@execute
            }
            val channel = talkback ?: YooseeTalkback(host, port).also { talkback = it }
            if (!channel.open()) {
                onStatus("La cámara rechazó el canal de voz")
                return@execute
            }
            val result = tts.speak(phrase, TextToSpeech.QUEUE_FLUSH, Bundle(), UUID.randomUUID().toString())
            if (result == TextToSpeech.ERROR) onStatus("No se pudo iniciar la voz")
        }
    }

    private fun transmit(bytes: ByteArray) {
        if (encoding != AudioFormat.ENCODING_PCM_16BIT || sampleRate <= 0 || channelCount !in 1..2) {
            onStatus("Formato de voz no compatible: " + sampleRate + "Hz/" + channelCount + " canales")
            return
        }
        val sent = talkback?.sendPcm(resampleTo8kMono(bytes, sampleRate, channelCount)) == true
        onStatus(if (sent) "Voz enviada a la cámara" else "Falló el envío de voz a la cámara")
    }

    private fun resampleTo8kMono(input: ByteArray, inputRate: Int, channels: Int): ByteArray {
        val frameBytes = 2 * channels
        val frames = input.size / frameBytes
        if (frames == 0) return ByteArray(0)
        val mono = ShortArray(frames)
        var src = 0
        for (i in 0 until frames) {
            var sum = 0
            repeat(channels) {
                val lo = input[src++].toInt() and 0xff
                val hi = input[src++].toInt()
                sum += (hi shl 8) or lo
            }
            mono[i] = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        val outputFrames = (frames.toLong() * 8_000L / inputRate).toInt().coerceAtLeast(1)
        val result = ByteArray(outputFrames * 2)
        for (i in 0 until outputFrames) {
            val sourceIndex = (i.toLong() * inputRate / 8_000L).toInt().coerceAtMost(frames - 1)
            val value = mono[sourceIndex].toInt()
            result[i * 2] = (value and 0xff).toByte()
            result[i * 2 + 1] = (value shr 8).toByte()
        }
        return result
    }

    override fun close() {
        talkback?.close()
        talkback = null
        tts.stop()
        tts.shutdown()
        executor.shutdownNow()
    }
}

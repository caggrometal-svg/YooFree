package br.yoofree.app.rtsp

import java.io.Closeable
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Yoosee RTSP audio backchannel.
 *
 * Protocol observed in the public realldz/yoosee-intercom implementation:
 * USER_CMD_SET AudioCtlCmd:OPEN, then '$' frames with a little-endian length,
 * 12-byte prefix and 320-byte mono s16le PCM payload.
 *
 * This transport is intentionally isolated: camera firmware compatibility
 * must be confirmed against the target device before enabling automatic speech.
 */
class YooseeTalkback(
    private val host: String,
    private val port: Int = 554,
    private val sampleRate: Int = 8_000,
    private val connectTimeoutMs: Int = 4_000,
) : Closeable {
    private var socket: Socket? = null
    private var opened = false

    @Synchronized
    fun open(): Boolean {
        if (opened && socket?.isConnected == true) return true
        close()
        return try {
            val s = Socket()
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), connectTimeoutMs)
            s.soTimeout = connectTimeoutMs
            val request = (
                "USER_CMD_SET rtsp://$host/onvif0 RTSP/1.0\r\n" +
                    "CSeq: 8\r\n" +
                    "Content-length: strlen(Content-type)\r\n" +
                    "Content-type: AudioCtlCmd:OPEN\r\n\r\n"
                ).toByteArray(Charsets.US_ASCII)
            s.getOutputStream().write(request)
            s.getOutputStream().flush()
            // TCP puede dividir la respuesta RTSP en varios paquetes. No asumir
            // que una sola llamada read() contiene el encabezado completo.
            val input = s.getInputStream()
            val response = StringBuilder()
            val buffer = ByteArray(1024)
            var accepted = false
            while (response.length < MAX_RESPONSE_BYTES) {
                val count = input.read(buffer)
                if (count <= 0) break
                response.append(String(buffer, 0, count, Charsets.US_ASCII))
                if (response.contains("CSeq: 8", ignoreCase = true)) {
                    accepted = true
                    break
                }
            }
            if (!accepted) {
                s.close()
                false
            } else {
                s.soTimeout = 0
                socket = s
                opened = true
                true
            }
        } catch (_: Exception) {
            close()
            false
        }
    }

    /** Sends mono signed 16-bit little-endian PCM at [sampleRate] Hz. */
    @Synchronized
    fun sendPcm(pcm: ByteArray): Boolean {
        val s = socket ?: return false
        if (!opened || sampleRate !in setOf(8_000, 16_000)) return false
        return try {
            val output = s.getOutputStream()
            var offset = 0
            while (offset < pcm.size) {
                val size = minOf(FRAME_PCM_BYTES, pcm.size - offset)
                val payload = ByteArray(FRAME_PCM_BYTES)
                System.arraycopy(pcm, offset, payload, 0, size)
                val header = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                    .put(0x24.toByte()).put(0x02.toByte())
                    .putShort((FRAME_PCM_BYTES + FRAME_PREFIX_BYTES).toShort()).array()
                output.write(header)
                output.write(ByteArray(FRAME_PREFIX_BYTES))
                output.write(payload)
                output.flush()
                offset += size
                if (offset < pcm.size) Thread.sleep(20L)
            }
            output.flush()
            true
        } catch (_: Exception) {
            close()
            false
        }
    }

    @Synchronized
    override fun close() {
        val s = socket
        socket = null
        opened = false
        if (s != null) {
            runCatching {
                val request = (
                    "USER_CMD_SET rtsp://$host/onvif1 RTSP/1.0\r\n" +
                        "CSeq: 10\r\n" +
                        "Content-length: strlen(Content-type)\r\n" +
                        "Content-type: AudioCtlCmd:CLOSE\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                s.getOutputStream().write(request)
                s.getOutputStream().flush()
            }
            runCatching { s.close() }
        }
    }

    companion object {
        const val MAX_RESPONSE_BYTES = 8 * 1024
        const val FRAME_PCM_BYTES = 320
        const val FRAME_PREFIX_BYTES = 12
        const val FRAME_BYTES = FRAME_PCM_BYTES + FRAME_PREFIX_BYTES
    }
}

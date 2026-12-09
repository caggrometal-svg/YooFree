package br.yoofree.app

import android.app.Application
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import br.yoofree.app.net.LanScanner
import br.yoofree.app.ai.PersonFrameDetector
import br.yoofree.app.ai.AiEventStore
import br.yoofree.app.ai.AiNotifier
import br.yoofree.app.ai.SuspiciousBehaviorMonitor
import java.util.concurrent.Executors

/**
 * Guarda a sessao da camera fora da Activity, para sobreviver a rotacao de tela
 * (a Activity recria na rotacao; o stream continua aqui).
 */
class CameraViewModel(app: Application) : AndroidViewModel(app) {

    private val res = app.resources

    var host by mutableStateOf("")
    var password by mutableStateOf("")
    var status by mutableStateOf(res.getString(R.string.status_stopped))
    var connected by mutableStateOf(false)
    /** Ha video de verdade na tela (primeiro frame decodificado). */
    var streaming by mutableStateOf(false)
    var recording by mutableStateOf(false)
    var zoom by mutableStateOf(1.0f)
    var offsetX by mutableStateOf(0f)
    var offsetY by mutableStateOf(0f)
    var rotation by mutableStateOf(0)
    var scanning by mutableStateOf(false)
    var foundHosts by mutableStateOf(listOf<String>())
    var audioOn by mutableStateOf(true)
    var aiEnabled by mutableStateOf(true)
    var aiStatus by mutableStateOf("IA local activa")
    var aiLastAlert by mutableStateOf("")
    var aiEvents by mutableStateOf(listOf<String>())

    /** Câmera de cabeça pra baixo: inverte os comandos PTZ. */
    var ptzInvert by mutableStateOf(false)

    // Tamanho do quadro do video na tela (nao e estado de UI: so geometria).
    var viewW = 0f
    var viewH = 0f

    private var scanner: LanScanner? = null
    private val main = Handler(Looper.getMainLooper())

    private var session: CameraSession? = null
    private var currentSurface: Surface? = null
    private var textureView: TextureView? = null
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private var personDetector: PersonFrameDetector? = null
    private val aiEventStore by lazy { AiEventStore(getApplication()) }
    private val aiNotifier by lazy { AiNotifier(getApplication()) }
    private val behaviorMonitor = SuspiciousBehaviorMonitor(
        zone = SuspiciousBehaviorMonitor.NormalizedZone(0.25f, 0.20f, 0.75f, 0.95f),
        longStayMillis = 30_000L,
        approachWindowMillis = 120_000L,
        repeatedApproaches = 3,
    )
    @Volatile private var aiFramePending = false
    @Volatile private var foreground = true

    fun setTextureView(view: TextureView?) { textureView = view }

    /** Captura un fotograma del RTSP ya renderizado y lo analiza localmente. */
    fun analyzeCurrentFrame() {
        if (!aiEnabled || !connected || !streaming || aiFramePending) return
        val bitmap = runCatching { textureView?.getBitmap(640, 360) }.getOrNull() ?: return
        aiFramePending = true
        aiExecutor.execute {
            try {
                val detector = personDetector ?: PersonFrameDetector(getApplication()).also { personDetector = it }
                val now = System.currentTimeMillis()
                val observations = detector.detect(bitmap, now).map {
                    SuspiciousBehaviorMonitor.Observation(it.id, it.centerX, it.centerY, now)
                }
                behaviorMonitor.advanceTime(now)
                val alerts = behaviorMonitor.observe(observations)
                if (alerts.isNotEmpty()) {
                    alerts.forEach { alert ->
                        val image = aiEventStore.record(bitmap, alert)
                        val line = "${java.text.SimpleDateFormat("dd/MM HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(alert.timestampMillis))} · ${alert.type.name}"
                        main.post {
                            aiLastAlert = alert.voicePhrase
                            aiStatus = "Persona detectada: ${alert.type.name}"
                            aiEvents = (listOf(line + (if (image != null) " · captura guardada" else "")) + aiEvents).take(20)
                            aiNotifier.notifyPerson(alert.voicePhrase, alert.timestampMillis.hashCode())
                            session?.announce(alert.voicePhrase)
                        }
                    }
                }
            } catch (error: Exception) {
                main.post { aiStatus = "IA: ${error.message ?: "error del detector"}" }
            } finally {
                bitmap.recycle()
                aiFramePending = false
            }
        }
    }

    fun setSurface(surface: Surface?) {
        currentSurface = surface
        session?.setSurface(surface)
    }

    fun toggleConnection() {
        if (connected) {
            cancelRepeat()
            session?.disconnect()
            session = null
            connected = false
            streaming = false
            recording = false
        } else {
            val target = host.trim()
            if (target.isEmpty()) return
            val (h, p) = parseHostPort(target)
            // O status chega da thread do RTSP: publicar em Compose de la
            // desalinha o snapshot. Sempre pela main.
            val s = CameraSession(getApplication(), h, p, password.trim()) { msg ->
                main.post { status = msg }
            }
            s.onFirstFrame = { main.post { streaming = true } }
            s.onLost = { main.post { streaming = false } }
            s.onEnded = {
                main.post {
                    // Sessao acabou (desistiu ou desconectou): encerra decoder e
                    // audio desta sessao e volta o botao para "conectar".
                    cancelRepeat()
                    session?.disconnect()
                    session = null
                    connected = false
                    streaming = false
                    recording = false
                }
            }
            s.setRetryAllowed(foreground)
            session = s
            // O Surface do TextureView normalmente ja existe antes de conectar.
            s.setSurface(currentSurface)
            s.setAudioEnabled(audioOn)
            s.connect()
            connected = true
        }
    }

    /**
     * O app saiu da tela: segura as reconexoes em vez de bater na camera de 2
     * em 2 segundos. O stream que ja esta de pe continua.
     */
    fun setAppForeground(value: Boolean) {
        foreground = value
        session?.setRetryAllowed(value)
    }

    /** Aceita "192.168.1.2" ou "192.168.1.2:8554" (tunel/port-forward). */
    private fun parseHostPort(target: String): Pair<String, Int> {
        val i = target.lastIndexOf(':')
        if (i > 0) {
            val port = target.substring(i + 1).toIntOrNull()
            if (port != null && port in 1..65535) return target.substring(0, i) to port
        }
        return target to 554
    }

    fun toggleRecording() {
        val s = session ?: return
        recording = s.toggleRecording()
    }

    fun ptz(command: String) {
        session?.ptz(invertPtz(command))
    }

    /** Fala pelo alto-falante Yoosee; requer sesión de cámara conectada. */
    fun announceCameraVoice(phrase: String = "Sonría para la foto") {
        session?.announce(phrase)
    }

    /**
     * Botao PTZ pressionado (issue #29): o comando sai no toque e repete
     * enquanto o dedo fica no botao — movimento continuo, em vez de um
     * degrau solto no ACTION_UP. [ptzStop] manda a parada no gesto de soltar.
     */
    fun ptzStart(direction: String) = beginRepeat(invertPtz(direction), "STOP")

    /** Botao PTZ solto: para a repeticao e manda o STOP guardado. */
    fun ptzStop(direction: String) = endRepeat(invertPtz(direction))

    /**
     * Zoom da CAMERA (otico/digital do firmware) por botao segurado — antes os
     * botoes +/- so faziam zoom digital da tela e nada era enviado (issue #29).
     * [zoomIn] true = ZOOM_IN, false = ZOOM_OUT.
     */
    fun cameraZoomStart(zoomIn: Boolean) =
        beginRepeat(if (zoomIn) "ZOOM_IN" else "ZOOM_OUT", "ZOOM_STOP")

    fun cameraZoomStop(zoomIn: Boolean) =
        endRepeat(if (zoomIn) "ZOOM_IN" else "ZOOM_OUT")

    private fun invertPtz(command: String): String = if (ptzInvert) when (command) {
        "UP" -> "DOWN"
        "DOWN" -> "UP"
        "LEFT" -> "RIGHT"
        "RIGHT" -> "LEFT"
        else -> command
    } else command

    /** Comando em repeticao no momento (null = nenhum botao segurado). */
    private var repeatCommand: String? = null
    private var repeatStopCmd = "STOP"
    private var repeatRunnable: Runnable? = null

    private fun beginRepeat(cmd: String, stopCmd: String) {
        if (repeatCommand == cmd) return
        // Segundo botao apertado com o primeiro ainda preso: o primeiro ganha
        // um STOP e o novo assume (nao deixar dois comandos se alternando).
        endRepeat(sendStop = true)
        repeatStopCmd = stopCmd
        repeatCommand = cmd
        session?.ptz(cmd)
        val r = object : Runnable {
            override fun run() {
                if (repeatCommand == cmd) {
                    session?.ptz(cmd)
                    main.postDelayed(this, PTZ_REPEAT_MS)
                }
            }
        }
        repeatRunnable = r
        main.postDelayed(r, PTZ_REPEAT_MS)
    }

    private fun endRepeat(cmd: String? = null, sendStop: Boolean = true) {
        val active = repeatCommand ?: return
        if (cmd != null && cmd != active) return // soltou um botao que ja nao esta ativo
        repeatRunnable?.let { main.removeCallbacks(it) }
        repeatRunnable = null
        repeatCommand = null
        if (sendStop) session?.ptz(repeatStopCmd)
    }

    /** Sessao acabou: cala a repeticao sem mandar STOP (nao ha pra quem enviar). */
    private fun cancelRepeat() = endRepeat(sendStop = false)

    fun toggleAudio() {
        audioOn = !audioOn
        session?.setAudioEnabled(audioOn)
    }

    /** Zoom pelos botoes +/-: centrado no meio do quadro. */
    fun zoomBy(delta: Float) {
        if (viewW <= 0f || viewH <= 0f) {
            zoom = (zoom + delta).coerceIn(1f, MAX_ZOOM)
            return
        }
        applyGesture((zoom + delta) / zoom, 0f, 0f, viewW / 2f, viewH / 2f)
    }

    /**
     * Zoom por gesto (pinch): fator multiplicativo ancorado no ponto sob os
     * dedos (centroid), com arrasto (pan) junto, travado pra nao mostrar borda.
     */
    fun applyGesture(zoomChange: Float, panX: Float, panY: Float, cx: Float, cy: Float) {
        val w = viewW
        val h = viewH
        if (w <= 0f || h <= 0f) return
        val newZoom = (zoom * zoomChange).coerceIn(1f, MAX_ZOOM)
        val f = newZoom / zoom
        val dx = cx - w / 2f
        val dy = cy - h / 2f
        val nx = offsetX * f + dx * (1f - f) + panX
        val ny = offsetY * f + dy * (1f - f) + panY
        zoom = newZoom
        val swapped = rotation == 90 || rotation == 270
        val contentW = if (swapped) newZoom * h else newZoom * w
        val contentH = if (swapped) newZoom * w else newZoom * h
        val maxX = ((contentW - w) / 2f).coerceAtLeast(0f)
        val maxY = ((contentH - h) / 2f).coerceAtLeast(0f)
        offsetX = nx.coerceIn(-maxX, maxX)
        offsetY = ny.coerceIn(-maxY, maxY)
    }

    /** Toque duplo: alterna entre 1x e 2x ancorado no ponto tocado. */
    fun onDoubleTap(x: Float, y: Float) {
        if (zoom > 1.01f) {
            resetView()
        } else {
            applyGesture(2f, 0f, 0f, x, y)
        }
    }

    fun resetView() {
        zoom = 1f
        offsetX = 0f
        offsetY = 0f
    }

    fun cycleRotation() {
        rotation = (rotation + 90) % 360
        offsetX = 0f
        offsetY = 0f
    }

    fun onSurfaceReady(): Boolean = connected

    /** Varre a rede local atras de cameras RTSP. Resultado vai para foundHosts. */
    fun scanNetwork() {
        if (scanning) {
            scanner?.cancel()
            scanner = null
            scanning = false
            status = res.getString(R.string.status_scan_cancelled)
            return
        }
        foundHosts = emptyList()
        scanning = true
        status = res.getString(R.string.status_scanning)
        val s = LanScanner(
            onFound = { ip ->
                main.post {
                    foundHosts = foundHosts + ip
                    status = res.getString(R.string.status_camera_found, ip)
                }
            },
            onDone = {
                main.post {
                    scanning = false
                    scanner = null
                    if (foundHosts.isEmpty()) status = res.getString(R.string.status_no_camera) else
                        status = res.getString(R.string.status_pick_ip)
                }
            }
        )
        scanner = s
        s.start()
    }

    override fun onCleared() {
        scanner?.cancel()
        cancelRepeat()
        session?.disconnect()
        session = null
        aiExecutor.execute { personDetector?.close(); personDetector = null }
        aiExecutor.shutdown()
    }

    private companion object {
        const val MAX_ZOOM = 5f
        /** Repeticao do comando enquanto o botao fica pressionado. */
        const val PTZ_REPEAT_MS = 400L
    }
}

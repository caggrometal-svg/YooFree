package br.yoofree.app.ai

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Stores AI alerts and JPEG evidence inside the app's private external files. */
class AiEventStore(context: Context) {
    private val directory = File(context.getExternalFilesDir(null), "YooFree/AI-events")
        .apply { mkdirs() }
    private val logFile = File(directory, "events.csv")

    @Synchronized
    fun record(bitmap: Bitmap, alert: SuspiciousBehaviorMonitor.Alert): File? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
            .format(Date(alert.timestampMillis))
        val image = File(directory, "event_" + stamp + "_" + alert.type.name.lowercase(Locale.US) + ".jpg")
        val saved = runCatching {
            image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        }.getOrDefault(false)
        if (!saved) return null
        val line = listOf(
            alert.timestampMillis.toString(),
            alert.personId,
            alert.type.name,
            image.name,
            alert.voicePhrase.replace(",", " "),
        ).joinToString(",") + "\n"
        runCatching { logFile.appendText(line) }
        return image
    }

    fun historyFile(): File = logFile
}

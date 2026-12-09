package br.yoofree.app.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.task.vision.detector.ObjectDetector

/** On-device COCO person detector with a lightweight centroid tracker. */
class PersonFrameDetector(context: Context) : AutoCloseable {
    data class PersonBox(val id: String, val centerX: Float, val centerY: Float)
    private data class Track(val id: String, var x: Float, var y: Float, var lastSeen: Long)

    private val detector: ObjectDetector
    private val tracks = mutableMapOf<String, Track>()
    private var nextId = 1

    init {
        val options = ObjectDetector.ObjectDetectorOptions.builder()
            .setMaxResults(5)
            .setScoreThreshold(0.45f)
            .build()
        detector = ObjectDetector.createFromFileAndOptions(
            context.applicationContext,
            "lite-model_efficientdet_lite0_detection_metadata_1.tflite",
            options,
        )
    }

    @Synchronized
    fun detect(bitmap: Bitmap, timestampMillis: Long): List<PersonBox> {
        val results = detector.detect(TensorImage.fromBitmap(bitmap))
        val used = mutableSetOf<String>()
        val people = results.mapNotNull { detection ->
            val category = detection.categories.maxByOrNull { it.score } ?: return@mapNotNull null
            if (!category.label.equals("person", ignoreCase = true) || category.score < 0.45f) {
                return@mapNotNull null
            }
            val box: RectF = detection.boundingBox
            val x = ((box.left + box.right) / 2f / bitmap.width).coerceIn(0f, 1f)
            val y = ((box.top + box.bottom) / 2f / bitmap.height).coerceIn(0f, 1f)
            val match = tracks.values
                .filter { it.id !in used && timestampMillis - it.lastSeen <= TRACK_TIMEOUT_MS }
                .minByOrNull { distanceSquared(it.x, it.y, x, y) }
                ?.takeIf { distanceSquared(it.x, it.y, x, y) <= MAX_TRACK_DISTANCE_SQUARED }
            val track = match ?: Track("person-" + nextId++, x, y, timestampMillis)
            track.x = x
            track.y = y
            track.lastSeen = timestampMillis
            tracks[track.id] = track
            used += track.id
            PersonBox(track.id, x, y)
        }
        tracks.entries.removeAll { timestampMillis - it.value.lastSeen > TRACK_TIMEOUT_MS }
        return people
    }

    private fun distanceSquared(ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = ax - bx
        val dy = ay - by
        return dx * dx + dy * dy
    }

    override fun close() {
        detector.close()
        tracks.clear()
    }

    private companion object {
        const val TRACK_TIMEOUT_MS = 5_000L
        const val MAX_TRACK_DISTANCE_SQUARED = 0.08f
    }
}

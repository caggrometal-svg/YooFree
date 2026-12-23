package br.yoofree.app.ai

/**
 * Analiza observaciones de personas producidas por un detector visual.
 * Coordenadas normalizadas: x/y entre 0 y 1. No realiza deteccion por si mismo.
 */
class SuspiciousBehaviorMonitor(
    private val zone: NormalizedZone,
    private val longStayMillis: Long = 30_000L,
    private val approachWindowMillis: Long = 120_000L,
    private val repeatedApproaches: Int = 3,
    private val cooldownMillis: Long = 60_000L,
) {
    data class Observation(
        val personId: String,
        val x: Float,
        val y: Float,
        val timestampMillis: Long,
    )

    data class NormalizedZone(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        init {
            require(left in 0f..1f && top in 0f..1f)
            require(right in 0f..1f && bottom in 0f..1f)
            require(left < right && top < bottom)
        }

        fun contains(x: Float, y: Float): Boolean =
            x in left..right && y in top..bottom
    }

    enum class AlertType { LONG_STAY, REPEATED_APPROACH }

    data class Alert(
        val personId: String,
        val type: AlertType,
        val timestampMillis: Long,
        val voicePhrase: String,
    )

    private data class PersonState(
        var insideSinceAt: Long?,
        var lastSeenAt: Long,
        var insideZone: Boolean,
        var longStayAlerted: Boolean = false,
        val entries: ArrayDeque<Long> = ArrayDeque(),
        val lastAlertAt: MutableMap<AlertType, Long> = mutableMapOf(),
    )

    private val people = mutableMapOf<String, PersonState>()

    @Synchronized
    fun observe(observations: List<Observation>): List<Alert> {
        val alerts = mutableListOf<Alert>()
        for (observation in observations) {
            if (observation.personId.isBlank() ||
                observation.x !in 0f..1f || observation.y !in 0f..1f
            ) continue

            val now = observation.timestampMillis
            val inside = zone.contains(observation.x, observation.y)
            val state = people[observation.personId]
            if (state == null) {
                people[observation.personId] = PersonState(if (inside) now else null, now, inside).also {
                    if (inside) it.entries.addLast(now)
                }
                continue
            }

            // Si el tracker reaparece tras una interrupcion larga, no sumar
            // el tiempo ausente como permanencia frente a la camara.
            if (now - state.lastSeenAt > MAX_TRACK_GAP_MILLIS || now < state.lastSeenAt) {
                state.insideSinceAt = if (inside) now else null
                state.longStayAlerted = false
                state.insideZone = inside
                state.entries.clear()
                if (inside) state.entries.addLast(now)
            } else {
                if (inside && !state.insideZone) {
                    state.entries.addLast(now)
                    state.insideSinceAt = now
                    state.longStayAlerted = false
                } else if (!inside) {
                    state.insideSinceAt = null
                }
                state.insideZone = inside
            }
            state.lastSeenAt = now

            while (state.entries.isNotEmpty() &&
                now - state.entries.first() > approachWindowMillis
            ) state.entries.removeFirst()

            val insideSince = state.insideSinceAt
            if (!state.longStayAlerted && inside && insideSince != null && now - insideSince >= longStayMillis) {
                if (emitAllowed(state, AlertType.LONG_STAY, now)) {
                    alerts += Alert(
                        observation.personId, AlertType.LONG_STAY, now,
                        "Sonría para la foto"
                    )
                    state.longStayAlerted = true
                }
            }

            if (state.entries.size >= repeatedApproaches &&
                emitAllowed(state, AlertType.REPEATED_APPROACH, now)
            ) {
                alerts += Alert(
                    observation.personId, AlertType.REPEATED_APPROACH, now,
                    "Sonría para la foto"
                )
                state.entries.clear()
            }
        }

        // Evita acumular indefinidamente identidades que ya no aparecen.
        observations.maxOfOrNull { it.timestampMillis }?.let(::advanceTime)
        return alerts
    }

    /** Limpia identidades incluso cuando el detector no encuentra personas. */
    @Synchronized
    fun advanceTime(nowMillis: Long) {
        people.entries.removeAll {
            nowMillis < it.value.lastSeenAt ||
                nowMillis - it.value.lastSeenAt > MAX_TRACK_GAP_MILLIS * 2
        }
    }

    private fun emitAllowed(state: PersonState, type: AlertType, now: Long): Boolean {
        val previous = state.lastAlertAt[type]
        if (previous != null && now - previous < cooldownMillis) return false
        state.lastAlertAt[type] = now
        return true
    }

    companion object {
        private const val MAX_TRACK_GAP_MILLIS = 5_000L
    }
}

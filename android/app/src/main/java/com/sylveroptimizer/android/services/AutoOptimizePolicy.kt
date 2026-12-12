package com.sylveroptimizer.android.services

/**
 * Decide cuándo Auto-RAM vuelve a pedir el cierre de apps, para no hacerlo en bucle mientras la
 * memoria sigue alta (en Android es lo normal: el sistema mantiene apps en caché a propósito).
 *
 * - Histéresis: tras una solicitud queda desarmada hasta que la RAM baja del umbral menos
 *   [REARM_MARGIN_PERCENT] puntos.
 * - Espera creciente: si la RAM no bajó del umbral, o la siguiente solicitud hace falta antes de que
 *   pasen [EFFECT_WINDOW_MS] después de la espera, la espera mínima se duplica hasta
 *   [MAX_COOLDOWN_MS]. Una solicitud cuyo efecto dura la devuelve a [BASE_COOLDOWN_MS].
 *
 * Es la misma política que usa la versión de Windows.
 */
class AutoOptimizePolicy {

    /** false desde una solicitud hasta que la RAM baja lo suficiente. */
    var isArmed: Boolean = true
        private set

    /** Espera mínima entre dos solicitudes automáticas. */
    var cooldownMs: Long = BASE_COOLDOWN_MS
        private set

    private var lastTrimMs: Long = NEVER

    fun reset() {
        isArmed = true
        cooldownMs = BASE_COOLDOWN_MS
        lastTrimMs = NEVER
    }

    /**
     * Se llama en cada lectura de telemetría. Vuelve a armar la política si la RAM bajó lo suficiente
     * y devuelve true si corresponde pedir el cierre ahora.
     */
    fun shouldTrim(ramPercent: Double, thresholdPercent: Int, nowMs: Long): Boolean {
        if (!isArmed && ramPercent < thresholdPercent - REARM_MARGIN_PERCENT) {
            isArmed = true
        }
        return isArmed && ramPercent >= thresholdPercent && nowMs - lastTrimMs >= cooldownMs
    }

    /**
     * Registra una solicitud automática ([trimStartMs] es cuando empezó) y el uso de RAM medido
     * después. Devuelve true si la espera mínima aumentó.
     */
    fun recordTrim(ramAfterPercent: Double, thresholdPercent: Int, trimStartMs: Long): Boolean {
        val cameBackSoon = trimStartMs - lastTrimMs < cooldownMs + EFFECT_WINDOW_MS
        val ineffective = ramAfterPercent >= thresholdPercent

        lastTrimMs = trimStartMs
        isArmed = false

        return if (ineffective || cameBackSoon) {
            val doubled = minOf(cooldownMs * 2, MAX_COOLDOWN_MS)
            val increased = doubled > cooldownMs
            cooldownMs = doubled
            increased
        } else {
            cooldownMs = BASE_COOLDOWN_MS
            false
        }
    }

    companion object {
        const val REARM_MARGIN_PERCENT = 5.0
        const val BASE_COOLDOWN_MS = 60_000L
        const val MAX_COOLDOWN_MS = 30L * 60_000L
        const val EFFECT_WINDOW_MS = 5L * 60_000L

        /** Valor inicial lejano en el pasado; la mitad de Long.MIN_VALUE evita desbordar al restar. */
        private const val NEVER = Long.MIN_VALUE / 2
    }
}

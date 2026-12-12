package com.sylveroptimizer.android.services

/** Valores de /proc/meminfo que usa la telemetría, en bytes. */
internal data class ProcMemData(
    val cachedPlusBuffersBytes: Long,
    val swapTotalBytes: Long,
    val swapFreeBytes: Long
)

/**
 * Interpreta las líneas de /proc/meminfo ("Cached:  123456 kB"). Las claves que faltan o no se pueden
 * leer valen 0. Está separada de la lectura del archivo para poder probarla sin Android.
 */
internal fun parseProcMemInfo(lines: Sequence<String>): ProcMemData {
    var cachedKb = 0L
    var buffersKb = 0L
    var swapTotalKb = 0L
    var swapFreeKb = 0L

    for (line in lines) {
        when {
            line.startsWith("Cached:") -> cachedKb = extractKbValue(line)
            line.startsWith("Buffers:") -> buffersKb = extractKbValue(line)
            line.startsWith("SwapTotal:") -> swapTotalKb = extractKbValue(line)
            line.startsWith("SwapFree:") -> swapFreeKb = extractKbValue(line)
        }
    }

    return ProcMemData(
        cachedPlusBuffersBytes = (cachedKb + buffersKb) * 1024L,
        swapTotalBytes = swapTotalKb * 1024L,
        swapFreeBytes = swapFreeKb * 1024L
    )
}

/** Primer número después de los dos puntos ("SwapFree:  1024 kB" -> 1024), o 0 si no hay. */
internal fun extractKbValue(line: String): Long {
    return line.substringAfter(':')
        .trim()
        .split(Regex("\\s+"))
        .firstOrNull()
        ?.toLongOrNull() ?: 0L
}

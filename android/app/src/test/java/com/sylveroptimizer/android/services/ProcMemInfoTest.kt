package com.sylveroptimizer.android.services

import org.junit.Assert.assertEquals
import org.junit.Test

class ProcMemInfoTest {

    private val sample = """
        MemTotal:        3884416 kB
        MemFree:          123456 kB
        MemAvailable:    1500000 kB
        Buffers:           20480 kB
        Cached:          1048576 kB
        SwapCached:         4096 kB
        SwapTotal:       2097152 kB
        SwapFree:        1048576 kB
    """.trimIndent()

    @Test
    fun parsesCacheAndSwapInBytes() {
        val data = parseProcMemInfo(sample.lineSequence())

        assertEquals((1_048_576L + 20_480L) * 1024L, data.cachedPlusBuffersBytes)
        assertEquals(2_097_152L * 1024L, data.swapTotalBytes)
        assertEquals(1_048_576L * 1024L, data.swapFreeBytes)
    }

    @Test
    fun swapCachedDoesNotOverrideCached() {
        // "SwapCached:" no empieza con "Cached:", así que no debe pisar el valor de Cached
        val data = parseProcMemInfo(sequenceOf("Cached: 100 kB", "SwapCached: 999 kB"))

        assertEquals(100L * 1024L, data.cachedPlusBuffersBytes)
    }

    @Test
    fun missingKeysAreZero() {
        val data = parseProcMemInfo(sequenceOf("MemTotal: 1000 kB"))

        assertEquals(ProcMemData(0L, 0L, 0L), data)
    }

    @Test
    fun emptyInputIsZero() {
        assertEquals(ProcMemData(0L, 0L, 0L), parseProcMemInfo(emptySequence()))
    }

    @Test
    fun extractKbValueHandlesSpacingAndGarbage() {
        assertEquals(1024L, extractKbValue("SwapFree:\t   1024 kB"))
        assertEquals(0L, extractKbValue("SwapFree: n/a"))
        assertEquals(0L, extractKbValue("SwapFree:"))
    }
}

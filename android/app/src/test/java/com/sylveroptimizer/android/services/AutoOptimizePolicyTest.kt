package com.sylveroptimizer.android.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoOptimizePolicyTest {

    private val threshold = 85
    private val t0 = 1_767_225_600_000L // 2026-01-01 00:00:00 UTC

    @Test
    fun belowThresholdDoesNotTrim() {
        assertFalse(AutoOptimizePolicy().shouldTrim(84.9, threshold, t0))
    }

    @Test
    fun atThresholdWhenArmedTrims() {
        assertTrue(AutoOptimizePolicy().shouldTrim(85.0, threshold, t0))
    }

    @Test
    fun staysDisarmedUntilRamDropsBelowRearmLevel() {
        val policy = AutoOptimizePolicy()
        policy.recordTrim(ramAfterPercent = 82.0, thresholdPercent = threshold, trimStartMs = t0)
        val oneHourLater = t0 + 3_600_000L

        // 82 % está entre el umbral menos 5 (80) y el umbral: no se rearma aunque pase la espera
        assertFalse(policy.shouldTrim(90.0, threshold, oneHourLater))
        assertFalse(policy.isArmed)

        assertFalse(policy.shouldTrim(79.0, threshold, oneHourLater))
        assertTrue(policy.isArmed)
        assertTrue(policy.shouldTrim(90.0, threshold, oneHourLater))
    }

    @Test
    fun ineffectiveRequestsDoubleTheCooldownUpToTheMaximum() {
        val policy = AutoOptimizePolicy()
        var now = t0
        val cooldownMinutes = mutableListOf<Long>()

        repeat(8) {
            policy.recordTrim(ramAfterPercent = 90.0, thresholdPercent = threshold, trimStartMs = now)
            cooldownMinutes += policy.cooldownMs / 60_000L
            now += 2 * 3_600_000L
        }

        assertEquals(listOf(2L, 4L, 8L, 16L, 30L, 30L, 30L, 30L), cooldownMinutes)
    }

    @Test
    fun lastingRequestResetsTheCooldownToBase() {
        val policy = AutoOptimizePolicy()
        policy.recordTrim(ramAfterPercent = 90.0, thresholdPercent = threshold, trimStartMs = t0)
        assertEquals(2 * 60_000L, policy.cooldownMs)

        policy.recordTrim(ramAfterPercent = 60.0, thresholdPercent = threshold, trimStartMs = t0 + 3_600_000L)
        assertEquals(AutoOptimizePolicy.BASE_COOLDOWN_MS, policy.cooldownMs)
    }

    @Test
    fun ramThatRefillsQuicklyIsRequestedAtGrowingIntervals() {
        // La RAM baja a 70 % tras cada solicitud y vuelve a 90 % a los 30 s
        val policy = AutoOptimizePolicy()
        val requests = mutableListOf<Int>()

        for (second in 0 until 7200) {
            val sinceLast = if (requests.isEmpty()) Int.MAX_VALUE else second - requests.last()
            val ram = if (sinceLast < 30) 70.0 else 90.0
            val now = t0 + second * 1000L
            if (policy.shouldTrim(ram, threshold, now)) {
                requests += second
                policy.recordTrim(ramAfterPercent = 70.0, thresholdPercent = threshold, trimStartMs = now)
            }
        }

        assertEquals(listOf(0, 60, 180, 420, 900, 1860, 3660, 5460), requests)
    }

    @Test
    fun resetRestoresArmedStateAndBaseCooldown() {
        val policy = AutoOptimizePolicy()
        policy.recordTrim(ramAfterPercent = 90.0, thresholdPercent = threshold, trimStartMs = t0)

        policy.reset()

        assertTrue(policy.isArmed)
        assertEquals(AutoOptimizePolicy.BASE_COOLDOWN_MS, policy.cooldownMs)
        assertTrue(policy.shouldTrim(90.0, threshold, t0))
    }
}

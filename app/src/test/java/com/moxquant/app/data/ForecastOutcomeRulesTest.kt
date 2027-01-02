package com.moxquant.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForecastOutcomeRulesTest {
    @Test
    fun outcomeDirectionKeepsFlatMovesNeutral() {
        assertEquals(1, forecastOutcomeDirection(0.001))
        assertEquals(0, forecastOutcomeDirection(-0.001))
        assertEquals(2, forecastOutcomeDirection(0.0))
    }

    @Test
    fun completeForecastWindowRequiresEveryClosedCandle() {
        val first = Candle(1_100L, 10.0, 11.0, 9.0, 10.5, 1.0, 1_199L)
        val second = Candle(1_200L, 10.5, 11.5, 10.0, 11.0, 1.0, 1_299L)
        val complete = mapOf(first.openTime to first, second.openTime to second)

        assertTrue(hasCompleteForecastWindow(1_000L, 2, 100L, complete))
        assertFalse(hasCompleteForecastWindow(1_000L, 2, 100L, mapOf(first.openTime to first)))
    }

    @Test
    fun malformedOrStillOpenCandleMakesWindowIncomplete() {
        val malformed = Candle(1_100L, 10.0, 11.0, 9.0, 10.5, 1.0, 1_198L)
        val validSecond = Candle(1_200L, 10.5, 11.5, 10.0, 11.0, 1.0, 1_299L)
        val candles = mapOf(malformed.openTime to malformed, validSecond.openTime to validSecond)

        assertFalse(hasCompleteForecastWindow(1_000L, 2, 100L, candles))
    }
}

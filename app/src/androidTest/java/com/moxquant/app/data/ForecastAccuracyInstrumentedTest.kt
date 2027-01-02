package com.moxquant.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ForecastAccuracyInstrumentedTest {
    private lateinit var store: LocalMarketStore

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MoxDatabase.get(context).clearAllTables()
        store = LocalMarketStore(context)
    }

    @Test
    fun forecastIsNotGradedUntilExactTargetCandleHasFullyClosed() = runBlocking {
        val intervalMillis = 300_000L
        val evaluationTime = 1_800_000_000_000L
        val targetOpen = evaluationTime - (evaluationTime % intervalMillis)
        val sourceOpen = targetOpen - intervalMillis
        val targetClose = targetOpen + intervalMillis - 1L
        val sourcePrice = 50_000.0
        store.saveForecast(
            ForecastRecord(
                id = "BTCUSDT_5m_1_$sourceOpen",
                symbol = "BTCUSDT",
                interval = "5m",
                horizon = 1,
                sourceOpenTime = sourceOpen,
                sourcePrice = sourcePrice,
                probabilityUp = 0.72,
                expectedReturn = 0.01,
                expectedPrice = 50_500.0,
                lowerPrice = 49_500.0,
                upperPrice = 51_000.0,
                signal = "BULLISH_BIAS",
                actualReturn = null,
                actualDirection = null,
                evaluatedAt = null,
                marketRegime = "TREND_UP",
                riskLevel = "NORMAL",
                supportPrice = 49_000.0,
                resistancePrice = 52_000.0
            )
        )
        store.saveCandles(
            "BTCUSDT", "5m",
            listOf(Candle(
                openTime = targetOpen,
                open = 50_000.0,
                high = 50_600.0,
                low = 49_900.0,
                close = 50_400.0,
                volume = 10.0,
                closeTime = targetClose
            ))
        )

        assertEquals(0, store.evaluatePendingForecasts("BTCUSDT", "5m", targetClose))
        assertNull(store.loadForecasts("BTCUSDT", "5m").single().actualReturn)

        assertEquals(1, store.evaluatePendingForecasts("BTCUSDT", "5m", targetClose + 1L))
        val evaluated = store.loadForecasts("BTCUSDT", "5m").single()
        assertEquals(0.008, requireNotNull(evaluated.actualReturn), 1e-8)
        assertEquals(1, evaluated.actualDirection)
        assertEquals(targetClose + 1L, evaluated.evaluatedAt)
        assertEquals("TREND_UP", evaluated.marketRegime)
        assertEquals("NORMAL", evaluated.riskLevel)
        assertEquals(49_000.0, requireNotNull(evaluated.supportPrice), 0.0)
        assertEquals(52_000.0, requireNotNull(evaluated.resistancePrice), 0.0)
    }
}

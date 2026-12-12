package com.moxquant.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MarketCacheValidationTest {
    private fun candle(openTime: Long = 60_000L): Candle =
        Candle(openTime, 100.0, 110.0, 90.0, 105.0, 1.0, openTime + 59_999L)

    @Test
    fun tradeAndMarkCandlesRejectMalformedRowsAndConflictingDuplicates() {
        assertEquals(listOf(candle()), MarketCacheValidation.candles("BTCUSDT", "1m", listOf(candle())))
        assertThrows(IllegalArgumentException::class.java) {
            MarketCacheValidation.candles("BTCUSDT", "1m", listOf(candle().copy(high = 80.0)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MarketCacheValidation.markPriceCandles(
                "BTCUSDT", "1m", listOf(candle(), candle().copy(close = 106.0))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            MarketCacheValidation.candles("BTCUSDT", "1h", listOf(candle()))
        }
    }

    @Test
    fun fundingCacheRejectsDuplicateAndMalformedEvents() {
        val event = FundingObservation(60_000L, 0.001, 50_000.0)
        assertEquals(listOf(event), MarketCacheValidation.funding("BTCUSDT", listOf(event)))
        assertThrows(IllegalArgumentException::class.java) {
            MarketCacheValidation.funding("BTCUSDT", listOf(event, event))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MarketCacheValidation.funding("BTCUSDT", listOf(event.copy(fundingRate = Double.NaN)))
        }
    }

    @Test
    fun openInterestCacheCollapsesExactOverlapAndRejectsConflicts() {
        val row = OpenInterestObservation(60_000L, 10.0, 500_000.0)
        assertEquals(listOf(row), MarketCacheValidation.openInterest("BTCUSDT", "5m", listOf(row, row)))
        assertThrows(IllegalArgumentException::class.java) {
            MarketCacheValidation.openInterest(
                "BTCUSDT", "5m", listOf(row, row.copy(openInterestValue = 500_001.0))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            MarketCacheValidation.openInterest("BTCUSDT", "1m", listOf(row))
        }
    }

    @Test
    fun tickerCacheRejectsNonFiniteOrImpossibleMarketFields() {
        val ticker = MarketTicker(
            "BTCUSDT", 50_000.0, 1.0, 51_000.0, 49_000.0, 1_000_000.0,
            50_001.0, 50_000.0, 0.0001, 100.0, 2.0, 1_800_000L
        )
        assertEquals(ticker, MarketCacheValidation.ticker(ticker))
        assertThrows(IllegalArgumentException::class.java) {
            MarketCacheValidation.ticker(ticker.copy(markPrice = Double.NaN))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MarketCacheValidation.ticker(ticker.copy(spreadBps = -1.0))
        }
    }
}

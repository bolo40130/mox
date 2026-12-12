package com.moxquant.app.data

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PaperSummaryCalculatorTest {
    private val account = PaperAccount(
        initialCash = 10_000.0,
        cash = 10_000.0,
        quoteCurrency = "USDT",
        autoEnabled = false,
        autoSymbol = null
    )

    private fun summary(position: PaperPosition): PaperSummary? =
        PaperSummaryCalculator.calculate(
            account = account,
            positions = listOf(position),
            markPrices = mapOf("BTCUSDT" to 50_000.0),
            grossRealizedPnl = 0.0,
            fees = 0.0,
            fundingPnl = 0.0,
            snapshotEquities = emptyList()
        )

    @Test
    fun validOpenPositionProducesSummary() {
        assertNotNull(summary(PaperPosition(
            symbol = "BTCUSDT",
            quantity = 0.01,
            averageEntry = 49_000.0,
            leverage = 5.0,
            isolatedMargin = 100.0,
            accumulatedFunding = -0.5
        )))
    }

    @Test
    fun malformedPersistedPositionFailsSummaryClosed() {
        val valid = PaperPosition("BTCUSDT", 0.01, 49_000.0, 5.0, 100.0, -0.5)
        val malformed = listOf(
            valid.copy(symbol = " "),
            valid.copy(quantity = 0.0),
            valid.copy(averageEntry = -1.0),
            valid.copy(leverage = 0.0),
            valid.copy(leverage = 201.0),
            valid.copy(isolatedMargin = -1.0),
            valid.copy(accumulatedFunding = Double.NaN)
        )

        malformed.forEach { position ->
            assertNull("Malformed position must not produce a portfolio summary: $position",
                summary(position))
        }
    }
}

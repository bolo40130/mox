package com.moxquant.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaperSummaryTest {
    private val account = PaperAccount(
        initialCash = 1_000.0,
        cash = 950.0,
        quoteCurrency = "USDT",
        autoEnabled = false,
        autoSymbol = null
    )

    @Test
    fun equityIsCashPlusUnrealizedPnlAndExposureUsesMarkPrice() {
        val summary = PaperSummaryCalculator.calculate(
            account = account,
            positions = listOf(PaperPosition("BTCUSDT", 0.01, 50_000.0, 5.0)),
            markPrices = mapOf("BTCUSDT" to 52_000.0),
            grossRealizedPnl = 30.0,
            fees = 2.0,
            fundingPnl = -1.0,
            snapshotEquities = listOf(1_000.0, 980.0)
        )

        assertEquals(970.0, summary?.equity ?: 0.0, 1e-8)
        assertEquals(20.0, summary?.unrealizedPnl ?: 0.0, 1e-8)
        assertEquals(520.0, summary?.grossExposure ?: 0.0, 1e-8)
        assertEquals(-0.03, summary?.roi ?: 0.0, 1e-8)
    }

    @Test
    fun shortPositionMarkToMarketUsesSignedQuantityAndAbsoluteExposure() {
        val summary = PaperSummaryCalculator.calculate(
            account = account.copy(cash = 1_000.0),
            positions = listOf(PaperPosition("BTCUSDT", -0.02, 50_000.0, 5.0)),
            markPrices = mapOf("BTCUSDT" to 48_000.0),
            grossRealizedPnl = 0.0,
            fees = 0.0,
            fundingPnl = 0.0,
            snapshotEquities = emptyList()
        )

        assertEquals(40.0, summary?.unrealizedPnl ?: 0.0, 1e-8)
        assertEquals(1_040.0, summary?.equity ?: 0.0, 1e-8)
        assertEquals(960.0, summary?.grossExposure ?: 0.0, 1e-8)
    }

    @Test
    fun missingMarkForAnyOpenPositionReturnsNullInsteadOfAssumingEntryPrice() {
        val summary = PaperSummaryCalculator.calculate(
            account = account,
            positions = listOf(
                PaperPosition("BTCUSDT", 0.01, 50_000.0, 5.0),
                PaperPosition("ETHUSDT", 0.2, 3_000.0, 3.0)
            ),
            markPrices = mapOf("BTCUSDT" to 51_000.0),
            grossRealizedPnl = 0.0,
            fees = 0.0,
            fundingPnl = 0.0,
            snapshotEquities = emptyList()
        )

        assertNull(summary)
    }

    @Test
    fun emptyPortfolioCanProduceCashOnlySummaryWithoutMarketPrices() {
        val summary = PaperSummaryCalculator.calculate(
            account = account,
            positions = emptyList(),
            markPrices = emptyMap(),
            grossRealizedPnl = 0.0,
            fees = 0.0,
            fundingPnl = 0.0,
            snapshotEquities = listOf(1_000.0, 950.0)
        )

        assertEquals(950.0, summary?.equity ?: 0.0, 1e-8)
        assertEquals(0.0, summary?.grossExposure ?: -1.0, 1e-8)
        assertEquals(-0.05, summary?.maxDrawdown ?: 0.0, 1e-8)
    }

    @Test
    fun currentMarkToMarketLossContributesToDrawdownBetweenSnapshots() {
        val summary = PaperSummaryCalculator.calculate(
            account = account,
            positions = listOf(PaperPosition("BTCUSDT", 0.01, 50_000.0, 5.0)),
            markPrices = mapOf("BTCUSDT" to 45_000.0),
            grossRealizedPnl = 0.0,
            fees = 0.0,
            fundingPnl = 0.0,
            snapshotEquities = listOf(1_000.0)
        )

        assertEquals(900.0, summary?.equity ?: 0.0, 1e-8)
        assertEquals(-0.10, summary?.maxDrawdown ?: 0.0, 1e-8)
    }

    @Test
    fun currentEquityDeclineFromHistoricalPeakContributesToDrawdown() {
        val summary = PaperSummaryCalculator.calculate(
            account = account.copy(cash = 1_050.0),
            positions = emptyList(),
            markPrices = emptyMap(),
            grossRealizedPnl = 0.0,
            fees = 0.0,
            fundingPnl = 0.0,
            snapshotEquities = listOf(1_000.0, 1_100.0)
        )

        assertEquals(1_050.0, summary?.equity ?: 0.0, 1e-8)
        assertEquals(1_050.0 / 1_100.0 - 1.0, summary?.maxDrawdown ?: 0.0, 1e-8)
    }

    @Test
    fun externalCashDepositsDoNotArtificiallyIncreaseRoiOrHideDrawdown() {
        val summary = PaperSummaryCalculator.calculate(
            account = account.copy(cash = 1_450.0),
            positions = emptyList(),
            markPrices = emptyMap(),
            grossRealizedPnl = 0.0,
            fees = 0.0,
            fundingPnl = 0.0,
            // The store passes performance-normalized snapshots: the final
            // 1,450 raw equity includes a 400 deposit, so its performance
            // equity is 1,050 and the decline from 1,100 remains visible.
            snapshotEquities = listOf(1_000.0, 1_100.0, 1_050.0),
            netCashAdjustments = 400.0
        )

        assertEquals(1_450.0, summary?.equity ?: 0.0, 1e-8)
        assertEquals(0.05, summary?.roi ?: 0.0, 1e-8)
        assertEquals(1_050.0 / 1_100.0 - 1.0, summary?.maxDrawdown ?: 0.0, 1e-8)
    }

    @Test
    fun externalCashWithdrawalsDoNotCreateArtificialDrawdown() {
        val summary = PaperSummaryCalculator.calculate(
            account = account.copy(cash = 800.0),
            positions = emptyList(),
            markPrices = emptyMap(),
            grossRealizedPnl = 0.0,
            fees = 0.0,
            fundingPnl = 0.0,
            // The 200 withdrawal is removed from the raw 800 cash balance.
            snapshotEquities = listOf(1_000.0, 1_000.0),
            netCashAdjustments = -200.0
        )

        assertEquals(800.0, summary?.equity ?: 0.0, 1e-8)
        assertEquals(0.0, summary?.roi ?: -1.0, 1e-8)
        assertEquals(0.0, summary?.maxDrawdown ?: -1.0, 1e-8)
    }

    @Test
    fun nonPositiveHistoricalEquityInvalidatesSummary() {
        val summary = PaperSummaryCalculator.calculate(
            account = account,
            positions = emptyList(),
            markPrices = emptyMap(),
            grossRealizedPnl = 0.0,
            fees = 0.0,
            fundingPnl = 0.0,
            snapshotEquities = listOf(1_000.0, 0.0)
        )

        assertNull(summary)
    }

    @Test
    fun invalidPersistedPositionValuesInvalidateSummary() {
        val summary = PaperSummaryCalculator.calculate(
            account = account,
            positions = listOf(PaperPosition("BTCUSDT", Double.NaN, 50_000.0, 5.0)),
            markPrices = mapOf("BTCUSDT" to 51_000.0),
            grossRealizedPnl = 0.0,
            fees = 0.0,
            fundingPnl = 0.0,
            snapshotEquities = emptyList()
        )

        assertNull(summary)
    }

    @Test
    fun overflowInNetRealizedPnlInvalidatesSummary() {
        val summary = PaperSummaryCalculator.calculate(
            account = account,
            positions = emptyList(),
            markPrices = emptyMap(),
            grossRealizedPnl = -Double.MAX_VALUE,
            fees = Double.MAX_VALUE,
            fundingPnl = 0.0,
            snapshotEquities = emptyList()
        )

        assertNull(summary)
    }

    @Test
    fun overflowInReturnOnTinyInitialCapitalInvalidatesSummary() {
        val summary = PaperSummaryCalculator.calculate(
            account = account.copy(
                initialCash = Double.MIN_VALUE,
                cash = Double.MAX_VALUE
            ),
            positions = emptyList(),
            markPrices = emptyMap(),
            grossRealizedPnl = 0.0,
            fees = 0.0,
            fundingPnl = 0.0,
            snapshotEquities = emptyList()
        )

        assertNull(summary)
    }

    @Test
    fun feesAreSubtractedOnceFromGrossRealizedPnl() {
        val summary = PaperSummaryCalculator.calculate(
            account = account,
            positions = emptyList(),
            markPrices = emptyMap(),
            grossRealizedPnl = 125.0,
            fees = 25.0,
            fundingPnl = 4.0,
            snapshotEquities = emptyList()
        )

        assertEquals(100.0, summary?.realizedPnl ?: 0.0, 1e-8)
        assertEquals(25.0, summary?.fees ?: 0.0, 1e-8)
        assertEquals(4.0, summary?.fundingPnl ?: 0.0, 1e-8)
    }
    @Test
    fun cashReconcilesToNetRealizedPnlAndFundingWithoutDoubleCounting() {
        // Fees are already included in net realized PnL; funding is tracked separately.
        val summary = PaperSummaryCalculator.calculate(
            account = account,
            positions = emptyList(),
            markPrices = emptyMap(),
            grossRealizedPnl = 80.0,
            fees = 10.0,
            fundingPnl = -120.0,
            snapshotEquities = emptyList()
        )

        assertEquals(70.0, summary?.realizedPnl ?: 0.0, 1e-8)
        val result = requireNotNull(summary)
        assertEquals(
            account.initialCash + result.realizedPnl + result.fundingPnl,
            result.cash,
            1e-8
        )
        assertEquals(950.0, result.cash, 1e-8)
    }

}

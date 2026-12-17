package com.moxquant.app.model

import com.moxquant.app.data.Candle
import com.moxquant.app.data.FundingObservation
import com.moxquant.app.data.OpenInterestObservation
import com.moxquant.app.data.PaperPosition
import com.moxquant.app.data.MaintenanceMarginTier
import java.io.File
import java.nio.file.Files
import kotlin.math.sin
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileQuantModelTest {
    @Test
    fun liveForecastRequiresBothDirectionAndReturnHeadsToBeApproved() {
        assertTrue(MobileQuantModel.approvalGateReasons(true, true).isEmpty())
        assertEquals(
            listOf("MODEL_EDGE_NOT_APPROVED"),
            MobileQuantModel.approvalGateReasons(false, true)
        )
        assertEquals(
            listOf("RETURN_FORECAST_NOT_APPROVED"),
            MobileQuantModel.approvalGateReasons(true, false)
        )
        assertEquals(
            listOf("MODEL_EDGE_NOT_APPROVED", "RETURN_FORECAST_NOT_APPROVED"),
            MobileQuantModel.approvalGateReasons(false, false)
        )
    }

    @Test
    fun recursiveMarketContextIndicatorsResetAfterCandleHistoryGap() {
        val interval = 300_000L
        fun series(prefixPrice: Double): List<Candle> {
            val prefix = (0 until 70).map { index ->
                Candle(
                    index * interval, prefixPrice, prefixPrice + 1.0, prefixPrice - 1.0,
                    prefixPrice, 10.0, (index + 1) * interval - 1L
                )
            }
            val suffix = (100 until 160).map { index ->
                Candle(
                    index * interval, 100.0, 101.0, 99.0, 100.0,
                    10.0, (index + 1) * interval - 1L
                )
            }
            return prefix + suffix
        }

        val ordinaryPrefix = MobileQuantModel.mobileMarketContexts(series(100.0)).last()
        val extremePrefix = MobileQuantModel.mobileMarketContexts(series(1_000.0)).last()
        assertEquals("RANGE", ordinaryPrefix.regime)
        assertEquals("RANGE", extremePrefix.regime)
        assertEquals(ordinaryPrefix.regime, extremePrefix.regime)
    }

    @Test
    fun trainingAndBacktestRejectConflictingFundingEventsButAllowExactDuplicates() {
        val valid = FundingObservation(10_000L, 0.0001, 50_000.0)
        assertTrue(MobileQuantModel.hasValidFundingObservations(emptyList()))
        assertTrue(MobileQuantModel.hasValidFundingObservations(listOf(valid, valid)))
        assertFalse(MobileQuantModel.hasValidFundingObservations(listOf(
            valid, valid.copy(fundingRate = 0.0002)
        )))
        assertFalse(MobileQuantModel.hasValidFundingObservations(listOf(
            valid.copy(fundingTime = 0L)
        )))
        assertFalse(MobileQuantModel.hasValidFundingObservations(listOf(
            valid.copy(markPrice = Double.NaN)
        )))
    }

    @Test
    fun predictionsAndBacktestsMustRespectFitAndApprovalTimeBoundaries() {
        assertFalse(MobileQuantModel.evaluationStartsAfterModelFit(10_000L, 9_999L))
        assertFalse(MobileQuantModel.evaluationStartsAfterModelFit(10_000L, 10_000L))
        assertTrue(MobileQuantModel.evaluationStartsAfterModelFit(10_000L, 10_001L))
        assertFalse(MobileQuantModel.evaluationStartsAfterModelFit(0L, 10_001L))

        assertFalse(MobileQuantModel.predictionIsAfterApprovalEvaluation(9_999L, 10_000L))
        assertTrue(MobileQuantModel.predictionIsAfterApprovalEvaluation(10_000L, 10_000L))
        assertTrue(MobileQuantModel.predictionIsAfterApprovalEvaluation(10_001L, 10_000L))
        assertFalse(MobileQuantModel.predictionIsAfterApprovalEvaluation(10_001L, 0L))

        assertFalse(MobileQuantModel.backtestStartsAfterModelApproval(10_000L, 12_000L, 11_999L))
        assertTrue(MobileQuantModel.backtestStartsAfterModelApproval(10_000L, 12_000L, 12_000L))
        assertTrue(MobileQuantModel.backtestStartsAfterModelApproval(10_000L, 12_000L, 12_001L))
        assertFalse(MobileQuantModel.backtestStartsAfterModelApproval(10_000L, 12_000L, 10_001L))
    }

    @Test
    fun directionAndReturnHeadsMustAgreeBeforeEmittingDirectionalSignal() {
        assertTrue(MobileQuantModel.returnDirectionConsistent("UP", 0.01))
        assertTrue(MobileQuantModel.returnDirectionConsistent("DOWN", -0.01))
        assertFalse(MobileQuantModel.returnDirectionConsistent("UP", -0.01))
        assertFalse(MobileQuantModel.returnDirectionConsistent("DOWN", 0.01))
        assertFalse(MobileQuantModel.returnDirectionConsistent("UP", Double.NaN))
        assertTrue(MobileQuantModel.returnDirectionConsistent("NO_EDGE", 0.0))
    }

    @Test
    fun backtestEntryRequiresDirectionalReturnAndPositiveNetReturnAfterRoundTripCosts() {
        // 7 bps entry + 7 bps exit + 4 bps assumed round-trip spread = 18 bps.
        assertEquals(1, MobileQuantModel.backtestPosition(.80, .0020, true, 7.0, 7.0))
        assertEquals(-1, MobileQuantModel.backtestPosition(.20, -.0020, true, 7.0, 7.0))
        assertEquals(0, MobileQuantModel.backtestPosition(.80, .0018, true, 7.0, 7.0))
        assertEquals(0, MobileQuantModel.backtestPosition(.80, -.01, true, 7.0, 7.0))
        assertEquals(0, MobileQuantModel.backtestPosition(.20, .01, true, 7.0, 7.0))
        assertEquals(0, MobileQuantModel.backtestPosition(.80, .01, false, 7.0, 7.0))
        assertEquals(0, MobileQuantModel.backtestPosition(.50, .01, true, 7.0, 7.0))
        assertEquals(0, MobileQuantModel.backtestPosition(Double.NaN, .01, true, 7.0, 7.0))
        assertEquals(0, MobileQuantModel.backtestPosition(.80, .01, true, 7.0, 7.0, marketRegime = "TREND_DOWN"))
        assertEquals(0, MobileQuantModel.backtestPosition(.20, -.01, true, 7.0, 7.0, marketRegime = "TREND_UP"))
        assertEquals(0, MobileQuantModel.backtestPosition(.80, .01, true, 7.0, 7.0, marketRiskLevel = "HIGH"))
        assertEquals(0, MobileQuantModel.backtestPosition(.80, .01, true, 7.0, 7.0, nearResistance = true))
        assertEquals(0, MobileQuantModel.backtestPosition(.20, -.01, true, 7.0, 7.0, nearSupport = true))
        assertEquals(1, MobileQuantModel.backtestPosition(.80, .01, true, 7.0, 7.0, marketRegime = "TREND_UP"))
        assertEquals(1, MobileQuantModel.backtestPosition(
            .80, .001, true, 7.0, 7.0, feesEnabled = false, assumedSpreadBps = 4.0
        ))
    }

    @Test
    fun backtestConfidenceThresholdMatchesAutomaticLedgerExecution() {
        assertEquals(0, MobileQuantModel.backtestPosition(.6199, .02, true, 0.0, 0.0))
        assertEquals(1, MobileQuantModel.backtestPosition(.62, .02, true, 0.0, 0.0))
        assertEquals(0, MobileQuantModel.backtestPosition(.3801, -.02, true, 0.0, 0.0))
        assertEquals(-1, MobileQuantModel.backtestPosition(.38, -.02, true, 0.0, 0.0))
        assertEquals(.62, MobileQuantModel.DEFAULT_AI_CONFIDENCE_THRESHOLD, 0.0)
    }

    @Test
    fun fundingCostUsesFundingTimeMarkNotionalRelativeToEntryNotional() {
        assertEquals(0.0012, MobileQuantModel.fundingReturnCost(0.12, 100.0, 1), 1e-12)
        assertEquals(-0.0012, MobileQuantModel.fundingReturnCost(0.12, 100.0, -1), 1e-12)
        assertEquals(0.0006, MobileQuantModel.fundingReturnCost(0.12, 200.0, 1), 1e-12)
        assertTrue(MobileQuantModel.fundingReturnCost(0.12, 0.0, 1).isNaN())
    }

    @Test
    fun expectedReturnIsRebasedFromSignalCloseToNextBarEntryPrice() {
        assertEquals(110.0 / 105.0 - 1.0,
            MobileQuantModel.rebaseExpectedReturnForEntry(100.0, 0.10, 105.0), 1e-12)
        assertEquals(110.0 / 90.0 - 1.0,
            MobileQuantModel.rebaseExpectedReturnForEntry(100.0, 0.10, 90.0), 1e-12)
        assertTrue(MobileQuantModel.rebaseExpectedReturnForEntry(100.0, .10, 0.0).isNaN())
    }

    @Test
    fun historicalMarketContextAtSignalIndexDoesNotDependOnFutureCandles() {
        val candles = (0 until 180).map { index ->
            val close = 100.0 + index * 0.05 + sin(index / 9.0)
            Candle(
                openTime = index * 300_000L,
                open = close - 0.02,
                high = close + 0.8,
                low = close - 0.8,
                close = close,
                volume = 20.0,
                closeTime = (index + 1) * 300_000L - 1L
            )
        }
        val changedFuture = candles.mapIndexed { index, candle ->
            if (index < 100) candle else {
                val close = 400.0 + index * 2.0
                candle.copy(open = close - 1.0, high = close + 20.0, low = close - 20.0, close = close)
            }
        }
        val originalSnapshot = MobileQuantModel.mobileMarketContexts(candles)[99]
        val alteredSnapshot = MobileQuantModel.mobileMarketContexts(changedFuture)[99]
        assertEquals(originalSnapshot, alteredSnapshot)
    }

    @Test
    fun backtestRequiresExactMarkPriceCoverageForEveryExecutableHoldoutCandle() {
        val trades = (0..3).map { index ->
            Candle(
                openTime = index * 60_000L,
                open = 100.0, high = 102.0, low = 98.0, close = 101.0,
                volume = 10.0, closeTime = (index + 1) * 60_000L - 1L
            )
        }
        val marks = trades.map { it.copy(open = 100.5, high = 102.5, low = 98.5, close = 101.5, volume = 0.0) }
        assertTrue(MobileQuantModel.hasCompleteBacktestMarkPriceHistory(trades, marks, 1, 3))
        assertFalse(MobileQuantModel.hasCompleteBacktestMarkPriceHistory(trades, marks.dropLast(1), 1, 3))
        assertFalse(MobileQuantModel.hasCompleteBacktestMarkPriceHistory(trades, marks + marks[2], 1, 3))
        assertFalse(MobileQuantModel.hasCompleteBacktestMarkPriceHistory(
            trades, marks.mapIndexed { index, candle ->
                if (index == 2) candle.copy(closeTime = candle.closeTime + 1L) else candle
            }, 1, 3
        ))
        assertFalse(MobileQuantModel.hasCompleteBacktestMarkPriceHistory(
            trades, marks.mapIndexed { index, candle ->
                if (index == 2) candle.copy(high = candle.low - 1.0) else candle
            }, 1, 3
        ))
        assertFalse(MobileQuantModel.hasCompleteBacktestMarkPriceHistory(trades, marks, -1, 3))
    }

    @Test
    fun backtestEquityReturnScalesPnlAndCostsByPositionNotional() {
        // 20% equity allocation at 5x means 1.0x account notional exposure.
        assertEquals(0.098, MobileQuantModel.backtestEquityReturn(
            marketReturn = 0.10, fundingReturnOnNotional = 0.0,
            positionFraction = 0.20, leverage = 5.0,
            openFeeBps = 10.0, closeFeeBps = 10.0,
            assumedSpreadBps = 0.0, feesEnabled = true
        ), 1e-12)
        // 10% allocation at 2x means 20% notional exposure; 1% loss is 0.2% equity.
        assertEquals(-0.002, MobileQuantModel.backtestEquityReturn(
            marketReturn = -0.01, fundingReturnOnNotional = 0.0,
            positionFraction = 0.10, leverage = 2.0,
            openFeeBps = 0.0, closeFeeBps = 0.0,
            assumedSpreadBps = 0.0, feesEnabled = true
        ), 1e-12)
        // Funding and fees are also charged against position notional.
        assertEquals(0.0032, MobileQuantModel.backtestEquityReturn(
            marketReturn = 0.01, fundingReturnOnNotional = 0.001,
            positionFraction = 0.20, leverage = 2.0,
            openFeeBps = 5.0, closeFeeBps = 5.0,
            assumedSpreadBps = 0.0, feesEnabled = true
        ), 1e-12)
        // Isolated loss cannot consume more than the allocated margin.
        assertEquals(-0.20, MobileQuantModel.backtestEquityReturn(
            marketReturn = -1.0, fundingReturnOnNotional = 0.0,
            positionFraction = 0.20, leverage = 20.0,
            openFeeBps = 0.0, closeFeeBps = 0.0,
            assumedSpreadBps = 0.0, feesEnabled = true
        ), 1e-12)
        assertTrue(MobileQuantModel.backtestEquityReturn(
            marketReturn = 0.01, fundingReturnOnNotional = 0.0,
            positionFraction = 0.20, leverage = 201.0,
            openFeeBps = 0.0, closeFeeBps = 0.0,
            assumedSpreadBps = 0.0, feesEnabled = true
        ).isNaN())
    }


    @Test
    fun backtestEquityReturnChargesClosingCostsOnActualExitNotional() {
        val result = MobileQuantModel.backtestEquityReturn(
            marketReturn = 0.10,
            fundingReturnOnNotional = 0.0,
            positionFraction = 1.0,
            leverage = 1.0,
            openFeeBps = 10.0,
            closeFeeBps = 10.0,
            assumedSpreadBps = 20.0,
            feesEnabled = true,
            exitNotionalRatio = 1.10
        )
        // 10 bps entry fee + 11 bps exit fee + 21 bps combined half-spread.
        assertEquals(0.0958, result, 1e-12)
        assertTrue(MobileQuantModel.backtestEquityReturn(
            marketReturn = 0.01,
            fundingReturnOnNotional = 0.0,
            positionFraction = 0.2,
            leverage = 2.0,
            openFeeBps = 0.0,
            closeFeeBps = 0.0,
            assumedSpreadBps = 0.0,
            feesEnabled = true,
            exitNotionalRatio = 0.0
        ).isNaN())
    }

    @Test
    fun backtestLiquidationReturnUsesLedgerWalletLossCapAndFundingCashFlow() {
        val result = MobileQuantModel.backtestLiquidationEquityReturn(
            grossRealizedPnl = -40.0,
            accumulatedFunding = -2.0,
            isolatedWalletBalance = 18.0,
            closingFee = 1.0,
            liquidationFee = 1.0,
            openingFee = 2.0,
            accountEquity = 100.0
        )
        // Ledger caps gross loss + liquidation fees at -18, then books the
        // separately paid funding and opening fee against account equity.
        assertEquals(-0.22, result, 1e-12)

        val withEntrySpread = MobileQuantModel.backtestLiquidationEquityReturn(
            grossRealizedPnl = -40.0,
            accumulatedFunding = -2.0,
            isolatedWalletBalance = 18.0,
            closingFee = 1.0,
            liquidationFee = 1.0,
            openingFee = 2.0,
            accountEquity = 100.0,
            entrySpreadCost = 0.4
        )
        // Forced exits must include the same entry half-spread already used by
        // ordinary backtest exits and intratrade drawdown accounting.
        assertEquals(-0.224, withEntrySpread, 1e-12)
        assertTrue(MobileQuantModel.backtestLiquidationEquityReturn(
            grossRealizedPnl = -1.0,
            accumulatedFunding = 0.0,
            isolatedWalletBalance = 10.0,
            closingFee = 0.0,
            liquidationFee = 0.0,
            openingFee = 0.0,
            accountEquity = 100.0,
            entrySpreadCost = -0.1
        ).isNaN())
    }

    @Test
    fun backtestRiskExitFindsLongStopLossOnHistoricalMarkBar() {
        val trades = (0..2).map { i ->
            Candle(i * 60_000L, 100.0, 102.0, 98.0, 100.0, 1.0, (i + 1) * 60_000L - 1L)
        }
        val marks = trades.mapIndexed { i, c -> if (i == 2) c.copy(low = 90.0) else c }
        val position = PaperPosition("BTCUSDT", 1.0, 100.0, 5.0, 20.0, 0.0)
        val result = MobileQuantModel.backtestRiskExit(trades, marks, emptyList(), 0, 2, position, 5.0)
        assertEquals(2, result?.exitIndex)
        assertEquals(95.0, result?.exitPrice ?: 0.0, 1e-12)
        assertEquals(false, result?.liquidation)
        assertEquals(true, result?.stopLoss)
        assertEquals(-5.0, result?.worstUnrealizedPnl ?: 0.0, 1e-12)
    }

    @Test
    fun backtestRiskExitTracksAdverseIntrabarMarkToMarketBeforeRecovery() {
        val trades = (0..2).map { i ->
            Candle(i * 60_000L, 100.0, 102.0, 98.0, 100.0, 1.0, (i + 1) * 60_000L - 1L)
        }
        val marks = trades.mapIndexed { i, c ->
            if (i == 1) c.copy(low = 90.0, high = 110.0, close = 105.0) else c
        }
        val position = PaperPosition("BTCUSDT", 1.0, 100.0, 1.0, 100.0, 0.0)
        val result = MobileQuantModel.backtestRiskExit(
            trades, marks, emptyList(), 0, 2, position, null,
            maintenanceMarginRate = 0.005
        )
        assertEquals(2, result?.exitIndex)
        assertEquals(100.0, result?.exitPrice ?: 0.0, 1e-12)
        assertEquals(-10.0, result?.worstUnrealizedPnl ?: 0.0, 1e-12)
        assertEquals(10.0, result?.bestUnrealizedPnl ?: 0.0, 1e-12)
    }

    @Test
    fun backtestRiskExitDetectsLiquidationGapAtMarkCandleOpen() {
        val trades = (0..2).map { i ->
            Candle(i * 60_000L, 100.0, 102.0, 98.0, 100.0, 1.0, (i + 1) * 60_000L - 1L)
        }
        val marks = trades.mapIndexed { i, c ->
            if (i == 1) c.copy(open = 75.0, high = 79.0, low = 70.0, close = 76.0) else c
        }
        val position = PaperPosition("BTCUSDT", 1.0, 100.0, 5.0, 20.0, 0.0)
        val result = MobileQuantModel.backtestRiskExit(
            trades, marks, emptyList(), 0, 2, position, null
        )
        assertEquals(1, result?.exitIndex)
        assertEquals(75.0, result?.exitPrice ?: 0.0, 1e-12)
        assertEquals(true, result?.liquidation)
        assertEquals(false, result?.stopLoss)
        // The account drawdown cannot lose more than the isolated wallet assigned
        // to this position, even when the opening mark gaps far beyond liquidation.
        assertEquals(-20.0, result?.worstUnrealizedPnl ?: 0.0, 1e-12)
    }


    @Test
    fun backtestLiquidationDrawdownCapRemainsInitialMarginAfterFundingCashFlow() {
        val trades = (0..2).map { i ->
            Candle(i * 60_000L, 100.0, 102.0, 98.0, 100.0, 1.0, (i + 1) * 60_000L - 1L)
        }
        val marks = trades.mapIndexed { i, c ->
            if (i == 1) c.copy(open = 75.0, high = 79.0, low = 70.0, close = 76.0) else c
        }
        val position = PaperPosition("BTCUSDT", 1.0, 100.0, 5.0, 20.0, 0.0)
        // A negative funding rate pays the long position at the opening boundary.
        // Funding changes the isolated wallet, but it is also a separate account
        // cash flow; total account loss remains capped at the original allocated margin.
        val funding = listOf(FundingObservation(60_000L, -0.02, 75.0))
        val result = MobileQuantModel.backtestRiskExit(
            trades, marks, funding, 0, 2, position, null
        )
        assertEquals(1, result?.exitIndex)
        assertEquals(true, result?.liquidation)
        assertEquals(1.5, result?.accumulatedFunding ?: Double.NaN, 1e-12)
        assertEquals(-20.0, result?.worstUnrealizedPnl ?: Double.NaN, 1e-12)
    }

    @Test
    fun backtestRiskExitDoesNotChargeCloseFundingAfterIntrabarStop() {
        val trades = (0..2).map { i ->
            Candle(i * 60_000L, 100.0, 102.0, 98.0, 100.0, 1.0, (i + 1) * 60_000L - 1L)
        }
        val marks = trades.mapIndexed { i, c -> if (i == 2) c.copy(low = 90.0) else c }
        val closeFunding = listOf(FundingObservation(179_999L, 0.01, 100.0))
        val position = PaperPosition("BTCUSDT", 1.0, 100.0, 5.0, 20.0, 0.0)
        val result = MobileQuantModel.backtestRiskExit(
            trades, marks, closeFunding, 0, 2, position, 5.0
        )
        assertEquals(2, result?.exitIndex)
        assertEquals(false, result?.liquidation)
        assertEquals(0.0, result?.accumulatedFunding ?: Double.NaN, 1e-12)
    }

    @Test
    fun backtestRiskExitIncludesFundingAtTargetCloseWhenPositionSurvivesBar() {
        val trades = (0..2).map { i ->
            Candle(i * 60_000L, 100.0, 102.0, 98.0, 100.0, 1.0, (i + 1) * 60_000L - 1L)
        }
        val marks = trades.map { it.copy(volume = 0.0) }
        val closeFunding = listOf(FundingObservation(179_999L, 0.001, 100.0))
        val position = PaperPosition("BTCUSDT", 1.0, 100.0, 5.0, 20.0, 0.0)
        val result = MobileQuantModel.backtestRiskExit(
            trades, marks, closeFunding, 0, 2, position, null
        )
        assertEquals(2, result?.exitIndex)
        assertEquals(-0.1, result?.accumulatedFunding ?: Double.NaN, 1e-12)
    }

    @Test
    fun backtestRiskExitMirrorsLedgerWhenFundingIsPartiallyPaid() {
        val trades = (0..2).map { i ->
            Candle(i * 60_000L, 100.0, 102.0, 98.0, 100.0, 1.0, (i + 1) * 60_000L - 1L)
        }
        val marks = trades.map { it.copy(volume = 0.0) }
        // The requested 30-unit payment exceeds the 20-unit isolated wallet.
        // The ledger caps payment at -20, then the open-mark risk check liquidates.
        val funding = listOf(FundingObservation(60_000L, 0.30, 100.0))
        val position = PaperPosition("BTCUSDT", 1.0, 100.0, 5.0, 20.0, 0.0)

        val result = MobileQuantModel.backtestRiskExit(
            trades, marks, funding, 0, 2, position, null
        )

        assertEquals(1, result?.exitIndex)
        assertEquals(100.0, result?.exitPrice ?: Double.NaN, 1e-12)
        assertEquals(true, result?.liquidation)
        assertEquals(-20.0, result?.accumulatedFunding ?: Double.NaN, 1e-12)
        assertEquals(-20.0, result?.worstUnrealizedPnl ?: Double.NaN, 1e-12)
    }

    @Test
    fun backtestRiskExitCapsShortFundingDebitToRemainingIsolatedWallet() {
        val trades = (0..2).map { i ->
            Candle(i * 60_000L, 100.0, 102.0, 98.0, 100.0, 1.0, (i + 1) * 60_000L - 1L)
        }
        val marks = trades.map { it.copy(volume = 0.0) }
        // A short pays funding when the rate is negative. The requested 30-unit
        // debit is capped to the 20-unit isolated wallet before the open-mark
        // maintenance check, matching the ledger's signed-quantity calculation.
        val funding = listOf(FundingObservation(60_000L, -0.30, 100.0))
        val position = PaperPosition("BTCUSDT", -1.0, 100.0, 5.0, 20.0, 0.0)

        val result = MobileQuantModel.backtestRiskExit(
            trades, marks, funding, 0, 2, position, null
        )

        assertEquals(1, result?.exitIndex)
        assertEquals(100.0, result?.exitPrice ?: Double.NaN, 1e-12)
        assertEquals(true, result?.liquidation)
        assertEquals(-20.0, result?.accumulatedFunding ?: Double.NaN, 1e-12)
        assertEquals(-20.0, result?.worstUnrealizedPnl ?: Double.NaN, 1e-12)
    }

    @Test
    fun backtestRiskExitUsesConfiguredMaintenanceMarginTier() {
        val trades = (0..2).map { i ->
            Candle(i * 60_000L, 100.0, 102.0, 98.0, 100.0, 1.0, (i + 1) * 60_000L - 1L)
        }
        val marks = trades.mapIndexed { i, c ->
            if (i == 1) c.copy(open = 99.0, high = 101.0, low = 95.0, close = 99.0) else c
        }
        val position = PaperPosition("BTCUSDT", 1.0, 100.0, 10.0, 10.0, 0.0)
        val tiers = listOf(MaintenanceMarginTier(1_000.0, 0.20, 0.0))
        val defaultResult = MobileQuantModel.backtestRiskExit(
            trades, marks, emptyList(), 0, 2, position, null
        )
        val tieredResult = MobileQuantModel.backtestRiskExit(
            trades, marks, emptyList(), 0, 2, position, null,
            maintenanceMarginRate = 0.005, maintenanceMarginTiers = tiers
        )
        assertEquals(false, defaultResult?.liquidation)
        assertEquals(true, tieredResult?.liquidation)
    }


    @Test
    fun backtestIntrabarLiquidationUsesHighestNotionalMaintenanceTierInBar() {
        val trades = (0..2).map { i ->
            Candle(i * 60_000L, 100.0, 102.0, 98.0, 100.0, 1.0, (i + 1) * 60_000L - 1L)
        }
        val marks = trades.mapIndexed { i, c ->
            if (i == 1) c.copy(open = 100.0, high = 150.0, low = 97.5, close = 100.0) else c
        }
        val position = PaperPosition("BTCUSDT", 1.0, 100.0, 10.0, 10.0, 0.0)
        val tiers = listOf(
            MaintenanceMarginTier(120.0, 0.005, 0.0),
            MaintenanceMarginTier(200.0, 0.08, 0.0)
        )
        val defaultResult = MobileQuantModel.backtestRiskExit(
            trades, marks, emptyList(), 0, 2, position, null
        )
        val tieredResult = MobileQuantModel.backtestRiskExit(
            trades, marks, emptyList(), 0, 2, position, null,
            maintenanceMarginRate = 0.005, maintenanceMarginTiers = tiers
        )
        assertEquals(false, defaultResult?.liquidation)
        assertEquals(true, tieredResult?.liquidation)
    }

    @Test
    fun backtestRiskExitFailsClosedOnFundingInsideMarkCandle() {
        val trades = (0..2).map { i ->
            Candle(i * 60_000L, 100.0, 102.0, 98.0, 100.0, 1.0, (i + 1) * 60_000L - 1L)
        }
        val marks = trades.map { it.copy(volume = 0.0) }
        val position = PaperPosition("BTCUSDT", 1.0, 100.0, 5.0, 20.0, 0.0)
        val funding = listOf(FundingObservation(90_000L, 0.001, 100.0))
        assertEquals(null, MobileQuantModel.backtestRiskExit(trades, marks, funding, 0, 2, position, null))
    }

    @Test
    fun profitFactorWeightsEachTradeByCompoundedAccountEquity() {
        val result = MobileQuantModel.profitFactorFromCompoundedReturns(listOf(0.10, -0.10))
        assertEquals(10.0 / 11.0, result, 1e-12)
        assertEquals(99.0, MobileQuantModel.profitFactorFromCompoundedReturns(listOf(0.10)), 1e-12)
        assertEquals(0.0, MobileQuantModel.profitFactorFromCompoundedReturns(listOf(-0.10)), 1e-12)
        assertTrue(MobileQuantModel.profitFactorFromCompoundedReturns(listOf(Double.NaN)).isNaN())
    }

    @Test
    fun backtestExecutionWindowMatchesReplayCloseToCloseSchedule() {
        assertEquals(1 to 4, MobileQuantModel.backtestExecutionWindow(0, 4, 5))
        assertEquals(10 to 13, MobileQuantModel.backtestExecutionWindow(9, 4, 15))
        assertEquals(11 to 14, MobileQuantModel.backtestExecutionWindow(10, 4, 15))
        assertNull(MobileQuantModel.backtestExecutionWindow(-1, 4, 15))
        assertNull(MobileQuantModel.backtestExecutionWindow(0, 1, 15))
        assertNull(MobileQuantModel.backtestExecutionWindow(0, 0, 15))
    }

    @Test
    fun fundingEventsAtEntryCloseAreExcludedFromReplayAlignedBacktest() {
        val times = longArrayOf(100L, 200L, 300L)
        assertEquals(1, MobileQuantModel.upperBoundForTest(times, 100L))
        assertEquals(1, MobileQuantModel.upperBoundForTest(times, 150L))
        assertEquals(2, MobileQuantModel.upperBoundForTest(times, 200L))
        assertEquals(3, MobileQuantModel.upperBoundForTest(times, 400L))
    }

    @Test
    fun directionApprovalRequiresStatisticallySupportedEdgeOnEachSlice() {
        assertTrue(MobileQuantModel.directionForecastPasses(
            .70, .50, .68, .20, .25, .61
        ))
        // A positive point-estimate edge is rejected when its 95% lower bound
        // still overlaps the majority-class baseline.
        assertFalse(MobileQuantModel.directionForecastPasses(
            .53, .50, .52, .24, .25, .43
        ))
        assertFalse(MobileQuantModel.directionForecastPasses(
            .50, .50, .60, .20, .25, .40
        ))
        assertFalse(MobileQuantModel.directionForecastPasses(
            .70, .50, .68, .25, .25, .61
        ))
        assertFalse(MobileQuantModel.directionForecastPasses(
            Double.NaN, .50, .68, .20, .25, .61
        ))
        assertFalse(MobileQuantModel.directionForecastPasses(
            .70, .50, .68, .20, .25, Double.NaN
        ))
    }

    @Test
    fun returnForecastApprovalRequiresValidationAndHoldoutToBeatZeroBaseline() {
        assertTrue(MobileQuantModel.returnForecastPasses(0.008, 0.010, 0.009, 0.011))
        assertFalse(MobileQuantModel.returnForecastPasses(0.010, 0.010, 0.009, 0.011))
        assertFalse(MobileQuantModel.returnForecastPasses(0.008, 0.010, 0.011, 0.011))
        assertFalse(MobileQuantModel.returnForecastPasses(Double.NaN, 0.010, 0.009, 0.011))
        assertFalse(MobileQuantModel.returnForecastPasses(0.0, 0.0, 0.0, 0.011))
    }

    @Test
    fun trainsAndReloadsLocalModelFromChronologicalCandles() {
        val random = Random(20261129)
        val candles = (0 until 5_000).map { index ->
            val previous = 100.0 + (index - 1).coerceAtLeast(0) * 0.001 +
                sin((index - 1).coerceAtLeast(0) / 17.0) * 1.8 +
                random.nextDouble(-0.08, 0.08)
            val close = 100.0 + index * 0.001 + sin(index / 17.0) * 1.8 +
                random.nextDouble(-0.08, 0.08)
            Candle(
                openTime = index * 300_000L,
                open = previous,
                high = maxOf(previous, close) + random.nextDouble(0.01, 0.15),
                low = minOf(previous, close) - random.nextDouble(0.01, 0.15),
                close = close,
                volume = random.nextDouble(10.0, 100.0),
                closeTime = (index + 1) * 300_000L - 1L
            )
        }
        val directory = Files.createTempDirectory("mox-mobile-model").toFile()
        val modelFile = File(directory, "BTCUSDT_5m_4.json")
        assertFalse(MobileQuantModel.isTradingApproved(
            File(directory, "missing-model.json"), "BTC", "5m", 4
        ))
        val otherCandles = candles.map { it.copy(
            open = it.open * .5, high = it.high * .5, low = it.low * .5, close = it.close * .5
        ) }
        // Exchange OI history covers only a recent window. Older price candles
        // must remain valid training labels even when their OI feature is absent.
        val openInterestRows = candles.drop(4_200).mapIndexed { index, candle ->
            OpenInterestObservation(candle.closeTime, 50_000.0 + index, 5_000_000.0 + index * 100.0)
        }

        val result = MobileQuantModel.train(
            candles, 4, modelFile, openInterestRows = openInterestRows, otherAssetCandles = otherCandles
        )
        val forecast = MobileQuantModel.predict(
            candles, 4, modelFile, openInterestRows = openInterestRows, otherAssetCandles = otherCandles
        )
        val predictionWithoutFreshOi = MobileQuantModel.predict(
            candles, 4, modelFile, otherAssetCandles = otherCandles
        )

        assertTrue(predictionWithoutFreshOi != null && predictionWithoutFreshOi.signal == "NO_EDGE")
        assertTrue(modelFile.isFile)
        assertTrue(result.samples > 1_000)
        assertEquals(result.edgeApproved, MobileQuantModel.isTradingApproved(modelFile, "BTC", "5m", 4))
        assertFalse(MobileQuantModel.isTradingApproved(modelFile, "ETH", "5m", 4))
        assertTrue(result.holdoutAccuracy in 0.0..1.0)
        assertTrue(result.brierScore.isFinite())
        val savedModel = JSONObject(modelFile.readText(Charsets.UTF_8))
        assertTrue(result.returnMae.isFinite() && result.returnMae >= 0.0)
        assertTrue(result.validationReturnMae.isFinite() && result.validationReturnMae >= 0.0)
        assertTrue(result.validationReturnBaseline.isFinite() && result.validationReturnBaseline >= 0.0)
        assertTrue(result.holdoutReturnBaseline.isFinite() && result.holdoutReturnBaseline >= 0.0)
        assertEquals(result.returnForecastApproved, savedModel.getBoolean("returnForecastApproved"))
        assertTrue(savedModel.getDouble("validationReturnMae").isFinite())
        assertTrue(savedModel.getDouble("validationReturnBaseline").isFinite())
        assertTrue(savedModel.getDouble("holdoutReturnBaseline").isFinite())
        assertEquals(result.edgeApproved, savedModel.getBoolean("returnForecastApproved") &&
            savedModel.getBoolean("validationEdgeApproved") && savedModel.getBoolean("calibrationFitSucceeded") &&
            savedModel.getBoolean("edgeApproved"))
        assertTrue(savedModel.getDouble("calibrationA").isFinite())
        assertTrue(savedModel.getDouble("calibrationA") in 0.001..100.0)
        assertTrue(savedModel.getDouble("calibrationB").isFinite())
        assertTrue(savedModel.getDouble("calibrationB") in -50.0..50.0)
        assertTrue(!savedModel.getBoolean("edgeApproved") || savedModel.getBoolean("calibrationFitSucceeded"))
        assertTrue(result.validationIndependentSamples >= 100)
        assertTrue(result.validationAccuracyLower95 in 0.0..1.0)
        assertTrue(result.validationAccuracyUpper95 in 0.0..1.0)
        assertTrue(result.validationAccuracyLower95 <= result.validationAccuracyUpper95)
        assertTrue(result.holdoutIndependentSamples >= 100)
        assertTrue(result.holdoutAccuracyLower95 in 0.0..1.0)
        assertTrue(result.holdoutAccuracyUpper95 in 0.0..1.0)
        assertTrue(result.holdoutAccuracyLower95 <= result.holdoutAccuracyUpper95)
        assertTrue(result.validationCalibrationError in 0.0..1.0)
        assertTrue(result.holdoutCalibrationError in 0.0..1.0)
        assertTrue(savedModel.getDouble("validationCalibrationError") in 0.0..1.0)
        assertTrue(savedModel.getDouble("holdoutCalibrationError") in 0.0..1.0)
        assertEquals(14, savedModel.getInt("version"))
        assertTrue(savedModel.getLong("modelFitThroughCloseTime") > 0L)
        assertTrue(savedModel.getLong("holdoutEvaluatedThroughCloseTime") >=
            savedModel.getLong("modelFitThroughCloseTime"))
        assertTrue(result.trainingUpRate in 0.0..1.0)
        assertTrue(result.calibrationUpRate in 0.0..1.0)
        assertTrue(result.validationUpRate in 0.0..1.0)
        assertTrue(result.holdoutUpRate in 0.0..1.0)
        assertEquals(result.trainingUpRate, savedModel.getDouble("trainingUpRate"), 1e-12)
        assertEquals(result.calibrationUpRate, savedModel.getDouble("calibrationUpRate"), 1e-12)
        assertEquals(result.validationUpRate, savedModel.getDouble("validationUpRate"), 1e-12)
        assertEquals(result.holdoutUpRate, savedModel.getDouble("holdoutUpRate"), 1e-12)
        val prediction = requireNotNull(forecast)
        assertEquals(result.validationIndependentSamples, prediction.validationIndependentSamples)
        assertEquals(result.validationReturnMae, prediction.validationReturnMae, 1e-12)
        assertEquals(result.validationReturnBaseline, prediction.validationReturnBaseline, 1e-12)
        assertEquals(result.holdoutReturnBaseline, prediction.holdoutReturnBaseline, 1e-12)
        assertEquals(result.returnForecastApproved, prediction.returnForecastApproved)
        assertEquals(result.holdoutIndependentSamples, prediction.holdoutIndependentSamples)
        assertEquals(result.trainingUpRate, prediction.trainingUpRate, 1e-12)
        assertEquals(result.calibrationUpRate, prediction.calibrationUpRate, 1e-12)
        assertEquals(result.validationUpRate, prediction.validationUpRate, 1e-12)
        assertEquals(result.holdoutUpRate, prediction.holdoutUpRate, 1e-12)
        assertTrue(prediction.probabilityUp in 0.0..1.0)
        assertTrue(prediction.expectedPrice.isFinite())
        assertTrue(prediction.lowerPrice.isFinite())
        assertTrue(prediction.upperPrice.isFinite())
        assertTrue(prediction.atrPercent.isFinite() && prediction.atrPercent >= 0.0)
        assertTrue(prediction.realizedVolatilityPercent.isFinite() && prediction.realizedVolatilityPercent >= 0.0)
        assertTrue(prediction.marketRegime in setOf("TREND_UP", "TREND_DOWN", "RANGE"))
        assertTrue(prediction.riskLevel in setOf("NORMAL", "HIGH"))
        assertTrue(prediction.atrPercentile in 0.0..100.0)
        assertTrue(prediction.contextGateReasons.all { it in setOf(
            "HIGH_VOLATILITY", "CONFLICTING_TREND", "NEAR_RESISTANCE", "NEAR_SUPPORT",
            "OPEN_INTEREST_UNAVAILABLE", "RETURN_DIRECTION_CONFLICT"
        ) })
        assertTrue(prediction.signal in setOf("NO_EDGE", "BULLISH_BIAS", "BEARISH_BIAS"))
        assertNull(MobileQuantModel.predict(candles, 3, modelFile, otherAssetCandles = otherCandles))
        assertNull(MobileQuantModel.predict(
            candles, 4, modelFile, asset = "ETH", otherAssetCandles = otherCandles
        ))
        // A one-bar-stale paired market must not silently pass as synchronized.
        assertNull(MobileQuantModel.predict(
            candles, 4, modelFile, otherAssetCandles = otherCandles.dropLast(1)
        ))

        // Backtest only on candles strictly after the model's final approval holdout.
        // Reusing the training/holdout window must fail closed rather than evaluate on
        // observations already consumed by model approval.
        val backtestCandles = candles + (5_000 until 6_500).map { index ->
            val previous = 100.0 + (index - 1) * 0.001 +
                sin((index - 1) / 17.0) * 1.8 + random.nextDouble(-0.08, 0.08)
            val close = 100.0 + index * 0.001 + sin(index / 17.0) * 1.8 +
                random.nextDouble(-0.08, 0.08)
            Candle(
                openTime = index * 300_000L,
                open = previous,
                high = maxOf(previous, close) + random.nextDouble(0.01, 0.15),
                low = minOf(previous, close) - random.nextDouble(0.01, 0.15),
                close = close,
                volume = random.nextDouble(10.0, 100.0),
                closeTime = (index + 1) * 300_000L - 1L
            )
        }
        val backtestOtherCandles = backtestCandles.map { it.copy(
            open = it.open * .5, high = it.high * .5, low = it.low * .5, close = it.close * .5
        ) }
        val backtestOpenInterestRows = backtestCandles.mapIndexed { index, candle ->
            OpenInterestObservation(candle.closeTime, 50_000.0 + index, 5_000_000.0 + index * 100.0)
        }
        val fundingRows = (0..backtestCandles.lastIndex step 96).map { index ->
            FundingObservation(backtestCandles[index].closeTime, 0.0001, backtestCandles[index].close)
        }
        val backtest = requireNotNull(MobileQuantModel.backtest(
            backtestCandles, 4, modelFile, fundingRows = fundingRows,
            openInterestRows = backtestOpenInterestRows, otherAssetCandles = backtestOtherCandles,
            markPriceCandles = backtestCandles
        ))
        assertEquals(backtest.edgeApproved && backtest.returnForecastApproved, backtest.edgeApproved)
        if (!backtest.edgeApproved) assertEquals(0, backtest.trades)
        assertTrue(backtest.totalReturn.isFinite())
        assertTrue(backtest.maxDrawdown in 0.0..1.0)
        assertNull(MobileQuantModel.backtest(candles, 4, modelFile, otherAssetCandles = otherCandles))

        // The backtest must use the same final validation + holdout gate as live inference.
        val holdoutRejected = JSONObject(modelFile.readText(Charsets.UTF_8))
            .put("validationEdgeApproved", true)
            .put("edgeApproved", false)
        modelFile.writeText(holdoutRejected.toString(), Charsets.UTF_8)
        assertFalse(MobileQuantModel.isTradingApproved(modelFile, "BTC", "5m", 4))
        val gatedBacktest = requireNotNull(MobileQuantModel.backtest(
            backtestCandles, 4, modelFile, fundingRows = fundingRows,
            openInterestRows = backtestOpenInterestRows, otherAssetCandles = backtestOtherCandles,
            markPriceCandles = backtestCandles
        ))
        assertEquals(0, gatedBacktest.trades)
        assertFalse(gatedBacktest.edgeApproved)

        // Older model files use a different feature schema and must be retrained;
        // they must never inherit trading approval after the schema change.
        val legacyModel = JSONObject(modelFile.readText(Charsets.UTF_8))
            .put("version", 10)
            .put("edgeApproved", true)
        legacyModel.remove("validationReturnMae")
        legacyModel.remove("validationReturnBaseline")
        legacyModel.remove("holdoutReturnBaseline")
        legacyModel.remove("returnForecastApproved")
        modelFile.writeText(legacyModel.toString(), Charsets.UTF_8)
        assertFalse(MobileQuantModel.isTradingApproved(modelFile, "BTC", "5m", 4))

        val calibrationRejected = JSONObject(modelFile.readText(Charsets.UTF_8))
            .put("calibrationFitSucceeded", false)
        modelFile.writeText(calibrationRejected.toString(), Charsets.UTF_8)
        assertFalse(MobileQuantModel.isTradingApproved(modelFile, "BTC", "5m", 4))
        val invalidClassBalance = JSONObject(modelFile.readText(Charsets.UTF_8))
            .put("holdoutUpRate", 1.5)
        modelFile.writeText(invalidClassBalance.toString(), Charsets.UTF_8)
        assertFalse(MobileQuantModel.isTradingApproved(modelFile, "BTC", "5m", 4))
        val corrupted = JSONObject(modelFile.readText(Charsets.UTF_8))
            .put("directionWeights", JSONArray())
        modelFile.writeText(corrupted.toString(), Charsets.UTF_8)
        assertFalse(MobileQuantModel.isTradingApproved(modelFile, "BTC", "5m", 4))
        assertNull(MobileQuantModel.predict(candles, 4, modelFile, otherAssetCandles = otherCandles))

        directory.deleteRecursively()
    }
    @Test
    fun technicalSnapshotRejectsMalformedOhlcCandles() {
        val candles = (0 until 60).map { index ->
            val price = 100.0 + index * 0.1
            Candle(
                openTime = index * 300_000L,
                open = price,
                high = price + 1.0,
                low = price - 1.0,
                close = price + 0.2,
                volume = 10.0,
                closeTime = (index + 1) * 300_000L - 1L
            )
        }.toMutableList()
        candles[59] = candles[59].copy(high = candles[59].low - 1.0)

        assertNull(MobileQuantModel.technicalSnapshot(candles))
    }

    @Test
    fun trainingRejectsPrimaryCandleGapsInsteadOfCompressingSamples() {
        val candles = (0 until 5_000).map { index ->
            val price = 100.0 + index * 0.001 + sin(index / 13.0) * 2.0
            Candle(
                openTime = index * 300_000L,
                open = price,
                high = price + 1.0,
                low = price - 1.0,
                close = price + 0.1,
                volume = 10.0,
                closeTime = (index + 1) * 300_000L - 1L
            )
        }
        val gapCandles = candles.filterIndexed { index, _ -> index != 400 }
        val otherCandles = candles.map { it.copy(
            open = it.open * .5, high = it.high * .5, low = it.low * .5, close = it.close * .5
        ) }
        val directory = Files.createTempDirectory("mox-mobile-gap").toFile()
        val failure = runCatching {
            MobileQuantModel.train(
                gapCandles, 4, File(directory, "BTCUSDT_5m_4.json"),
                otherAssetCandles = otherCandles
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException && failure.message.orEmpty().contains("gaps"))
        directory.deleteRecursively()
    }


    @Test
    fun technicalSnapshotRejectsConflictingDuplicateCandleTimestamps() {
        val candles = (0 until 180).map { index ->
            val close = 100.0 + index * 0.05 + sin(index / 9.0)
            Candle(
                openTime = index * 300_000L,
                open = close - 0.02,
                high = close + 0.8,
                low = close - 0.8,
                close = close,
                volume = 20.0,
                closeTime = (index + 1) * 300_000L - 1L
            )
        }
        val conflicting = candles + candles[100].copy(close = candles[100].close + 1.0)

        assertNull(MobileQuantModel.technicalSnapshot(conflicting))
        assertTrue(MobileQuantModel.technicalSnapshot(candles) != null)
    }

}

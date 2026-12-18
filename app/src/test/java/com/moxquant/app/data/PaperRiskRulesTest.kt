package com.moxquant.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PaperRiskRulesTest {
    @Test fun holdAndNoEdgePreserveExistingPositionInsteadOfClosingIt() {
        assertNull(PaperRiskRules.directionForSignal("HOLD", 0.50, 0.62))
        assertNull(PaperRiskRules.directionForSignal("NO_EDGE", 0.50, 0.62))
        assertNull(PaperRiskRules.directionForSignal("BULLISH_BIAS", 0.55, 0.62))
    }

    @Test fun expectedNetReturnMustExceedRoundTripFeesAndSpread() {
        assertEquals(true, PaperRiskRules.hasPositiveExpectedNetReturn(
            "BULLISH_BIAS", 0.0025, true, 0.0007, 0.0007, 10.0
        ))
        assertEquals(false, PaperRiskRules.hasPositiveExpectedNetReturn(
            "BULLISH_BIAS", 0.0024, true, 0.0007, 0.0007, 10.0
        ))
        assertEquals(true, PaperRiskRules.hasPositiveExpectedNetReturn(
            "BEARISH_BIAS", -0.0030, true, 0.0007, 0.0007, 10.0
        ))
        assertEquals(false, PaperRiskRules.hasPositiveExpectedNetReturn(
            "BEARISH_BIAS", 0.0030, true, 0.0007, 0.0007, 10.0
        ))
    }

    @Test fun disabledFeesStillAccountForSpreadInExpectedNetReturnGate() {
        assertEquals(false, PaperRiskRules.hasPositiveExpectedNetReturn(
            "UP", 0.0004, false, 0.10, 0.10, 5.0
        ))
        assertEquals(true, PaperRiskRules.hasPositiveExpectedNetReturn(
            "UP", 0.0006, false, 0.10, 0.10, 5.0
        ))
    }

    @Test fun directionalSignalsRequireConfidenceAndExplicitExitIsFlat() {
        assertEquals(1, PaperRiskRules.directionForSignal("UP", 0.70, 0.62))
        assertEquals(-1, PaperRiskRules.directionForSignal("DOWN", 0.30, 0.62))
        assertEquals(0, PaperRiskRules.directionForSignal("EXIT", 0.50, 0.62))
        assertEquals(0, PaperRiskRules.directionForSignal("CLOSE", 0.50, 0.62))
    }

    @Test fun isolatedWalletBalanceAtMarkIncludesUnrealizedPnlAndFunding() {
        assertEquals(25.0, PaperRiskRules.isolatedWalletBalanceAtMark(
            1.0, 100.0, 20.0, -5.0, 110.0
        ) ?: Double.NaN, 1e-12)
        assertEquals(5.0, PaperRiskRules.isolatedWalletBalanceAtMark(
            -1.0, 100.0, 20.0, -5.0, 110.0
        ) ?: Double.NaN, 1e-12)
        assertEquals(0.0, PaperRiskRules.isolatedWalletBalanceAtMark(
            1.0, 100.0, 20.0, -5.0, 70.0
        ) ?: Double.NaN, 1e-12)
        assertNull(PaperRiskRules.isolatedWalletBalanceAtMark(
            1.0, 100.0, 20.0, 0.0, Double.NaN
        ))
    }

    @Test fun checkpointAdvanceCannotClearBlockedState() {
        assertEquals(false, PaperRiskRules.canAdvanceReplayCheckpoint("BLOCKED", 100L, 100L, 200L))
        assertEquals(true, PaperRiskRules.canAdvanceReplayCheckpoint("READY", 100L, 100L, 200L))
        assertEquals(false, PaperRiskRules.canAdvanceReplayCheckpoint("READY", 101L, 100L, 200L))
        assertEquals(false, PaperRiskRules.canAdvanceReplayCheckpoint("READY", 100L, 100L, 100L))
    }

    @Test fun snapshotTimestampMustBeStrictlyNewerThanLastSnapshot() {
        assertEquals(false, PaperRiskRules.shouldRecordSnapshot(1000L, 1000L, 0L))
        assertEquals(false, PaperRiskRules.shouldRecordSnapshot(1000L, 999L, 0L))
        assertEquals(true, PaperRiskRules.shouldRecordSnapshot(1000L, 1001L, 0L))
    }

    @Test fun snapshotRespectsMinimumIntervalAfterChronologyCheck() {
        assertEquals(false, PaperRiskRules.shouldRecordSnapshot(1000L, 1099L, 100L))
        assertEquals(true, PaperRiskRules.shouldRecordSnapshot(1000L, 1100L, 100L))
    }

    @Test fun snapshotRejectsNegativeMinimumInterval() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.shouldRecordSnapshot(1000L, 1100L, -1L)
        }
    }

    @Test fun liveSettlementRejectsFundingSymbolsWithoutMarkPriceCoverage() {
        assertThrows(IllegalStateException::class.java) {
            PaperRiskRules.requireFundingSymbolsCovered(
                fundingSymbols = setOf("BTCUSDT", "ETHUSDT"),
                markPriceSymbols = setOf("BTCUSDT")
            )
        }
    }

    @Test fun liveSettlementAcceptsFundingSymbolsWithMarkPriceCoverage() {
        PaperRiskRules.requireFundingSymbolsCovered(
            fundingSymbols = setOf("BTCUSDT"),
            markPriceSymbols = setOf("BTCUSDT", "ETHUSDT")
        )
    }

    @Test fun riskSettlementRejectsMissingMarkForAnyOpenPosition() {
        val positions = listOf(
            PaperPosition("BTCUSDT", 1.0, 50_000.0, 10.0),
            PaperPosition("ETHUSDT", -1.0, 3_000.0, 5.0)
        )
        assertThrows(IllegalStateException::class.java) {
            PaperRiskRules.requirePositionMarkPrices(
                positions, mapOf("BTCUSDT" to 51_000.0)
            )
        }
    }

    @Test fun riskSettlementRejectsInvalidMarkInsteadOfSkippingPosition() {
        val positions = listOf(PaperPosition("BTCUSDT", 1.0, 50_000.0, 10.0))
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.requirePositionMarkPrices(
                positions, mapOf("BTCUSDT" to Double.NaN)
            )
        }
    }

    @Test fun historicalFundingUsesItsObservedMarkPriceInsteadOfCurrentTicker() {
        assertEquals(
            98.5,
            PaperRiskRules.resolveFundingMarkPrice(
                observedMarkPrice = 98.5,
                fallbackMarkPrice = 105.0,
                hasOpenPosition = true
            ),
            0.000001
        )
    }

    @Test fun missingHistoricalFundingMarkRejectsSettlementForOpenPosition() {
        assertThrows(IllegalStateException::class.java) {
            PaperRiskRules.resolveFundingMarkPrice(
                observedMarkPrice = 0.0,
                fallbackMarkPrice = 105.0,
                hasOpenPosition = true
            )
        }
    }

    @Test fun missingHistoricalFundingMarkMayUseFallbackWhenNoPositionExists() {
        assertEquals(
            105.0,
            PaperRiskRules.resolveFundingMarkPrice(
                observedMarkPrice = 0.0,
                fallbackMarkPrice = 105.0,
                hasOpenPosition = false
            ),
            0.000001
        )
    }

    @Test fun supportsMaximumTwoHundredXAndCalculatesMargin() {
        val result = PaperRiskRules.estimate(
            10_000.0, 50_000.0, 1, PaperRiskConfig(positionFraction = 0.20, leverage = 200.0)
        )
        assertEquals(400_000.0, result.notional, 0.001)
        assertEquals(2_000.0, result.requiredMargin, 0.001)
        assertNotNull(result.estimatedLiquidationPrice)
    }

    @Test fun estimateRejectsOpeningFeeThatConsumesIsolatedMargin() {
        // At 200x, a 0.5% opening fee consumes the full 0.5% initial margin.
        // A 10% stress fee exceeds it by a wide margin; neither is an executable entry.
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.estimate(
                equity = 10_000.0,
                entryPrice = 50_000.0,
                side = 1,
                config = PaperRiskConfig(
                    positionFraction = 0.20,
                    leverage = 200.0,
                    openFeeRate = 0.005
                )
            )
        }
    }

    @Test fun tenPercentEachSideProducesTwentyPercentRoundTripFee() {
        val result = PaperRiskRules.estimate(
            10_000.0, 50_000.0, 1,
            PaperRiskConfig(positionFraction = 0.20, leverage = 1.0,
                openFeeRate = 0.10, closeFeeRate = 0.10)
        )
        assertEquals(200.0, result.openingFee, 0.001)
        assertEquals(200.0, result.closingFee, 0.001)
        assertEquals(400.0, result.estimatedRoundTripFees, 0.001)
    }

    @Test fun disabledFeesAreZero() {
        val result = PaperRiskRules.estimate(
            10_000.0, 50_000.0, -1,
            PaperRiskConfig(feesEnabled = false, openFeeRate = 0.10, closeFeeRate = 0.10)
        )
        assertEquals(0.0, result.estimatedRoundTripFees, 0.0)
    }

    @Test fun rejectsLeverageAboveTwoHundred() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.estimate(10_000.0, 50_000.0, 1, PaperRiskConfig(leverage = 201.0))
        }
    }

    @Test fun rejectsInvalidPositionFraction() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.estimate(10_000.0, 50_000.0, 1, PaperRiskConfig(positionFraction = 1.1))
        }
    }

    @Test fun oneTimesHasNoEstimatedLiquidationPrice() {
        val result = PaperRiskRules.estimate(10_000.0, 50_000.0, -1, PaperRiskConfig())
        assertNull(result.estimatedLiquidationPrice)
    }

    @Test fun selectsMaintenanceBracketByPositionNotional() {
        val config = PaperRiskConfig(
            positionFraction = 0.20,
            leverage = 10.0,
            maintenanceMarginTiers = listOf(
                MaintenanceMarginTier(15_000.0, 0.004, 0.0),
                MaintenanceMarginTier(30_000.0, 0.005, 15.0),
                MaintenanceMarginTier(100_000.0, 0.01, 165.0)
            )
        )
        val result = PaperRiskRules.estimate(10_000.0, 50_000.0, 1, config)
        assertEquals(20_000.0, result.notional, 0.001)
        assertEquals(0.005, result.maintenanceMarginRate, 0.000001)
        assertEquals(15.0, result.maintenanceAmount, 0.001)
    }

    @Test fun longLiquidationEstimateIsBelowEntryWhenMarginExceedsMaintenance() {
        val result = PaperRiskRules.estimate(
            equity = 10_000.0,
            entryPrice = 50_000.0,
            side = 1,
            config = PaperRiskConfig(
                positionFraction = 0.20,
                leverage = 10.0,
                maintenanceMarginRate = 0.004,
                openFeeRate = 0.0007
            )
        )
        assertNotNull(result.estimatedLiquidationPrice)
        org.junit.Assert.assertEquals(true, result.estimatedLiquidationPrice!! < 50_000.0)
    }

    @Test fun shortLiquidationEstimateIsAboveEntryWhenMarginExceedsMaintenance() {
        val result = PaperRiskRules.estimate(
            equity = 10_000.0,
            entryPrice = 50_000.0,
            side = -1,
            config = PaperRiskConfig(
                positionFraction = 0.20,
                leverage = 10.0,
                maintenanceMarginRate = 0.004,
                openFeeRate = 0.0007
            )
        )
        assertNotNull(result.estimatedLiquidationPrice)
        org.junit.Assert.assertEquals(true, result.estimatedLiquidationPrice!! > 50_000.0)
    }

    @Test fun rejectsNotionalAboveLastConfiguredBracket() {
        val config = PaperRiskConfig(
            positionFraction = 1.0,
            leverage = 20.0,
            maintenanceMarginTiers = listOf(MaintenanceMarginTier(50_000.0, 0.01))
        )
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.estimate(10_000.0, 50_000.0, 1, config)
        }
    }

    @Test fun rejectsUnorderedMaintenanceBrackets() {
        val config = PaperRiskConfig(
            maintenanceMarginTiers = listOf(
                MaintenanceMarginTier(50_000.0, 0.005),
                MaintenanceMarginTier(25_000.0, 0.01)
            )
        )
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.estimate(10_000.0, 50_000.0, 1, config)
        }
    }

    @Test fun separatesOpeningAndClosingFeesForPartialClose() {
        val fees = PaperRiskRules.feeForExecution(
            openingNotional = 1_000.0,
            closingNotional = 500.0,
            config = PaperRiskConfig(openFeeRate = 0.01, closeFeeRate = 0.02)
        )
        assertEquals(10.0, fees.first, 0.001)
        assertEquals(10.0, fees.second, 0.001)
    }

    @Test fun liquidationCheckTriggersForLongAfterMaintenanceBreach() {
        assertEquals(true, PaperRiskRules.isLiquidationBreached(
            quantity = 1.0, entryPrice = 100.0, markPrice = 90.0,
            leverage = 10.0, maintenanceMarginRate = 0.005
        ))
    }

    @Test fun liquidationCheckTriggersForShortAfterMaintenanceBreach() {
        assertEquals(true, PaperRiskRules.isLiquidationBreached(
            quantity = -1.0, entryPrice = 100.0, markPrice = 110.0,
            leverage = 10.0, maintenanceMarginRate = 0.005
        ))
    }

    @Test fun liquidationCheckDoesNotTriggerWhileIsolatedEquityExceedsMaintenance() {
        assertEquals(false, PaperRiskRules.isLiquidationBreached(
            quantity = 1.0, entryPrice = 100.0, markPrice = 99.0,
            leverage = 10.0, maintenanceMarginRate = 0.005
        ))
    }

    @Test fun liquidationCheckRejectsInvalidInputs() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.isLiquidationBreached(
                quantity = 0.0, entryPrice = 100.0, markPrice = 90.0,
                leverage = 10.0, maintenanceMarginRate = 0.005
            )
        }
    }



    @Test fun positiveFundingCreditDelaysLiquidation() {
        assertEquals(false, PaperRiskRules.isLiquidationBreached(
            quantity = 1.0, entryPrice = 100.0, markPrice = 90.0,
            leverage = 10.0, maintenanceMarginRate = 0.005,
            isolatedMargin = 10.0, accumulatedFunding = 1.0
        ))
    }

    @Test fun negativeFundingPaymentMovesPositionCloserToLiquidation() {
        assertEquals(true, PaperRiskRules.isLiquidationBreached(
            quantity = 1.0, entryPrice = 100.0, markPrice = 91.0,
            leverage = 10.0, maintenanceMarginRate = 0.005,
            isolatedMargin = 10.0, accumulatedFunding = -1.0
        ))
    }


    @Test fun liquidationPriceUsesPersistedLongMarginAndFunding() {
        val price = PaperRiskRules.estimateLiquidationPrice(
            quantity = 1.0, entryPrice = 100.0,
            isolatedMargin = 10.0, accumulatedFunding = 1.0
        )
        assertEquals(89.4472, price!!, 0.001)
    }

    @Test fun liquidationPriceUsesPersistedShortMarginAndFunding() {
        val price = PaperRiskRules.estimateLiquidationPrice(
            quantity = -1.0, entryPrice = 100.0,
            isolatedMargin = 10.0, accumulatedFunding = -1.0
        )
        assertEquals(108.4577, price!!, 0.001)
    }



    @Test fun maintenanceDeductionReducesRequiredMaintenance() {
        assertEquals(false, PaperRiskRules.isLiquidationBreached(
            quantity = 1.0, entryPrice = 100.0, markPrice = 90.5,
            leverage = 10.0, maintenanceMarginRate = 0.005,
            isolatedMargin = 10.0, maintenanceAmount = 0.5
        ))
    }

    @Test fun maintenanceTierUsesHighestBracketForExistingPositionAboveMaximum() {
        val selected = PaperRiskRules.maintenanceTierForNotional(
            20_000.0, listOf(
                MaintenanceMarginTier(10_000.0, 0.005),
                MaintenanceMarginTier(15_000.0, 0.01, 50.0)
            )
        )
        assertEquals(0.01, selected.maintenanceMarginRate, 0.000001)
        assertEquals(50.0, selected.maintenanceAmount, 0.000001)
    }

    @Test fun liquidationBuyFillPaysHalfSpreadAndSellReceivesLess() {
        assertEquals(100.05, PaperRiskRules.estimatedFillPrice(100.0, "BUY", 10.0), 0.000001)
        assertEquals(99.95, PaperRiskRules.estimatedFillPrice(100.0, "SELL", 10.0), 0.000001)
    }

    @Test fun liquidationLossIsCappedAtRemainingIsolatedWallet() {
        val settlement = PaperRiskRules.settleIsolatedLiquidation(
            grossRealizedPnl = -150.0, closingFee = 2.0,
            liquidationFee = 3.0, isolatedWalletBalance = 100.0
        )
        assertEquals(-100.0, settlement.first, 0.000001)
        assertEquals(0.0, settlement.second, 0.000001)
    }

    @Test fun liquidationFeesAreFullyChargedWhenWalletCanCoverThem() {
        val settlement = PaperRiskRules.settleIsolatedLiquidation(
            grossRealizedPnl = -20.0, closingFee = 2.0,
            liquidationFee = 3.0, isolatedWalletBalance = 100.0
        )
        assertEquals(-25.0, settlement.first, 0.000001)
        assertEquals(5.0, settlement.second, 0.000001)
    }



    @Test fun liquidationPriceAccountsForMaintenanceDeduction() {
        val withoutDeduction = PaperRiskRules.estimateLiquidationPrice(
            quantity = 1.0, entryPrice = 100.0,
            isolatedMargin = 10.0, accumulatedFunding = 0.0
        )!!
        val withDeduction = PaperRiskRules.estimateLiquidationPrice(
            quantity = 1.0, entryPrice = 100.0,
            isolatedMargin = 10.0, accumulatedFunding = 0.0,
            maintenanceAmount = 0.5
        )!!
        assertEquals(true, withDeduction < withoutDeduction)
    }

    @Test fun invalidSpreadIsRejectedByFillEstimator() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.estimatedFillPrice(100.0, "BUY", Double.NaN)
        }
    }



    @Test fun halfSpreadEstimatorRejectsSpreadThatWouldCreateNonPositiveSellFill() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.estimatedFillPrice(100.0, "SELL", 20_000.0)
        }
    }



    @Test fun liquidationCheckAcceptsHigherConfiguredTierMaintenanceRate() {
        assertEquals(true, PaperRiskRules.isLiquidationBreached(
            quantity = 1.0, entryPrice = 100.0, markPrice = 95.0,
            leverage = 10.0, maintenanceMarginRate = 0.15,
            isolatedMargin = 10.0
        ))
    }



    @Test fun shortLiquidationPriceIncludesMaintenanceDeductionInCorrectDirection() {
        val withoutDeduction = PaperRiskRules.estimateLiquidationPrice(
            quantity = -1.0, entryPrice = 100.0,
            isolatedMargin = 10.0, accumulatedFunding = 0.0,
            maintenanceMarginRate = 0.005, maintenanceAmount = 0.0
        )!!
        val withDeduction = PaperRiskRules.estimateLiquidationPrice(
            quantity = -1.0, entryPrice = 100.0,
            isolatedMargin = 10.0, accumulatedFunding = 0.0,
            maintenanceMarginRate = 0.005, maintenanceAmount = 0.5
        )!!
        assertEquals(true, withDeduction > withoutDeduction)
    }

    @Test fun liquidationCheckAcceptsConfiguredMaintenanceRateAboveTenPercent() {
        assertEquals(true, PaperRiskRules.isLiquidationBreached(
            quantity = 1.0, entryPrice = 100.0, markPrice = 95.0,
            leverage = 10.0, maintenanceMarginRate = 0.15,
            isolatedMargin = 10.0
        ))
    }

    @Test fun liquidationCheckAcceptsZeroMaintenanceRate() {
        assertEquals(false, PaperRiskRules.isLiquidationBreached(
            quantity = 1.0, entryPrice = 100.0, markPrice = 100.0,
            leverage = 10.0, maintenanceMarginRate = 0.0,
            isolatedMargin = 10.0
        ))
    }

    @Test fun riskConfigRejectsNonMonotonicMaintenanceDeductions() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskConfig(
                maintenanceMarginTiers = listOf(
                    MaintenanceMarginTier(10_000.0, 0.005, 20.0),
                    MaintenanceMarginTier(20_000.0, 0.01, 10.0)
                )
            ).validate()
        }
    }



    @Test fun negativeFundingPaymentCannotOverdrawIsolatedWallet() {
        assertEquals(-25.0, PaperRiskRules.settleFundingPayment(-80.0, 25.0), 0.000001)
    }

    @Test fun positiveFundingPaymentIsCreditedInFull() {
        assertEquals(12.5, PaperRiskRules.settleFundingPayment(12.5, 0.0), 0.000001)
    }

    @Test fun negativeFundingPaymentIsZeroWhenIsolatedWalletIsEmpty() {
        assertEquals(0.0, PaperRiskRules.settleFundingPayment(-12.5, 0.0), 0.000001)
    }



    @Test fun consecutiveNegativeFundingPaymentsCannotOverdrawWallet() {
        var wallet = 25.0
        val first = PaperRiskRules.settleFundingPayment(-20.0, wallet)
        wallet += first
        val second = PaperRiskRules.settleFundingPayment(-20.0, wallet)
        wallet += second
        assertEquals(-20.0, first, 0.000001)
        assertEquals(-5.0, second, 0.000001)
        assertEquals(0.0, wallet, 0.000001)
    }



    @Test fun sameSideAddBlendsEntryAndAddsIsolatedMargin() {
        val result = PaperRiskRules.adjustPosition(
            currentQuantity = 1.0, averageEntry = 100.0, currentLeverage = 10.0,
            isolatedMargin = 10.0, accumulatedFunding = 2.0,
            signedDelta = 1.0, executionPrice = 120.0, requestedLeverage = 20.0,
            feesEnabled = false, openFeeRate = 0.001, closeFeeRate = 0.001
        )
        assertEquals(2.0, result.quantity, 0.000001)
        assertEquals(110.0, result.averageEntry, 0.000001)
        assertEquals(16.0, result.isolatedMargin, 0.000001)
        assertEquals(2.0, result.accumulatedFunding, 0.000001)
        assertEquals(13.75, result.leverage, 0.000001)
    }

    @Test fun partialCloseReleasesMarginAndFundingProRata() {
        val result = PaperRiskRules.adjustPosition(
            currentQuantity = 2.0, averageEntry = 100.0, currentLeverage = 10.0,
            isolatedMargin = 20.0, accumulatedFunding = 4.0,
            signedDelta = -0.5, executionPrice = 110.0, requestedLeverage = 5.0,
            feesEnabled = false, openFeeRate = 0.001, closeFeeRate = 0.001
        )
        assertEquals(1.5, result.quantity, 0.000001)
        assertEquals(100.0, result.averageEntry, 0.000001)
        assertEquals(15.0, result.isolatedMargin, 0.000001)
        assertEquals(3.0, result.accumulatedFunding, 0.000001)
        assertEquals(5.0, result.realizedPnl, 0.000001)
        assertEquals(10.0, result.leverage, 0.000001)
    }

    @Test fun reversePositionClosesOldSideAndStartsFreshMarginLedger() {
        val result = PaperRiskRules.adjustPosition(
            currentQuantity = 2.0, averageEntry = 100.0, currentLeverage = 10.0,
            isolatedMargin = 20.0, accumulatedFunding = 3.0,
            signedDelta = -3.0, executionPrice = 90.0, requestedLeverage = 15.0,
            feesEnabled = false, openFeeRate = 0.001, closeFeeRate = 0.001
        )
        assertEquals(-1.0, result.quantity, 0.000001)
        assertEquals(90.0, result.averageEntry, 0.000001)
        assertEquals(6.0, result.isolatedMargin, 0.000001)
        assertEquals(0.0, result.accumulatedFunding, 0.000001)
        assertEquals(-20.0, result.realizedPnl, 0.000001)
        assertEquals(15.0, result.leverage, 0.000001)
    }



    @Test fun openingFeeReducesNewIsolatedWalletAndClosingFeeIsSeparate() {
        val result = PaperRiskRules.adjustPosition(
            currentQuantity = 0.0, averageEntry = 0.0, currentLeverage = 10.0,
            isolatedMargin = 0.0, accumulatedFunding = 0.0,
            signedDelta = 2.0, executionPrice = 100.0, requestedLeverage = 10.0,
            feesEnabled = true, openFeeRate = 0.01, closeFeeRate = 0.02
        )
        assertEquals(2.0, result.openingFee, 0.000001)
        assertEquals(0.0, result.closingFee, 0.000001)
        assertEquals(18.0, result.isolatedMargin, 0.000001)
        assertEquals(2.0, result.totalFee, 0.000001)
    }

    @Test fun adjustmentRejectsNonPositiveEntryForAnOpenPosition() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.adjustPosition(
                currentQuantity = 1.0, averageEntry = 0.0, currentLeverage = 10.0,
                isolatedMargin = 10.0, accumulatedFunding = 0.0,
                signedDelta = 1.0, executionPrice = 100.0, requestedLeverage = 10.0,
                feesEnabled = false, openFeeRate = 0.0, closeFeeRate = 0.0
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.adjustPosition(
                currentQuantity = -1.0, averageEntry = -100.0, currentLeverage = 10.0,
                isolatedMargin = 10.0, accumulatedFunding = 0.0,
                signedDelta = 1.0, executionPrice = 100.0, requestedLeverage = 10.0,
                feesEnabled = false, openFeeRate = 0.0, closeFeeRate = 0.0
            )
        }
    }

    @Test fun adjustmentRejectsOpeningFeeThatConsumesAllIsolatedMargin() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.adjustPosition(
                currentQuantity = 0.0, averageEntry = 0.0, currentLeverage = 200.0,
                isolatedMargin = 0.0, accumulatedFunding = 0.0,
                signedDelta = 1.0, executionPrice = 100.0, requestedLeverage = 200.0,
                feesEnabled = true, openFeeRate = 0.005, closeFeeRate = 0.0
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.adjustPosition(
                currentQuantity = 1.0, averageEntry = 100.0, currentLeverage = 200.0,
                isolatedMargin = 0.1, accumulatedFunding = 0.0,
                signedDelta = 1.0, executionPrice = 100.0, requestedLeverage = 200.0,
                feesEnabled = true, openFeeRate = 0.006, closeFeeRate = 0.0
            )
        }
    }

    @Test fun executionFeeCalculationRemainsFiniteForExtremeFiniteNotional() {
        val fees = PaperRiskRules.feeForExecution(
            openingNotional = Double.MAX_VALUE,
            closingNotional = 0.0,
            config = PaperRiskConfig(openFeeRate = 0.10)
        )
        assertEquals(Double.MAX_VALUE * 0.10, fees.first, 0.0)
        assertEquals(0.0, fees.second, 0.0)
    }

    @Test fun adjustmentRejectsFiniteInputsThatOverflowLedgerArithmetic() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.adjustPosition(
                currentQuantity = 1.0e308, averageEntry = 100.0, currentLeverage = 10.0,
                isolatedMargin = 10.0, accumulatedFunding = 0.0,
                signedDelta = 1.0e308, executionPrice = 100.0, requestedLeverage = 10.0,
                feesEnabled = false, openFeeRate = 0.001, closeFeeRate = 0.001
            )
        }
    }

    @Test fun fullyClosedPositionReleasesMarginAndFundingLedger() {
        val result = PaperRiskRules.adjustPosition(
            currentQuantity = -1.0, averageEntry = 100.0, currentLeverage = 5.0,
            isolatedMargin = 20.0, accumulatedFunding = -2.0,
            signedDelta = 1.0, executionPrice = 90.0, requestedLeverage = 10.0,
            feesEnabled = false, openFeeRate = 0.001, closeFeeRate = 0.001
        )
        assertEquals(0.0, result.quantity, 0.000001)
        assertEquals(0.0, result.averageEntry, 0.000001)
        assertEquals(0.0, result.isolatedMargin, 0.000001)
        assertEquals(0.0, result.accumulatedFunding, 0.000001)
        assertEquals(10.0, result.realizedPnl, 0.000001)
    }




    @Test fun zeroPersistedIsolatedMarginIsNotReconstructedDuringLiquidationChecks() {
        assertEquals(true, PaperRiskRules.isLiquidationBreached(
            quantity = 1.0,
            entryPrice = 100.0,
            markPrice = 100.0,
            leverage = 10.0,
            maintenanceMarginRate = 0.005,
            isolatedMargin = 0.0
        ))
    }

    @Test fun zeroPersistedIsolatedMarginCanProduceLiquidationPriceEstimate() {
        val price = PaperRiskRules.estimateLiquidationPrice(
            quantity = 1.0,
            entryPrice = 100.0,
            isolatedMargin = 0.0,
            accumulatedFunding = 0.0
        )
        assertNotNull(price)
        org.junit.Assert.assertEquals(100.5025, price!!, 0.001)
    }

    @Test fun orderEstimateRejectsFiniteInputsThatOverflowNotionalOrQuantity() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.estimate(
                equity = Double.MAX_VALUE,
                entryPrice = 50_000.0,
                side = 1,
                config = PaperRiskConfig(positionFraction = 1.0, leverage = 200.0)
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.estimate(
                equity = 1.0,
                entryPrice = 1.0e-320,
                side = -1,
                config = PaperRiskConfig(positionFraction = 1.0, leverage = 1.0)
            )
        }
    }

    @Test fun liquidationCheckRejectsFiniteInputsThatOverflowMarkNotional() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.isLiquidationBreached(
                quantity = 1.0e308,
                entryPrice = 100.0,
                markPrice = 1.0e308,
                leverage = 10.0,
                maintenanceMarginRate = 0.005,
                isolatedMargin = 10.0
            )
        }
    }

    @Test fun liquidationFeeSumOverflowIsRejectedBeforeSettlement() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.settleIsolatedLiquidation(
                grossRealizedPnl = 0.0,
                closingFee = Double.MAX_VALUE,
                liquidationFee = Double.MAX_VALUE,
                isolatedWalletBalance = 100.0
            )
        }
    }

    @Test fun liveExecutionSpreadMustBeObservedRatherThanDefaultedToZero() {
        assertEquals(0.0, PaperRiskRules.requireObservedSpreadBps(0.0), 0.0)
        assertEquals(12.5, PaperRiskRules.requireObservedSpreadBps(12.5), 0.0)
        assertThrows(IllegalStateException::class.java) {
            PaperRiskRules.requireObservedSpreadBps(null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.requireObservedSpreadBps(Double.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.requireObservedSpreadBps(-0.1)
        }
    }

}

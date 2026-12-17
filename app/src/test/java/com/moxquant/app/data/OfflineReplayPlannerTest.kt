package com.moxquant.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class OfflineReplayPlannerTest {
    private fun candle(openTime: Long, interval: Long = 60_000L): Candle =
        Candle(
            openTime = openTime,
            open = 100.0,
            high = 110.0,
            low = 90.0,
            close = 105.0,
            volume = 0.0,
            closeTime = openTime + interval - 1L
        )

    @Test
    fun offlineReplayContinuationDecisionRetriesUntilHistoryIsComplete() {
        assertTrue(OfflineReplayPlanner.requiresOfflineReplayContinuation(null, true))
        assertTrue(OfflineReplayPlanner.requiresOfflineReplayContinuation("missing history", false))
        assertFalse(OfflineReplayPlanner.requiresOfflineReplayContinuation(null, false))

        assertTrue(OfflineReplayPlanner.shouldScheduleReplayOnlyContinuation(false, true))
        assertFalse(OfflineReplayPlanner.shouldScheduleReplayOnlyContinuation(true, true))
        assertFalse(OfflineReplayPlanner.shouldScheduleReplayOnlyContinuation(false, false))
    }

    @Test
    fun modelNewsNormalizationCollapsesExactOverlapAndRejectsConflicts() {
        val item = NewsHeadline(
            "news-1", "feed", "Bitcoin market update", "https://example.com/article",
            100L, "BTC", 0.5, "Brief description"
        )
        assertEquals(
            listOf(item),
            OfflineReplayPlanner.normalizeNewsObservations(listOf(item, item))
        )
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.normalizeNewsObservations(
                listOf(item, item.copy(sentimentScore = -0.5))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.normalizeNewsObservations(
                listOf(item.copy(url = "http://example.com/article"))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.normalizeNewsObservations(
                listOf(item.copy(sentimentScore = Double.NaN))
            )
        }
    }

    @Test
    fun historicalPaginationMustAdvanceOrFailClosed() {
        assertEquals(101L, OfflineReplayPlanner.nextHistoryPageCursor(100L, 101L))
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.nextHistoryPageCursor(100L, 100L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.nextHistoryPageCursor(100L, 99L)
        }
    }

    @Test
    fun fundingHistoryPagesMustBeOrderedAndStayInsideRequestedCursorWindow() {
        val valid = listOf(
            FundingObservation(100L, 0.001, 50_000.0),
            FundingObservation(200L, -0.001, 50_100.0)
        )
        assertEquals(valid, OfflineReplayPlanner.validateFundingHistoryPage(valid, 100L, 201L))
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateFundingHistoryPage(valid, 101L, 201L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateFundingHistoryPage(valid, 100L, 200L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateFundingHistoryPage(valid.reversed(), 100L, 201L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateFundingHistoryPage(
                listOf(valid.first(), valid.first()), 100L, 201L
            )
        }
    }

    @Test
    fun openInterestHistoryPagesMustBeOrderedAndStayInsideRequestedCursorWindow() {
        val valid = listOf(
            OpenInterestObservation(100L, 10.0, 500_000.0),
            OpenInterestObservation(200L, 11.0, 550_000.0)
        )
        assertEquals(valid, OfflineReplayPlanner.validateOpenInterestHistoryPage(valid, 100L, 201L))
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateOpenInterestHistoryPage(valid, 101L, 201L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateOpenInterestHistoryPage(valid, 100L, 200L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateOpenInterestHistoryPage(valid.reversed(), 100L, 201L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateOpenInterestHistoryPage(
                listOf(valid.first(), valid.first()), 100L, 201L
            )
        }
    }

    @Test
    fun boundedReplayReportsRemainingClosedCandlesUntilLatestIsReached() {
        assertTrue(OfflineReplayPlanner.hasRemainingClosedFrames(119_999L, 180_000L))
        assertTrue(OfflineReplayPlanner.hasRemainingClosedFrames(179_999L, 180_000L))
        assertFalse(OfflineReplayPlanner.hasRemainingClosedFrames(239_999L, 180_000L))
    }

    @Test
    fun markPriceCandlesRequireAlignedCompleteIntervalsAndValidOhlc() {
        val valid = candle(60_000L)
        assertTrue(OfflineReplayPlanner.isValidMarkPriceCandle(valid, 60_000L))
        assertFalse(OfflineReplayPlanner.isValidMarkPriceCandle(valid.copy(openTime = 60_001L), 60_000L))
        assertFalse(OfflineReplayPlanner.isValidMarkPriceCandle(valid.copy(closeTime = 119_998L), 60_000L))
        assertFalse(OfflineReplayPlanner.isValidMarkPriceCandle(valid.copy(low = 111.0), 60_000L))
    }

    @Test
    fun identicalDuplicateCandlesCollapseToOneOrderedObservation() {
        val first = candle(60_000L)
        val later = candle(120_000L)
        assertEquals(
            listOf(first, later),
            OfflineReplayPlanner.validateUniqueCandles(listOf(later, first, first))
        )
    }

    @Test
    fun conflictingDuplicateCandlesAreRejectedBeforeDeduplication() {
        val original = candle(60_000L)
        val conflicting = original.copy(close = 106.0, high = 111.0)
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateUniqueCandles(listOf(original, conflicting))
        }
    }

    @Test
    fun fundingEventsInsideAnOpenPositionCandleRequireFinerResolution() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateFundingEventBoundaries(
                60_000L, 119_999L, setOf("BTCUSDT"),
                mapOf("BTCUSDT" to listOf(FundingObservation(90_000L, 0.001, 50_000.0)))
            )
        }
    }

    @Test
    fun fundingEventsAtCandleBoundariesHaveDeterministicRiskOrdering() {
        OfflineReplayPlanner.validateFundingEventBoundaries(
            60_000L, 119_999L, setOf("BTCUSDT"),
            mapOf("BTCUSDT" to listOf(
                FundingObservation(60_000L, 0.001, 50_000.0),
                FundingObservation(119_999L, -0.001, 50_100.0)
            ))
        )
    }

    @Test
    fun fundingEventsAcrossSymbolsAreOrderedByExchangeTimeWithStableTieBreak() {
        val ordered = OfflineReplayPlanner.orderedFundingEvents(mapOf(
            "ETHUSDT" to listOf(FundingObservation(180_000L, 0.001, 100.0)),
            "BTCUSDT" to listOf(
                FundingObservation(120_000L, 0.001, 50_000.0),
                FundingObservation(180_000L, -0.001, 50_100.0)
            )
        ))
        assertEquals(
            listOf("BTCUSDT", "BTCUSDT", "ETHUSDT"),
            ordered.map { it.first }
        )
        assertEquals(listOf(120_000L, 180_000L, 180_000L),
            ordered.map { it.second.fundingTime })
    }

    @Test
    fun fundingEventsAreAttachedToTheFrameCoveringTheirExchangeTimestamp() {
        val window = OfflineReplayPlanner.planSynchronized(
            checkpointTime = 59_999L,
            endTime = 240_000L,
            intervalMillis = 60_000L,
            tradeCandlesBySymbol = mapOf("BTCUSDT" to listOf(candle(60_000L), candle(120_000L), candle(180_000L))),
            markCandlesBySymbol = mapOf("BTCUSDT" to listOf(candle(60_000L), candle(120_000L), candle(180_000L)))
        )
        val events = listOf(
            FundingObservation(60_000L, 0.001, 101.0),
            FundingObservation(150_000L, -0.0005, 102.0),
            FundingObservation(240_000L, 0.0001, 0.0)
        )
        val result = OfflineReplayPlanner.attachFundingEvents(
            window, 59_999L, mapOf("BTCUSDT" to events)
        )
        assertEquals(listOf(60_000L), result.frames[0].fundingEventsBySymbol["BTCUSDT"]!!.map { it.fundingTime })
        assertEquals(listOf(150_000L), result.frames[1].fundingEventsBySymbol["BTCUSDT"]!!.map { it.fundingTime })
        assertEquals(emptyList<FundingObservation>(), result.frames[2].fundingEventsBySymbol["BTCUSDT"])
    }

    @Test
    fun modelFundingNormalizationCollapsesExactOverlapAndRejectsConflicts() {
        val event = FundingObservation(100L, 0.001, 50_000.0)
        assertEquals(
            listOf(event),
            OfflineReplayPlanner.normalizeFundingObservations(listOf(event, event))
        )
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.normalizeFundingObservations(
                listOf(event, event.copy(fundingRate = 0.002))
            )
        }
        val missingHistoricalMark = event.copy(markPrice = 0.0)
        assertEquals(
            listOf(missingHistoricalMark),
            OfflineReplayPlanner.normalizeFundingObservations(listOf(missingHistoricalMark))
        )
    }

    @Test
    fun fundingHistoryRejectsDuplicateTimestampsInsteadOfSilentlyKeepingOne() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateUniqueFundingEvents(listOf(
                FundingObservation(90_000L, 0.001, 100.0),
                FundingObservation(90_000L, -0.001, 101.0)
            ))
        }
    }

    @Test
    fun fundingHistoryRejectsInvalidMarkPriceAndRate() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateUniqueFundingEvents(listOf(
                FundingObservation(90_000L, Double.NaN, 100.0)
            ))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateUniqueFundingEvents(listOf(
                FundingObservation(90_000L, 0.001, Double.POSITIVE_INFINITY)
            ))
        }
    }

    @Test
    fun fundingCoverageRequiresPriorEventAndRejectsMissingSettlementIntervals() {
        val checkpoint = 100_000_000L
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateFundingHistoryCoverage(
                checkpoint, checkpoint + 2L * OfflineReplayPlanner.MAX_FUNDING_EVENT_GAP_MILLIS,
                emptyList()
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateFundingHistoryCoverage(
                checkpoint, checkpoint + 10L,
                listOf(FundingObservation(checkpoint - 13L * 60L * 60L * 1000L, 0.001, 100.0))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateFundingHistoryCoverage(
                checkpoint, checkpoint + 20L * 60L * 60L * 1000L,
                listOf(
                    FundingObservation(checkpoint - 1L, 0.001, 100.0),
                    FundingObservation(checkpoint + 13L * 60L * 60L * 1000L, 0.001, 100.0)
                )
            )
        }
    }

    @Test
    fun fundingCoverageRejectsOneMissingEightHourSettlementBeforeNextEvent() {
        val checkpoint = 100_000_000L
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateFundingHistoryCoverage(
                checkpoint,
                checkpoint + 8L * 60L * 60L * 1000L + 1L,
                listOf(FundingObservation(checkpoint - 1L, 0.001, 100.0))
            )
        }
    }

    @Test
    fun fundingCoverageAcceptsAnEightHourBoundaryWithoutMissingAnEvent() {
        val checkpoint = 100_000_000L
        OfflineReplayPlanner.validateFundingHistoryCoverage(
            checkpoint,
            checkpoint + 8L * 60L * 60L * 1000L - 1L,
            listOf(FundingObservation(checkpoint - 1L, 0.001, 100.0))
        )
    }

    @Test
    fun fundingCoverageAcceptsContinuousHistoryAcrossCheckpointAndWindow() {
        val checkpoint = 100_000_000L
        OfflineReplayPlanner.validateFundingHistoryCoverage(
            checkpoint, checkpoint + 10L * 60L * 60L * 1000L,
            listOf(
                FundingObservation(checkpoint - 4L * 60L * 60L * 1000L, 0.001, 100.0),
                FundingObservation(checkpoint + 4L * 60L * 60L * 1000L, 0.001, 101.0)
            )
        )
    }

    @Test
    fun fundingEventAtCheckpointIsCoverageAnchorAndIsNotReplayedAgain() {
        val window = OfflineReplayPlanner.planSynchronized(
            checkpointTime = 59_999L,
            endTime = 120_000L,
            intervalMillis = 60_000L,
            tradeCandlesBySymbol = mapOf("BTCUSDT" to listOf(candle(60_000L))),
            markCandlesBySymbol = mapOf("BTCUSDT" to listOf(candle(60_000L)))
        )
        val event = FundingObservation(59_999L, 0.001, 100.0)
        val result = OfflineReplayPlanner.attachFundingEvents(
            window, 59_999L, mapOf("BTCUSDT" to listOf(event))
        )
        assertEquals(emptyList<FundingObservation>(), result.frames.single().fundingEventsBySymbol["BTCUSDT"])
    }

    @Test
    fun fundingTimelineRejectsDuplicatesInvalidRowsAndSymbolGaps() {
        val window = OfflineReplayPlanner.planSynchronized(
            59_999L, 120_000L, 60_000L,
            mapOf("BTCUSDT" to listOf(candle(60_000L))),
            mapOf("BTCUSDT" to listOf(candle(60_000L)))
        )
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.attachFundingEvents(
                window, 59_999L,
                mapOf("BTCUSDT" to listOf(
                    FundingObservation(90_000L, 0.001, 100.0),
                    FundingObservation(90_000L, 0.001, 100.0)
                ))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.attachFundingEvents(
                window, 59_999L,
                mapOf("ETHUSDT" to emptyList())
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.attachFundingEvents(
                window, 59_999L,
                mapOf("BTCUSDT" to listOf(FundingObservation(90_000L, Double.NaN, 100.0)))
            )
        }
    }

    @Test
    fun synchronizedBatchRejectsFundingOutsideItsFrameAndDuplicateFundingTimes() {
        val trade = candle(60_000L)
        val mark = trade.copy(open = 101.0, high = 111.0, low = 91.0, close = 106.0)
        val outside = SynchronizedReplayFrame(
            60_000L, 119_999L,
            mapOf("BTCUSDT" to trade), mapOf("BTCUSDT" to mark),
            mapOf("BTCUSDT" to listOf(FundingObservation(120_000L, 0.001, 100.0)))
        )
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateSynchronizedBatch(
                59_999L, 120_000L, 60_000L, listOf("BTCUSDT"), listOf(outside)
            )
        }
        val duplicate = outside.copy(fundingEventsBySymbol = mapOf(
            "BTCUSDT" to listOf(
                FundingObservation(90_000L, 0.001, 100.0),
                FundingObservation(90_000L, 0.001, 100.0)
            )
        ))
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateSynchronizedBatch(
                59_999L, 120_000L, 60_000L, listOf("BTCUSDT"), listOf(duplicate)
            )
        }
    }

    @Test
    fun intrabarExitUsesLowForLongAndHighForShort() {
        val bar = candle(60_000L)
        assertEquals(
            ReplayIntrabarExit(ReplayExitReason.LIQUIDATION, 95.0),
            OfflineReplayPlanner.intrabarExit(bar, 2.0, 95.0, 92.0)
        )
        assertEquals(
            ReplayIntrabarExit(ReplayExitReason.STOP_LOSS, 105.0),
            OfflineReplayPlanner.intrabarExit(bar, 2.0, 80.0, 105.0)
        )
        assertEquals(
            ReplayIntrabarExit(ReplayExitReason.LIQUIDATION, 105.0),
            OfflineReplayPlanner.intrabarExit(bar, -2.0, 105.0, 108.0)
        )
        assertEquals(
            ReplayIntrabarExit(ReplayExitReason.STOP_LOSS, 108.0),
            OfflineReplayPlanner.intrabarExit(bar, -2.0, 120.0, 108.0)
        )
        assertEquals(null, OfflineReplayPlanner.intrabarExit(bar, -2.0, 120.0, 115.0))
    }

    @Test
    fun configuredStopLossPriceUsesTheCorrectSideForLongAndShort() {
        val long = PaperPosition("BTCUSDT", 1.0, 100.0, 10.0, 10.0, 0.0)
        val short = PaperPosition("ETHUSDT", -1.0, 100.0, 10.0, 10.0, 0.0)

        assertEquals(95.0, OfflineReplayPlanner.stopLossPrice(long, 5.0)!!, 0.000001)
        assertEquals(105.0, OfflineReplayPlanner.stopLossPrice(short, 5.0)!!, 0.000001)
        assertEquals(null, OfflineReplayPlanner.stopLossPrice(long, null))
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.stopLossPrice(long, 100.0)
        }
    }

    @Test
    fun liquidationTriggerUsesLongLowAndShortHigh() {
        val long = PaperPosition("BTCUSDT", 1.0, 100.0, 10.0, 10.0, 0.0)
        val short = PaperPosition("ETHUSDT", -1.0, 100.0, 10.0, 10.0, 0.0)
        val longBar = Candle(60_000L, 100.0, 105.0, 90.0, 100.0, 1.0, 119_999L)
        val shortBar = Candle(60_000L, 100.0, 110.0, 95.0, 100.0, 1.0, 119_999L)

        val longTrigger = OfflineReplayPlanner.liquidationTriggerPrice(long, longBar)
        val shortTrigger = OfflineReplayPlanner.liquidationTriggerPrice(short, shortBar)

        org.junit.Assert.assertNotNull(longTrigger)
        org.junit.Assert.assertNotNull(shortTrigger)
        org.junit.Assert.assertTrue(longTrigger!! > longBar.low)
        org.junit.Assert.assertTrue(shortTrigger!! < shortBar.high)
        org.junit.Assert.assertNull(
            OfflineReplayPlanner.liquidationTriggerPrice(
                long, longBar.copy(low = 95.0, high = 105.0)
            )
        )
    }

    @Test
    fun combinedPositionRiskUsesMarkPriceForLongAndShortStopLoss() {
        val long = PaperPosition("BTCUSDT", 1.0, 100.0, 10.0, 10.0, 0.0)
        val short = PaperPosition("ETHUSDT", -1.0, 100.0, 10.0, 10.0, 0.0)
        val longStopBar = Candle(60_000L, 100.0, 102.0, 94.0, 99.0, 0.0, 119_999L)
        val shortStopBar = Candle(60_000L, 100.0, 106.0, 98.0, 101.0, 0.0, 119_999L)

        assertEquals(
            ReplayIntrabarExit(ReplayExitReason.STOP_LOSS, 95.0),
            OfflineReplayPlanner.evaluatePositionRisk(long, longStopBar, 5.0)
        )
        assertEquals(
            ReplayIntrabarExit(ReplayExitReason.STOP_LOSS, 105.0),
            OfflineReplayPlanner.evaluatePositionRisk(short, shortStopBar, 5.0)
        )
        assertEquals(null, OfflineReplayPlanner.evaluatePositionRisk(long, longStopBar, null))
    }

    @Test
    fun combinedPositionRiskKeepsLiquidationPriorityWhenBothLevelsAreCrossed() {
        val long = PaperPosition("BTCUSDT", 1.0, 100.0, 10.0, 10.0, 0.0)
        val short = PaperPosition("ETHUSDT", -1.0, 100.0, 10.0, 10.0, 0.0)
        val longBar = Candle(60_000L, 100.0, 112.0, 80.0, 101.0, 0.0, 119_999L)
        val shortBar = Candle(60_000L, 100.0, 120.0, 88.0, 101.0, 0.0, 119_999L)

        val longExit = OfflineReplayPlanner.evaluatePositionRisk(long, longBar, 5.0)
        val shortExit = OfflineReplayPlanner.evaluatePositionRisk(short, shortBar, 5.0)

        org.junit.Assert.assertNotNull(longExit)
        org.junit.Assert.assertNotNull(shortExit)
        assertEquals(ReplayExitReason.LIQUIDATION, longExit!!.reason)
        assertEquals(ReplayExitReason.LIQUIDATION, shortExit!!.reason)
    }

    @Test
    fun accumulatedFundingDebitMovesLongLiquidationThresholdAgainstThePosition() {
        val noFunding = PaperPosition("BTCUSDT", 1.0, 100.0, 10.0, 10.0, 0.0)
        // A debit is persisted as negative accumulated funding. It reduces the
        // isolated wallet and moves the long liquidation threshold upward.
        val fundingDebit = noFunding.copy(accumulatedFunding = -1.0)
        val bar = Candle(60_000L, 100.0, 102.0, 91.0, 99.0, 0.0, 119_999L)

        assertEquals(null, OfflineReplayPlanner.evaluatePositionRisk(noFunding, bar, null))
        assertEquals(
            ReplayExitReason.LIQUIDATION,
            OfflineReplayPlanner.evaluatePositionRisk(fundingDebit, bar, null)?.reason
        )
    }

    @Test
    fun combinedPositionRiskRejectsMalformedMarkBarsAndFundingState() {
        val position = PaperPosition("BTCUSDT", 1.0, 100.0, 10.0, 10.0, 0.0)
        val bar = candle(60_000L)
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.evaluatePositionRisk(position, bar.copy(high = 80.0), 5.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.evaluatePositionRisk(position.copy(accumulatedFunding = Double.NaN), bar, 5.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.evaluatePositionRisk(position, bar, 99.1)
        }
    }

    @Test
    fun intrabarExitRejectsInvalidRiskInputs() {
        val bar = candle(60_000L)
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.intrabarExit(bar, 0.0, 95.0, null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.intrabarExit(bar, 1.0, Double.NaN, null)
        }
    }

    @Test
    fun planReturnsChronologicalFullyClosedBarsAfterCheckpoint() {
        val bars = listOf(candle(60_000L), candle(120_000L), candle(180_000L))
        val result = OfflineReplayPlanner.plan(
            checkpointTime = 59_999L,
            endTime = 240_000L,
            intervalMillis = 60_000L,
            markCandles = bars
        )
        assertEquals(listOf(60_000L, 120_000L, 180_000L), result.candles.map { it.openTime })
        assertEquals(239_999L, result.throughCloseTime)
    }

    @Test
    fun planRejectsMissingHistoricalBarInsteadOfSkippingIt() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.plan(
                checkpointTime = 59_999L,
                endTime = 240_000L,
                intervalMillis = 60_000L,
                markCandles = listOf(candle(60_000L), candle(180_000L))
            )
        }
    }

    @Test
    fun planIgnoresIncompleteTrailingBar() {
        val partial = Candle(120_000L, 100.0, 110.0, 90.0, 105.0, 0.0, 179_999L)
        val result = OfflineReplayPlanner.plan(
            checkpointTime = 59_999L,
            endTime = 179_000L,
            intervalMillis = 60_000L,
            markCandles = listOf(candle(60_000L), partial)
        )
        assertEquals(listOf(60_000L), result.candles.map { it.openTime })
    }

    @Test
    fun sideAwareIntrabarExitPrefersLiquidationOverStopForBothDirections() {
        val bar = Candle(60_000L, 100.0, 112.0, 88.0, 101.0, 0.0, 119_999L)
        assertEquals(
            ReplayIntrabarExit(ReplayExitReason.LIQUIDATION, 90.0),
            OfflineReplayPlanner.intrabarExit(bar, 1.0, 90.0, 95.0)
        )
        assertEquals(
            ReplayIntrabarExit(ReplayExitReason.LIQUIDATION, 110.0),
            OfflineReplayPlanner.intrabarExit(bar, -1.0, 110.0, 105.0)
        )
    }

    @Test
    fun liquidationWinsWhenStopAndLiquidationAreBothInsideSameBar() {
        val bar = Candle(60_000L, 100.0, 112.0, 88.0, 101.0, 0.0, 119_999L)
        assertEquals("LIQUIDATION", OfflineReplayPlanner.conservativeExit(bar, 90.0, 95.0))
        assertEquals("STOP_LOSS", OfflineReplayPlanner.conservativeExit(bar, 80.0, 95.0))
        assertEquals(null, OfflineReplayPlanner.conservativeExit(bar, 80.0, 120.0))
    }
    @Test
    fun replayBatchRequiresContiguousClosedBarsAndReturnsLastCloseTime() {
        val candles = listOf(
            Candle(60_000L, 10.0, 12.0, 9.0, 11.0, 0.0, 119_999L),
            Candle(120_000L, 11.0, 13.0, 10.0, 12.0, 0.0, 179_999L)
        )
        assertEquals(179_999L, OfflineReplayPlanner.validateBatch(
            1L, 200_000L, 60_000L, candles
        ))
    }

    @Test
    fun replayBatchRejectsGapsAndOutOfOrderBars() {
        val first = Candle(60_000L, 10.0, 12.0, 9.0, 11.0, 0.0, 119_999L)
        val third = Candle(180_000L, 11.0, 13.0, 10.0, 12.0, 0.0, 239_999L)
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateBatch(1L, 250_000L, 60_000L, listOf(first, third))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateBatch(1L, 250_000L, 60_000L, listOf(third, first))
        }
    }

    @Test
    fun replayBatchRejectsIncompleteFutureBarsAndOversizedTransactions() {
        val candle = Candle(60_000L, 10.0, 12.0, 9.0, 11.0, 0.0, 119_999L)
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateBatch(1L, 119_999L, 60_000L, listOf(candle))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateBatch(1L, 200_000L, 60_000L, listOf(candle), maxCandles = 0)
        }
    }

    @Test
    fun historicalAiContextRequiresEveryExpectedCandleExactlyOnce() {
        val rows = listOf(candle(60_000L), candle(120_000L), candle(180_000L))
        assertEquals(
            listOf(60_000L, 120_000L, 180_000L),
            OfflineReplayPlanner.validateContextHistory(rows, 60_000L, 180_000L, 60_000L)
                .map { it.openTime }
        )
    }

    @Test
    fun historicalAiContextRejectsMissingOrDuplicateCandles() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateContextHistory(
                listOf(candle(60_000L), candle(180_000L)),
                60_000L, 180_000L, 60_000L
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateContextHistory(
                listOf(candle(60_000L), candle(120_000L), candle(120_000L), candle(180_000L)),
                60_000L, 180_000L, 60_000L
            )
        }
    }

    @Test
    fun historicalAiContextRejectsInvalidAndMisalignedCandles() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateContextHistory(
                listOf(candle(60_000L), candle(120_000L).copy(closeTime = 179_998L)),
                60_000L, 120_000L, 60_000L
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateContextHistory(
                listOf(candle(60_000L), candle(120_000L)),
                60_000L, 180_000L, 60_000L
            )
        }
    }

    @Test
    fun replayContextIncludesCandleThatClosesBeforeNextReplayBoundary() {
        val interval = 3_600_000L
        val checkpoint = 10L * interval + 37L * 60_000L
        val firstReplayOpen = 11L * interval
        val contextEndExclusive = OfflineReplayPlanner.replayContextEndExclusive(
            checkpoint, interval
        )

        assertEquals(firstReplayOpen, contextEndExclusive)
        assertEquals(firstReplayOpen - interval, contextEndExclusive - interval)
        assertEquals(
            firstReplayOpen - 1L,
            (contextEndExclusive - interval) + interval - 1L
        )
    }

    @Test
    fun replayContextBoundaryDoesNotIncludeTheFirstReplayCandle() {
        val interval = 3_600_000L
        val checkpoint = 10L * interval + 37L * 60_000L
        val endExclusive = OfflineReplayPlanner.replayContextEndExclusive(
            checkpoint, interval
        )
        assertEquals(11L * interval, endExclusive)
        assertEquals(10L * interval, endExclusive - interval)
    }

    @Test
    fun historicalForecastUsesImmediatelyPrecedingClosedCandle() {
        assertEquals(
            3_600_000L,
            OfflineReplayPlanner.forecastSourceOpenTime(7_200_000L, 3_600_000L)
        )
    }

    @Test
    fun historicalForecastRejectsFrameWithoutAValidPriorCandle() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.forecastSourceOpenTime(3_600_000L, 3_600_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.forecastSourceOpenTime(7_200_000L, 0L)
        }
    }

    @Test
    fun legacyCheckpointUsesLatestPersistedLedgerEventInsteadOfCurrentLaunchTime() {
        assertEquals(900_000L, OfflineReplayPlanner.legacyCheckpointTime(900_000L, 100_000L))
    }

    @Test
    fun legacyCheckpointFallsBackToAccountCreationWhenSnapshotsAreAbsent() {
        assertEquals(100_000L, OfflineReplayPlanner.legacyCheckpointTime(null, 100_000L))
    }

    @Test
    fun legacyCheckpointRejectsMissingOrInvalidTimestamps() {
        assertThrows(IllegalStateException::class.java) {
            OfflineReplayPlanner.legacyCheckpointTime(null, null)
        }
        assertThrows(IllegalStateException::class.java) {
            OfflineReplayPlanner.legacyCheckpointTime(0L, -1L)
        }
    }


    @Test
    fun synchronizedReplayCanBeEmptyWhenNoClosedHistoricalBarsAreAvailable() {
        val result = OfflineReplayPlanner.planSynchronized(
            checkpointTime = 59_999L,
            endTime = 119_999L,
            intervalMillis = 60_000L,
            tradeCandlesBySymbol = mapOf("BTCUSDT" to emptyList()),
            markCandlesBySymbol = mapOf("BTCUSDT" to emptyList())
        )

        assertEquals(emptyList<SynchronizedReplayFrame>(), result.frames)
    }

    @Test
    fun synchronizedReplayAlignsTradeAndMarkBarsAcrossSymbols() {
        val btcTrade = candle(60_000L)
        val ethTrade = candle(60_000L).copy(open = 200.0, high = 220.0, low = 180.0, close = 205.0)
        val btcMark = candle(60_000L).copy(open = 101.0, high = 111.0, low = 91.0, close = 106.0)
        val ethMark = candle(60_000L).copy(open = 201.0, high = 221.0, low = 181.0, close = 206.0)

        val result = OfflineReplayPlanner.planSynchronized(
            checkpointTime = 59_999L,
            endTime = 120_000L,
            intervalMillis = 60_000L,
            tradeCandlesBySymbol = mapOf("BTCUSDT" to listOf(btcTrade), "ETHUSDT" to listOf(ethTrade)),
            markCandlesBySymbol = mapOf("BTCUSDT" to listOf(btcMark), "ETHUSDT" to listOf(ethMark))
        )

        assertEquals(listOf("BTCUSDT", "ETHUSDT"), result.symbols)
        assertEquals(1, result.frames.size)
        assertEquals(60_000L, result.frames.single().openTime)
        assertEquals(119_999L, result.frames.single().closeTime)
        assertEquals(btcTrade, result.frames.single().tradeCandles["BTCUSDT"])
        assertEquals(ethMark, result.frames.single().markCandles["ETHUSDT"])
    }

    @Test
    fun synchronizedReplayBlocksWhenAnySymbolTradeHistoryHasGap() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.planSynchronized(
                checkpointTime = 59_999L,
                endTime = 120_000L,
                intervalMillis = 60_000L,
                tradeCandlesBySymbol = mapOf(
                    "BTCUSDT" to listOf(candle(60_000L)),
                    "ETHUSDT" to emptyList()
                ),
                markCandlesBySymbol = mapOf(
                    "BTCUSDT" to listOf(candle(60_000L)),
                    "ETHUSDT" to listOf(candle(60_000L))
                )
            )
        }
    }

    @Test
    fun synchronizedReplayRejectsMismatchedSymbolSetsAndDuplicateBars() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.planSynchronized(
                59_999L, 120_000L, 60_000L,
                mapOf("BTCUSDT" to listOf(candle(60_000L))),
                mapOf("ETHUSDT" to listOf(candle(60_000L)))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.planSynchronized(
                59_999L, 120_000L, 60_000L,
                mapOf("BTCUSDT" to listOf(candle(60_000L), candle(60_000L))),
                mapOf("BTCUSDT" to listOf(candle(60_000L)))
            )
        }
    }


    @Test
    fun planRejectsDuplicateMarkPriceBars() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.plan(
                checkpointTime = 59_999L,
                endTime = 120_000L,
                intervalMillis = 60_000L,
                markCandles = listOf(candle(60_000L), candle(60_000L))
            )
        }
    }

    @Test
    fun synchronizedBatchValidatesEverySymbolAndReturnsSharedWatermark() {
        val firstTrade = candle(60_000L)
        val secondTrade = candle(120_000L)
        val firstMark = firstTrade.copy(open = 101.0, high = 111.0, low = 91.0, close = 106.0)
        val secondMark = secondTrade.copy(open = 102.0, high = 112.0, low = 92.0, close = 107.0)
        val frames = listOf(
            SynchronizedReplayFrame(60_000L, 119_999L, mapOf("BTCUSDT" to firstTrade), mapOf("BTCUSDT" to firstMark)),
            SynchronizedReplayFrame(120_000L, 179_999L, mapOf("BTCUSDT" to secondTrade), mapOf("BTCUSDT" to secondMark))
        )
        assertEquals(179_999L, OfflineReplayPlanner.validateSynchronizedBatch(
            59_999L, 200_000L, 60_000L, listOf("BTCUSDT"), frames
        ))
    }

    @Test
    fun synchronizedBatchRejectsMissingSymbolCandleAndMisalignedFrame() {
        val trade = candle(60_000L)
        val mark = trade.copy(open = 101.0, high = 111.0, low = 91.0, close = 106.0)
        val missing = SynchronizedReplayFrame(
            60_000L, 119_999L, mapOf("BTCUSDT" to trade), mapOf("BTCUSDT" to mark)
        )
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateSynchronizedBatch(
                59_999L, 120_000L, 60_000L, listOf("BTCUSDT", "ETHUSDT"), listOf(missing)
            )
        }
        val misaligned = missing.copy(openTime = 61_000L)
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateSynchronizedBatch(
                59_999L, 120_000L, 60_000L, listOf("BTCUSDT"), listOf(misaligned)
            )
        }
    }

    @Test
    fun synchronizedBatchRejectsEmptyOrOversizedBatch() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateSynchronizedBatch(
                59_999L, 120_000L, 60_000L, listOf("BTCUSDT"), emptyList()
            )
        }
    }

    @Test
    fun openInterestValidationCollapsesExactDuplicatesAndRejectsConflictsOrInvalidValues() {
        val row = OpenInterestObservation(60_000L, 10.0, 1_000.0)
        assertEquals(
            listOf(row),
            OfflineReplayPlanner.validateUniqueOpenInterestObservations(listOf(row, row))
        )
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateUniqueOpenInterestObservations(
                listOf(row, row.copy(openInterestValue = 1_001.0))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateUniqueOpenInterestObservations(
                listOf(row.copy(openInterest = Double.NaN))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.validateUniqueOpenInterestObservations(
                listOf(row.copy(timestamp = 0L))
            )
        }
    }

    @Test
    fun planIgnoresCurrentIncompleteBarWhenEndTimeIsInsideIt() {
        val result = OfflineReplayPlanner.plan(
            checkpointTime = 59_999L,
            endTime = 179_000L,
            intervalMillis = 60_000L,
            markCandles = listOf(candle(60_000L), candle(120_000L))
        )
        assertEquals(listOf(60_000L), result.candles.map { it.openTime })
        assertEquals(119_999L, result.throughCloseTime)
    }

    @Test
    fun planReturnsLastBarWhenEndTimeIsExactlyItsCloseBoundary() {
        val result = OfflineReplayPlanner.plan(
            checkpointTime = 59_999L,
            endTime = 120_000L,
            intervalMillis = 60_000L,
            markCandles = listOf(candle(60_000L))
        )
        assertEquals(listOf(60_000L), result.candles.map { it.openTime })
    }

    @Test
    fun openInterestPaginationAdvancesByOneWholeObservationPeriod() {
        assertEquals(
            900_000L,
            OfflineReplayPlanner.nextOpenInterestHistoryCursor(
                currentCursor = 600_000L,
                lastTimestamp = 600_000L,
                periodMillis = 300_000L
            )
        )
        assertThrows(IllegalArgumentException::class.java) {
            OfflineReplayPlanner.nextOpenInterestHistoryCursor(
                currentCursor = 900_000L,
                lastTimestamp = 600_000L,
                periodMillis = 300_000L
            )
        }
    }

    @Test
    fun shortOpenInterestPageDoesNotMeanHistoryIsComplete() {
        // Binance omits intervals with no trades, so a sparse page can contain
        // fewer than 500 observations while later observations still exist.
        assertEquals(
            false,
            OfflineReplayPlanner.isOpenInterestHistoryComplete(
                pageSize = 120, nextCursor = 10_000L, endTime = 20_000L
            )
        )
        assertEquals(
            true,
            OfflineReplayPlanner.isOpenInterestHistoryComplete(
                pageSize = 0, nextCursor = 10_000L, endTime = 20_000L
            )
        )
        assertEquals(
            true,
            OfflineReplayPlanner.isOpenInterestHistoryComplete(
                pageSize = 120, nextCursor = 20_000L, endTime = 20_000L
            )
        )
    }
}

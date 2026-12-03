package com.moxquant.app.data

import org.junit.Assert.assertEquals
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
        assertThrows(IllegalStateException::class.java) {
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

}

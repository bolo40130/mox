package com.moxquant.app.data

data class OfflineReplayWindow(
    val fromOpenTime: Long,
    val throughCloseTime: Long,
    val candles: List<Candle>
)

/**
 * Builds a deterministic, gap-free replay window from fully closed mark-price bars.
 * The checkpoint is a wall-clock watermark; the first bar begins at the next
 * interval boundary after it. Incomplete trailing bars are deliberately ignored.
 */
object OfflineReplayPlanner {
    fun plan(
        checkpointTime: Long,
        endTime: Long,
        intervalMillis: Long,
        markCandles: List<Candle>
    ): OfflineReplayWindow {
        require(checkpointTime > 0L)
        require(endTime > checkpointTime)
        require(intervalMillis > 0L)
        val firstOpen = (checkpointTime / intervalMillis + 1L) * intervalMillis
        val lastOpen = ((endTime - 1L) / intervalMillis) * intervalMillis
        if (firstOpen > lastOpen) {
            return OfflineReplayWindow(firstOpen, firstOpen - 1L, emptyList())
        }

        val byOpen = markCandles
            .filter { it.openTime in firstOpen..lastOpen && it.closeTime < endTime }
            .associateBy { it.openTime }
        val expectedCount = ((lastOpen - firstOpen) / intervalMillis + 1L)
        require(expectedCount <= 250_000L) { "Replay window is too large; split it into smaller batches." }

        val ordered = ArrayList<Candle>(expectedCount.toInt())
        var openTime = firstOpen
        while (openTime <= lastOpen) {
            val candle = byOpen[openTime]
                ?: throw IllegalStateException("Historical mark-price gap at $openTime; replay is blocked.")
            require(
                candle.closeTime == openTime + intervalMillis - 1L &&
                    candle.open.isFinite() && candle.high.isFinite() &&
                    candle.low.isFinite() && candle.close.isFinite() &&
                    candle.open > 0.0 && candle.high > 0.0 &&
                    candle.low > 0.0 && candle.close > 0.0 &&
                    candle.high >= maxOf(candle.open, candle.close, candle.low) &&
                    candle.low <= minOf(candle.open, candle.close, candle.high)
            ) { "Invalid historical mark-price candle at $openTime; replay is blocked." }
            ordered.add(candle)
            openTime += intervalMillis
        }
        return OfflineReplayWindow(
            fromOpenTime = firstOpen,
            throughCloseTime = ordered.last().closeTime,
            candles = ordered
        )
    }

    /**
     * Validates a single bounded batch before any ledger writes begin.
     * Returns the final fully-closed candle timestamp used as the new watermark.
     */
    fun validateBatch(
        checkpointTime: Long,
        endTime: Long,
        intervalMillis: Long,
        candles: List<Candle>,
        maxCandles: Int = 1_000
    ): Long {
        require(checkpointTime > 0L && endTime > checkpointTime && intervalMillis > 0L)
        require(maxCandles in 1..10_000)
        require(candles.isNotEmpty()) { "An empty replay batch cannot advance the checkpoint." }
        require(candles.size <= maxCandles) { "Replay batch exceeds the safe transaction size." }
        var expectedOpen = Math.multiplyExact(checkpointTime / intervalMillis + 1L, intervalMillis)
        candles.forEach { candle ->
            require(
                candle.openTime == expectedOpen &&
                    candle.closeTime == expectedOpen + intervalMillis - 1L &&
                    candle.closeTime < endTime &&
                    candle.open.isFinite() && candle.high.isFinite() &&
                    candle.low.isFinite() && candle.close.isFinite() &&
                    candle.open > 0.0 && candle.high > 0.0 &&
                    candle.low > 0.0 && candle.close > 0.0 &&
                    candle.high >= maxOf(candle.open, candle.close, candle.low) &&
                    candle.low <= minOf(candle.open, candle.close, candle.high)
            ) { "Replay batch is incomplete, out of order, or contains an invalid candle at ${candle.openTime}." }
            expectedOpen = Math.addExact(expectedOpen, intervalMillis)
        }
        return candles.last().closeTime
    }

    /**
     * OHLC alone cannot reveal whether a bar touched its high or low first.
     * If both liquidation and stop thresholds were crossed in one bar, choose
     * liquidation first so the replay never assumes the more favorable outcome.
     */
    fun conservativeExit(
        candle: Candle,
        liquidationPrice: Double?,
        stopPrice: Double?
    ): String? {
        fun crossed(level: Double?): Boolean =
            level != null && level.isFinite() && level > 0.0 &&
                candle.low <= level && candle.high >= level

        return when {
            crossed(liquidationPrice) -> "LIQUIDATION"
            crossed(stopPrice) -> "STOP_LOSS"
            else -> null
        }
    }

    /**
     * Chooses a safe starting watermark when upgrading an account created before
     * replay checkpoints existed. Prefer the latest persisted equity snapshot;
     * account creation time is only a fallback for an account with no snapshots.
     */
    fun legacyCheckpointTime(latestLedgerEventTime: Long?, accountCreatedAt: Long?): Long {
        return latestLedgerEventTime?.takeIf { it > 0L }
            ?: accountCreatedAt?.takeIf { it > 0L }
            ?: throw IllegalStateException("No persisted account timestamp is available for replay initialization.")
    }
}

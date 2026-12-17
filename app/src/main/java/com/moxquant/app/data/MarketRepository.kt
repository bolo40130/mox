package com.moxquant.app.data

import kotlinx.coroutines.CancellationException

data class DerivativesSyncResult(
    val fundingCount: Int?,
    val openInterestCount: Int?,
    val fundingError: String?,
    val openInterestError: String?
) {
    val hasAnyFailure: Boolean get() = fundingError != null || openInterestError != null
}

class MarketRepository(
    private val api: MarketApi,
    private val local: LocalMarketStore
) {
    suspend fun loadCached(symbol: String, interval: String): Pair<MarketTicker?, List<Candle>> =
        local.loadTicker(symbol) to local.loadCandles(symbol, interval)

    suspend fun syncHistory(symbol: String, interval: String, days: Int): List<Candle> {
        val history = validateCandles(api.fetchHistoricalCandles(symbol, interval, days), interval)
        require(history.isNotEmpty()) { "The exchange returned no valid closed candles" }
        local.saveCandles(symbol, interval, history)
        return history
    }

    /**
     * Downloads and persists historical mark-price OHLC for offline risk replay.
     * This data is intentionally stored separately from trade-price candles.
     */
    /**
     * Backfills the bounded pre-replay trade-candle context needed for deterministic
     * historical inference. The final context candle may close after a non-aligned
     * checkpoint, but must be fully closed before the first replay frame begins.
     */
    suspend fun syncReplayContextHistory(
        symbol: String,
        interval: String,
        checkpointTime: Long,
        lookbackBars: Int = 800
    ): List<Candle> {
        require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
        require(checkpointTime > 0L && lookbackBars in 60..5_000)
        val intervalMillis = when (interval) {
            "1h" -> 3_600_000L
            else -> throw IllegalArgumentException("Unsupported replay context interval: $interval")
        }
        val startIndex = (checkpointTime / intervalMillis - lookbackBars - 1L).coerceAtLeast(0L)
        val startTime = Math.multiplyExact(startIndex, intervalMillis)
        val endExclusive = OfflineReplayPlanner.replayContextEndExclusive(
            checkpointTime, intervalMillis
        )
        val expectedLastOpen = Math.subtractExact(endExclusive, intervalMillis)
        val downloaded = api.fetchHistoricalCandlesBetween(
            symbol, interval, startTime, endExclusive
        )
        val rows = OfflineReplayPlanner.validateContextHistory(
            downloaded, startTime, expectedLastOpen, intervalMillis
        )
        // Cache only a complete, contiguous, duplicate-free context window.
        local.saveCandles(symbol, interval, rows)
        return rows
    }

    suspend fun syncMarkPriceHistory(
        symbol: String,
        interval: String,
        startTimeMillis: Long,
        endTimeMillis: Long = System.currentTimeMillis()
    ): List<Candle> {
        val history = api.fetchHistoricalMarkCandles(
            symbol, interval, startTimeMillis, endTimeMillis
        )
        require(history.isNotEmpty()) { "The exchange returned no mark-price history for the requested interval." }
        local.saveMarkPriceCandles(symbol, interval, history)
        return history
    }

    suspend fun loadCachedMarkPriceHistory(
        symbol: String,
        interval: String,
        startTimeMillis: Long,
        endTimeMillis: Long
    ): List<Candle> = local.loadMarkPriceCandles(
        symbol, interval, startTimeMillis, endTimeMillis
    )

    /**
     * Downloads both price domains for the exact replay interval. The pair is
     * persisted only after synchronized gap/duplicate validation succeeds.
     */
    suspend fun syncReplayHistory(
        symbol: String,
        interval: String,
        checkpointTime: Long,
        endTimeMillis: Long
    ): Pair<List<Candle>, List<Candle>> {
        require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
        val intervalMillis = when (interval) {
            "1m" -> 60_000L
            "5m" -> 300_000L
            "15m" -> 900_000L
            "1h" -> 3_600_000L
            "4h" -> 14_400_000L
            "1d" -> 86_400_000L
            else -> throw IllegalArgumentException("Unsupported replay interval: $interval")
        }
        require(checkpointTime > 0L && endTimeMillis > checkpointTime)
        val trade = api.fetchHistoricalCandlesBetween(
            symbol, interval, checkpointTime, endTimeMillis
        ).filter { isValidCandle(it, interval) }
        val mark = api.fetchHistoricalMarkCandles(
            symbol, interval, checkpointTime, endTimeMillis
        )
        OfflineReplayPlanner.planSynchronized(
            checkpointTime, endTimeMillis, intervalMillis,
            mapOf(symbol to trade), mapOf(symbol to mark)
        )
        // Both domains have passed synchronized validation. Persist them
        // atomically so a crash cannot leave a mixed-generation cache pair.
        local.saveReplayPricePair(symbol, interval, trade, mark)
        return trade to mark
    }
    /**
     * Funding and open-interest feeds are independent sources. Persist each
     * successful feed even when the other endpoint is unavailable, and report
     * partial success explicitly instead of discarding the whole sync result.
     */
    suspend fun syncDerivatives(symbol: String, days: Int = 365): DerivativesSyncResult {
        var fundingCount: Int? = null
        var fundingError: String? = null
        try {
            val funding = api.fetchFundingHistory(symbol, days)
            local.saveFunding(symbol, funding)
            fundingCount = funding.size
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            fundingError = failure.message ?: failure.javaClass.simpleName
        }

        var openInterestCount: Int? = null
        var openInterestError: String? = null
        try {
            val openInterest = api.fetchOpenInterestHistory(symbol, "5m", minOf(days, 30))
            require(openInterest.isNotEmpty()) {
                "Binance returned no 5-minute open-interest observations for $symbol in the recent window."
            }
            local.saveOpenInterest(symbol, "5m", openInterest)
            openInterestCount = openInterest.size
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            openInterestError = failure.message ?: failure.javaClass.simpleName
        }
        return DerivativesSyncResult(
            fundingCount, openInterestCount, fundingError, openInterestError
        )
    }

    /** Downloads funding events; persistence is deferred until synchronized coverage validates. */
    suspend fun syncReplayFundingHistory(
        symbol: String,
        checkpointTime: Long,
        endTimeMillis: Long
    ): List<FundingObservation> {
        // Include one maximum settlement interval before the replay watermark.
        // The planner uses it to prove that the fetched funding timeline is continuous.
        val historyStart = (checkpointTime - OfflineReplayPlanner.MAX_FUNDING_EVENT_GAP_MILLIS)
            .coerceAtLeast(1L)
        return api.fetchFundingHistoryBetween(symbol, historyStart, endTimeMillis)
    }

    /** Cached historical funding events used by the replay settlement layer. */
    suspend fun loadFundingHistory(symbol: String): List<FundingObservation> =
        local.loadFunding(symbol)
    /** Backfills once, then refreshes only funding events newer than the local cache. */
    suspend fun syncRecentFunding(symbol: String, initialLookbackDays: Int = 365): Int {
        require(initialLookbackDays in 1..365)
        val latestStored = local.latestFundingTime(symbol)
        val startTime = latestStored ?: (
            System.currentTimeMillis() - initialLookbackDays.toLong() * 86_400_000L
        )
        val funding = api.fetchFundingHistorySince(symbol, startTime)
        local.saveFunding(symbol, funding)
        return funding.size
    }

    suspend fun refresh(symbol: String, interval: String): Pair<MarketTicker, List<Candle>> {
        val ticker = api.fetchTicker(symbol)
        val candles = validateCandles(api.fetchCandles(symbol, interval), interval)
        require(candles.isNotEmpty()) { "The exchange returned no valid closed candles" }
        local.saveTicker(ticker)
        local.saveCandles(symbol, interval, candles)
        return ticker to candles
    }

    private fun validateCandles(rows: List<Candle>, interval: String): List<Candle> =
        OfflineReplayPlanner.validateUniqueCandles(
            rows.filter { isValidCandle(it, interval) }
        )

    companion object {
        fun isValidCandle(candle: Candle, interval: String): Boolean {
            val intervalMillis = when (interval) {
                "1m" -> 60_000L
                "5m" -> 300_000L
                "15m" -> 900_000L
                "1h" -> 3_600_000L
                "4h" -> 14_400_000L
                "1d" -> 86_400_000L
                else -> return false
            }
            return candle.openTime >= 0L && candle.closeTime >= candle.openTime &&
                candle.openTime % intervalMillis == 0L &&
                candle.closeTime - candle.openTime == intervalMillis - 1L &&
                candle.open.isFinite() && candle.high.isFinite() && candle.low.isFinite() &&
                candle.close.isFinite() && candle.volume.isFinite() &&
                candle.open > 0.0 && candle.high > 0.0 && candle.low > 0.0 &&
                candle.close > 0.0 && candle.volume >= 0.0 &&
                candle.high >= maxOf(candle.open, candle.close, candle.low) &&
                candle.low <= minOf(candle.open, candle.close, candle.high)
        }
    }
}

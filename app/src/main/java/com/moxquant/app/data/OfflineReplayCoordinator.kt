package com.moxquant.app.data

/**
 * Runs bounded, deterministic offline settlement when the app returns online.
 * Network retrieval happens before each database batch; only fully validated
 * historical frames are allowed to mutate the paper ledger.
 */
data class OfflineReplayResult(
    val framesProcessed: Int,
    val throughTime: Long,
    val liquidatedSymbols: List<String>,
    val skippedReason: String? = null
)

class OfflineReplayCoordinator(
    private val repository: MarketRepository,
    private val store: PaperTradingStore
) {
    suspend fun catchUp(
        nowMillis: Long = System.currentTimeMillis(),
        interval: String = "1h"
    ): OfflineReplayResult {
        require(nowMillis > 0L)
        val intervalMillis = when (interval) {
            "1h" -> 3_600_000L
            else -> throw IllegalArgumentException("Offline paper replay currently requires the 1h interval.")
        }
        val account = store.account()
            ?: return OfflineReplayResult(0, 0L, emptyList(), "No virtual account exists.")
        store.initializeReplayCheckpointIfMissing()
        val checkpoint = store.replayCheckpoint()
            ?: throw IllegalStateException("Offline replay checkpoint is unavailable.")
        if (checkpoint.status != "READY") {
            return OfflineReplayResult(
                0, checkpoint.lastProcessedMarketTime, emptyList(),
                "Offline replay is blocked; resolve the earlier data or ledger error first."
            )
        }
        if (nowMillis <= checkpoint.lastProcessedMarketTime) {
            return OfflineReplayResult(0, checkpoint.lastProcessedMarketTime, emptyList())
        }

        // AI decisions must be replayed at their historical candle times too.
        // Until the historical inference path is connected, do not advance the
        // watermark and silently omit trades from an enabled autonomous strategy.
        if (account.autoEnabled) {
            return OfflineReplayResult(
                0, checkpoint.lastProcessedMarketTime, emptyList(),
                "Autonomous AI history replay is not connected yet; checkpoint was left unchanged."
            )
        }

        val openSymbols = store.positions().map { it.symbol }.distinct().sorted()
        if (openSymbols.isEmpty()) {
            check(store.advanceReplayCheckpoint(checkpoint.lastProcessedMarketTime, nowMillis)) {
                "Offline replay checkpoint changed while idle catch-up was being committed."
            }
            return OfflineReplayResult(0, nowMillis, emptyList())
        }

        val tradeBySymbol = linkedMapOf<String, List<Candle>>()
        val markBySymbol = linkedMapOf<String, List<Candle>>()
        val fundingBySymbol = linkedMapOf<String, List<FundingObservation>>()
        for (symbol in openSymbols) {
            val (trade, mark) = repository.syncReplayHistory(
                symbol, interval, checkpoint.lastProcessedMarketTime, nowMillis
            )
            tradeBySymbol[symbol] = trade
            markBySymbol[symbol] = mark
            fundingBySymbol[symbol] = repository.syncReplayFundingHistory(
                symbol, checkpoint.lastProcessedMarketTime, nowMillis
            )
        }

        val window = OfflineReplayPlanner.planSynchronized(
            checkpoint.lastProcessedMarketTime,
            nowMillis,
            intervalMillis,
            tradeBySymbol,
            markBySymbol
        )
        if (window.frames.isEmpty()) {
            return OfflineReplayResult(0, checkpoint.lastProcessedMarketTime, emptyList())
        }
        val withFunding = OfflineReplayPlanner.attachFundingEvents(
            window, checkpoint.lastProcessedMarketTime, fundingBySymbol
        )

        var expectedCheckpoint = checkpoint.lastProcessedMarketTime
        val liquidated = linkedSetOf<String>()
        var processed = 0
        withFunding.frames.chunked(MAX_FRAMES_PER_BATCH).forEach { batch ->
            val through = store.applySynchronizedReplayBatch(
                expectedCheckpointTime = expectedCheckpoint,
                endTime = nowMillis,
                intervalMillis = intervalMillis,
                symbols = openSymbols,
                frames = batch
            ) { frame ->
                liquidated += store.settleReplayFrame(frame)
            }
            expectedCheckpoint = through
            processed += batch.size
        }
        return OfflineReplayResult(processed, expectedCheckpoint, liquidated.toList())
    }

    private companion object {
        const val MAX_FRAMES_PER_BATCH = 500
    }
}

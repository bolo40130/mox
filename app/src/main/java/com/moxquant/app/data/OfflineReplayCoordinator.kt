package com.moxquant.app.data

import com.moxquant.app.model.MobileQuantModel
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Runs bounded, deterministic offline settlement when the app returns online.
 * Network retrieval happens before each database batch; only fully validated
 * historical frames are allowed to mutate the paper ledger.
 */
private class AutomaticReplayDisabledDuringReplayException(message: String) : Exception(message)

data class OfflineReplayResult(
    val framesProcessed: Int,
    val throughTime: Long,
    val forcedExitSymbols: List<String>,
    val skippedReason: String? = null,
    /** More fully closed candles remain after this invocation's bounded replay window. */
    val hasMoreClosedFrames: Boolean = false
)

class OfflineReplayCoordinator(
    private val repository: MarketRepository,
    private val store: PaperTradingStore,
    private val localStore: LocalMarketStore
) {
    suspend fun catchUp(
        nowMillis: Long = System.currentTimeMillis(),
        interval: String = "1h",
        modelFile: File? = null,
        horizon: Int = 4,
        expectedAccountGeneration: Long? = null,
        maintenanceTiers: List<MaintenanceMarginTier> = emptyList(),
        riskConfig: PaperRiskConfig? = null
    ): OfflineReplayResult {
        require(nowMillis > 0L)
        require(horizon in 1..288)
        val intervalMillis = when (interval) {
            "1h" -> 3_600_000L
            else -> throw IllegalArgumentException("Offline paper replay currently requires the 1h interval.")
        }
        val accountGeneration = expectedAccountGeneration ?: store.accountGeneration()
            ?: return OfflineReplayResult(0, 0L, emptyList(), "No virtual account exists.")
        val account = store.account()
            ?: return OfflineReplayResult(0, 0L, emptyList(), "No virtual account exists.")
        val effectiveRiskConfig = riskConfig ?: store.settings().toPaperRiskConfig(
            maintenanceMarginTiers = maintenanceTiers
        )
        effectiveRiskConfig.validate()
        require(effectiveRiskConfig.maintenanceMarginTiers == maintenanceTiers ||
            maintenanceTiers.isEmpty()) {
            "Offline replay maintenance tiers conflict with the shared risk configuration."
        }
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

        val openSymbols = store.positions().map { it.symbol }.distinct().toSet()
        val autoSymbol = if (account.autoEnabled) account.autoSymbol else null
        if (account.autoEnabled) {
            if (autoSymbol == null || autoSymbol !in setOf("BTCUSDT", "ETHUSDT")) {
                return OfflineReplayResult(
                    0, checkpoint.lastProcessedMarketTime, emptyList(),
                    "Automatic replay requires a configured BTCUSDT or ETHUSDT symbol."
                )
            }
            if (modelFile == null || !modelFile.isFile) {
                return OfflineReplayResult(
                    0, checkpoint.lastProcessedMarketTime, emptyList(),
                    "The on-device AI model for the automatic-trading symbol is unavailable; checkpoint was left unchanged."
                )
            }
            val modelAsset = if (autoSymbol == "BTCUSDT") "BTC" else "ETH"
            if (!MobileQuantModel.isTradingApproved(modelFile, modelAsset, interval, horizon)) {
                return OfflineReplayResult(
                    0, checkpoint.lastProcessedMarketTime, emptyList(),
                    "The on-device AI model has not passed validation and independent holdout approval; checkpoint was left unchanged."
                )
            }
        }

        val symbols = linkedSetOf<String>().apply {
            addAll(openSymbols)
            autoSymbol?.let {
                add(it)
                add(if (it == "BTCUSDT") "ETHUSDT" else "BTCUSDT")
            }
        }.sorted()
        if (symbols.isEmpty()) {
            check(store.advanceReplayCheckpoint(
                checkpoint.lastProcessedMarketTime, nowMillis, accountGeneration
            )) {
                "Offline replay checkpoint or account changed while idle catch-up was being committed."
            }
            return OfflineReplayResult(0, nowMillis, emptyList())
        }

        val firstExpectedOpen = Math.multiplyExact(
            checkpoint.lastProcessedMarketTime / intervalMillis + 1L, intervalMillis
        )
        val lastClosedBarIndex = nowMillis / intervalMillis - 1L
        if (lastClosedBarIndex < 0L) {
            return OfflineReplayResult(0, checkpoint.lastProcessedMarketTime, emptyList())
        }
        val lastClosedOpen = Math.multiplyExact(lastClosedBarIndex, intervalMillis)
        if (firstExpectedOpen > lastClosedOpen) {
            return OfflineReplayResult(0, checkpoint.lastProcessedMarketTime, emptyList())
        }
        // Bound memory and total CPU per invocation. Longer outages resume from
        // the committed watermark on the next app refresh or worker run.
        val replayEndTime = minOf(
            nowMillis,
            Math.addExact(
                firstExpectedOpen,
                Math.multiplyExact(MAX_FRAMES_PER_RUN.toLong(), intervalMillis)
            )
        )

        // Rebuild enough pre-window context for the exact same local model used by
        // the foreground worker. This is downloaded before ledger transactions.
        if (autoSymbol != null) {
            val pairedSymbol = if (autoSymbol == "BTCUSDT") "ETHUSDT" else "BTCUSDT"
            repository.syncReplayContextHistory(
                autoSymbol, interval, checkpoint.lastProcessedMarketTime, 800
            )
            repository.syncReplayContextHistory(
                pairedSymbol, interval, checkpoint.lastProcessedMarketTime, 800
            )
            repository.syncRecentFunding(autoSymbol, 365)
        }

        val tradeBySymbol = linkedMapOf<String, List<Candle>>()
        val markBySymbol = linkedMapOf<String, List<Candle>>()
        val fundingBySymbol = linkedMapOf<String, List<FundingObservation>>()
        for (symbol in symbols) {
            val (trade, mark) = repository.syncReplayHistory(
                symbol, interval, checkpoint.lastProcessedMarketTime, replayEndTime
            )
            tradeBySymbol[symbol] = trade
            markBySymbol[symbol] = mark
            fundingBySymbol[symbol] = repository.syncReplayFundingHistory(
                symbol, checkpoint.lastProcessedMarketTime, replayEndTime
            )
        }

        val window = OfflineReplayPlanner.planSynchronized(
            checkpoint.lastProcessedMarketTime,
            replayEndTime,
            intervalMillis,
            tradeBySymbol,
            markBySymbol
        )
        if (window.frames.isEmpty()) {
            // The caller must not continue with a fresh live mark settlement when
            // an expected historical interval has no synchronized closed candles.
            // Doing so could write newer risk events ahead of the missing replay window.
            return OfflineReplayResult(
                0,
                checkpoint.lastProcessedMarketTime,
                emptyList(),
                "Historical replay data contains no synchronized closed candles for the required interval; risk settlement is paused."
            )
        }
        val withFunding = OfflineReplayPlanner.attachFundingEvents(
            window, checkpoint.lastProcessedMarketTime, fundingBySymbol
        )
        // Do not poison the reusable local cache with a partial/invalid funding
        // response. Persist every replay symbol only after coverage validation.
        localStore.saveReplayFundingBatch(fundingBySymbol)

        val primaryHistory = if (autoSymbol != null) {
            localStore.loadAllCandles(autoSymbol, interval)
        } else emptyList()
        val pairedSymbol = autoSymbol?.let { if (it == "BTCUSDT") "ETHUSDT" else "BTCUSDT" }
        val pairedHistory = if (pairedSymbol != null) {
            localStore.loadAllCandles(pairedSymbol, interval)
        } else emptyList()
        val fundingContext = if (autoSymbol != null) repository.loadFundingHistory(autoSymbol) else emptyList()
        val openInterestContext = if (autoSymbol != null) {
            localStore.loadOpenInterest(autoSymbol, "5m")
        } else emptyList()
        val newsContext = if (autoSymbol != null) localStore.loadNews() else emptyList()
        if (autoSymbol != null) {
            require(primaryHistory.size >= 60 && pairedHistory.size >= 700) {
                "Insufficient pre-window BTC/ETH candle history for historical AI inference; checkpoint was left unchanged."
            }
        }


        var expectedCheckpoint = checkpoint.lastProcessedMarketTime
        val forcedExits = linkedSetOf<String>()
        var processed = 0
        withFunding.frames.chunked(MAX_FRAMES_PER_BATCH).forEach { batch ->
            // Forecasts are pure historical calculations, so prepare this bounded
            // batch before opening its SQLite write transaction. Each prefix is cut
            // off at that candle's open time to prevent future-data leakage.
            val forecastsByOpenTime = if (autoSymbol == null) {
                emptyMap()
            } else withContext(Dispatchers.Default) {
                batch.associate { frame ->
                    // Build this signal only from the last fully closed bar BEFORE
                    // the current replay frame. Current-frame OHLC is future information.
                    val sourceOpenTime = OfflineReplayPlanner.forecastSourceOpenTime(
                        frame.openTime, intervalMillis
                    )
                    val signalCutoffTime = frame.openTime - 1L
                    val primaryPrefix = primaryHistory
                        .asSequence()
                        .filter { it.openTime < frame.openTime && it.closeTime <= signalCutoffTime }
                        .distinctBy { it.openTime }
                        .sortedBy { it.openTime }
                        .toList()
                        .takeLast(MAX_MODEL_CONTEXT_CANDLES)
                    val pairedPrefix = pairedHistory
                        .filter { it.openTime < frame.openTime && it.closeTime <= signalCutoffTime }
                        .sortedBy { it.openTime }
                        .takeLast(MAX_MODEL_CONTEXT_CANDLES)
                    check(primaryPrefix.lastOrNull()?.let {
                        it.openTime == sourceOpenTime && it.closeTime == signalCutoffTime
                    } == true) {
                        "Historical primary signal candle is missing; refusing look-ahead or stale inference."
                    }
                    check(pairedPrefix.lastOrNull()?.let {
                        it.openTime == sourceOpenTime && it.closeTime == signalCutoffTime
                    } == true) {
                        "Historical paired signal candle is missing; refusing misaligned cross-asset inference."
                    }
                    val fundingPrefix = fundingContext.filter { it.fundingTime <= signalCutoffTime }
                    val openInterestPrefix = openInterestContext.filter { it.timestamp <= signalCutoffTime }
                    val newsPrefix = newsContext.filter { it.publishedAt <= signalCutoffTime }
                    val asset = if (autoSymbol == "BTCUSDT") "BTC" else "ETH"
                    val forecast = MobileQuantModel.predict(
                        primaryPrefix, horizon, modelFile!!, asset,
                        fundingPrefix, openInterestPrefix, newsPrefix, pairedPrefix
                    ) ?: throw IllegalStateException(
                        "Historical AI inference failed at ${frame.openTime}; no ledger batch was started."
                    )
                    check(forecast.sourceOpenTime == sourceOpenTime) {
                        "Historical AI model did not use the immediately preceding fully closed candle."
                    }
                    frame.openTime to forecast
                }
            }

            val batchForcedExits = linkedSetOf<String>()
            val through = try {
                store.applySynchronizedReplayBatch(
                expectedCheckpointTime = expectedCheckpoint,
                endTime = replayEndTime,
                intervalMillis = intervalMillis,
                symbols = symbols,
                frames = batch,
                expectedAccountGeneration = accountGeneration
            ) { frame ->
                // Historical candles do not contain historical bid/ask quotes. Use
                // the same explicit 4 bps round-trip proxy documented by backtesting;
                // never represent the missing historical order book as zero spread.
                val replaySpreads = symbols.associateWith { HISTORICAL_REPLAY_ASSUMED_SPREAD_BPS }
                val frameForcedExits = store.settleReplayFrame(
                    frame,
                    spreadBpsBySymbol = replaySpreads,
                    recordSnapshot = autoSymbol == null,
                    maintenanceMarginRate = effectiveRiskConfig.maintenanceMarginRate,
                    liquidationFeeRate = effectiveRiskConfig.liquidationFeeRate,
                    maintenanceTiers = effectiveRiskConfig.maintenanceMarginTiers
                )
                batchForcedExits += frameForcedExits

                if (autoSymbol != null && autoSymbol !in frameForcedExits) {
                    val forecast = forecastsByOpenTime[frame.openTime]
                        ?: throw IllegalStateException("Historical AI forecast is missing for ${frame.openTime}.")
                    val markPrices = frame.markCandles.mapValues { it.value.close }
                    val execution = store.executeForecast(
                        symbol = autoSymbol,
                        signal = forecast.signal,
                        probabilityUp = forecast.probabilityUp,
                        price = frame.tradeCandles.getValue(autoSymbol).close,
                        sourceOpenTime = forecast.sourceOpenTime,
                        confidenceThreshold = MobileQuantModel.DEFAULT_AI_CONFIDENCE_THRESHOLD,
                        spreadBps = HISTORICAL_REPLAY_ASSUMED_SPREAD_BPS,
                        markPrices = markPrices,
                        requireAutoEnabled = true,
                        marketTimeMillis = frame.closeTime,
                        positionEventOrder = 40,
                        expectedReturn = MobileQuantModel.rebaseExpectedReturnForEntry(
                            forecast.sourcePrice,
                            forecast.expectedReturn,
                            frame.tradeCandles.getValue(autoSymbol).close
                        )
                    )
                    if (execution.message.startsWith("Automatic trading was disabled")) {
                        throw AutomaticReplayDisabledDuringReplayException(
                            "Automatic trading was disabled during historical replay; the uncommitted batch was rolled back."
                        )
                    }
                }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (disabled: AutomaticReplayDisabledDuringReplayException) {
                // A user-requested stop is not corrupted historical data. Keep the
                // committed checkpoint and leave the replay READY for risk-only catch-up.
                return OfflineReplayResult(
                    processed, expectedCheckpoint, forcedExits.toList(), disabled.message
                )
            } catch (failure: Exception) {
                // The entire ledger batch has rolled back. Persist a generation- and
                // watermark-guarded BLOCKED state so repeated workers cannot silently
                // retry ambiguous/corrupt historical settlement forever.
                store.markReplayBlocked(expectedCheckpoint, accountGeneration)
                throw failure
            }
            forcedExits += batchForcedExits
            expectedCheckpoint = through
            processed += batch.size
        }
        val hasMoreClosedFrames = OfflineReplayPlanner.hasRemainingClosedFrames(
            expectedCheckpoint, lastClosedOpen
        )
        return OfflineReplayResult(
            processed, expectedCheckpoint, forcedExits.toList(),
            hasMoreClosedFrames = hasMoreClosedFrames
        )
    }

    private companion object {
        const val HISTORICAL_REPLAY_ASSUMED_SPREAD_BPS = 4.0
        const val MAX_FRAMES_PER_BATCH = 500
        const val MAX_FRAMES_PER_RUN = 5_000
        const val MAX_MODEL_CONTEXT_CANDLES = 1_000
    }
}

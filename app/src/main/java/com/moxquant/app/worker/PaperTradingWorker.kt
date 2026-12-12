package com.moxquant.app.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.moxquant.app.data.LocalMarketStore
import com.moxquant.app.data.MarketApi
import com.moxquant.app.data.MarketRepository
import com.moxquant.app.data.OfflineReplayCoordinator
import com.moxquant.app.data.PaperTradingStore
import com.moxquant.app.data.PAPER_MARK_PRICE_MAX_AGE_MILLIS
import com.moxquant.app.data.OfflineReplayPlanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Runs historical one-hour AI decisions through the same deterministic replay
 * path used when the user reopens the app. A separate fresh-mark settlement
 * remains active between candle closes for current isolated risk protection.
 */
class PaperTradingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        var paper: PaperTradingStore? = null
        var workerGeneration: Long? = null
        try {
            val store = PaperTradingStore(applicationContext)
            paper = store
            val accountGeneration = store.accountGeneration()
                ?: return@withContext Result.success()
            val account = store.account() ?: return@withContext Result.success()
            workerGeneration = accountGeneration
            val replayOnly = inputData.getBoolean("replay_only", false)
            val automationWasEnabled = account.autoEnabled
            if (automationWasEnabled && !replayOnly) {
                store.recordAutomationStarted(expectedAccountGeneration = accountGeneration)
            }
            val symbol = if (automationWasEnabled) {
                account.autoSymbol?.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("Automatic trading is enabled without a configured symbol.")
            } else null
            val local = LocalMarketStore(applicationContext)
            val modelFile = symbol?.let {
                File(applicationContext.filesDir, "models/" + it + "_1h_4.json")
            }
            val marketApi = MarketApi()
            val repository = MarketRepository(marketApi, local)
            val replay = OfflineReplayCoordinator(repository, store, local).catchUp(
                modelFile = modelFile,
                horizon = 4,
                expectedAccountGeneration = accountGeneration
            )
            // A disabled account still needs historical settlement for manual
            // positions, but must never enter live AI trading or live mark settlement.
            val latestAccount = store.account()
                ?: return@withContext Result.success()
            // Foreground-triggered continuation work is replay-only even if the
            // user enables automation while it is queued. The periodic worker owns
            // live mark settlement, avoiding two independent jobs doing both.
            if (replayOnly) {
                return@withContext if (OfflineReplayPlanner.requiresOfflineReplayContinuation(
                    replay.skippedReason, replay.hasMoreClosedFrames
                )) Result.retry() else Result.success()
            }
            if (!latestAccount.autoEnabled) {
                return@withContext if (OfflineReplayPlanner.requiresOfflineReplayContinuation(
                    replay.skippedReason, replay.hasMoreClosedFrames
                )) Result.retry() else Result.success()
            }
            // If automation was enabled while this one-time manual-position
            // continuation was running, let the newly scheduled periodic worker
            // take over rather than retrying this stale no-model request forever.
            if (symbol == null && latestAccount.autoEnabled) return@withContext Result.success()
            if (latestAccount.autoSymbol != symbol) {
                store.recordAutomationFailure("Automatic-trading symbol changed while the worker was running.", expectedAccountGeneration = accountGeneration)
                return@withContext Result.retry()
            }

            // Do not settle a newer mark price on top of an unresolved historical
            // interval: that would move the ledger past its checkpoint and make a
            // later replay non-chronological or duplicate a risk exit.
            if (OfflineReplayPlanner.requiresOfflineReplayContinuation(
                replay.skippedReason, replay.hasMoreClosedFrames
            )) {
                val reason = replay.skippedReason
                    ?: "Historical replay is continuing in bounded batches; live settlement is paused until every closed candle is processed."
                store.recordAutomationFailure(reason, expectedAccountGeneration = accountGeneration)
                return@withContext Result.retry()
            }
            // Refresh current marks directly in this worker instead of assuming the
            // separate market-sync job has run recently. A failed refresh may still use
            // a cache that remains inside the explicit freshness window.
            val symbolsToRefresh = (listOf("BTCUSDT", "ETHUSDT") + store.positions().map { it.symbol }).distinct()
            symbolsToRefresh.forEach { marketSymbol ->
                try {
                    local.saveTicker(marketApi.fetchTicker(marketSymbol))
                } catch (cancelled: CancellationException) {
                    // WorkManager cancellation must stop the refresh loop immediately;
                    // never continue settlement from cache after cancellation was requested.
                    throw cancelled
                } catch (_: Exception) {
                    // A transient ticker failure may use a still-fresh cached quote below.
                }
            }
            val now = System.currentTimeMillis()
            val monitoredTickers = LinkedHashMap<String, com.moxquant.app.data.MarketTicker>()
            val monitoredSymbols = (listOf("BTCUSDT", "ETHUSDT") + listOfNotNull(symbol)).distinct()
            for (marketSymbol in monitoredSymbols) {
                val ticker = local.loadTicker(marketSymbol)
                if (ticker != null && ticker.markPrice.isFinite() && ticker.markPrice > 0.0 &&
                    now - ticker.updatedAt in 0L..PAPER_MARK_PRICE_MAX_AGE_MILLIS
                ) {
                    monitoredTickers[marketSymbol] = ticker
                }
            }
            val markPrices = monitoredTickers.mapValues { entry -> entry.value.markPrice }
            val openPositionSymbols = store.positions().map { it.symbol }
            if (openPositionSymbols.any { positionSymbol -> positionSymbol !in markPrices }) {
                store.recordAutomationFailure("A fresh mark price is unavailable for one or more open positions.", expectedAccountGeneration = accountGeneration)
                return@withContext Result.retry()
            }
            if (markPrices.isNotEmpty()) {
                val fundingRowsBySymbol = LinkedHashMap<String, List<com.moxquant.app.data.FundingObservation>>()
                for (marketSymbol in monitoredTickers.keys) {
                    fundingRowsBySymbol[marketSymbol] = local.loadFunding(marketSymbol)
                }
                val spreads = LinkedHashMap<String, Double>()
                for ((marketSymbol, ticker) in monitoredTickers) {
                    val spread = ticker.spreadBps
                    if (spread != null && spread.isFinite() && spread >= 0.0) {
                        spreads[marketSymbol] = spread.coerceAtMost(19_999.0)
                    }
                }
                store.settleMarketCycle(
                    markPrices = markPrices,
                    fundingRowsBySymbol = fundingRowsBySymbol,
                    spreadBpsBySymbol = spreads,
                    marketTimeMillis = now,
                    expectedAccountGeneration = accountGeneration
                )
            }
            // The coordinator owns AI decisions for every fully closed 1h bar.
            // No second live forecast is run for a candle already represented by the replay watermark.
            if (latestAccount.autoEnabled) {
                store.recordAutomationSucceeded(expectedAccountGeneration = accountGeneration)
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            paper?.recordAutomationInterrupted(
                cancelled.message ?: "Background paper-trading task was cancelled.",
                expectedAccountGeneration = workerGeneration
            )
            throw cancelled
        } catch (failure: Exception) {
            paper?.let { currentStore ->
                if (!inputData.getBoolean("replay_only", false) &&
                    currentStore.account()?.autoEnabled == true
                ) {
                    currentStore.recordAutomationFailure(
                        failure.message ?: failure.javaClass.simpleName,
                        expectedAccountGeneration = workerGeneration
                    )
                }
            }
            // Periodic automation must recover after transient network/data errors;
            // the ledger remains protected by transactional replay and generation checks.
            Result.retry()
        }
    }
}

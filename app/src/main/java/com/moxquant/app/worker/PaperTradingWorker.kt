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
        try {
            val paper = PaperTradingStore(applicationContext)
            val accountGeneration = paper.accountGeneration()
                ?: return@withContext Result.success()
            val account = paper.account() ?: return@withContext Result.success()
            if (!account.autoEnabled) return@withContext Result.success()

            val symbol = account.autoSymbol?.takeIf { it.isNotBlank() }
                ?: return@withContext Result.success()
            val local = LocalMarketStore(applicationContext)
            val modelFile = File(
                applicationContext.filesDir,
                "models/" + symbol + "_1h_4.json"
            )
            val repository = MarketRepository(MarketApi(), local)
            val replay = OfflineReplayCoordinator(repository, paper, local).catchUp(
                modelFile = modelFile,
                horizon = 4,
                expectedAccountGeneration = accountGeneration
            )
            // The user may disable automation while historical replay is in flight.
            // Re-read the persisted switch before any live settlement or retry decision.
            val latestAccount = paper.account()
            if (latestAccount?.autoEnabled != true) return@withContext Result.success()
            if (latestAccount.autoSymbol != symbol) return@withContext Result.retry()

            // Do not settle a newer mark price on top of an unresolved historical
            // interval: that would move the ledger past its checkpoint and make a
            // later replay non-chronological or duplicate a risk exit.
            if (replay.skippedReason != null) return@withContext Result.retry()
            val now = System.currentTimeMillis()
            val monitoredTickers = listOf("BTCUSDT", "ETHUSDT", symbol).distinct().mapNotNull { marketSymbol ->
                local.loadTicker(marketSymbol)?.takeIf { ticker ->
                    ticker.markPrice.isFinite() && ticker.markPrice > 0.0 &&
                        now - ticker.updatedAt in 0L..PAPER_MARK_PRICE_MAX_AGE_MILLIS
                }?.let { marketSymbol to it }
            }.toMap()
            val markPrices = monitoredTickers.mapValues { it.value.markPrice }
            val openPositionSymbols = paper.positions().map { it.symbol }
            if (openPositionSymbols.any { it !in markPrices }) return@withContext Result.retry()
            if (markPrices.isNotEmpty()) {
                val fundingRowsBySymbol = monitoredTickers.keys.associateWith { local.loadFunding(it) }
                val spreads = monitoredTickers.mapNotNull { (marketSymbol, ticker) ->
                    ticker.spreadBps?.takeIf { it.isFinite() && it >= 0.0 }
                        ?.coerceAtMost(19_999.0)?.let { marketSymbol to it }
                }.toMap()
                paper.settleMarketCycle(
                    markPrices = markPrices,
                    fundingRowsBySymbol = fundingRowsBySymbol,
                    spreadBpsBySymbol = spreads,
                    marketTimeMillis = now,
                    expectedAccountGeneration = accountGeneration
                )
            }
            // The coordinator owns AI decisions for every fully closed 1h bar.
            // No second live forecast is run for a candle already represented by the replay watermark.
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Periodic automation must recover after transient network/data errors;
            // the ledger remains protected by transactional replay and generation checks.
            Result.retry()
        }
    }
}

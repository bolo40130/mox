package com.moxquant.app.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.moxquant.app.data.LocalMarketStore
import com.moxquant.app.data.PaperTradingStore
import com.moxquant.app.model.MobileQuantModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class PaperTradingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val paper = PaperTradingStore(applicationContext)
            val account = paper.account() ?: return@withContext Result.success()
            if (!account.autoEnabled) return@withContext Result.success()

            val symbol = account.autoSymbol?.takeIf { it.isNotBlank() } ?: return@withContext Result.success()
            val interval = "1h"
            val horizon = 4
            val otherSymbol = if (symbol == "BTCUSDT") "ETHUSDT" else "BTCUSDT"
            val store = LocalMarketStore(applicationContext)
            val ticker = store.loadTicker(symbol) ?: return@withContext Result.retry()
            val intervalMillis = 3_600_000L
            val tickerAge = System.currentTimeMillis() - ticker.updatedAt
            if (ticker.markPrice <= 0.0 || tickerAge !in 0L..(intervalMillis * 3)) {
                return@withContext Result.retry()
            }

            val history = store.loadAllCandles(symbol, interval)
            val otherHistory = store.loadAllCandles(otherSymbol, interval)
            val fundingRows = store.loadFunding(symbol)
            paper.applyFunding(symbol, fundingRows, ticker.markPrice)
            val liquidated = paper.liquidateBreachedPositions(
                markPrices = mapOf(symbol to ticker.markPrice),
                spreadBpsBySymbol = ticker.spreadBps
                    ?.takeIf { it.isFinite() && it >= 0.0 }
                    ?.coerceAtMost(19_999.0)
                    ?.let { mapOf(symbol to it) } ?: emptyMap()
            )
            paper.recordMarkToMarketSnapshot(mapOf(symbol to ticker.markPrice))
            // Never reopen a position in the same worker cycle immediately after forced liquidation.
            if (symbol in liquidated) return@withContext Result.success()
            val modelFile = File(
                applicationContext.filesDir,
                "models/" + symbol + "_" + interval + "_" + horizon + ".json"
            )
            if (!modelFile.isFile || history.size < 750 || otherHistory.size < 750) {
                return@withContext Result.success()
            }
            val asset = if (symbol == "BTCUSDT") "BTC" else "ETH"
            val forecast = withContext(Dispatchers.Default) {
                MobileQuantModel.predict(
                    history, horizon, modelFile, asset,
                    fundingRows, store.loadOpenInterest(symbol, "5m"),
                    store.loadNews(), otherHistory
                )
            } ?: return@withContext Result.success()

            paper.executeForecast(
                symbol = symbol, signal = forecast.signal,
                probabilityUp = forecast.probabilityUp, price = ticker.markPrice,
                sourceOpenTime = forecast.sourceOpenTime,
                confidenceThreshold = 0.62,
                requireAutoEnabled = true
            )
            Result.success()
        } catch (_: IllegalArgumentException) {
            Result.success()
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}

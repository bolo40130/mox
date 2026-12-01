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
            val intervalMillis = 3_600_000L
            val now = System.currentTimeMillis()
            val monitoredTickers = listOf("BTCUSDT", "ETHUSDT", symbol).distinct().mapNotNull { marketSymbol ->
                store.loadTicker(marketSymbol)?.takeIf { ticker ->
                    ticker.markPrice.isFinite() && ticker.markPrice > 0.0 &&
                        now - ticker.updatedAt in 0L..(intervalMillis * 3)
                }?.let { marketSymbol to it }
            }.toMap()
            val ticker = monitoredTickers[symbol] ?: return@withContext Result.retry()

            val history = store.loadAllCandles(symbol, interval)
            val otherHistory = store.loadAllCandles(otherSymbol, interval)
            val markPrices = monitoredTickers.mapValues { it.value.markPrice }
            // Do not continue automatic execution while any existing position lacks a fresh mark.
            val openPositionSymbols = paper.positions().map { it.symbol }
            if (openPositionSymbols.any { it !in markPrices }) return@withContext Result.retry()
            val fundingRowsBySymbol = monitoredTickers.keys.associateWith { store.loadFunding(it) }
            monitoredTickers.forEach { (marketSymbol, marketTicker) ->
                paper.applyFunding(
                    marketSymbol, fundingRowsBySymbol[marketSymbol].orEmpty(), marketTicker.markPrice
                )
            }
            val spreads = monitoredTickers.mapNotNull { (marketSymbol, marketTicker) ->
                marketTicker.spreadBps?.takeIf { it.isFinite() && it >= 0.0 }
                    ?.coerceAtMost(19_999.0)?.let { marketSymbol to it }
            }.toMap()
            val liquidated = paper.liquidateBreachedPositions(
                markPrices = markPrices,
                spreadBpsBySymbol = spreads
            )
            paper.recordMarkToMarketSnapshot(markPrices)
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
                    fundingRowsBySymbol[symbol].orEmpty(), store.loadOpenInterest(symbol, "5m"),
                    store.loadNews(), otherHistory
                )
            } ?: return@withContext Result.success()

            paper.executeForecast(
                symbol = symbol, signal = forecast.signal,
                probabilityUp = forecast.probabilityUp, price = ticker.markPrice,
                sourceOpenTime = forecast.sourceOpenTime,
                confidenceThreshold = 0.62,
                spreadBps = ticker.spreadBps?.takeIf { it.isFinite() && it >= 0.0 }?.coerceAtMost(19_999.0) ?: 0.0,
                markPrices = markPrices,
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

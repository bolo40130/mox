package com.moxquant.app.data

class MarketRepository(
    private val api: MarketApi,
    private val local: LocalMarketStore
) {
    suspend fun loadCached(symbol: String, interval: String): Pair<MarketTicker?, List<Candle>> =
        local.loadTicker(symbol) to local.loadCandles(symbol, interval)

    suspend fun syncHistory(symbol: String, interval: String, days: Int): List<Candle> {
        val history = validateCandles(api.fetchHistoricalCandles(symbol, interval, days))
        require(history.isNotEmpty()) { "The exchange returned no valid closed candles" }
        local.saveCandles(symbol, interval, history)
        return history
    }

    suspend fun syncDerivatives(symbol: String, days: Int = 30): Pair<Int, Int> {
        val funding = api.fetchFundingHistory(symbol, days)
        val openInterest = api.fetchOpenInterestHistory(symbol, "5m", minOf(days, 30))
        local.saveFunding(symbol, funding)
        local.saveOpenInterest(symbol, "5m", openInterest)
        return funding.size to openInterest.size
    }

    suspend fun refresh(symbol: String, interval: String): Pair<MarketTicker, List<Candle>> {
        val ticker = api.fetchTicker(symbol)
        val candles = validateCandles(api.fetchCandles(symbol, interval))
        require(candles.isNotEmpty()) { "The exchange returned no valid closed candles" }
        local.saveTicker(ticker)
        local.saveCandles(symbol, interval, candles)
        return ticker to candles
    }

    private fun validateCandles(rows: List<Candle>): List<Candle> = rows.asSequence()
        .filter { candle ->
            val prices = listOf(candle.open, candle.high, candle.low, candle.close)
            prices.all { it.isFinite() && it > 0.0 } &&
                candle.volume.isFinite() && candle.volume >= 0.0 &&
                candle.closeTime >= candle.openTime &&
                candle.high >= maxOf(candle.open, candle.close, candle.low) &&
                candle.low <= minOf(candle.open, candle.close, candle.high)
        }
        .distinctBy { it.openTime }
        .sortedBy { it.openTime }
        .toList()
}

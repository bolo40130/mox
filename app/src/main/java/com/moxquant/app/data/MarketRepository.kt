package com.moxquant.app.data

class MarketRepository(
    private val api: MarketApi,
    private val local: LocalMarketStore
) {
    suspend fun loadCached(symbol: String, interval: String): Pair<MarketTicker?, List<Candle>> =
        local.loadTicker(symbol) to local.loadCandles(symbol, interval)

    suspend fun syncHistory(symbol: String, interval: String, days: Int): List<Candle> {
        val history = api.fetchHistoricalCandles(symbol, interval, days)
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
        val candles = api.fetchCandles(symbol, interval)
        local.saveTicker(ticker)
        local.saveCandles(symbol, interval, candles)
        return ticker to candles
    }
}

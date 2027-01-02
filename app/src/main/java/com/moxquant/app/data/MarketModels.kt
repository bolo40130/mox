package com.moxquant.app.data

data class MarketTicker(
    val symbol: String,
    val lastPrice: Double,
    val priceChangePercent: Double,
    val highPrice: Double,
    val lowPrice: Double,
    val quoteVolume: Double,
    val markPrice: Double,
    val indexPrice: Double,
    val fundingRate: Double,
    val openInterest: Double,
    val spreadBps: Double?,
    val updatedAt: Long
)

data class Candle(
    val openTime: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val closeTime: Long
)

data class MarketScreenState(
    val symbol: String = "BTCUSDT",
    val interval: String = "1h",
    val ticker: MarketTicker? = null,
    val candles: List<Candle> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    // Until a live HTTP response or stream event is received, any visible data
    // may be only a persisted cache and must not be presented as live.
    val isOffline: Boolean = true,
    val lastUpdated: Long? = null,
    val error: String? = null
)

data class FundingObservation(
    val fundingTime: Long,
    val fundingRate: Double,
    val markPrice: Double
)

data class OpenInterestObservation(
    val timestamp: Long,
    val openInterest: Double,
    val openInterestValue: Double
)

data class ForecastRecord(
    val id: String,
    val symbol: String,
    val interval: String,
    val horizon: Int,
    val sourceOpenTime: Long,
    val sourcePrice: Double,
    val probabilityUp: Double,
    val expectedReturn: Double,
    val expectedPrice: Double,
    val lowerPrice: Double,
    val upperPrice: Double,
    val signal: String,
    val actualReturn: Double?,
    val actualDirection: Int?,
    val evaluatedAt: Long?,
    val marketRegime: String = "UNKNOWN",
    val riskLevel: String = "UNKNOWN",
    val supportPrice: Double? = null,
    val resistancePrice: Double? = null
)


/** Direction codes persisted in forecast_records: 1=up, 0=down, 2=flat/neutral. */
internal fun forecastOutcomeDirection(actualReturn: Double): Int {
    require(actualReturn.isFinite())
    return when {
        actualReturn > 0.0 -> 1
        actualReturn < 0.0 -> 0
        else -> 2
    }
}

/** A forecast is gradeable only when every expected candle in its horizon is present and closed. */
internal fun hasCompleteForecastWindow(
    sourceOpenTime: Long,
    horizon: Int,
    intervalMillis: Long,
    candlesByOpenTime: Map<Long, Candle>
): Boolean {
    if (sourceOpenTime <= 0L || horizon !in 1..288 || intervalMillis <= 0L) return false
    return (1..horizon).all { offset ->
        val expectedOpenTime = sourceOpenTime + intervalMillis * offset
        val candle = candlesByOpenTime[expectedOpenTime]
        candle != null && candle.openTime == expectedOpenTime &&
            candle.closeTime == expectedOpenTime + intervalMillis - 1L &&
            candle.close.isFinite() && candle.close > 0.0
    }
}

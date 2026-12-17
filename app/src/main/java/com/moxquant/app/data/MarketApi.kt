package com.moxquant.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class MarketApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(18, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun get(path: String): String {
        val request = Request.Builder()
            .url("https://fapi.binance.com$path")
            .header("Accept", "application/json")
            .header("User-Agent", "MOX-Quant-Android/0.1")
            .get()
            .build()
        var lastError: Exception? = null
        for (attempt in 0..2) {
            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        return response.body?.string() ?: throw IllegalStateException("Empty Binance response")
                    }
                    val code = response.code
                    val errorBody = response.body?.string().orEmpty().take(400)
                    val retryable = code == 429 || code in 500..599
                    val retrySeconds = response.header("Retry-After")?.toLongOrNull()
                        ?: (attempt + 1).toLong()
                    if (!retryable || attempt == 2) {
                        throw IllegalStateException(
                            "Binance HTTP $code" + if (errorBody.isBlank()) "" else ": $errorBody"
                        )
                    }
                    response.close()
                    Thread.sleep(retrySeconds.coerceIn(1L, 3L) * 1_000L)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            } catch (e: Exception) {
                lastError = e
                val httpCode = Regex("^Binance HTTP (\\d{3})")
                    .find(e.message.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (httpCode != null && httpCode != 429 && httpCode !in 500..599) throw e
                if (attempt == 2) throw e
            }
        }
        throw IllegalStateException("Binance request failed", lastError)
    }

    suspend fun fetchTicker(symbol: String): MarketTicker = withContext(Dispatchers.IO) {
        val ticker = JSONObject(get("/fapi/v1/ticker/24hr?symbol=$symbol"))
        val mark = JSONObject(get("/fapi/v1/premiumIndex?symbol=$symbol"))
        val interest = JSONObject(get("/fapi/v1/openInterest?symbol=$symbol"))
        val book = JSONObject(get("/fapi/v1/depth?symbol=$symbol&limit=5"))
        val bids = book.optJSONArray("bids") ?: JSONArray()
        val asks = book.optJSONArray("asks") ?: JSONArray()
        fun number(source: JSONObject, key: String, positive: Boolean = false, nonNegative: Boolean = false): Double {
            val value = source.optString(key).toDoubleOrNull()
                ?: throw IllegalStateException("Binance response is missing numeric field: $key")
            require(value.isFinite() && (!positive || value > 0.0) && (!nonNegative || value >= 0.0)) {
                "Binance returned an invalid numeric field: $key"
            }
            return value
        }
        val lastPrice = number(ticker, "lastPrice", positive = true)
        val highPrice = number(ticker, "highPrice", positive = true)
        val lowPrice = number(ticker, "lowPrice", positive = true)
        require(highPrice >= lastPrice && lowPrice <= lastPrice && highPrice >= lowPrice) {
            "Binance returned inconsistent 24-hour price fields"
        }
        // The freshness timestamp must come from the Mark Price response itself.
        // Stamping the combined ticker at the end of four sequential REST calls can
        // make an older mark look newer than it really is.
        val markUpdatedAt = mark.optLong("time", 0L)
        require(markUpdatedAt > 0L) {
            "Binance Mark Price response is missing its exchange timestamp"
        }
        val spread = if (bids.length() > 0 && asks.length() > 0) {
            val bid = bids.getJSONArray(0).getString(0).toDoubleOrNull()
                ?: throw IllegalStateException("Invalid best bid")
            val ask = asks.getJSONArray(0).getString(0).toDoubleOrNull()
                ?: throw IllegalStateException("Invalid best ask")
            require(bid.isFinite() && ask.isFinite() && bid > 0.0 && ask >= bid) {
                "Binance returned an invalid order book"
            }
            (((ask - bid) / ((ask + bid) / 2.0)) * 10_000.0).takeIf { it.isFinite() }
                ?: throw IllegalStateException("Invalid order-book spread")
        } else null

        MarketTicker(
            symbol = symbol,
            lastPrice = lastPrice,
            priceChangePercent = number(ticker, "priceChangePercent"),
            highPrice = highPrice,
            lowPrice = lowPrice,
            quoteVolume = number(ticker, "quoteVolume", nonNegative = true),
            markPrice = number(mark, "markPrice", positive = true),
            indexPrice = number(mark, "indexPrice", positive = true),
            fundingRate = number(mark, "lastFundingRate"),
            openInterest = number(interest, "openInterest", nonNegative = true),
            spreadBps = spread,
            updatedAt = markUpdatedAt
        )
    }

    suspend fun fetchFundingHistory(symbol: String, days: Int): List<FundingObservation> {
        require(days in 1..365)
        val startTime = System.currentTimeMillis() - days.toLong() * 86_400_000L
        return fetchFundingHistorySince(symbol, startTime)
    }

    /** Fetches funding observations incrementally from an exchange timestamp. */
    suspend fun fetchFundingHistorySince(
        symbol: String,
        startTimeMillis: Long
    ): List<FundingObservation> = withContext(Dispatchers.IO) {
        require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
        require(startTimeMillis > 0L)
        val endTime = System.currentTimeMillis()
        var cursor = startTimeMillis
        val result = ArrayList<FundingObservation>()
        var pages = 0
        while (cursor < endTime) {
            val array = JSONArray(get("/fapi/v1/fundingRate?symbol=" + symbol + "&startTime=" + cursor + "&limit=1000"))
            if (array.length() == 0) break
            val page = (0 until array.length()).map { i ->
                val row = array.getJSONObject(i)
                val fundingTime = row.optLong("fundingTime")
                val fundingRate = row.optString("fundingRate").toDoubleOrNull()
                    ?: throw IllegalStateException("Invalid Binance funding rate")
                val markPrice = row.optString("markPrice").toDoubleOrNull() ?: 0.0
                FundingObservation(fundingTime, fundingRate, markPrice)
            }
            OfflineReplayPlanner.validateFundingHistoryPage(page, cursor, endTime)
            result.addAll(page)
            val next = Math.addExact(page.last().fundingTime, 1L)
            cursor = OfflineReplayPlanner.nextHistoryPageCursor(cursor, next)
            pages++
            if (array.length() < 1000) break
            kotlinx.coroutines.delay(120)
            if (pages > 400) throw IllegalStateException("Funding pagination safety limit reached")
        }
        OfflineReplayPlanner.validateUniqueFundingEvents(result)
        result.sortedBy { it.fundingTime }
    }

    /** Exact funding-event history for the requested replay interval. */
    suspend fun fetchFundingHistoryBetween(
        symbol: String,
        startTimeMillis: Long,
        endTimeMillis: Long
    ): List<FundingObservation> = withContext(Dispatchers.IO) {
        require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
        require(startTimeMillis > 0L && endTimeMillis > startTimeMillis)
        val result = ArrayList<FundingObservation>()
        var cursor = startTimeMillis
        var pages = 0
        while (cursor < endTimeMillis) {
            val url = "/fapi/v1/fundingRate?symbol=" + symbol +
                "&startTime=" + cursor + "&endTime=" + endTimeMillis + "&limit=1000"
            val array = JSONArray(get(url))
            if (array.length() == 0) break
            val page = (0 until array.length()).map { i ->
                val row = array.getJSONObject(i)
                val time = row.optLong("fundingTime")
                val rate = row.optString("fundingRate").toDoubleOrNull()
                    ?: throw IllegalStateException("Invalid historical funding rate")
                val mark = row.optString("markPrice").toDoubleOrNull() ?: 0.0
                FundingObservation(time, rate, mark)
            }
            OfflineReplayPlanner.validateFundingHistoryPage(page, cursor, endTimeMillis)
            result.addAll(page)
            val next = Math.addExact(page.last().fundingTime, 1L)
            cursor = OfflineReplayPlanner.nextHistoryPageCursor(cursor, next)
            pages++
            if (array.length() < 1000) break
            kotlinx.coroutines.delay(120)
            if (pages > 400) throw IllegalStateException("Funding history pagination safety limit reached")
        }
        OfflineReplayPlanner.validateUniqueFundingEvents(result)
        result.sortedBy { it.fundingTime }
    }
    suspend fun fetchOpenInterestHistory(
        symbol: String, period: String = "5m", days: Int = 30
    ): List<OpenInterestObservation> = withContext(Dispatchers.IO) {
        require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
        require(period in setOf("5m", "15m", "30m", "1h", "2h", "4h")) {
            "Unsupported Binance open-interest period."
        }
        require(days in 1..30) { "Binance historical open interest is limited to a recent window" }
        val periodMillis = when (period) {
            "5m" -> 300_000L
            "15m" -> 900_000L
            "30m" -> 1_800_000L
            "1h" -> 3_600_000L
            "2h" -> 7_200_000L
            "4h" -> 14_400_000L
            else -> error("Period validation above should reject unsupported values")
        }
        val endTime = System.currentTimeMillis()
        val requestedStart = endTime - days.toLong() * 86_400_000L
        // Align the first cursor to an observation boundary. Subsequent requests
        // advance by one full period so the endpoint cannot return the last bucket
        // again when it rounds startTime down to the containing interval.
        var cursor = ((requestedStart + periodMillis - 1L) / periodMillis) * periodMillis
        val result = ArrayList<OpenInterestObservation>()
        var pages = 0
        while (cursor < endTime) {
            val array = JSONArray(get(
                "/futures/data/openInterestHist?symbol=" + symbol +
                    "&period=" + period + "&startTime=" + cursor +
                    "&endTime=" + endTime + "&limit=500"
            ))
            if (array.length() == 0) break
            val page = (0 until array.length()).map { i ->
                val row = array.getJSONObject(i)
                val timestamp = row.optLong("timestamp")
                val amount = row.optString("sumOpenInterest").toDoubleOrNull()
                    ?: throw IllegalStateException("Invalid Binance open-interest amount")
                val value = row.optString("sumOpenInterestValue").toDoubleOrNull()
                    ?: throw IllegalStateException("Invalid Binance open-interest value")
                OpenInterestObservation(timestamp, amount, value)
            }
            OfflineReplayPlanner.validateOpenInterestHistoryPage(page, cursor, endTime)
            result.addAll(page)
            cursor = OfflineReplayPlanner.nextOpenInterestHistoryCursor(
                cursor, page.last().timestamp, periodMillis
            )
            pages++
            // Binance omits periods with no trades. A short page therefore does
            // not prove that the requested time range is complete; keep paging
            // until the cursor reaches endTime or the endpoint returns no rows.
            if (OfflineReplayPlanner.isOpenInterestHistoryComplete(array.length(), cursor, endTime)) break
            kotlinx.coroutines.delay(150)
            if (pages > 100) throw IllegalStateException("Open-interest pagination safety limit reached")
        }
        OfflineReplayPlanner.validateUniqueOpenInterestObservations(result)
    }

    suspend fun fetchHistoricalCandles(
        symbol: String,
        interval: String,
        days: Int,
        onProgress: ((Int, Int) -> Unit)? = null
    ): List<Candle> = withContext(Dispatchers.IO) {
        require(days in 1..1095) { "History range must be between 1 and 1095 days" }
        val intervalMillis = when (interval) {
            "5m" -> 300_000L
            "15m" -> 900_000L
            "1h" -> 3_600_000L
            "4h" -> 14_400_000L
            "1d" -> 86_400_000L
            else -> throw IllegalArgumentException("Unsupported interval: " + interval)
        }
        val endTime = System.currentTimeMillis()
        val startTime = endTime - days.toLong() * 86_400_000L
        val estimated = (days.toLong() * 86_400_000L / intervalMillis).toInt()
        val collected = ArrayList<Candle>(estimated)
        var cursor = startTime
        var pages = 0
        while (cursor < endTime) {
            val url = "/fapi/v1/klines?symbol=" + symbol + "&interval=" + interval +
                "&startTime=" + cursor + "&limit=1500"
            val array = JSONArray(get(url))
            if (array.length() == 0) break
            for (i in 0 until array.length()) {
                val row = array.getJSONArray(i)
                val candle = Candle(
                    openTime = row.getLong(0),
                    open = row.getString(1).toDouble(),
                    high = row.getString(2).toDouble(),
                    low = row.getString(3).toDouble(),
                    close = row.getString(4).toDouble(),
                    volume = row.getString(5).toDouble(),
                    closeTime = row.getLong(6)
                )
                if (candle.closeTime < endTime) collected.add(candle)
            }
            val nextCursor = Math.addExact(
                array.getJSONArray(array.length() - 1).getLong(6), 1L
            )
            cursor = OfflineReplayPlanner.nextHistoryPageCursor(cursor, nextCursor)
            pages += 1
            onProgress?.invoke(minOf(collected.size, estimated), estimated)
            if (array.length() < 1500) break
            kotlinx.coroutines.delay(120)
            if (pages > 400) throw IllegalStateException("History pagination safety limit reached")
        }
        OfflineReplayPlanner.validateUniqueCandles(collected)
    }

    /**
     * Fetches an exact historical trade-price window for deterministic replay.
     * Only fully closed candles are returned; callers must still validate gaps.
     */
    suspend fun fetchHistoricalCandlesBetween(
        symbol: String,
        interval: String,
        startTimeMillis: Long,
        endTimeMillis: Long
    ): List<Candle> = withContext(Dispatchers.IO) {
        require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
        require(startTimeMillis > 0L && endTimeMillis > startTimeMillis)
        val intervalMillis = when (interval) {
            "1m" -> 60_000L
            "5m" -> 300_000L
            "15m" -> 900_000L
            "1h" -> 3_600_000L
            "4h" -> 14_400_000L
            "1d" -> 86_400_000L
            else -> throw IllegalArgumentException("Unsupported replay interval: $interval")
        }
        val result = ArrayList<Candle>()
        var cursor = startTimeMillis
        var pages = 0
        while (cursor < endTimeMillis) {
            val url = "/fapi/v1/klines?symbol=" + symbol +
                "&interval=" + interval + "&startTime=" + cursor +
                "&endTime=" + endTimeMillis + "&limit=1500"
            val array = JSONArray(get(url))
            if (array.length() == 0) break
            for (i in 0 until array.length()) {
                val row = array.getJSONArray(i)
                val candle = Candle(
                    openTime = row.getLong(0),
                    open = row.getString(1).toDouble(),
                    high = row.getString(2).toDouble(),
                    low = row.getString(3).toDouble(),
                    close = row.getString(4).toDouble(),
                    volume = row.getString(5).toDouble(),
                    closeTime = row.getLong(6)
                )
                require(candle.openTime >= 0L && candle.closeTime >= candle.openTime &&
                    candle.openTime % intervalMillis == 0L &&
                    candle.closeTime - candle.openTime == intervalMillis - 1L &&
                    candle.open.isFinite() && candle.high.isFinite() &&
                    candle.low.isFinite() && candle.close.isFinite() &&
                    candle.volume.isFinite() && candle.open > 0.0 &&
                    candle.high >= maxOf(candle.open, candle.close, candle.low) &&
                    candle.low <= minOf(candle.open, candle.close, candle.high) &&
                    candle.volume >= 0.0
                ) { "Binance returned an invalid historical trade candle." }
                if (candle.closeTime < endTimeMillis && candle.openTime >= startTimeMillis) {
                    result.add(candle)
                }
            }
            val nextCursor = array.getJSONArray(array.length() - 1).getLong(6) + 1L
            if (nextCursor <= cursor) throw IllegalStateException("Trade history pagination did not advance")
            cursor = nextCursor
            pages++
            if (array.length() < 1500) break
            kotlinx.coroutines.delay(120)
            if (pages > 400) throw IllegalStateException("Trade history pagination safety limit reached")
        }
        OfflineReplayPlanner.validateUniqueCandles(result)
    }
    /**
     * Historical mark-price candles are separate from trade-price candles because
     * liquidation replay must use mark prices, not last-trade OHLC values.
     */
    suspend fun fetchHistoricalMarkCandles(
        symbol: String,
        interval: String,
        startTimeMillis: Long,
        endTimeMillis: Long
    ): List<Candle> = withContext(Dispatchers.IO) {
        require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
        require(startTimeMillis > 0L && endTimeMillis > startTimeMillis)
        val intervalMillis = when (interval) {
            "1m" -> 60_000L
            "5m" -> 300_000L
            "15m" -> 900_000L
            "1h" -> 3_600_000L
            "4h" -> 14_400_000L
            "1d" -> 86_400_000L
            else -> throw IllegalArgumentException("Unsupported mark-price interval: $interval")
        }
        val result = ArrayList<Candle>()
        var cursor = startTimeMillis
        var pages = 0
        while (cursor < endTimeMillis) {
            val url = "/fapi/v1/markPriceKlines?symbol=" + symbol +
                "&interval=" + interval + "&startTime=" + cursor +
                "&endTime=" + endTimeMillis + "&limit=1500"
            val array = JSONArray(get(url))
            if (array.length() == 0) break
            for (i in 0 until array.length()) {
                val row = array.getJSONArray(i)
                val candle = Candle(
                    openTime = row.getLong(0),
                    open = row.getString(1).toDouble(),
                    high = row.getString(2).toDouble(),
                    low = row.getString(3).toDouble(),
                    close = row.getString(4).toDouble(),
                    volume = 0.0,
                    closeTime = row.getLong(6)
                )
                require(
                    OfflineReplayPlanner.isValidMarkPriceCandle(candle, intervalMillis) &&
                        candle.openTime >= startTimeMillis
                ) { "Binance returned an invalid or out-of-range mark-price candle" }
                if (candle.openTime >= startTimeMillis && candle.closeTime < endTimeMillis) {
                    result.add(candle)
                }
            }
            val next = array.getJSONArray(array.length() - 1).getLong(6) + 1L
            if (next <= cursor) throw IllegalStateException("Mark-price history pagination did not advance")
            cursor = next
            pages++
            if (array.length() < 1500) break
            kotlinx.coroutines.delay(120)
            if (pages > 400) throw IllegalStateException("Mark-price history pagination safety limit reached")
        }
        OfflineReplayPlanner.validateUniqueCandles(result)
    }

    suspend fun fetchCandles(symbol: String, interval: String, limit: Int = 240): List<Candle> =
        withContext(Dispatchers.IO) {
            val array = JSONArray(get("/fapi/v1/klines?symbol=$symbol&interval=$interval&limit=$limit"))
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val row = array.getJSONArray(i)
                    add(
                        Candle(
                            openTime = row.getLong(0),
                            open = row.getString(1).toDouble(),
                            high = row.getString(2).toDouble(),
                            low = row.getString(3).toDouble(),
                            close = row.getString(4).toDouble(),
                            volume = row.getString(5).toDouble(),
                            closeTime = row.getLong(6)
                        )
                    )
                }
            }.filter { it.closeTime < System.currentTimeMillis() }
        }
}

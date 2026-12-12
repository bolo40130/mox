package com.moxquant.app.data

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

data class MarketStreamUpdate(
    val lastPrice: Double? = null,
    val priceChangePercent: Double? = null,
    val highPrice: Double? = null,
    val lowPrice: Double? = null,
    val quoteVolume: Double? = null,
    val markPrice: Double? = null,
    val indexPrice: Double? = null,
    val fundingRate: Double? = null,
    val markUpdatedAt: Long? = null,
    val candle: Candle? = null,
    val candleClosed: Boolean = false
)

class MarketStreamClient {
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .build()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var active = false
    @Volatile private var retryDelay = 2_000L
    private var currentSymbol = ""
    private var currentInterval = "1h"
    @Volatile private var callback: ((MarketStreamUpdate) -> Unit)? = null

    private val reconnect = Runnable { openSocket() }

    private fun hasValues(update: MarketStreamUpdate): Boolean =
        update.lastPrice != null || update.priceChangePercent != null ||
            update.highPrice != null || update.lowPrice != null || update.quoteVolume != null ||
            update.markPrice != null || update.indexPrice != null || update.fundingRate != null ||
            update.candle != null

    private fun finite(value: String): Double? = value.toDoubleOrNull()?.takeIf { it.isFinite() }
    private fun positive(value: String): Double? = finite(value)?.takeIf { it > 0.0 }
    private fun nonNegative(value: String): Double? = finite(value)?.takeIf { it >= 0.0 }

    fun connect(symbol: String, interval: String, onUpdate: (MarketStreamUpdate) -> Unit) {
        close()
        currentSymbol = symbol.lowercase(Locale.US)
        currentInterval = interval
        callback = onUpdate
        active = true
        retryDelay = 2_000L
        openSocket()
    }

    private fun openSocket() {
        if (!active || currentSymbol.isBlank()) return
        val streams = currentSymbol + "@ticker/" + currentSymbol + "@markPrice@1s/" + currentSymbol + "@kline_" + currentInterval
        val request = Request.Builder()
            .url("wss://fstream.binance.com/stream?streams=" + streams)
            .build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = Unit

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (socket !== webSocket) return
                runCatching {
                    val root = JSONObject(text)
                    val data = root.optJSONObject("data") ?: root
                    when (data.optString("e")) {
                        "24hrTicker" -> MarketStreamUpdate(
                            lastPrice = positive(data.optString("c")),
                            priceChangePercent = finite(data.optString("P")),
                            highPrice = positive(data.optString("h")),
                            lowPrice = positive(data.optString("l")),
                            quoteVolume = nonNegative(data.optString("q"))
                        )
                        "markPriceUpdate" -> {
                            val markPrice = positive(data.optString("p"))
                            MarketStreamUpdate(
                                markPrice = markPrice,
                                indexPrice = positive(data.optString("i")),
                                fundingRate = finite(data.optString("r")),
                                markUpdatedAt = markPriceEventTimestamp(markPrice, data.optLong("E", 0L))
                            )
                        }
                        "kline" -> data.optJSONObject("k")?.let { kline ->
                            val openTime = kline.optLong("t")
                            val closeTime = kline.optLong("T")
                            val open = positive(kline.optString("o"))
                            val high = positive(kline.optString("h"))
                            val low = positive(kline.optString("l"))
                            val close = positive(kline.optString("c"))
                            val volume = nonNegative(kline.optString("v"))
                            if (open == null || high == null || low == null || close == null ||
                                volume == null || openTime < 0L || closeTime < openTime ||
                                high < maxOf(open, close, low) || low > minOf(open, close, high)
                            ) null else {
                                val candle = Candle(openTime, open, high, low, close, volume, closeTime)
                                if (!MarketRepository.isValidCandle(candle, currentInterval)) null
                                else MarketStreamUpdate(candle = candle, candleClosed = kline.optBoolean("x"))
                            }
                        }
                        else -> null
                    }
                }.getOrNull()?.takeIf(::hasValues)?.let { update ->
                    retryDelay = 2_000L
                    val sourceCallback = callback ?: return@let
                    main.post {
                        if (shouldDeliverMarketStreamUpdate(
                                active, socket, webSocket, callback, sourceCallback
                            )
                        ) {
                            sourceCallback(update)
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (socket === webSocket) scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (socket === webSocket) scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (!active) return
        main.removeCallbacks(reconnect)
        main.postDelayed(reconnect, retryDelay)
        retryDelay = (retryDelay * 2).coerceAtMost(30_000L)
    }

    fun close() {
        active = false
        main.removeCallbacks(reconnect)
        socket?.close(1000, "screen stopped")
        socket = null
        callback = null
    }
}


/**
 * Re-checks delivery ownership on the main thread. A queued event from an old
 * socket or callback must not leak into a newly selected market screen.
 */
internal fun shouldDeliverMarketStreamUpdate(
    active: Boolean,
    currentSocket: Any?,
    sourceSocket: Any?,
    currentCallback: Any?,
    sourceCallback: Any?
): Boolean =
    active && currentSocket != null && currentSocket === sourceSocket &&
        currentCallback != null && currentCallback === sourceCallback


/** Exchange event time is required before a stream mark may refresh risk freshness. */
internal fun markPriceEventTimestamp(markPrice: Double?, eventTimeMillis: Long): Long? =
    eventTimeMillis.takeIf { markPrice != null && markPrice.isFinite() && markPrice > 0.0 && it > 0L }

/** Reject delayed stream events that would move the cached mark watermark backwards. */
internal fun isNewerMarkPriceUpdate(
    currentUpdatedAt: Long,
    markPrice: Double?,
    eventTimeMillis: Long
): Boolean = markPriceEventTimestamp(markPrice, eventTimeMillis)?.let { it >= currentUpdatedAt } == true

/**
 * A mark-price stream event does not contain the order book. Once it advances the
 * ticker freshness watermark, the previously cached spread must no longer appear fresh.
 */
internal fun spreadAfterMarkPriceStreamUpdate(
    currentSpreadBps: Double?,
    markPrice: Double?,
    eventTimeMillis: Long
): Double? = if (markPriceEventTimestamp(markPrice, eventTimeMillis) != null) null else currentSpreadBps

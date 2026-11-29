package com.moxquant.app.model

import com.moxquant.app.data.Candle
import com.moxquant.app.data.FundingObservation
import com.moxquant.app.data.NewsHeadline
import com.moxquant.app.data.OpenInterestObservation
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

data class MobileContextFeatures(
    val fundingRate: DoubleArray,
    val fundingZScore: DoubleArray,
    val markBasis: DoubleArray,
    val openInterestChange1h: DoubleArray,
    val openInterestZScore: DoubleArray,
    val newsSentiment1h: DoubleArray,
    val newsCount1h: DoubleArray,
    val newsSentiment24h: DoubleArray,
    val newsCount24h: DoubleArray
)

object MobileContextBuilder {
    fun build(
        candles: List<Candle>,
        asset: String,
        fundingRows: List<FundingObservation>,
        openInterestRows: List<OpenInterestObservation>,
        newsRows: List<NewsHeadline>
    ): MobileContextFeatures {
        val n = candles.size
        val fundingRate = DoubleArray(n)
        val fundingZ = DoubleArray(n)
        val basis = DoubleArray(n)
        val oiChange = DoubleArray(n)
        val oiZ = DoubleArray(n)
        val newsSentiment1h = DoubleArray(n)
        val newsCount1h = DoubleArray(n)
        val newsSentiment24h = DoubleArray(n)
        val newsCount24h = DoubleArray(n)

        val funding = fundingRows.sortedBy { it.fundingTime }
        var fundingIndex = -1
        val oi = openInterestRows.sortedBy { it.timestamp }
        var oiIndex = -1
        var oiLagIndex = -1
        val news = newsRows.filter {
            it.publishedAt > 0 && it.assets.split(",").contains(asset)
        }.sortedBy { it.publishedAt }
        val newsPrefix = DoubleArray(news.size + 1)
        for (i in news.indices) newsPrefix[i + 1] = newsPrefix[i] + news[i].sentimentScore
        var newsRight = 0
        var newsLeft1h = 0
        var newsLeft24h = 0

        candles.forEachIndexed { index, candle ->
            val time = candle.openTime
            while (fundingIndex + 1 < funding.size && funding[fundingIndex + 1].fundingTime <= time) fundingIndex++
            if (fundingIndex >= 0) {
                val row = funding[fundingIndex]
                if (time - row.fundingTime <= 24L * 60 * 60 * 1000) {
                    fundingRate[index] = row.fundingRate
                    if (row.markPrice > 0 && candle.close > 0) basis[index] = (row.markPrice - candle.close) / candle.close
                    val from = max(0, fundingIndex - 29)
                    val count = fundingIndex - from + 1
                    var sum = 0.0
                    for (j in from..fundingIndex) sum += funding[j].fundingRate
                    val mean = sum / count
                    var variance = 0.0
                    for (j in from..fundingIndex) {
                        val delta = funding[j].fundingRate - mean
                        variance += delta * delta
                    }
                    val std = sqrt(variance / count)
                    if (std > 1e-12) fundingZ[index] = (row.fundingRate - mean) / std
                }
            }

            while (oiIndex + 1 < oi.size && oi[oiIndex + 1].timestamp <= time) oiIndex++
            if (oiIndex >= 0) {
                val current = oi[oiIndex]
                if (time - current.timestamp <= 2L * 60 * 60 * 1000) {
                    while (oiLagIndex + 1 <= oiIndex && oiLagIndex + 1 < oi.size &&
                        oi[oiLagIndex + 1].timestamp <= time - 60L * 60 * 1000) oiLagIndex++
                    if (oiLagIndex >= 0 && oi[oiLagIndex].openInterestValue > 0) {
                        oiChange[index] = current.openInterestValue / oi[oiLagIndex].openInterestValue - 1.0
                    }
                    val from = max(0, oiIndex - 23)
                    val count = oiIndex - from + 1
                    var sum = 0.0
                    for (j in from..oiIndex) sum += oi[j].openInterestValue
                    val mean = sum / count
                    var variance = 0.0
                    for (j in from..oiIndex) {
                        val delta = oi[j].openInterestValue - mean
                        variance += delta * delta
                    }
                    val std = sqrt(variance / count)
                    if (std > 1e-9) oiZ[index] = (current.openInterestValue - mean) / std
                }
            }

            while (newsRight < news.size && news[newsRight].publishedAt <= time) newsRight++
            val oneHourAgo = time - 60L * 60 * 1000
            val oneDayAgo = time - 24L * 60 * 60 * 1000
            while (newsLeft1h < newsRight && news[newsLeft1h].publishedAt < oneHourAgo) newsLeft1h++
            while (newsLeft24h < newsRight && news[newsLeft24h].publishedAt < oneDayAgo) newsLeft24h++
            val count1h = newsRight - newsLeft1h
            val count24h = newsRight - newsLeft24h
            newsCount1h[index] = ln(1.0 + count1h)
            newsCount24h[index] = ln(1.0 + count24h)
            if (count1h > 0) newsSentiment1h[index] =
                (newsPrefix[newsRight] - newsPrefix[newsLeft1h]) / count1h
            if (count24h > 0) newsSentiment24h[index] =
                (newsPrefix[newsRight] - newsPrefix[newsLeft24h]) / count24h
        }

        return MobileContextFeatures(
            fundingRate, fundingZ, basis, oiChange, oiZ,
            newsSentiment1h, newsCount1h, newsSentiment24h, newsCount24h
        )
    }
}

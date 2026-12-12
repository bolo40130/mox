package com.moxquant.app.model

import com.moxquant.app.data.Candle
import com.moxquant.app.data.FundingObservation
import com.moxquant.app.data.NewsHeadline
import com.moxquant.app.data.OpenInterestObservation
import com.moxquant.app.data.OfflineReplayPlanner
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

data class MobileContextFeatures(
    val fundingRate: DoubleArray,
    val fundingZScore: DoubleArray,
    val markBasis: DoubleArray,
    val openInterestChange1h: DoubleArray,
    val openInterestZScore: DoubleArray,
    val openInterestAvailable: BooleanArray,
    val newsSentiment1h: DoubleArray,
    val newsCount1h: DoubleArray,
    val newsSentiment24h: DoubleArray,
    val newsCount24h: DoubleArray,
    val crossAssetReturn1: DoubleArray,
    val crossAssetReturn12: DoubleArray,
    val crossAssetVolatility20: DoubleArray,
    val crossAssetEma20Distance: DoubleArray,
    val crossAssetCorrelation20: DoubleArray
)

object MobileContextBuilder {
    fun build(
        candles: List<Candle>,
        asset: String,
        fundingRows: List<FundingObservation>,
        openInterestRows: List<OpenInterestObservation>,
        newsRows: List<NewsHeadline>,
        otherAssetCandles: List<Candle> = emptyList()
    ): MobileContextFeatures {
        val n = candles.size
        val fundingRate = DoubleArray(n)
        val fundingZ = DoubleArray(n)
        val basis = DoubleArray(n)
        val oiChange = DoubleArray(n)
        val oiZ = DoubleArray(n)
        val oiAvailable = BooleanArray(n)
        val newsSentiment1h = DoubleArray(n)
        val newsCount1h = DoubleArray(n)
        val newsSentiment24h = DoubleArray(n)
        val newsCount24h = DoubleArray(n)
        val crossReturn1 = DoubleArray(n)
        val crossReturn12 = DoubleArray(n)
        val crossVolatility20 = DoubleArray(n)
        val crossEma20Distance = DoubleArray(n)
        val crossCorrelation20 = DoubleArray(n)
        val other = otherAssetCandles.sortedBy { it.openTime }
        val otherClose = DoubleArray(other.size) { other[it].close }
        val otherIntervalMillis = inferIntervalMillis(other)
        val otherEma20 = ema(other, 20, otherIntervalMillis)
        val targetIntervalMillis = inferIntervalMillis(candles)
        val alignedOther = IntArray(n) { -1 }
        var otherIndex = -1

        val funding = OfflineReplayPlanner.normalizeFundingObservations(fundingRows)
        var fundingIndex = -1
        val oi = OfflineReplayPlanner.validateUniqueOpenInterestObservations(openInterestRows)
        var oiIndex = -1
        var oiLagIndex = -1
        val news = OfflineReplayPlanner.normalizeNewsObservations(newsRows).filter { row ->
            row.assets.split(",").any { it.trim() == asset }
        }
        val newsPrefix = DoubleArray(news.size + 1)
        for (i in news.indices) newsPrefix[i + 1] = newsPrefix[i] + news[i].sentimentScore
        var newsRight = 0
        var newsLeft1h = 0
        var newsLeft24h = 0

        fun otherWindowIsContiguous(endIndex: Int, bars: Int): Boolean {
            if (otherIntervalMillis == null) return false
            val startIndex = endIndex - bars + 1
            if (startIndex < 0) return false
            for (j in startIndex + 1..endIndex) {
                if (other[j].openTime - other[j - 1].openTime != otherIntervalMillis) return false
            }
            return true
        }

        // Features are evaluated after the primary candle closes. All external
        // observations and paired-market bars must be available by this instant.
        candles.forEachIndexed { index, candle ->
            val time = candle.closeTime
            while (otherIndex + 1 < other.size && other[otherIndex + 1].closeTime <= time) otherIndex++
            val alignedIndex = if (otherIndex >= 0 && otherIntervalMillis == targetIntervalMillis &&
                other[otherIndex].closeTime == time) otherIndex else -1
            alignedOther[index] = alignedIndex
            if (alignedIndex >= 1 && otherWindowIsContiguous(alignedIndex, 2)) {
                crossReturn1[index] = otherClose[alignedIndex] / otherClose[alignedIndex - 1] - 1.0
            }
            if (alignedIndex >= 12 && otherWindowIsContiguous(alignedIndex, 13)) {
                crossReturn12[index] = otherClose[alignedIndex] / otherClose[alignedIndex - 12] - 1.0
            }
            if (alignedIndex >= 20 && otherWindowIsContiguous(alignedIndex, 21)) {
                crossEma20Distance[index] = otherClose[alignedIndex] / otherEma20[alignedIndex] - 1.0
                var returnSum = 0.0
                for (j in alignedIndex - 19..alignedIndex) returnSum += otherClose[j] / otherClose[j - 1] - 1.0
                val meanReturn = returnSum / 20.0
                var returnVariance = 0.0
                for (j in alignedIndex - 19..alignedIndex) {
                    val value = otherClose[j] / otherClose[j - 1] - 1.0
                    returnVariance += (value - meanReturn) * (value - meanReturn)
                }
                crossVolatility20[index] = sqrt(returnVariance / 20.0)
            }
            // Twenty returns require twenty-one contiguous closes. Include the
            // candle immediately before the first return; otherwise a gap at that
            // boundary would be silently bridged by the return calculation below.
            if (index >= 20 && (index - 20..index).all { alignedOther[it] > 0 } &&
                (index - 20 until index).all { alignedOther[it + 1] == alignedOther[it] + 1 } &&
                (index - 20 until index).all {
                    targetIntervalMillis != null &&
                        candles[it + 1].openTime - candles[it].openTime == targetIntervalMillis
                }) {
                var targetSum = 0.0
                var otherSum = 0.0
                for (offset in 0 until 20) {
                    val targetIndex = index - 19 + offset
                    val otherAt = alignedOther[targetIndex]
                    targetSum += candles[targetIndex].close / candles[targetIndex - 1].close - 1.0
                    otherSum += otherClose[otherAt] / otherClose[otherAt - 1] - 1.0
                }
                val targetMean = targetSum / 20.0
                val otherMean = otherSum / 20.0
                var covariance = 0.0
                var targetVariance = 0.0
                var otherVariance = 0.0
                for (offset in 0 until 20) {
                    val targetIndex = index - 19 + offset
                    val otherAt = alignedOther[targetIndex]
                    val a = candles[targetIndex].close / candles[targetIndex - 1].close - 1.0 - targetMean
                    val b = otherClose[otherAt] / otherClose[otherAt - 1] - 1.0 - otherMean
                    covariance += a * b
                    targetVariance += a * a
                    otherVariance += b * b
                }
                val denominator = sqrt(targetVariance * otherVariance)
                if (denominator > 1e-12) crossCorrelation20[index] = (covariance / denominator).coerceIn(-1.0, 1.0)
            }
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
                if (time - current.timestamp in 0L..(2L * 60 * 60 * 1000)) {
                    oiAvailable[index] = true
                    while (oiLagIndex + 1 <= oiIndex && oiLagIndex + 1 < oi.size &&
                        oi[oiLagIndex + 1].timestamp <= time - 60L * 60 * 1000) oiLagIndex++
                    if (oiLagIndex >= 0 && oi[oiLagIndex].openInterestValue > 0.0) {
                        val lagAge = time - 60L * 60 * 1000 - oi[oiLagIndex].timestamp
                        if (lagAge in 0L..(2L * 60 * 60 * 1000)) {
                            oiChange[index] = current.openInterestValue / oi[oiLagIndex].openInterestValue - 1.0
                        }
                    }
                    val from = max(0, oiIndex - 23)
                    val oiWindowIsRecent = current.timestamp - oi[from].timestamp <= 24L * 60 * 60 * 1000 &&
                        (from until oiIndex).all {
                            oi[it + 1].timestamp - oi[it].timestamp <= 2L * 60 * 60 * 1000
                        }
                    if (oiWindowIsRecent) {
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
            fundingRate, fundingZ, basis, oiChange, oiZ, oiAvailable,
            newsSentiment1h, newsCount1h, newsSentiment24h, newsCount24h,
            crossReturn1, crossReturn12, crossVolatility20, crossEma20Distance, crossCorrelation20
        )
    }

    private fun inferIntervalMillis(candles: List<Candle>): Long? {
        if (candles.size < 2) return null
        val frequencies = HashMap<Long, Int>()
        for (i in 1 until minOf(candles.size, 2_000)) {
            val delta = candles[i].openTime - candles[i - 1].openTime
            if (delta > 0) frequencies[delta] = (frequencies[delta] ?: 0) + 1
        }
        return frequencies.maxByOrNull { it.value }?.key
    }

    /**
     * Recursive context indicators must restart at every missing-candle boundary.
     * A later contiguous feature window must not inherit price state from before
     * an earlier gap merely because the gap lies outside that feature window.
     */
    private fun ema(
        candles: List<Candle>,
        period: Int,
        intervalMillis: Long?
    ): DoubleArray {
        val output = DoubleArray(candles.size)
        if (candles.isEmpty()) return output
        val alpha = 2.0 / (period + 1.0)
        output[0] = candles[0].close
        for (i in 1 until candles.size) {
            val contiguous = intervalMillis != null &&
                candles[i].openTime - candles[i - 1].openTime == intervalMillis
            output[i] = if (contiguous) {
                alpha * candles[i].close + (1.0 - alpha) * output[i - 1]
            } else {
                candles[i].close
            }
        }
        return output
    }
}

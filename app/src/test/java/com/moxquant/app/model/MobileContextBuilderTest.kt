package com.moxquant.app.model

import com.moxquant.app.data.Candle
import com.moxquant.app.data.FundingObservation
import com.moxquant.app.data.NewsHeadline
import com.moxquant.app.data.OpenInterestObservation
import kotlin.math.ln
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileContextBuilderTest {
    @Test
    fun joinsOnlyContextPublishedAtOrBeforeEachCandle() {
        val candles = listOf(
            Candle(1_000L, 100.0, 101.0, 99.0, 100.0, 10.0, 1_299L),
            Candle(2_000L, 100.0, 102.0, 99.0, 101.0, 12.0, 2_299L),
            Candle(3_000L, 101.0, 103.0, 100.0, 102.0, 14.0, 3_299L)
        )
        val funding = listOf(FundingObservation(2_000L, 0.0002, 101.5))
        val oi = listOf(OpenInterestObservation(2_000L, 500.0, 50_000.0))
        val news = listOf(
            NewsHeadline("id", "feed", "Bitcoin market update", "https://example.com", 2_000L, "BTC", 1.0)
        )

        val context = MobileContextBuilder.build(candles, "BTC", funding, oi, news, candles.map {
            it.copy(open = it.open / 2.0, high = it.high / 2.0, low = it.low / 2.0,
                close = it.close / 2.0)
        })

        assertEquals(0.0, context.fundingRate[0], 0.0)
        assertEquals(0.0002, context.fundingRate[1], 0.0)
        assertEquals(0.0002, context.fundingRate[2], 0.0)
        assertEquals(0.0, context.newsCount1h[0], 0.0)
        assertEquals(ln(2.0), context.newsCount1h[1], 1e-9)
        assertEquals(ln(2.0), context.newsCount1h[2], 1e-9)
        assertTrue(context.markBasis[1] > 0.0)
        assertEquals(0.01, context.crossAssetReturn1[1], 1e-9)
        assertEquals(51.0 / 50.5 - 1.0, context.crossAssetReturn1[2], 1e-9)
    }
    @Test
    fun crossAssetReturnsDoNotBridgeMissingCandleIntervals() {
        val primary = (0 until 41).map { index ->
            val price = 100.0 + index
            Candle(
                openTime = index * 300_000L,
                open = price,
                high = price + 1.0,
                low = price - 1.0,
                close = price + 0.5,
                volume = 10.0,
                closeTime = (index + 1) * 300_000L - 1L
            )
        }
        val paired = primary.filterIndexed { index, _ -> index != 20 }

        val context = MobileContextBuilder.build(
            candles = primary,
            asset = "BTC",
            fundingRows = emptyList(),
            openInterestRows = emptyList(),
            newsRows = emptyList(),
            otherAssetCandles = paired
        )

        assertEquals(0.0, context.crossAssetReturn1[22], 0.0)
        assertEquals(0.0, context.crossAssetReturn12[22], 0.0)
        assertEquals(0.0, context.crossAssetCorrelation20[22], 0.0)
    }


    @Test
    fun contextUsesOnlyObservationsAvailableByPrimaryCandleClose() {
        val primary = listOf(
            Candle(1_000L, 100.0, 101.0, 99.0, 100.0, 10.0, 1_999L),
            Candle(2_000L, 100.0, 102.0, 99.0, 101.0, 12.0, 2_999L),
            Candle(3_000L, 101.0, 103.0, 100.0, 102.0, 14.0, 3_999L)
        )
        val news = listOf(
            NewsHeadline("future", "feed", "Not yet published", "https://example.com", 2_500L, "BTC", 1.0)
        )
        val paired = primary.map { candle ->
            candle.copy(
                open = candle.open / 2.0,
                high = candle.high / 2.0,
                low = candle.low / 2.0,
                close = candle.close / 2.0
            )
        }

        val context = MobileContextBuilder.build(
            primary, "BTC", emptyList(), emptyList(), news, paired
        )

        assertEquals(0.0, context.newsCount1h[0], 0.0)
        assertEquals(0.0, context.newsCount1h[1], 0.0)
        assertEquals(ln(2.0), context.newsCount1h[2], 1e-9)
        assertEquals(0.0, context.crossAssetReturn1[0], 0.0)
        assertEquals(0.01, context.crossAssetReturn1[1], 1e-9)

        val changedFuture = paired.mapIndexed { index, candle ->
            if (index <= 1) candle else candle.copy(
                open = candle.open * 10.0,
                high = candle.high * 10.0,
                low = candle.low * 10.0,
                close = candle.close * 10.0
            )
        }
        val unchangedPrefix = MobileContextBuilder.build(
            primary, "BTC", emptyList(), emptyList(), emptyList(), changedFuture
        )
        assertEquals(context.crossAssetReturn1[1], unchangedPrefix.crossAssetReturn1[1], 0.0)
    }

}

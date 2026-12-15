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

        assertEquals(122.5 / 121.5 - 1.0, context.crossAssetReturn1[22], 1e-12)
        assertEquals(0.0, context.crossAssetReturn12[22], 0.0)
        assertEquals(0.0, context.crossAssetCorrelation20[22], 0.0)
        // At index 40, the nominal 20-return window starts at 21, but its
        // first return needs the missing paired candle at index 20 as a base.
        // The feature must remain unavailable rather than bridge that gap.
        assertEquals(0.0, context.crossAssetCorrelation20[40], 0.0)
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
        assertEquals(ln(2.0), context.newsCount1h[1], 1e-9)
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


    @Test
    fun futureExternalObservationsDoNotChangeEarlierReplayFeatures() {
        val hour = 3_600_000L
        val primary = listOf(
            Candle(0L, 100.0, 101.0, 99.0, 100.0, 10.0, hour - 1L),
            Candle(hour, 100.0, 102.0, 99.0, 101.0, 12.0, 2L * hour - 1L),
            Candle(2L * hour, 101.0, 103.0, 100.0, 102.0, 14.0, 3L * hour - 1L)
        )
        val funding = listOf(FundingObservation(hour + hour / 2L, 0.0003, 101.5))
        val openInterest = listOf(
            OpenInterestObservation(hour / 2L, 100.0, 100.0),
            OpenInterestObservation(hour + hour / 2L, 150.0, 150.0),
            OpenInterestObservation(2L * hour + hour / 2L, 900.0, 900.0)
        )
        val news = listOf(
            NewsHeadline("future-news", "feed", "Future event", "https://example.com",
                hour + hour / 2L, "BTC", 0.8)
        )

        val context = MobileContextBuilder.build(
            primary, "BTC", funding, openInterest, news
        )

        assertEquals(0.0, context.fundingRate[0], 0.0)
        assertEquals(0.0003, context.fundingRate[1], 0.0)
        assertEquals(0.0, context.newsCount1h[0], 0.0)
        assertEquals(ln(2.0), context.newsCount1h[1], 1e-9)
        assertEquals(0.0, context.openInterestChange1h[0], 0.0)
        assertEquals(0.5, context.openInterestChange1h[1], 1e-9)

        val changedFuture = MobileContextBuilder.build(
            primary, "BTC",
            funding + FundingObservation(3L * hour + hour / 2L, 0.9, 999.0),
            openInterest + OpenInterestObservation(3L * hour + hour / 2L, 9_000.0, 9_000.0),
            news + NewsHeadline("later-news", "feed", "Later event", "https://example.com",
                3L * hour + hour / 2L, "BTC", -0.9)
        )
        assertEquals(context.fundingRate[1], changedFuture.fundingRate[1], 0.0)
        assertEquals(context.openInterestChange1h[1], changedFuture.openInterestChange1h[1], 0.0)
        assertEquals(context.newsSentiment1h[1], changedFuture.newsSentiment1h[1], 0.0)
    }


    @Test
    fun openInterestChangeDoesNotCompareAgainstAnAncientLagObservation() {
        val hour = 3_600_000L
        val candles = listOf(
            Candle(3L * hour, 100.0, 101.0, 99.0, 100.0, 10.0, 4L * hour - 1L),
            Candle(4L * hour, 100.0, 102.0, 99.0, 101.0, 12.0, 5L * hour - 1L)
        )
        val context = MobileContextBuilder.build(
            candles = candles,
            asset = "BTC",
            fundingRows = emptyList(),
            openInterestRows = listOf(
                OpenInterestObservation(hour, 100.0, 100.0),
                OpenInterestObservation(4L * hour + hour / 2L, 150.0, 150.0)
            ),
            newsRows = emptyList()
        )

        assertTrue(context.openInterestAvailable.last())
        assertEquals(0.0, context.openInterestChange1h.last(), 0.0)
    }

    @Test
    fun openInterestAvailabilityDistinguishesMissingFreshAndStaleCache() {
        val hour = 3_600_000L
        val candles = listOf(
            Candle(0L, 100.0, 101.0, 99.0, 100.0, 10.0, hour - 1L),
            Candle(hour, 100.0, 102.0, 99.0, 101.0, 12.0, 2L * hour - 1L),
            Candle(3L * hour, 101.0, 103.0, 100.0, 102.0, 14.0, 4L * hour - 1L)
        )
        val context = MobileContextBuilder.build(
            candles = candles,
            asset = "BTC",
            fundingRows = emptyList(),
            openInterestRows = listOf(
                OpenInterestObservation(hour + hour / 2L, 150.0, 150.0)
            ),
            newsRows = emptyList()
        )

        assertEquals(false, context.openInterestAvailable[0])
        assertEquals(true, context.openInterestAvailable[1])
        assertEquals(false, context.openInterestAvailable[2])
    }

    @Test
    fun crossAssetEmaRestartsAfterEarlierHistoryGap() {
        val hour = 3_600_000L
        fun series(preGapPrice: Double): List<Candle> = (0 until 24).map { index ->
            val openTime = when {
                index < 2 -> index * hour
                else -> (index + 1L) * hour
            }
            val price = if (index < 2) preGapPrice + index else 100.0 + index * 0.25
            Candle(
                openTime = openTime,
                open = price,
                high = price + 1.0,
                low = price - 1.0,
                close = price + 0.5,
                volume = 10.0,
                closeTime = openTime + hour - 1L
            )
        }
        val primary = series(200.0)
        val lowPreGap = MobileContextBuilder.build(
            primary, "BTC", emptyList(), emptyList(), emptyList(), series(20.0)
        )
        val highPreGap = MobileContextBuilder.build(
            primary, "BTC", emptyList(), emptyList(), emptyList(), series(20_000.0)
        )

        assertTrue(lowPreGap.crossAssetEma20Distance.last().isFinite())
        assertEquals(
            lowPreGap.crossAssetEma20Distance.last(),
            highPreGap.crossAssetEma20Distance.last(),
            1e-12
        )
    }

    @Test
    fun exactDuplicateFundingRowsDoNotReweightModelContextFeatures() {
        val hour = 3_600_000L
        val candles = listOf(
            Candle(0L, 100.0, 101.0, 99.0, 100.0, 10.0, hour - 1L),
            Candle(hour, 100.0, 102.0, 99.0, 101.0, 12.0, 2L * hour - 1L),
            Candle(2L * hour, 101.0, 103.0, 100.0, 102.0, 14.0, 3L * hour - 1L)
        )
        val funding = listOf(
            FundingObservation(30L * 60_000L, 0.001, 100.0),
            FundingObservation(90L * 60_000L, 0.002, 101.0),
            FundingObservation(150L * 60_000L, 0.003, 102.0)
        )
        val original = MobileContextBuilder.build(
            candles, "BTC", funding, emptyList(), emptyList()
        )
        val withOverlapDuplicate = MobileContextBuilder.build(
            candles, "BTC", funding + funding[0], emptyList(), emptyList()
        )

        assertEquals(original.fundingRate.last(), withOverlapDuplicate.fundingRate.last(), 0.0)
        assertEquals(original.fundingZScore.last(), withOverlapDuplicate.fundingZScore.last(), 0.0)
    }


    @Test
    fun newsIdsDeduplicateAndAssetTagsIgnoreSurroundingWhitespace() {
        val candles = listOf(
            Candle(1_000L, 100.0, 101.0, 99.0, 100.0, 10.0, 1_299L),
            Candle(2_000L, 100.0, 102.0, 99.0, 101.0, 12.0, 2_299L),
            Candle(3_000L, 101.0, 103.0, 100.0, 102.0, 14.0, 3_299L)
        )
        val news = listOf(
            NewsHeadline("same-id", "feed", "Bitcoin update", "https://example.com/a",
                2_000L, "BTC", 0.8)
        )
        val once = MobileContextBuilder.build(candles, "BTC", emptyList(), emptyList(), news)
        val duplicated = MobileContextBuilder.build(
            candles, "BTC", emptyList(), emptyList(), news + news
        )
        assertEquals(once.newsCount1h.last(), duplicated.newsCount1h.last(), 0.0)
        assertEquals(once.newsSentiment1h.last(), duplicated.newsSentiment1h.last(), 0.0)
        val spacedAssetTags = news.map { it.copy(assets = "BTC, ETH") }
        val ethContext = MobileContextBuilder.build(
            candles, "ETH", emptyList(), emptyList(), spacedAssetTags
        )
        assertEquals(ln(2.0), ethContext.newsCount1h.last(), 1e-9)
        assertEquals(0.8, ethContext.newsSentiment1h.last(), 0.0)
    }


    @Test
    fun fundingRateRemainsUsableWhenHistoricalMarkPriceIsUnavailable() {
        val candle = Candle(
            openTime = 0L,
            open = 100.0,
            high = 102.0,
            low = 99.0,
            close = 101.0,
            volume = 10.0,
            closeTime = 3_599_999L
        )
        val context = MobileContextBuilder.build(
            candles = listOf(candle),
            asset = "BTC",
            fundingRows = listOf(FundingObservation(1_000L, 0.0004, 0.0)),
            openInterestRows = emptyList(),
            newsRows = emptyList()
        )
        assertEquals(0.0004, context.fundingRate.single(), 0.0)
        assertEquals(0.0, context.markBasis.single(), 0.0)
        assertEquals(false, context.openInterestAvailable.single())
    }
}

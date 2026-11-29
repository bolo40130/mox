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
        assertEquals(0.0, context.crossAssetReturn1[1], 0.0)
        assertEquals(0.01, context.crossAssetReturn1[2], 1e-9)
    }
}

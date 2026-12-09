package com.moxquant.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalMarketStoreInstrumentedTest {
    @Test
    fun replayPricePairPersistsMatchingTradeAndMarkRows() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val local = LocalMarketStore(context)
        val symbol = "REPLAYPAIRTEST"
        val interval = "1h"
        val openTime = 1_800_000L
        val closeTime = openTime + 3_599_999L
        val trade = Candle(openTime, 100.0, 105.0, 98.0, 103.0, 12.0, closeTime)
        val mark = Candle(openTime, 100.5, 104.5, 98.5, 102.5, 0.0, closeTime)

        local.saveReplayPricePair(symbol, interval, listOf(trade), listOf(mark))

        assertEquals(listOf(trade), local.loadAllCandles(symbol, interval))
        assertEquals(
            listOf(mark),
            local.loadMarkPriceCandles(symbol, interval, openTime, closeTime)
        )
    }
}

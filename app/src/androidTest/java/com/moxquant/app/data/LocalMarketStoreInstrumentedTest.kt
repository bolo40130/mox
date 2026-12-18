package com.moxquant.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalMarketStoreInstrumentedTest {
    @Test
    fun validatedReplayFundingBatchPersistsEverySymbol() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val local = LocalMarketStore(context)
        val btc = listOf(FundingObservation(1_700_000_000_000L, 0.0001, 50_000.0))
        val eth = listOf(FundingObservation(1_700_000_000_000L, -0.0002, 2_500.0))

        local.saveReplayFundingBatch(mapOf("BTCUSDT" to btc, "ETHUSDT" to eth))

        assertEquals(btc, local.loadFunding("BTCUSDT").filter { it.fundingTime == btc.single().fundingTime })
        assertEquals(eth, local.loadFunding("ETHUSDT").filter { it.fundingTime == eth.single().fundingTime })
    }

    @Test
    fun olderTickerSnapshotCannotOverwriteNewerExchangeMarkTimestamp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val local = LocalMarketStore(context)
        val symbol = "TICKERMONOTONICTEST"
        val newer = MarketTicker(
            symbol, 101.0, 1.0, 105.0, 95.0, 1_000_000.0,
            100.5, 100.4, 0.0001, 500.0, 2.0, 1_800_000_000_000L
        )
        val older = newer.copy(
            lastPrice = 99.0, markPrice = 98.5, updatedAt = newer.updatedAt - 1_000L
        )

        local.saveTicker(newer)
        local.saveTicker(older)

        assertEquals(newer, local.loadTicker(symbol))
    }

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

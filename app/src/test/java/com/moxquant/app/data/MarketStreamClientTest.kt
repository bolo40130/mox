package com.moxquant.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketStreamClientTest {
    @Test
    fun queuedUpdateFromPreviousSocketIsDiscardedAfterReconnect() {
        val oldSocket = Any()
        val newSocket = Any()
        val callback = Any()

        assertFalse(
            shouldDeliverMarketStreamUpdate(
                active = true,
                currentSocket = newSocket,
                sourceSocket = oldSocket,
                currentCallback = callback,
                sourceCallback = callback
            )
        )
    }

    @Test
    fun queuedUpdateIsDiscardedWhenCallbackHasBeenReplaced() {
        val socket = Any()
        val oldCallback = Any()
        val newCallback = Any()

        assertFalse(
            shouldDeliverMarketStreamUpdate(
                active = true,
                currentSocket = socket,
                sourceSocket = socket,
                currentCallback = newCallback,
                sourceCallback = oldCallback
            )
        )
    }

    @Test
    fun queuedUpdateIsDiscardedAfterStreamStops() {
        val socket = Any()
        val callback = Any()

        assertFalse(
            shouldDeliverMarketStreamUpdate(
                active = false,
                currentSocket = socket,
                sourceSocket = socket,
                currentCallback = callback,
                sourceCallback = callback
            )
        )
    }

    @Test
    fun markPriceFreshnessUsesExchangeEventTimeAndRejectsMissingTimestamp() {
        assertTrue(markPriceEventTimestamp(50_000.0, 1_700_000_000_000L) == 1_700_000_000_000L)
        assertTrue(markPriceEventTimestamp(50_000.0, 0L) == null)
        assertTrue(markPriceEventTimestamp(null, 1_700_000_000_000L) == null)
        assertTrue(markPriceEventTimestamp(Double.NaN, 1_700_000_000_000L) == null)
    }

    @Test
    fun delayedMarkPriceEventCannotRegressFreshnessOrReplaceNewerMark() {
        assertTrue(isNewerMarkPriceUpdate(1_700_000_000_100L, 50_000.0, 1_700_000_000_100L))
        assertTrue(!isNewerMarkPriceUpdate(1_700_000_000_100L, 49_000.0, 1_700_000_000_000L))
        assertTrue(!isNewerMarkPriceUpdate(1_700_000_000_100L, 49_000.0, 0L))
    }

    @Test
    fun markPriceStreamInvalidatesPreviouslyCachedOrderBookSpread() {
        assertTrue(spreadAfterMarkPriceStreamUpdate(3.5, 50_000.0, 1_700_000_000_000L) == null)
        assertTrue(spreadAfterMarkPriceStreamUpdate(3.5, 50_000.0, 0L) == 3.5)
        assertTrue(spreadAfterMarkPriceStreamUpdate(null, 50_000.0, 1_700_000_000_000L) == null)
    }

    @Test
    fun currentSocketAndCallbackMayReceiveTheirQueuedUpdate() {
        val socket = Any()
        val callback = Any()

        assertTrue(
            shouldDeliverMarketStreamUpdate(
                active = true,
                currentSocket = socket,
                sourceSocket = socket,
                currentCallback = callback,
                sourceCallback = callback
            )
        )
    }
}

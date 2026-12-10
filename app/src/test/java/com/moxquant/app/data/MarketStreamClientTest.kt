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

package com.moxquant.app.data

import org.junit.Assert.assertTrue
import org.junit.Test

class MarketModelsTest {
    @Test
    fun marketScreenStartsInCacheOfflineStateUntilLiveDataArrives() {
        assertTrue(MarketScreenState().isOffline)
    }
}

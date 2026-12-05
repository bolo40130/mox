package com.moxquant.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PaperTradingStoreInstrumentedTest {
    private lateinit var store: PaperTradingStore
    private val databaseName = "mox-paper.db"

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(databaseName)
        store = PaperTradingStore(context)
    }

    @After
    fun tearDown() {
        store.close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(databaseName)
    }

    @Test
    fun fundingEventIsBookedOnlyOnceForAnOpenPosition() {
        val now = System.currentTimeMillis() - 120_000L
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 2.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0
            )
        )
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.90,
            price = 50_000.0,
            sourceOpenTime = now,
            marketTimeMillis = now + 1L
        )
        assertTrue(opened.executed)
        val position = store.positions().single()
        val event = FundingObservation(now + 2_000L, 0.001, 50_000.0)

        val firstPayment = store.applyFunding("BTCUSDT", listOf(event), 50_000.0)
        val cashAfterFirst = requireNotNull(store.account()).cash
        val secondPayment = store.applyFunding("BTCUSDT", listOf(event), 50_000.0)

        assertEquals(-position.quantity * 50_000.0 * 0.001, firstPayment, 1e-8)
        assertEquals(0.0, secondPayment, 1e-8)
        assertEquals(cashAfterFirst, requireNotNull(store.account()).cash, 1e-8)
    }

    @Test
    fun accountResetAdvancesGenerationAndDisablesAutomation() {
        store.createAccount(10_000.0)
        store.setAutoEnabled(true, "BTCUSDT")
        val previousGeneration = requireNotNull(store.accountGeneration())
        val previousCheckpoint = requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime

        store.resetAccount(12_000.0)

        assertTrue(requireNotNull(store.accountGeneration()) > previousGeneration)
        assertFalse(
            store.advanceReplayCheckpoint(
                previousCheckpoint, previousCheckpoint + 3_600_000L, previousGeneration
            )
        )
        assertFalse(requireNotNull(store.account()).autoEnabled)
        assertEquals(12_000.0, requireNotNull(store.account()).cash, 1e-8)
        assertTrue(store.positions().isEmpty())
    }

    @Test
    fun blockedReplayCheckpointCannotBeAdvancedByGenericWatermarkUpdate() {
        store.createAccount(10_000.0)
        val generation = requireNotNull(store.accountGeneration())
        val checkpoint = requireNotNull(store.replayCheckpoint())

        assertTrue(store.markReplayBlocked(checkpoint.lastProcessedMarketTime, generation))
        assertFalse(
            store.advanceReplayCheckpoint(
                checkpoint.lastProcessedMarketTime,
                checkpoint.lastProcessedMarketTime + 3_600_000L,
                generation
            )
        )
        assertEquals("BLOCKED", requireNotNull(store.replayCheckpoint()).status)
    }
}

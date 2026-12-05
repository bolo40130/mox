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
        val staleSettlement = runCatching {
            store.settleMarketCycle(
                markPrices = mapOf("BTCUSDT" to 50_000.0),
                fundingRowsBySymbol = emptyMap(),
                expectedAccountGeneration = previousGeneration
            )
        }.exceptionOrNull()
        assertTrue(staleSettlement is IllegalStateException)
        assertFalse(requireNotNull(store.account()).autoEnabled)
        assertEquals(12_000.0, requireNotNull(store.account()).cash, 1e-8)
        assertTrue(store.positions().isEmpty())
    }

    @Test
    fun interiorFundingEventForCarriedPositionRejectsAmbiguousOhlcReplay() {
        val frameOpen = System.currentTimeMillis() + 5_000L
        val frameClose = frameOpen + 3_599_999L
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
        store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.90,
            price = 50_000.0, sourceOpenTime = frameOpen,
            marketTimeMillis = frameOpen + 1L
        )
        val candle = Candle(
            openTime = frameOpen, open = 50_000.0, high = 50_100.0,
            low = 49_900.0, close = 50_050.0, volume = 10.0,
            closeTime = frameClose
        )
        val frame = SynchronizedReplayFrame(
            openTime = frameOpen,
            closeTime = frameClose,
            tradeCandles = mapOf("BTCUSDT" to candle),
            markCandles = mapOf("BTCUSDT" to candle),
            fundingEventsBySymbol = mapOf(
                "BTCUSDT" to listOf(FundingObservation(frameOpen + 1_800_000L, 0.001, 50_000.0))
            )
        )
        val cashBefore = requireNotNull(store.account()).cash

        val failure = runCatching { store.settleReplayFrame(frame) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals(cashBefore, requireNotNull(store.account()).cash, 1e-8)
        assertEquals(1, store.positions().size)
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

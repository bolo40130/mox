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
    fun staleWorkerCannotOverwriteStatusAfterAccountReset() {
        store.createAccount(10_000.0)
        val oldGeneration = requireNotNull(store.accountGeneration())
        store.recordAutomationStarted(expectedAccountGeneration = oldGeneration)

        store.resetAccount(12_000.0)
        store.recordAutomationFailure(
            "Stale worker failure",
            expectedAccountGeneration = oldGeneration
        )
        store.recordAutomationSucceeded(expectedAccountGeneration = oldGeneration)

        assertEquals(null, store.automationStatus())
    }

    @Test
    fun staleWorkerCannotSettleMarketCycleAfterAccountReset() {
        store.createAccount(10_000.0)
        val oldGeneration = requireNotNull(store.accountGeneration())

        store.resetAccount(12_000.0)
        var rejected = false
        try {
            store.settleMarketCycle(
                markPrices = mapOf("BTCUSDT" to 50_000.0),
                fundingRowsBySymbol = mapOf("BTCUSDT" to emptyList()),
                marketTimeMillis = System.currentTimeMillis() + 60_000L,
                expectedAccountGeneration = oldGeneration
            )
        } catch (_: IllegalStateException) {
            rejected = true
        }

        assertTrue("A worker from the previous account generation must be rejected.", rejected)
        assertEquals(12_000.0, requireNotNull(store.account()).cash, 0.0)
        assertTrue(store.positions().isEmpty())
        assertTrue(store.trades().isEmpty())
    }

    @Test
    fun stalePositionMutationCannotAppendBehindLatestPositionEvent() {
        store.createAccount(10_000.0)
        val openedAt = System.currentTimeMillis() + 60_000L
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.90,
            price = 50_000.0,
            sourceOpenTime = openedAt - 1_000L,
            marketTimeMillis = openedAt,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)
        val originalPosition = requireNotNull(store.positions().singleOrNull())
        val originalCash = requireNotNull(store.account()).cash

        val staleEventTime = openedAt - 10_000L
        var rejected = false
        try {
            store.executeForecast(
                symbol = "BTCUSDT",
                signal = "EXIT",
                probabilityUp = 0.50,
                price = 49_000.0,
                sourceOpenTime = staleEventTime - 1_000L,
                marketTimeMillis = staleEventTime,
                expectedReturn = 0.0, spreadBps = 0.0
            )
        } catch (_: IllegalStateException) {
            rejected = true
        }

        assertTrue("A delayed position mutation must not move event history backwards.", rejected)
        assertEquals(originalPosition, store.positions().single())
        assertEquals(originalCash, requireNotNull(store.account()).cash, 0.0)
        assertEquals(1, store.trades().size)
    }

    @Test
    fun automationWorkerStatusPersistsFailureAndClearsAfterSuccess() {
        store.createAccount(10_000.0)

        store.recordAutomationStarted(1_000L)
        store.recordAutomationFailure("Historical mark-price data is missing.", 2_000L)
        val failed = requireNotNull(store.automationStatus())
        assertEquals("RETRYING", failed.status)
        assertEquals(1_000L, failed.lastAttemptAt)
        assertEquals(1, failed.consecutiveFailures)
        assertEquals("Historical mark-price data is missing.", failed.lastError)

        store.recordAutomationStarted(3_000L)
        store.recordAutomationSucceeded(4_000L)
        val recovered = requireNotNull(store.automationStatus())
        assertEquals("SUCCEEDED", recovered.status)
        assertEquals(4_000L, recovered.lastSuccessAt)
        assertEquals(0, recovered.consecutiveFailures)
        assertEquals(null, recovered.lastError)

        store.recordAutomationFailure("A later retry failed.", 5_000L)
        store.resetAccount(12_000.0)
        assertEquals(null, store.automationStatus())
    }

    @Test
    fun versionEightMigrationSeedsOnlyTheCurrentPositionSnapshot() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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
        val openedAt = System.currentTimeMillis() + 1_000L
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.90,
            price = 50_000.0,
            sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)

        store.writableDatabase.execSQL("DROP TABLE paper_position_events")
        store.writableDatabase.setVersion(8)
        store.close()
        store = PaperTradingStore(context)

        val snapshot = store.readableDatabase.rawQuery(
            "SELECT event_type,event_time,quantity FROM paper_position_events WHERE symbol='BTCUSDT'",
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            Triple(cursor.getString(0), cursor.getLong(1), cursor.getDouble(2))
        }
        assertEquals("MIGRATION_SNAPSHOT", snapshot.first)
        assertEquals(openedAt + 1L, snapshot.second)
        assertTrue(snapshot.third > 0.0)
    }

    @Test
    fun versionElevenMigrationCarriesLegacyFundingIntoCycleNetPnl() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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
        val openedAt = System.currentTimeMillis() + 1_000L
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.90,
            price = 50_000.0,
            sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)

        val fundingTime = openedAt + 3_600_000L
        val bookedFunding = store.applyFunding(
            "BTCUSDT",
            listOf(FundingObservation(fundingTime, 0.001, 50_000.0)),
            50_000.0
        )
        assertTrue(bookedFunding < 0.0)

        // Recreate the v11 schema state: the active position and funding audit
        // rows exist, but the v12 cycle table has not been introduced yet.
        store.writableDatabase.execSQL("DROP TABLE paper_position_cycles")
        store.writableDatabase.setVersion(11)
        store.close()
        store = PaperTradingStore(context)

        val migratedCycle = store.readableDatabase.rawQuery(
            "SELECT net_pnl,gross_realized_pnl,fees,funding_pnl,is_complete " +
                "FROM paper_position_cycles WHERE symbol='BTCUSDT' AND closed_at IS NULL",
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            doubleArrayOf(
                cursor.getDouble(0), cursor.getDouble(1), cursor.getDouble(2),
                cursor.getDouble(3), cursor.getInt(4).toDouble()
            )
        }
        assertEquals(bookedFunding, migratedCycle[3], 1e-8)
        assertEquals(
            migratedCycle[1] - migratedCycle[2] + migratedCycle[3],
            migratedCycle[0],
            1e-8
        )
        assertEquals(0.0, migratedCycle[4], 0.0)
    }

    @Test
    fun applyFundingRejectsDuplicateTimestampsBeforeWritingLedgerRows() {
        store.createAccount(10_000.0)
        val cashBefore = requireNotNull(store.account()).cash
        val fundingTime = System.currentTimeMillis() + 1_000L
        val event = FundingObservation(fundingTime, 0.001, 50_000.0)

        assertThrows(IllegalArgumentException::class.java) {
            store.applyFunding(
                "BTCUSDT",
                listOf(event, event.copy(fundingRate = -0.001)),
                50_000.0
            )
        }

        assertEquals(cashBefore, requireNotNull(store.account()).cash, 0.0)
        val paymentCount = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_funding_payments WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        val cursorCount = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_funding_cursors WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(0, paymentCount)
        assertEquals(0, cursorCount)
    }

    @Test
    fun openBoundaryFundingIsOrderedBeforeSubsequentRiskExit() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 2.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                stopLossPercent = 1.0
            )
        )
        val openedAt = System.currentTimeMillis() + 1_000L
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.90,
            price = 50_000.0,
            sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)

        val fundingTime = openedAt + 3_600_000L
        val payment = store.applyFunding(
            "BTCUSDT",
            listOf(FundingObservation(fundingTime, 0.001, 50_000.0)),
            50_000.0,
            eventOrder = 10
        )
        assertTrue(payment < 0.0)
        val stopped = store.closeStopLossPositions(
            markPrices = mapOf("BTCUSDT" to 49_000.0),
            spreadBpsBySymbol = mapOf("BTCUSDT" to 0.0),
            marketTimeMillis = fundingTime,
            forcedStopPrices = mapOf("BTCUSDT" to 49_000.0),
            recordSnapshot = false,
            positionEventOrder = 20
        )
        assertEquals(listOf("BTCUSDT"), stopped)
        val completedCycle = store.readableDatabase.rawQuery(
            "SELECT net_pnl,funding_pnl,closed_at,close_reason FROM paper_position_cycles " +
                "WHERE symbol='BTCUSDT'",
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            listOf(cursor.getDouble(0), cursor.getDouble(1),
                cursor.getLong(2).toDouble()) to cursor.getString(3)
        }
        val fundingBooked = store.readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(payment),0) FROM paper_funding_payments WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getDouble(0) }
        val tradeNet = store.readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(realized_pnl-fee),0) FROM paper_trades WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getDouble(0) }
        assertEquals("STOP_LOSS", completedCycle.second)
        assertEquals(fundingBooked, completedCycle.first[1], 1e-8)
        assertEquals(tradeNet + fundingBooked, completedCycle.first[0], 1e-6)
        assertEquals(fundingTime.toDouble(), completedCycle.first[2], 0.0)

        val orderedEvents = store.readableDatabase.rawQuery(
            "SELECT event_type,event_order FROM paper_position_events " +
                "WHERE symbol='BTCUSDT' AND event_time=? ORDER BY event_order,id",
            arrayOf(fundingTime.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getInt(1))
            }
        }
        assertEquals(listOf("FUNDING" to 10, "STOP_LOSS" to 20), orderedEvents)
        assertTrue(store.positions().isEmpty())
    }

    @Test
    fun fundingBeforeFirstOpenKeepsTheHistoricalFundingSnapshotFlat() {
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
        val fundingTime = System.currentTimeMillis() + 10_000L
        val openTime = fundingTime + 1_000L
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.90,
            price = 50_000.0,
            sourceOpenTime = fundingTime - 3_600_000L,
            marketTimeMillis = openTime,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)

        val payment = store.applyFunding(
            "BTCUSDT",
            listOf(FundingObservation(fundingTime, 0.001, 50_000.0)),
            50_000.0,
            eventOrder = 10
        )
        assertEquals(0.0, payment, 1e-8)
        assertTrue(store.positions().single().accumulatedFunding == 0.0)

        val fundingSnapshot = store.readableDatabase.rawQuery(
            "SELECT quantity FROM paper_position_events " +
                "WHERE symbol='BTCUSDT' AND event_time=? AND event_type='FUNDING'",
            arrayOf(fundingTime.toString())
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getDouble(0)
        }
        assertEquals(0.0, fundingSnapshot, 1e-12)
        val openSnapshot = store.readableDatabase.rawQuery(
            "SELECT quantity FROM paper_position_events " +
                "WHERE symbol='BTCUSDT' AND event_time=? AND event_type='OPEN'",
            arrayOf(openTime.toString())
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getDouble(0)
        }
        assertTrue(openSnapshot > 0.0)
    }

    @Test
    fun closeBoundaryStopLossIsOrderedBeforeFundingAtSameTimestamp() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 2.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                stopLossPercent = 1.0
            )
        )
        val openedAt = System.currentTimeMillis() + 1_000L
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.90,
            price = 50_000.0,
            sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)

        val fundingTime = openedAt + 3_600_000L
        val stopped = store.closeStopLossPositions(
            markPrices = mapOf("BTCUSDT" to 49_000.0),
            spreadBpsBySymbol = mapOf("BTCUSDT" to 0.0),
            marketTimeMillis = fundingTime,
            forcedStopPrices = mapOf("BTCUSDT" to 49_000.0),
            recordSnapshot = false,
            positionEventOrder = 10
        )
        assertEquals(listOf("BTCUSDT"), stopped)
        assertTrue(store.positions().isEmpty())

        val payment = store.applyFunding(
            "BTCUSDT",
            listOf(FundingObservation(fundingTime, 0.001, 49_000.0)),
            49_000.0,
            eventOrder = 20
        )
        assertEquals(0.0, payment, 1e-8)
        val bookedQuantity = store.readableDatabase.rawQuery(
            "SELECT position_quantity FROM paper_funding_payments " +
                "WHERE symbol='BTCUSDT' AND funding_time=?",
            arrayOf(fundingTime.toString())
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getDouble(0)
        }
        assertEquals(0.0, bookedQuantity, 1e-12)
        val orderedEvents = store.readableDatabase.rawQuery(
            "SELECT event_type,event_order FROM paper_position_events " +
                "WHERE symbol='BTCUSDT' AND event_time=? ORDER BY event_order,id",
            arrayOf(fundingTime.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getInt(1))
            }
        }
        assertEquals(listOf("STOP_LOSS" to 10, "FUNDING" to 20), orderedEvents)
        val cycle = store.readableDatabase.rawQuery(
            "SELECT net_pnl,funding_pnl,close_reason FROM paper_position_cycles WHERE symbol='BTCUSDT'",
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            Triple(cursor.getDouble(0), cursor.getDouble(1), cursor.getString(2))
        }
        assertEquals(0.0, cycle.second, 1e-12)
        assertEquals("STOP_LOSS", cycle.third)
        val tradeNet = store.readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(realized_pnl-fee),0) FROM paper_trades WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getDouble(0) }
        assertEquals(tradeNet, cycle.first, 1e-8)
    }

    @Test
    fun fundingEventIsBookedOnlyOnceForAnOpenPosition() {
        val now = System.currentTimeMillis() + 1_000L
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
            marketTimeMillis = now + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)
        val position = store.positions().single()
        val events = listOf(
            FundingObservation(now + 2_000L, 0.001, 50_000.0),
            FundingObservation(now + 3_000L, 0.002, 50_000.0)
        )

        val firstPayment = store.applyFunding("BTCUSDT", events, 50_000.0)
        val cashAfterFirst = requireNotNull(store.account()).cash
        val secondPayment = store.applyFunding("BTCUSDT", events, 50_000.0)

        assertEquals(-position.quantity * 50_000.0 * 0.003, firstPayment, 1e-8)
        assertEquals(0.0, secondPayment, 1e-8)
        assertEquals(cashAfterFirst, requireNotNull(store.account()).cash, 1e-8)
        assertEquals(2, store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_funding_payments WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) })
        assertEquals(3, store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_position_events WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) })
        assertEquals(firstPayment, store.positions().single().accumulatedFunding, 1e-8)
        val cycleFunding = store.readableDatabase.rawQuery(
            "SELECT funding_pnl,net_pnl FROM paper_position_cycles WHERE closed_at IS NULL",
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getDouble(0) to cursor.getDouble(1)
        }
        assertEquals(firstPayment, cycleFunding.first, 1e-8)
        assertEquals(firstPayment, cycleFunding.second, 1e-8)
    }

    @Test
    fun fundingBackfillFailsClosedWhenPositionWasChangedAfterFundingTime() {
        val openedAt = System.currentTimeMillis() + 1_000L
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
            sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)

        val closed = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "FLAT",
            probabilityUp = 0.50,
            price = 50_000.0,
            sourceOpenTime = openedAt + 4_000L,
            marketTimeMillis = openedAt + 5_000L,
            expectedReturn = 0.0, spreadBps = 0.0
        )
        assertTrue(closed.executed)
        assertTrue(store.positions().isEmpty())

        val cashBefore = requireNotNull(store.account()).cash
        val event = FundingObservation(openedAt + 3_000L, 0.001, 50_000.0)
        val failure = runCatching {
            store.applyFunding("BTCUSDT", listOf(event), 50_000.0)
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals(cashBefore, requireNotNull(store.account()).cash, 1e-8)
        val paymentCount = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_funding_payments WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(0, paymentCount)
    }

    @Test
    fun fundingCursorCannotHideAnUnrecordedEventBehindPositionUpdatedAt() {
        val openedAt = System.currentTimeMillis() + 1_000L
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
            sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)
        val positionUpdatedAt = store.readableDatabase.rawQuery(
            "SELECT updated_at FROM paper_positions WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getLong(0) }
        store.writableDatabase.insertWithOnConflict(
            "paper_funding_cursors",
            null,
            android.content.ContentValues().apply {
                put("symbol", "BTCUSDT")
                put("last_funding_time", positionUpdatedAt)
            },
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )

        val cashBefore = requireNotNull(store.account()).cash
        val event = FundingObservation(positionUpdatedAt, 0.001, 50_000.0)
        val failure = runCatching {
            store.applyFunding("BTCUSDT", listOf(event), 50_000.0)
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals(cashBefore, requireNotNull(store.account()).cash, 1e-8)
        val paymentCount = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_funding_payments WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(0, paymentCount)
    }

    @Test
    fun expectedReturnMustAgreeWithSignalDirectionBeforeOpening() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0
            )
        )
        val now = System.currentTimeMillis()
        val bullishWithNegativeReturn = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 50_000.0,
            sourceOpenTime = now,
            expectedReturn = -0.02, spreadBps = 0.0
        )
        val bearishWithPositiveReturn = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "DOWN",
            probabilityUp = 0.05,
            price = 50_000.0,
            sourceOpenTime = now + 1_000L,
            expectedReturn = 0.02, spreadBps = 0.0
        )

        assertFalse(bullishWithNegativeReturn.executed)
        assertFalse(bearishWithPositiveReturn.executed)
        assertTrue(store.positions().isEmpty())
        val decisions = store.decisions()
        assertEquals(2, decisions.size)
        assertTrue(decisions.all { it.action == "HOLD" && it.rationale.contains("costGatePassed=false") })
    }

    @Test
    fun fundingCashOverflowRollsBackPaymentAndCursor() {
        store.createAccount(1.0e308)
        val now = System.currentTimeMillis()
        store.writableDatabase.execSQL(
            """INSERT INTO paper_positions(
                symbol,quantity,average_entry,leverage,isolated_margin,
                accumulated_funding,updated_at
            ) VALUES('BTCUSDT',1.0,1.0,1.0,1.0,0.0,?)""",
            arrayOf(now)
        )
        store.writableDatabase.execSQL(
            """INSERT INTO paper_position_events(
                symbol,event_time,event_order,event_type,quantity,average_entry,
                leverage,isolated_margin,accumulated_funding
            ) VALUES('BTCUSDT',?,0,'OPEN',1.0,1.0,1.0,1.0,0.0)""",
            arrayOf(now)
        )
        store.writableDatabase.execSQL(
            """INSERT INTO paper_position_cycles(
                symbol,direction,opened_at,net_pnl,gross_realized_pnl,
                fees,funding_pnl,is_complete
            ) VALUES('BTCUSDT',1,?,0.0,0.0,0.0,0.0,1)""",
            arrayOf(now)
        )

        val failure = runCatching {
            store.applyFunding(
                symbol = "BTCUSDT",
                rows = listOf(FundingObservation(now + 1L, -1.0e308, 1.0)),
                fallbackMark = 1.0
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals(1.0e308, requireNotNull(store.account()).cash, 0.0)
        val paymentCount = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_funding_payments WHERE symbol='BTCUSDT'", null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        val cursorCount = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_funding_cursors WHERE symbol='BTCUSDT'", null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(0, paymentCount)
        assertEquals(0, cursorCount)
        assertEquals(0.0, store.positions().single().accumulatedFunding, 0.0)
    }

    @Test
    fun executeForecastRejectsInvalidDecisionIdentityBeforeWriting() {
        store.createAccount(10_000.0)
        val now = System.currentTimeMillis()
        val invalidCalls = listOf<() -> Unit>(
            {
                store.executeForecast(
                    symbol = " ", signal = "UP", probabilityUp = 0.9, price = 50_000.0,
                    sourceOpenTime = now, expectedReturn = 0.02, spreadBps = 0.0
                )
            },
            {
                store.executeForecast(
                    symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.9, price = 50_000.0,
                    sourceOpenTime = 0L, expectedReturn = 0.02, spreadBps = 0.0
                )
            },
            {
                store.executeForecast(
                    symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.9, price = 50_000.0,
                    sourceOpenTime = now, positionEventOrder = -1, expectedReturn = 0.02, spreadBps = 0.0
                )
            }
        )

        invalidCalls.forEach { call ->
            assertTrue(
                "Invalid decision identity must be rejected before persistence.",
                runCatching { call() }.exceptionOrNull() is IllegalArgumentException
            )
        }
        assertTrue(store.decisions().isEmpty())
        assertTrue(store.trades().isEmpty())
    }

    @Test
    fun expectedReturnBelowRoundTripCostsDoesNotOpenPosition() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 2.0,
                feesEnabled = true,
                openFeeRate = 0.0007,
                closeFeeRate = 0.0007
            )
        )
        val now = System.currentTimeMillis()
        val execution = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "BULLISH_BIAS",
            probabilityUp = 0.90,
            price = 50_000.0,
            sourceOpenTime = now,
            spreadBps = 10.0,
            expectedReturn = 0.001
        )
        assertFalse(execution.executed)
        assertTrue(store.positions().isEmpty())
        val decision = store.decisions().first()
        assertEquals("HOLD", decision.action)
        assertTrue(decision.rationale.contains("costGatePassed=false"))
        val netReturn = decision.rationale.substringAfter("expectedNetReturn=")
            .substringBefore(";").toDouble()
        assertEquals(-0.0014, netReturn, 1e-12)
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
    fun openingFundingDebitLiquidatesImmediatelyAtTheHistoricalOpeningMark() {
        val frameOpen = System.currentTimeMillis() + 10_000L
        val frameClose = frameOpen + 3_599_999L
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 200.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                maxExposureMultiple = 200.0
            )
        )
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.99,
            price = 50_000.0,
            sourceOpenTime = frameOpen - 2L,
            marketTimeMillis = frameOpen - 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)
        val candle = Candle(
            openTime = frameOpen,
            open = 50_000.0,
            high = 50_000.0,
            low = 50_000.0,
            close = 50_000.0,
            volume = 10.0,
            closeTime = frameClose
        )
        val frame = SynchronizedReplayFrame(
            openTime = frameOpen,
            closeTime = frameClose,
            tradeCandles = mapOf("BTCUSDT" to candle),
            markCandles = mapOf("BTCUSDT" to candle),
            fundingEventsBySymbol = mapOf(
                "BTCUSDT" to listOf(FundingObservation(frameOpen, 0.01, 50_000.0))
            )
        )

        val forced = store.settleReplayFrame(frame, spreadBpsBySymbol = mapOf("BTCUSDT" to 0.0))

        assertEquals(listOf("BTCUSDT"), forced)
        assertTrue(store.positions().isEmpty())
        val liquidation = store.trades().first()
        assertTrue(liquidation.signal.contains("LIQUIDATION"))
        assertEquals(frameOpen, liquidation.createdAt)
        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(
            10_000.0 + summary.realizedPnl + summary.fundingPnl,
            summary.cash,
            1e-8
        )
        assertTrue(summary.fundingPnl < 0.0)
        val cycle = store.readableDatabase.rawQuery(
            "SELECT net_pnl,funding_pnl,close_reason FROM paper_position_cycles WHERE symbol='BTCUSDT'",
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            Triple(cursor.getDouble(0), cursor.getDouble(1), cursor.getString(2))
        }
        assertEquals(summary.fundingPnl, cycle.second, 1e-8)
        assertEquals("LIQUIDATION", cycle.third)
        val cycleTradeNet = store.readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(realized_pnl-fee),0) FROM paper_trades WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getDouble(0) }
        assertEquals(cycleTradeNet + cycle.second, cycle.first, 1e-6)
    }


    @Test
    fun replayUsesSameConservativeIntrabarMaintenanceTierForTriggerAndSettlement() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 5.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                stopLossPercent = null
            )
        )
        val start = System.currentTimeMillis() + 10_000L
        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.99,
            price = 100.0, sourceOpenTime = start,
            marketTimeMillis = start, expectedReturn = 0.20, spreadBps = 0.0
        ).executed)
        val frameOpen = start + 60_000L
        val frameClose = frameOpen + 3_599_999L
        val trade = Candle(
            openTime = frameOpen, open = 100.0, high = 101.0,
            low = 99.0, close = 100.0, volume = 1.0, closeTime = frameClose
        )
        val mark = Candle(
            openTime = frameOpen, open = 100.0, high = 200.0,
            low = 90.0, close = 100.0, volume = 0.0, closeTime = frameClose
        )
        val frame = SynchronizedReplayFrame(
            openTime = frameOpen, closeTime = frameClose,
            tradeCandles = mapOf("BTCUSDT" to trade),
            markCandles = mapOf("BTCUSDT" to mark)
        )
        val tiers = listOf(
            MaintenanceMarginTier(6_000.0, 0.005, 0.0),
            MaintenanceMarginTier(20_000.0, 0.25, 0.0)
        )

        val forced = store.settleReplayFrame(frame, maintenanceTiers = tiers, spreadBpsBySymbol = mapOf("BTCUSDT" to 0.0))

        assertEquals(listOf("BTCUSDT"), forced)
        assertTrue(store.positions().isEmpty())
        assertTrue(store.trades().any { it.signal == "LIQUIDATION" })
    }

    @Test
    fun closeBoundaryFundingDebitLiquidatesAtTheHistoricalFundingMark() {
        val frameOpen = System.currentTimeMillis() + 10_000L
        val frameClose = frameOpen + 3_599_999L
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 200.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                maxExposureMultiple = 200.0
            )
        )
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.99,
            price = 50_000.0,
            sourceOpenTime = frameOpen - 2L,
            marketTimeMillis = frameOpen - 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)
        val candle = Candle(
            openTime = frameOpen,
            open = 50_000.0,
            high = 50_000.0,
            low = 50_000.0,
            close = 50_000.0,
            volume = 10.0,
            closeTime = frameClose
        )
        val frame = SynchronizedReplayFrame(
            openTime = frameOpen,
            closeTime = frameClose,
            tradeCandles = mapOf("BTCUSDT" to candle),
            markCandles = mapOf("BTCUSDT" to candle),
            fundingEventsBySymbol = mapOf(
                "BTCUSDT" to listOf(FundingObservation(frameClose, 0.01, 50_000.0))
            )
        )

        val forced = store.settleReplayFrame(frame, spreadBpsBySymbol = mapOf("BTCUSDT" to 0.0))

        assertEquals(listOf("BTCUSDT"), forced)
        assertTrue(store.positions().isEmpty())
        val liquidation = store.trades().first()
        assertTrue(liquidation.signal.contains("LIQUIDATION"))
        assertEquals(frameClose, liquidation.createdAt)
        val paymentCount = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_funding_payments WHERE symbol='BTCUSDT' AND funding_time=?",
            arrayOf(frameClose.toString())
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(1, paymentCount)
        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(
            10_000.0 + summary.realizedPnl + summary.fundingPnl,
            summary.cash,
            1e-8
        )
        assertTrue(summary.fundingPnl < 0.0)
        val cycle = store.readableDatabase.rawQuery(
            "SELECT net_pnl,funding_pnl,close_reason FROM paper_position_cycles WHERE symbol='BTCUSDT'",
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            Triple(cursor.getDouble(0), cursor.getDouble(1), cursor.getString(2))
        }
        assertEquals(summary.fundingPnl, cycle.second, 1e-8)
        assertEquals("LIQUIDATION", cycle.third)
        val cycleTradeNet = store.readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(realized_pnl-fee),0) FROM paper_trades WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getDouble(0) }
        assertEquals(cycleTradeNet + cycle.second, cycle.first, 1e-6)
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
            marketTimeMillis = frameOpen + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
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
    fun configurableRiskSettingsPersistAndSurviveAccountReset() {
        store.createAccount(10_000.0)
        val configured = PaperTradingSettings(
            positionFraction = 0.25,
            leverage = 3.0,
            feesEnabled = true,
            openFeeRate = 0.10,
            closeFeeRate = 0.10,
            stopLossPercent = 2.5,
            maxExposureMultiple = 4.0,
            drawdownGuardPercent = 8.0
        )

        store.updateSettings(configured)
        assertEquals(configured, store.settings())

        store.resetAccount(12_000.0)
        assertEquals(configured, store.settings())
    }

    @Test
    fun configuredPortfolioExposureLimitBlocksOversizedOrderAtomically() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.20,
                leverage = 10.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                maxExposureMultiple = 1.0
            )
        )

        val failure = runCatching {
            store.executeForecast(
                symbol = "BTCUSDT",
                signal = "UP",
                probabilityUp = 0.95,
                price = 50_000.0,
                sourceOpenTime = System.currentTimeMillis() + 1_000L,
                expectedReturn = 0.25, spreadBps = 0.0
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(store.positions().isEmpty())
        assertTrue(store.trades().isEmpty())
    }

    @Test
    fun configuredDrawdownGuardClosesExistingPositionAtThreshold() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.20,
                leverage = 2.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                drawdownGuardPercent = 5.0
            )
        )
        val openedAt = System.currentTimeMillis() + 1_000L
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 50_000.0,
            sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)
        assertEquals(1, store.positions().size)

        val closedAt = openedAt + 3_600_000L
        val closed = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 40_000.0,
            sourceOpenTime = closedAt,
            markPrices = mapOf("BTCUSDT" to 40_000.0),
            marketTimeMillis = closedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )

        assertTrue(closed.executed)
        assertEquals("SELL", closed.action)
        assertTrue(store.positions().isEmpty())
        assertEquals(2, store.trades().size)
    }

    @Test
    fun riskReducingCloseRemainsAllowedAfterExposureLimitIsLowered() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.20,
                leverage = 10.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                maxExposureMultiple = 200.0
            )
        )
        val openedAt = System.currentTimeMillis() + 1_000L
        val opened = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.95,
            price = 50_000.0, sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)
        assertEquals(1, store.positions().size)

        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.20,
                leverage = 10.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                maxExposureMultiple = 1.0,
                drawdownGuardPercent = 5.0
            )
        )
        val exitTime = openedAt + 3_600_000L
        val closed = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.95,
            price = 40_000.0, sourceOpenTime = exitTime,
            markPrices = mapOf("BTCUSDT" to 40_000.0),
            marketTimeMillis = exitTime + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )

        assertTrue(closed.executed)
        assertEquals("SELL", closed.action)
        assertTrue(store.positions().isEmpty())
    }

    @Test
    fun tenPercentEntryAndExitFeeStressRatesAreAppliedToLedger() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 1.0,
                feesEnabled = true,
                openFeeRate = 0.10,
                closeFeeRate = 0.10,
                drawdownGuardPercent = 1.0
            )
        )
        val openedAt = System.currentTimeMillis() + 1_000L
        val opened = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.95,
            price = 50_000.0, sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)
        assertEquals(100.0, store.trades().first().fee, 1e-6)

        val exitTime = openedAt + 3_600_000L
        val closed = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.95,
            price = 44_000.0, sourceOpenTime = exitTime,
            markPrices = mapOf("BTCUSDT" to 44_000.0),
            marketTimeMillis = exitTime + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )

        assertTrue(closed.executed)
        assertEquals(88.0, store.trades().first().fee, 1e-6)
        assertEquals(188.0, store.trades().sumOf { it.fee }, 1e-6)
        assertTrue(store.positions().isEmpty())
    }

    @Test
    fun savedLeverageAndMarginBudgetDetermineActualOpenedPosition() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 3.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0
            )
        )
        val openedAt = System.currentTimeMillis() + 1_000L

        val execution = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 50_000.0,
            sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )

        assertTrue(execution.executed)
        val position = store.positions().single()
        assertEquals(0.06, position.quantity, 1e-8)
        assertEquals(3.0, position.leverage, 1e-8)
        assertEquals(1_000.0, position.isolatedMargin, 1e-6)
        assertEquals(3_000.0, position.quantity * position.averageEntry, 1e-6)
    }

    @Test
    fun riskSettingsAndReplayEffectiveTimeBoundaryCommitAtomically() {
        store.createAccount(10_000.0)
        val generation = requireNotNull(store.accountGeneration())
        val checkpoint = requireNotNull(store.replayCheckpoint())
        val configured = PaperTradingSettings(
            positionFraction = 0.30,
            leverage = 5.0,
            feesEnabled = true,
            openFeeRate = 0.01,
            closeFeeRate = 0.02,
            stopLossPercent = 3.0,
            maxExposureMultiple = 8.0,
            drawdownGuardPercent = 7.0
        )
        val boundary = checkpoint.lastProcessedMarketTime

        assertTrue(store.updateSettingsAtReplayBoundary(configured, boundary, generation))
        assertEquals(configured, store.settings())
        assertEquals(boundary, requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime)
    }

    @Test
    fun riskSettingsCannotAdvanceCheckpointPastUnreplayedMarketTime() {
        store.createAccount(10_000.0)
        val generation = requireNotNull(store.accountGeneration())
        val checkpoint = requireNotNull(store.replayCheckpoint())
        val original = store.settings()
        val changed = original.copy(leverage = 12.0)

        assertFalse(store.updateSettingsAtReplayBoundary(
            changed, checkpoint.lastProcessedMarketTime + 30L * 60L * 1000L, generation
        ))
        assertEquals(original, store.settings())
        assertEquals(
            checkpoint.lastProcessedMarketTime,
            requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime
        )
    }

    @Test
    fun riskSettingsCannotChangeWhenReplayIsBlockedOrAccountWasReset() {
        store.createAccount(10_000.0)
        val generation = requireNotNull(store.accountGeneration())
        val checkpoint = requireNotNull(store.replayCheckpoint())
        val original = store.settings()
        val changed = original.copy(leverage = 9.0)

        assertTrue(store.markReplayBlocked(checkpoint.lastProcessedMarketTime, generation))
        assertFalse(store.updateSettingsAtReplayBoundary(
            changed, checkpoint.lastProcessedMarketTime + 10_000L, generation
        ))
        assertEquals(original, store.settings())

        store.resetAccount(11_000.0)
        assertFalse(store.updateSettingsAtReplayBoundary(
            changed, System.currentTimeMillis() + 10_000L, generation
        ))
        assertEquals(original, store.settings())
    }

    @Test
    fun automaticTradingRejectsUnsupportedSymbolAndBlockedReplay() {
        store.createAccount(10_000.0)
        val invalidSymbol = runCatching {
            store.setAutoEnabled(true, "DOGEUSDT")
        }.exceptionOrNull()
        assertTrue(invalidSymbol is IllegalArgumentException)
        assertFalse(requireNotNull(store.account()).autoEnabled)

        val generation = requireNotNull(store.accountGeneration())
        val checkpoint = requireNotNull(store.replayCheckpoint())
        assertTrue(store.markReplayBlocked(checkpoint.lastProcessedMarketTime, generation))
        val blockedStart = runCatching {
            store.setAutoEnabled(true, "BTCUSDT")
        }.exceptionOrNull()
        assertTrue(blockedStart is IllegalStateException)
        assertFalse(requireNotNull(store.account()).autoEnabled)
        assertEquals("BLOCKED", requireNotNull(store.replayCheckpoint()).status)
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

    @Test
    fun manualCycleRollsBackFundingAndLedgerWhenOrderOrCheckpointCannotCommit() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.20,
                leverage = 10.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                maxExposureMultiple = 200.0
            )
        )
        val openedAt = System.currentTimeMillis() + 1_000L
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 50_000.0,
            sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)

        // The existing position is now above the deliberately lowered cap.
        // Funding would be booked first, but the attempted add must fail.
        store.updateSettings(store.settings().copy(positionFraction = 1.0, leverage = 200.0, maxExposureMultiple = 1.0))
        val beforeCash = requireNotNull(store.account()).cash
        val beforeCheckpoint = requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime
        val cycleTime = openedAt + 10_000L
        val funding = FundingObservation(cycleTime - 1L, 0.001, 50_000.0)

        val failure = runCatching {
            store.executeManualCycleAtomically(
                symbol = "BTCUSDT",
                signal = "UP",
                probabilityUp = 0.95,
                tradePrice = 50_000.0,
                sourceOpenTime = cycleTime - 2L,
                markPrices = mapOf("BTCUSDT" to 50_000.0),
                markPriceUpdatedAt = mapOf("BTCUSDT" to cycleTime),
                fundingRowsBySymbol = mapOf("BTCUSDT" to listOf(funding)),
                spreadBpsBySymbol = emptyMap(),
                marketTimeMillis = cycleTime,
                maximumMarkAgeMillis = 60_000L,
                expectedReturn = 0.01
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals(beforeCash, requireNotNull(store.account()).cash, 1e-8)
        assertEquals(beforeCheckpoint, requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime)
        val paymentCount = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_funding_payments", null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(0, paymentCount)
        assertEquals(1, store.trades().size)
        assertEquals(1, store.positions().size)
    }

    @Test
    fun fundingIsBookedOnceAcrossPartialAndFullCloseAndSummaryReconciles() {
        val openedAt = System.currentTimeMillis() + 1_000L
        val initialCash = 10_000.0
        store.createAccount(initialCash)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 2.0,
                feesEnabled = true,
                openFeeRate = 0.001,
                closeFeeRate = 0.002
            )
        )
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 50_000.0,
            sourceOpenTime = openedAt,
            marketTimeMillis = openedAt + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)

        // Increase the same long before funding. The add and weighted entry
        // must remain in this one position cycle, with its own opening fee.
        val quantityBeforeAdd = store.positions().single().quantity
        store.updateSettings(store.settings().copy(positionFraction = 0.20))
        val addedAt = openedAt + 1_000L
        val added = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 50_500.0,
            sourceOpenTime = addedAt,
            marketTimeMillis = addedAt + 1L,
            markPrices = mapOf("BTCUSDT" to 50_500.0),
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(added.executed)
        assertTrue(kotlin.math.abs(store.positions().single().quantity) >
            kotlin.math.abs(quantityBeforeAdd))

        val quantityBeforeFunding = store.positions().single().quantity
        val fundingTime = openedAt + 2_000L
        val fundingPayment = store.applyFunding(
            "BTCUSDT",
            listOf(FundingObservation(fundingTime, 0.001, 50_000.0)),
            50_000.0
        )
        assertTrue(fundingPayment < 0.0)
        val cashAfterFunding = requireNotNull(store.account()).cash
        assertEquals(
            initialCash + fundingPayment +
                store.trades().sumOf { it.realizedPnl - it.fee },
            cashAfterFunding,
            1e-8
        )

        // Reduce the target size after funding. The remaining position must retain
        // only its pro-rata funding attribution; cash must not be debited again.
        store.updateSettings(store.settings().copy(positionFraction = 0.05))
        val partialCloseTime = openedAt + 3_000L
        val partial = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 51_000.0,
            sourceOpenTime = partialCloseTime - 1L,
            marketTimeMillis = partialCloseTime,
            markPrices = mapOf("BTCUSDT" to 51_000.0),
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(partial.executed)
        val remaining = store.positions().single()
        assertTrue(kotlin.math.abs(remaining.quantity) < kotlin.math.abs(quantityBeforeFunding))
        assertEquals(
            fundingPayment * kotlin.math.abs(remaining.quantity / quantityBeforeFunding),
            remaining.accumulatedFunding,
            1e-8
        )
        val partialTrade = store.trades().last()
        assertEquals(
            cashAfterFunding,
            requireNotNull(store.account()).cash -
                (partialTrade.realizedPnl - partialTrade.fee),
            1e-8
        )

        val finalCloseTime = openedAt + 4_000L
        val closed = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "FLAT",
            probabilityUp = 0.50,
            price = 52_000.0,
            sourceOpenTime = finalCloseTime - 1L,
            marketTimeMillis = finalCloseTime,
            markPrices = mapOf("BTCUSDT" to 52_000.0),
            expectedReturn = 0.0, spreadBps = 0.0
        )
        assertTrue(closed.executed)
        assertTrue(store.positions().isEmpty())

        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(
            initialCash + summary.realizedPnl + summary.fundingPnl,
            summary.cash,
            1e-8
        )
        assertEquals(fundingPayment, summary.fundingPnl, 1e-8)

        // The entire open -> add -> funded partial reduction -> close sequence
        // must reconcile to one auditable cycle without duplicating funding or fees.
        val cycle = store.readableDatabase.rawQuery(
            "SELECT net_pnl,fees,funding_pnl,closed_at,is_complete " +
                "FROM paper_position_cycles WHERE symbol='BTCUSDT'",
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            doubleArrayOf(
                cursor.getDouble(0), cursor.getDouble(1), cursor.getDouble(2),
                cursor.getLong(3).toDouble(), cursor.getInt(4).toDouble()
            )
        }
        assertEquals(1, store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_position_cycles WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) })
        assertEquals(summary.realizedPnl + summary.fundingPnl, cycle[0], 1e-7)
        assertEquals(summary.fees, cycle[1], 1e-7)
        assertTrue("The add and both exits must produce non-zero audited fees.", cycle[1] > 0.0)
        assertEquals(summary.fundingPnl, cycle[2], 1e-8)
        assertTrue(cycle[3] > 0.0)
        assertEquals(1.0, cycle[4], 0.0)

        assertEquals(
            1,
            store.readableDatabase.rawQuery(
                "SELECT COUNT(*) FROM paper_funding_payments WHERE symbol='BTCUSDT' AND funding_time=?",
                arrayOf(fundingTime.toString())
            ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        )
    }


    @Test
    fun enablingAutomationCannotSkipEvenShortRiskCatchUpForExistingPositions() {
        store.createAccount(10_000.0)
        val now = System.currentTimeMillis()
        val staleCheckpoint = now - 2L * 60_000L
        val execution = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.99,
            price = 50_000.0,
            sourceOpenTime = staleCheckpoint - 3_600_000L,
            marketTimeMillis = staleCheckpoint,
            expectedReturn = 0.50, spreadBps = 0.0
        )
        assertTrue(execution.executed)
        store.writableDatabase.execSQL(
            "UPDATE offline_replay_checkpoint SET last_processed_market_time=? WHERE id=1",
            arrayOf(staleCheckpoint)
        )
        val checkpointBefore = requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime

        val failure = runCatching {
            store.setAutoEnabled(true, "BTCUSDT")
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertFalse(requireNotNull(store.account()).autoEnabled)
        assertEquals(
            checkpointBefore,
            requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime
        )
        assertEquals(1, store.positions().size)
    }

    @Test
    fun synchronizedReplayBatchRollsBackFrameLedgerAndCheckpointTogether() {
        store.createAccount(10_000.0)
        val checkpoint = requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 1.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                stopLossPercent = 1.0
            )
        )
        val opened = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 100.0,
            sourceOpenTime = checkpoint,
            marketTimeMillis = checkpoint + 1L,
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)
        val interval = 3_600_000L
        val openTime = (checkpoint / interval + 1L) * interval
        val closeTime = openTime + interval - 1L
        val candle = Candle(
            openTime = openTime,
            open = 100.0,
            high = 110.0,
            low = 98.0,
            close = 105.0,
            volume = 0.0,
            closeTime = closeTime
        )
        val frame = SynchronizedReplayFrame(
            openTime = openTime,
            closeTime = closeTime,
            tradeCandles = mapOf("BTCUSDT" to candle),
            markCandles = mapOf("BTCUSDT" to candle)
        )
        val snapshotsBefore = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_snapshots", null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }

        val failure = runCatching {
            store.applySynchronizedReplayBatch(
                expectedCheckpointTime = checkpoint,
                endTime = closeTime + 1L,
                intervalMillis = interval,
                symbols = listOf("BTCUSDT"),
                frames = listOf(frame),
                expectedAccountGeneration = requireNotNull(store.accountGeneration())
            ) {
                store.settleReplayFrame(it)
                throw IllegalStateException("Injected failure after frame settlement.")
            }
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals(checkpoint, requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime)
        assertEquals("READY", requireNotNull(store.replayCheckpoint()).status)
        val snapshotsAfter = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_snapshots", null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(snapshotsBefore, snapshotsAfter)
        assertEquals(1, store.positions().size)
        assertEquals(1, store.trades().size)
        val cycleState = store.readableDatabase.rawQuery(
            "SELECT COUNT(*),SUM(CASE WHEN closed_at IS NULL THEN 1 ELSE 0 END) " +
                "FROM paper_position_cycles",
            null
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0) to cursor.getInt(1)
        }
        // The frame attempted a stop-loss close, but its enclosing batch failed.
        // The active cycle, open position and checkpoint must all roll back together.
        assertEquals(1, cycleState.first)
        assertEquals(1, cycleState.second)
    }


    @Test
    fun cashDepositDoesNotEraseDrawdownFromPreAdjustmentPeak() {
        store.createAccount(10_000.0)
        val checkpointTime = requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime
        val peakTime = checkpointTime + 1_000L
        store.writableDatabase.insertOrThrow(
            "paper_snapshots",
            null,
            android.content.ContentValues().apply {
                put("timestamp", peakTime)
                put("equity", 11_000.0)
                put("roi", 0.10)
                put("gross_exposure", 0.0)
            }
        )

        store.adjustCash(500.0, "Deposit after drawdown")

        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(10_500.0, summary.equity, 1e-8)
        assertEquals(0.0, summary.roi, 1e-8)
        assertEquals(10_000.0 / 11_000.0 - 1.0, summary.maxDrawdown, 1e-8)
    }

    @Test
    fun cashDepositCannotHideDrawdownFromAutomaticTradingGuard() {
        store.createAccount(10_000.0)
        // Establish an 11,000 performance-equity peak before the external deposit.
        val peakTime = requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime + 1_000L
        store.writableDatabase.insertOrThrow(
            "paper_snapshots",
            null,
            android.content.ContentValues().apply {
                put("timestamp", peakTime)
                put("equity", 11_000.0)
                put("roi", 0.10)
                put("gross_exposure", 0.0)
            }
        )

        store.adjustCash(10_000.0, "Large external deposit")
        // Raw cash equity is 19,000, but after removing the 10,000 deposit
        // performance equity is only 9,000: an 18.18% drawdown from the peak.
        store.writableDatabase.execSQL("UPDATE paper_account SET cash=19000.0 WHERE id=1")

        val result = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 50_000.0,
            sourceOpenTime = peakTime + 10_000L,
            marketTimeMillis = peakTime + 10_001L,
            expectedReturn = 0.25, spreadBps = 0.0
        )

        assertFalse("A cash deposit must not mask a drawdown beyond the 15% guard.", result.executed)
        assertTrue(result.message.contains("drawdownHalt=true"))
        assertTrue(store.positions().isEmpty())
    }

    @Test
    fun cashWithdrawalDoesNotArtificiallyTriggerDrawdownGuard() {
        store.createAccount(10_000.0)
        val peakTime = requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime + 1_000L
        store.writableDatabase.insertOrThrow(
            "paper_snapshots",
            null,
            android.content.ContentValues().apply {
                put("timestamp", peakTime)
                put("equity", 11_000.0)
                put("roi", 0.10)
                put("gross_exposure", 0.0)
            }
        )

        store.adjustCash(-1_000.0, "External withdrawal")
        // Raw cash is 9,000, but the 1,000 withdrawal is not a trading loss:
        // performance equity remains 10,000, only 9.09% below the 11,000 peak.
        val result = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 50_000.0,
            sourceOpenTime = peakTime + 10_000L,
            marketTimeMillis = peakTime + 10_001L,
            expectedReturn = 0.25, spreadBps = 0.0
        )

        assertTrue("A withdrawal alone must not trigger the 15% drawdown guard.", result.executed)
        assertTrue(store.positions().isNotEmpty())
    }

    @Test
    fun cashDepositIsAuditedAndExcludedFromPerformanceReturn() {
        store.createAccount(10_000.0)

        store.adjustCash(500.0, "Test deposit")

        assertEquals(10_500.0, requireNotNull(store.account()).cash, 1e-8)
        val adjustment = store.cashAdjustments().single()
        assertEquals(500.0, adjustment.amount, 1e-8)
        assertEquals("Test deposit", adjustment.reason)
        assertEquals(10_500.0, adjustment.cashAfter, 1e-8)
        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(10_500.0, summary.equity, 1e-8)
        assertEquals(0.0, summary.roi, 1e-8)
        assertEquals(0.0, summary.maxDrawdown, 1e-8)
    }

    @Test
    fun cashWithdrawalIsAuditedAndDoesNotCreateArtificialLoss() {
        store.createAccount(10_000.0)

        store.adjustCash(-400.0, "Test withdrawal")

        assertEquals(9_600.0, requireNotNull(store.account()).cash, 1e-8)
        assertEquals(-400.0, store.cashAdjustments().single().amount, 1e-8)
        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(0.0, summary.roi, 1e-8)
        assertEquals(0.0, summary.maxDrawdown, 1e-8)
    }

    @Test
    fun cashAdjustmentRejectsInvalidOrNonPositiveResultingBalance() {
        store.createAccount(100.0)

        assertTrue(runCatching { store.adjustCash(0.0, "zero") }.isFailure)
        assertTrue(runCatching { store.adjustCash(Double.NaN, "nan") }.isFailure)
        assertTrue(runCatching { store.adjustCash(-100.0, "empty account") }.isFailure)
        assertTrue(store.cashAdjustments().isEmpty())
        assertEquals(100.0, requireNotNull(store.account()).cash, 1e-8)
    }

    @Test
    fun cashAdjustmentRequiresAutomationDisabledAndNoOpenPositions() {
        store.createAccount(10_000.0)
        store.writableDatabase.execSQL("UPDATE paper_account SET auto_enabled=1 WHERE id=1")
        assertTrue(runCatching { store.adjustCash(100.0, "automation enabled") }.isFailure)
        store.writableDatabase.execSQL("UPDATE paper_account SET auto_enabled=0 WHERE id=1")
        store.writableDatabase.execSQL(
            """INSERT INTO paper_positions(
                symbol,quantity,average_entry,leverage,isolated_margin,
                accumulated_funding,updated_at
            ) VALUES('BTCUSDT',0.01,50000,2,250,0,1000)"""
        )
        assertTrue(runCatching { store.adjustCash(100.0, "position open") }.isFailure)
        assertTrue(store.cashAdjustments().isEmpty())
        assertEquals(10_000.0, requireNotNull(store.account()).cash, 1e-8)
    }

    @Test
    fun resetAccountClearsCashAdjustmentAuditHistory() {
        store.createAccount(10_000.0)
        store.adjustCash(250.0, "Temporary test deposit")

        store.resetAccount(12_000.0)

        assertTrue(store.cashAdjustments().isEmpty())
        assertEquals(12_000.0, requireNotNull(store.account()).cash, 1e-8)
        assertEquals(0.0, requireNotNull(store.summary(emptyMap())).roi, 1e-8)
    }

    @Test
    fun cashAdjustmentInvalidatesWorkersStartedAgainstPreviousAccountGeneration() {
        store.createAccount(10_000.0)
        val oldGeneration = requireNotNull(store.accountGeneration())
        store.recordAutomationStarted(expectedAccountGeneration = oldGeneration)

        store.adjustCash(250.0, "Generation boundary")
        store.recordAutomationFailure(
            "Stale worker failure",
            expectedAccountGeneration = oldGeneration
        )

        assertTrue(requireNotNull(store.accountGeneration()) > oldGeneration)
        assertEquals(null, store.automationStatus())
        assertEquals(10_250.0, requireNotNull(store.account()).cash, 1e-8)
    }

    @Test
    fun cashAdjustmentIsRejectedWhenReplayCheckpointIsBlocked() {
        store.createAccount(10_000.0)
        store.writableDatabase.execSQL(
            "UPDATE offline_replay_checkpoint SET status='BLOCKED' WHERE id=1"
        )

        assertTrue(runCatching { store.adjustCash(100.0, "Replay blocked") }.isFailure)
        assertTrue(store.cashAdjustments().isEmpty())
        assertEquals(10_000.0, requireNotNull(store.account()).cash, 1e-8)
    }


    @Test
    fun partialClosesAccumulateIntoOneCompletedPositionCycle() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.20,
                leverage = 1.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0
            )
        )
        val start = System.currentTimeMillis() + 10_000L
        val opened = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.95,
            price = 100.0, sourceOpenTime = start,
            targetFraction = 0.20, marketTimeMillis = start,
            expectedReturn = 0.10, spreadBps = 0.0
        )
        assertTrue(opened.executed)

        val reduced = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.95,
            price = 110.0, sourceOpenTime = start + 60_000L,
            targetFraction = 0.10,
            markPrices = mapOf("BTCUSDT" to 110.0),
            marketTimeMillis = start + 60_000L,
            expectedReturn = 0.10, spreadBps = 0.0
        )
        assertTrue(reduced.executed)
        assertTrue(store.positions().isNotEmpty())
        assertEquals(0, requireNotNull(store.summary(mapOf("BTCUSDT" to 110.0))).closedCycles)

        val closed = store.executeForecast(
            symbol = "BTCUSDT", signal = "CLOSE", probabilityUp = 0.50,
            price = 120.0, sourceOpenTime = start + 120_000L,
            markPrices = mapOf("BTCUSDT" to 120.0),
            marketTimeMillis = start + 120_000L,
            expectedReturn = 0.0, spreadBps = 0.0
        )
        assertTrue(closed.executed)
        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(1, summary.closedCycles)
        assertEquals(1, summary.winningCycles)
        assertEquals(0, summary.losingCycles)
        assertEquals(1.0, requireNotNull(summary.winRate), 1e-8)
    }

    @Test
    fun reversalClosesOldCycleAndStartsANewIndependentCycle() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 1.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0
            )
        )
        val start = System.currentTimeMillis() + 10_000L
        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.95,
            price = 100.0, sourceOpenTime = start,
            marketTimeMillis = start, expectedReturn = 0.10, spreadBps = 0.0
        ).executed)

        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "DOWN", probabilityUp = 0.05,
            price = 90.0, sourceOpenTime = start + 60_000L,
            markPrices = mapOf("BTCUSDT" to 90.0),
            marketTimeMillis = start + 60_000L, expectedReturn = -0.10, spreadBps = 0.0
        ).executed)
        val afterReverse = requireNotNull(store.summary(mapOf("BTCUSDT" to 90.0)))
        assertEquals(1, afterReverse.closedCycles)
        assertEquals(1, afterReverse.losingCycles)
        assertEquals(0, afterReverse.winningCycles)

        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "CLOSE", probabilityUp = 0.50,
            price = 80.0, sourceOpenTime = start + 120_000L,
            markPrices = mapOf("BTCUSDT" to 80.0),
            marketTimeMillis = start + 120_000L, expectedReturn = 0.0, spreadBps = 0.0
        ).executed)
        val finalSummary = requireNotNull(store.summary(emptyMap()))
        assertEquals(2, finalSummary.closedCycles)
        assertEquals(1, finalSummary.winningCycles)
        assertEquals(1, finalSummary.losingCycles)
        assertEquals(0.5, requireNotNull(finalSummary.winRate), 1e-8)
    }

    @Test
    fun stopLossCompletesThePositionCycleAndCountsItsNetOutcome() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 1.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0,
                stopLossPercent = 1.0
            )
        )
        val start = System.currentTimeMillis() + 10_000L
        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.95,
            price = 100.0, sourceOpenTime = start,
            marketTimeMillis = start, expectedReturn = 0.10, spreadBps = 0.0
        ).executed)

        val stopped = store.closeStopLossPositions(
            markPrices = mapOf("BTCUSDT" to 98.0),
            spreadBpsBySymbol = mapOf("BTCUSDT" to 0.0),
            marketTimeMillis = start + 60_000L
        )
        assertEquals(listOf("BTCUSDT"), stopped)
        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(1, summary.closedCycles)
        assertEquals(1, summary.losingCycles)
        assertEquals(0, summary.winningCycles)
        assertEquals(0.0, requireNotNull(summary.winRate), 1e-8)
    }


    @Test
    fun reversalAllocatesClosingAndOpeningFeesToTheirOwnPositionCycles() {
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 1.0,
                feesEnabled = true,
                openFeeRate = 0.01,
                closeFeeRate = 0.02
            )
        )
        val start = System.currentTimeMillis() + 10_000L
        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.95,
            price = 100.0, sourceOpenTime = start,
            marketTimeMillis = start, expectedReturn = 0.20, spreadBps = 0.0
        ).executed)
        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "DOWN", probabilityUp = 0.05,
            price = 90.0, sourceOpenTime = start + 60_000L,
            markPrices = mapOf("BTCUSDT" to 90.0),
            marketTimeMillis = start + 60_000L, expectedReturn = -0.20, spreadBps = 0.0
        ).executed)
        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "CLOSE", probabilityUp = 0.50,
            price = 80.0, sourceOpenTime = start + 120_000L,
            markPrices = mapOf("BTCUSDT" to 80.0),
            marketTimeMillis = start + 120_000L, expectedReturn = 0.0, spreadBps = 0.0
        ).executed)

        val cycleRows = store.readableDatabase.rawQuery(
            "SELECT net_pnl,fees FROM paper_position_cycles ORDER BY id", null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getDouble(0) to cursor.getDouble(1))
            }
        }
        assertEquals(2, cycleRows.size)
        // Old long: -100 realized, 10 opening fee and 18 closing fee.
        assertEquals(-128.0, cycleRows[0].first, 1e-6)
        assertEquals(28.0, cycleRows[0].second, 1e-6)
        // New short: its own 9.89 opening fee plus the later short closing fee.
        assertEquals(82.4166666667, cycleRows[1].first, 1e-5)
        assertEquals(27.4722222222, cycleRows[1].second, 1e-5)
        val summary = requireNotNull(store.summary(emptyMap()))
        val allCycleNet = store.readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(net_pnl),0) FROM paper_position_cycles",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getDouble(0) }
        assertEquals(summary.realizedPnl + summary.fundingPnl, allCycleNet, 1e-5)
    }

    @Test
    fun versionElevenMigrationExcludesAnAlreadyOpenLegacyCycleFromWinRate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        store.createAccount(10_000.0)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 1.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0
            )
        )
        val start = System.currentTimeMillis() + 10_000L
        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.95,
            price = 100.0, sourceOpenTime = start,
            marketTimeMillis = start, expectedReturn = 0.10, spreadBps = 0.0
        ).executed)

        // Recreate the database boundary immediately before the v12 migration.
        store.writableDatabase.execSQL("DROP TABLE paper_position_cycles")
        store.writableDatabase.execSQL("PRAGMA user_version=11")
        store.close()
        store = PaperTradingStore(context)

        assertTrue(store.account() != null) // Opens the database and runs v11 -> v12.
        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "CLOSE", probabilityUp = 0.50,
            price = 110.0, sourceOpenTime = start + 60_000L,
            markPrices = mapOf("BTCUSDT" to 110.0),
            marketTimeMillis = start + 60_000L, expectedReturn = 0.0, spreadBps = 0.0
        ).executed)

        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(0, summary.closedCycles)
        assertEquals(0, summary.winningCycles)
        assertEquals(0, summary.losingCycles)
        assertEquals(null, summary.winRate)
    }


    @Test
    fun resetAccountClearsCompletedAndOpenPositionCycles() {
        store.createAccount(10_000.0)
        val start = System.currentTimeMillis() + 10_000L
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 1.0,
                feesEnabled = false,
                openFeeRate = 0.0,
                closeFeeRate = 0.0
            )
        )
        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.95,
            price = 100.0, sourceOpenTime = start,
            marketTimeMillis = start, expectedReturn = 0.20, spreadBps = 0.0
        ).executed)
        assertTrue(store.executeForecast(
            symbol = "BTCUSDT", signal = "CLOSE", probabilityUp = 0.50,
            price = 110.0, sourceOpenTime = start + 60_000L,
            markPrices = mapOf("BTCUSDT" to 110.0),
            marketTimeMillis = start + 60_000L, expectedReturn = 0.0, spreadBps = 0.0
        ).executed)
        assertEquals(1, requireNotNull(store.summary(emptyMap())).closedCycles)

        assertTrue(store.executeForecast(
            symbol = "ETHUSDT", signal = "UP", probabilityUp = 0.95,
            price = 2_000.0, sourceOpenTime = start + 120_000L,
            marketTimeMillis = start + 120_000L, expectedReturn = 0.20, spreadBps = 0.0
        ).executed)
        val beforeReset = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_position_cycles", null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(2, beforeReset)

        store.resetAccount(12_000.0)
        val afterReset = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_position_cycles", null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(0, afterReset)
        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(0, summary.closedCycles)
        assertEquals(null, summary.winRate)
        assertTrue(store.positions().isEmpty())
    }

    @Test
    fun liquidationAfterAddsFundingAndPartialReductionReconcilesOnePositionCycle() {
        val start = System.currentTimeMillis() + 10_000L
        val initialCash = 10_000.0
        store.createAccount(initialCash)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 20.0,
                feesEnabled = true,
                openFeeRate = 0.001,
                closeFeeRate = 0.002,
                maxExposureMultiple = 200.0
            )
        )

        val opened = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.99,
            price = 50_000.0, sourceOpenTime = start,
            marketTimeMillis = start + 1L, expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)

        store.updateSettings(store.settings().copy(positionFraction = 0.20))
        val added = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.99,
            price = 50_000.0, sourceOpenTime = start + 1_000L,
            marketTimeMillis = start + 1_001L,
            markPrices = mapOf("BTCUSDT" to 50_000.0),
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(added.executed)
        val quantityAfterAdd = store.positions().single().quantity
        assertTrue(quantityAfterAdd > 0.0)

        val fundingTime = start + 2_000L
        val funding = store.applyFunding(
            "BTCUSDT",
            listOf(FundingObservation(fundingTime, 0.001, 50_000.0)),
            50_000.0
        )
        assertTrue(funding < 0.0)
        assertEquals(funding, store.positions().single().accumulatedFunding, 1e-8)

        store.updateSettings(store.settings().copy(positionFraction = 0.05))
        val partial = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.99,
            price = 50_000.0, sourceOpenTime = start + 3_000L,
            marketTimeMillis = start + 3_001L,
            markPrices = mapOf("BTCUSDT" to 50_000.0),
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(partial.executed)
        val remaining = store.positions().single()
        assertTrue(kotlin.math.abs(remaining.quantity) < quantityAfterAdd)
        assertEquals(
            funding * kotlin.math.abs(remaining.quantity / quantityAfterAdd),
            remaining.accumulatedFunding,
            1e-8
        )

        val forced = store.liquidateBreachedPositions(
            markPrices = mapOf("BTCUSDT" to 30_000.0),
            spreadBpsBySymbol = mapOf("BTCUSDT" to 0.0),
            liquidationFeeRate = 0.005,
            marketTimeMillis = start + 4_000L
        )
        assertEquals(listOf("BTCUSDT"), forced)
        assertTrue(store.positions().isEmpty())

        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(
            initialCash + summary.realizedPnl + summary.fundingPnl,
            summary.cash,
            1e-7
        )
        val cycle = store.readableDatabase.rawQuery(
            "SELECT net_pnl,gross_realized_pnl,fees,funding_pnl,close_reason,is_complete " +
                "FROM paper_position_cycles WHERE symbol='BTCUSDT'",
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            arrayOf(
                cursor.getDouble(0), cursor.getDouble(1), cursor.getDouble(2),
                cursor.getDouble(3), cursor.getString(4), cursor.getInt(5).toDouble()
            )
        }
        assertEquals(1, store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_position_cycles WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) })
        assertEquals(summary.realizedPnl + summary.fundingPnl, cycle[0] as Double, 1e-6)
        assertEquals(
            (cycle[1] as Double) - (cycle[2] as Double) + (cycle[3] as Double),
            cycle[0] as Double,
            1e-6
        )
        assertEquals(summary.fees, cycle[2] as Double, 1e-7)
        assertEquals(summary.fundingPnl, cycle[3] as Double, 1e-8)
        assertEquals("LIQUIDATION", cycle[4])
        assertEquals(1.0, cycle[5] as Double, 0.0)
    }

    @Test
    fun stopLossAfterAddsFundingAndPartialReductionReconcilesOnePositionCycle() {
        val start = System.currentTimeMillis() + 10_000L
        val initialCash = 10_000.0
        store.createAccount(initialCash)
        store.updateSettings(
            PaperTradingSettings(
                positionFraction = 0.10,
                leverage = 5.0,
                feesEnabled = true,
                openFeeRate = 0.001,
                closeFeeRate = 0.002,
                stopLossPercent = 1.0,
                maxExposureMultiple = 200.0
            )
        )

        val opened = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.99,
            price = 50_000.0, sourceOpenTime = start,
            marketTimeMillis = start + 1L, expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(opened.executed)

        store.updateSettings(store.settings().copy(positionFraction = 0.20))
        val added = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.99,
            price = 50_000.0, sourceOpenTime = start + 1_000L,
            marketTimeMillis = start + 1_001L,
            markPrices = mapOf("BTCUSDT" to 50_000.0),
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(added.executed)
        val quantityAfterAdd = store.positions().single().quantity
        assertTrue(quantityAfterAdd > 0.0)

        val fundingTime = start + 2_000L
        val funding = store.applyFunding(
            "BTCUSDT",
            listOf(FundingObservation(fundingTime, 0.001, 50_000.0)),
            50_000.0
        )
        assertTrue(funding < 0.0)
        assertEquals(funding, store.positions().single().accumulatedFunding, 1e-8)

        store.updateSettings(store.settings().copy(positionFraction = 0.05))
        val partial = store.executeForecast(
            symbol = "BTCUSDT", signal = "UP", probabilityUp = 0.99,
            price = 50_000.0, sourceOpenTime = start + 3_000L,
            marketTimeMillis = start + 3_001L,
            markPrices = mapOf("BTCUSDT" to 50_000.0),
            expectedReturn = 0.25, spreadBps = 0.0
        )
        assertTrue(partial.executed)
        val remaining = store.positions().single()
        assertTrue(kotlin.math.abs(remaining.quantity) < quantityAfterAdd)
        assertEquals(
            funding * kotlin.math.abs(remaining.quantity / quantityAfterAdd),
            remaining.accumulatedFunding,
            1e-8
        )

        val stopTime = start + 4_000L
        val stopped = store.closeStopLossPositions(
            markPrices = mapOf("BTCUSDT" to 49_000.0),
            spreadBpsBySymbol = mapOf("BTCUSDT" to 0.0),
            marketTimeMillis = stopTime,
            forcedStopPrices = mapOf("BTCUSDT" to 49_000.0)
        )
        assertEquals(listOf("BTCUSDT"), stopped)
        assertTrue(store.positions().isEmpty())

        val summary = requireNotNull(store.summary(emptyMap()))
        assertEquals(
            initialCash + summary.realizedPnl + summary.fundingPnl,
            summary.cash,
            1e-7
        )
        val cycle = store.readableDatabase.rawQuery(
            "SELECT net_pnl,gross_realized_pnl,fees,funding_pnl,close_reason,is_complete " +
                "FROM paper_position_cycles WHERE symbol='BTCUSDT'",
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            arrayOf(
                cursor.getDouble(0), cursor.getDouble(1), cursor.getDouble(2),
                cursor.getDouble(3), cursor.getString(4), cursor.getInt(5).toDouble()
            )
        }
        assertEquals(1, store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_position_cycles WHERE symbol='BTCUSDT'",
            null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) })
        assertEquals(summary.realizedPnl + summary.fundingPnl, cycle[0] as Double, 1e-6)
        assertEquals(
            (cycle[1] as Double) - (cycle[2] as Double) + (cycle[3] as Double),
            cycle[0] as Double,
            1e-6
        )
        assertEquals(summary.fees, cycle[2] as Double, 1e-7)
        assertEquals(summary.fundingPnl, cycle[3] as Double, 1e-8)
        assertEquals("STOP_LOSS", cycle[4])
        assertEquals(1.0, cycle[5] as Double, 0.0)
    }

    @Test
    fun synchronizedReplayBatchCannotBeAppliedTwiceAfterCheckpointAdvances() {
        store.createAccount(10_000.0)
        val checkpoint = requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime
        val interval = 60_000L
        val openTime = (checkpoint / interval + 1L) * interval
        val closeTime = openTime + interval - 1L
        val candle = Candle(
            openTime = openTime,
            open = 100.0,
            high = 105.0,
            low = 95.0,
            close = 102.0,
            volume = 1.0,
            closeTime = closeTime
        )
        val frame = SynchronizedReplayFrame(
            openTime = openTime,
            closeTime = closeTime,
            tradeCandles = mapOf("BTCUSDT" to candle),
            markCandles = mapOf("BTCUSDT" to candle)
        )
        val generation = requireNotNull(store.accountGeneration())

        val advanced = store.applySynchronizedReplayBatch(
            expectedCheckpointTime = checkpoint,
            endTime = closeTime + 1L,
            intervalMillis = interval,
            symbols = listOf("BTCUSDT"),
            frames = listOf(frame),
            expectedAccountGeneration = generation
        ) { store.settleReplayFrame(it) }
        assertEquals(closeTime, advanced)
        assertEquals(closeTime, requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime)

        val snapshotsAfterFirstApply = store.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM paper_snapshots", null
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        val replayTradesAfterFirstApply = store.trades().size

        val duplicateFailure = runCatching {
            store.applySynchronizedReplayBatch(
                expectedCheckpointTime = checkpoint,
                endTime = closeTime + 1L,
                intervalMillis = interval,
                symbols = listOf("BTCUSDT"),
                frames = listOf(frame),
                expectedAccountGeneration = generation
            ) { store.settleReplayFrame(it) }
        }.exceptionOrNull()

        assertTrue(duplicateFailure is IllegalStateException)
        assertEquals(closeTime, requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime)
        assertEquals(
            snapshotsAfterFirstApply,
            store.readableDatabase.rawQuery(
                "SELECT COUNT(*) FROM paper_snapshots", null
            ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        )
        assertEquals(replayTradesAfterFirstApply, store.trades().size)
    }

    @Test
    fun staleReplayGenerationCannotSettleOrBlockTheResetAccount() {
        store.createAccount(10_000.0)
        val staleGeneration = requireNotNull(store.accountGeneration())

        store.resetAccount(12_000.0)
        val currentGeneration = requireNotNull(store.accountGeneration())
        val checkpoint = requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime
        assertTrue(currentGeneration > staleGeneration)

        val interval = 3_600_000L
        val openTime = (checkpoint / interval + 1L) * interval
        val closeTime = openTime + interval - 1L
        val candle = Candle(
            openTime = openTime,
            open = 100.0,
            high = 105.0,
            low = 95.0,
            close = 102.0,
            volume = 1.0,
            closeTime = closeTime
        )
        val frame = SynchronizedReplayFrame(
            openTime = openTime,
            closeTime = closeTime,
            tradeCandles = mapOf("BTCUSDT" to candle),
            markCandles = mapOf("BTCUSDT" to candle)
        )

        val staleBatch = runCatching {
            store.applySynchronizedReplayBatch(
                expectedCheckpointTime = checkpoint,
                endTime = closeTime + 1L,
                intervalMillis = interval,
                symbols = listOf("BTCUSDT"),
                frames = listOf(frame),
                expectedAccountGeneration = staleGeneration
            ) { store.settleReplayFrame(it) }
        }.exceptionOrNull()

        assertTrue(staleBatch is IllegalStateException)
        assertFalse(store.markReplayBlocked(checkpoint, staleGeneration))
        assertEquals("READY", requireNotNull(store.replayCheckpoint()).status)
        assertEquals(checkpoint, requireNotNull(store.replayCheckpoint()).lastProcessedMarketTime)
        assertEquals(12_000.0, requireNotNull(store.account()).cash, 0.0)
        assertTrue(store.positions().isEmpty())
        assertTrue(store.trades().isEmpty())
        assertTrue(store.cashAdjustments().isEmpty())
    }

    @Test
    fun directionalExecutionWithoutObservedSpreadDoesNotOpenPosition() {
        store.createAccount(10_000.0)
        val now = System.currentTimeMillis() + 60_000L

        val execution = store.executeForecast(
            symbol = "BTCUSDT",
            signal = "UP",
            probabilityUp = 0.95,
            price = 50_000.0,
            sourceOpenTime = now - 1_000L,
            marketTimeMillis = now,
            expectedReturn = 0.25
        )

        assertFalse(execution.executed)
        assertTrue(store.positions().isEmpty())
        assertTrue(store.trades().isEmpty())
    }


}

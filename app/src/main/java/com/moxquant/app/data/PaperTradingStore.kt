package com.moxquant.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max

const val PAPER_MARK_PRICE_MAX_AGE_MILLIS = 1_800_000L

data class OfflineReplayCheckpoint(
    val lastProcessedMarketTime: Long,
    val updatedAt: Long,
    val status: String
)

data class PaperAccount(
    val initialCash: Double,
    val cash: Double,
    val quoteCurrency: String,
    val autoEnabled: Boolean,
    val autoSymbol: String?
)

data class PaperCashAdjustment(
    val id: String,
    val amount: Double,
    val reason: String,
    val createdAt: Long,
    val cashAfter: Double
)

data class PaperAutomationStatus(
    val status: String,
    val lastAttemptAt: Long?,
    val lastSuccessAt: Long?,
    val consecutiveFailures: Int,
    val lastError: String?
)

data class PaperTradingSettings(
    val positionFraction: Double = 0.20,
    val leverage: Double = 1.0,
    val feesEnabled: Boolean = true,
    val openFeeRate: Double = 0.0007,
    val closeFeeRate: Double = 0.0007,
    /** Null disables stop-loss; no percentage is assumed for existing accounts. */
    val stopLossPercent: Double? = null,
    val maxExposureMultiple: Double = 200.0,
    val drawdownGuardPercent: Double = 15.0
) {
    fun validate() {
        require(positionFraction.isFinite() && positionFraction in 0.01..1.0)
        require(leverage.isFinite() && leverage in 1.0..200.0)
        require(openFeeRate.isFinite() && openFeeRate in 0.0..0.10)
        require(closeFeeRate.isFinite() && closeFeeRate in 0.0..0.10)
        require(stopLossPercent == null ||
            (stopLossPercent.isFinite() && stopLossPercent in 0.1..99.0)) {
            "Stop-loss distance must be between 0.1% and 99%, or left blank to disable."
        }
        require(maxExposureMultiple.isFinite() && maxExposureMultiple in 1.0..200.0) {
            "Maximum portfolio exposure must be between 1x and 200x equity."
        }
        require(drawdownGuardPercent.isFinite() && drawdownGuardPercent in 1.0..90.0) {
            "Drawdown guard must be between 1% and 90%."
        }
    }
}

/**
 * Canonical risk configuration adapter shared by historical backtests and offline
 * ledger replay. Maintenance tiers remain explicit inputs because they are
 * contract-specific; absent tier data deliberately falls back to the documented
 * base maintenance rate rather than inventing exchange brackets.
 */
fun PaperTradingSettings.toPaperRiskConfig(
    maintenanceMarginRate: Double = 0.005,
    maintenanceMarginTiers: List<MaintenanceMarginTier> = emptyList(),
    liquidationFeeRate: Double = 0.005
): PaperRiskConfig = PaperRiskConfig(
    positionFraction = positionFraction,
    leverage = leverage,
    feesEnabled = feesEnabled,
    openFeeRate = openFeeRate,
    closeFeeRate = closeFeeRate,
    maintenanceMarginRate = maintenanceMarginRate,
    maintenanceMarginTiers = maintenanceMarginTiers,
    liquidationFeeRate = liquidationFeeRate
).also { it.validate() }

data class PaperPosition(
    val symbol: String,
    val quantity: Double,
    val averageEntry: Double,
    val leverage: Double,
    val isolatedMargin: Double = 0.0,
    val accumulatedFunding: Double = 0.0
)

data class PaperTrade(
    val id: Long,
    val symbol: String,
    val side: String,
    val quantity: Double,
    val price: Double,
    val fee: Double,
    val realizedPnl: Double,
    val signal: String,
    val createdAt: Long
)

data class PaperDecision(
    val id: String,
    val symbol: String,
    val signal: String,
    val probabilityUp: Double,
    val action: String,
    val rationale: String,
    val sourceOpenTime: Long,
    val createdAt: Long
)

data class PaperSummary(
    val initialCash: Double,
    val cash: Double,
    val equity: Double,
    val unrealizedPnl: Double,
    val realizedPnl: Double,
    val fees: Double,
    val fundingPnl: Double,
    val roi: Double,
    val maxDrawdown: Double,
    val grossExposure: Double,
    val closedCycles: Int,
    val winningCycles: Int,
    val losingCycles: Int,
    val breakevenCycles: Int
) {
    /** Break-even cycles are reported separately and excluded from the win-rate denominator. */
    val winRate: Double?
        get() {
            val decisiveCycles = winningCycles + losingCycles
            return if (decisiveCycles == 0) null
            else winningCycles.toDouble() / decisiveCycles
        }
}

data class PaperExecution(
    val action: String,
    val executed: Boolean,
    val orderId: Long?,
    val message: String
)

data class ManualPaperCycleResult(
    val forcedExitSymbols: List<String>,
    val execution: PaperExecution
)

/** Device-local virtual portfolio. This store has no broker or exchange order integration. */
class PaperTradingStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext, "mox-paper.db", null, 12
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE paper_account (
            id INTEGER PRIMARY KEY CHECK(id=1),
            initial_cash REAL NOT NULL,
            cash REAL NOT NULL,
            quote_currency TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            auto_enabled INTEGER NOT NULL DEFAULT 0,
            auto_symbol TEXT
        )""")
        db.execSQL("""CREATE TABLE paper_positions (
            symbol TEXT PRIMARY KEY,
            quantity REAL NOT NULL,
            average_entry REAL NOT NULL,
            leverage REAL NOT NULL,
            isolated_margin REAL NOT NULL DEFAULT 0.0,
            accumulated_funding REAL NOT NULL DEFAULT 0.0,
            updated_at INTEGER NOT NULL
        )""")
        db.execSQL("""CREATE TABLE paper_decisions (
            id TEXT PRIMARY KEY,
            symbol TEXT NOT NULL,
            signal TEXT NOT NULL,
            probability_up REAL NOT NULL,
            action TEXT NOT NULL,
            rationale TEXT NOT NULL,
            source_open_time INTEGER NOT NULL,
            created_at INTEGER NOT NULL,
            UNIQUE(symbol,source_open_time)
        )""")
        db.execSQL("""CREATE TABLE paper_trades (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            symbol TEXT NOT NULL,
            side TEXT NOT NULL,
            quantity REAL NOT NULL,
            price REAL NOT NULL,
            notional REAL NOT NULL,
            fee REAL NOT NULL,
            realized_pnl REAL NOT NULL,
            signal TEXT NOT NULL,
            decision_id TEXT NOT NULL,
            created_at INTEGER NOT NULL
        )""")
        db.execSQL("""CREATE TABLE paper_snapshots (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            timestamp INTEGER NOT NULL,
            equity REAL NOT NULL,
            roi REAL NOT NULL,
            gross_exposure REAL NOT NULL
        )""")
        db.execSQL("""CREATE TABLE paper_funding_cursors (
            symbol TEXT PRIMARY KEY,
            last_funding_time INTEGER NOT NULL
        )""")
        db.execSQL("""CREATE TABLE paper_funding_payments (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            symbol TEXT NOT NULL,
            funding_time INTEGER NOT NULL,
            position_quantity REAL NOT NULL,
            mark_price REAL NOT NULL,
            funding_rate REAL NOT NULL,
            payment REAL NOT NULL,
            requested_payment REAL NOT NULL DEFAULT 0.0,
            UNIQUE(symbol,funding_time)
        )""")
        db.execSQL("""CREATE TABLE offline_replay_checkpoint (
            id INTEGER PRIMARY KEY CHECK(id=1),
            last_processed_market_time INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            status TEXT NOT NULL
        )""")
        createPositionEventsTable(db)
        createSettingsTable(db)
        createAutomationStatusTable(db)
        createCashAdjustmentsTable(db)
        createPositionCyclesTable(db)
    }

    private fun createPositionEventsTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS paper_position_events (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            symbol TEXT NOT NULL,
            event_time INTEGER NOT NULL,
            event_order INTEGER NOT NULL DEFAULT 0,
            event_type TEXT NOT NULL,
            quantity REAL NOT NULL,
            average_entry REAL NOT NULL,
            leverage REAL NOT NULL,
            isolated_margin REAL NOT NULL,
            accumulated_funding REAL NOT NULL
        )""")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_paper_position_events_symbol_time " +
                "ON paper_position_events(symbol,event_time,event_order,id)"
        )
    }

    /** Records the post-mutation position state in the same SQLite transaction. */
    private fun recordPositionEvent(
        db: SQLiteDatabase,
        symbol: String,
        eventTime: Long,
        eventType: String,
        eventOrder: Int = 0,
        snapshotOverride: DoubleArray? = null,
        snapshotOverrideProvided: Boolean = false
    ) {
        require(eventTime > 0L && symbol.isNotBlank() && eventType.isNotBlank() && eventOrder >= 0)
        require(!snapshotOverrideProvided || snapshotOverride == null || snapshotOverride.size == 5)
        val duplicatePhase = db.rawQuery(
            "SELECT 1 FROM paper_position_events WHERE symbol=? AND event_time=? AND event_order=? LIMIT 1",
            arrayOf(symbol, eventTime.toString(), eventOrder.toString())
        ).use { it.moveToFirst() }
        check(!duplicatePhase) {
            "Multiple position events share the same timestamp and ordering phase for $symbol."
        }
        // Live workers and foreground actions can finish out of order after
        // capturing their market timestamps. Position mutations must never append
        // behind a newer persisted event. Flat funding observations are the one
        // exception: they may be safely backfilled before a later OPEN event.
        if (eventType != "FUNDING") {
            val latestPositionEvent = db.rawQuery(
                "SELECT event_time,event_order FROM paper_position_events " +
                    "WHERE symbol=? ORDER BY event_time DESC,event_order DESC,id DESC LIMIT 1",
                arrayOf(symbol)
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getLong(0) to cursor.getInt(1)
            }
            if (latestPositionEvent != null) {
                check(eventTime > latestPositionEvent.first ||
                    (eventTime == latestPositionEvent.first && eventOrder > latestPositionEvent.second)
                ) {
                    "Position event for $symbol would move the persisted timeline backwards."
                }
            }
        }
        val state = if (snapshotOverrideProvided) snapshotOverride else db.rawQuery(
            "SELECT quantity,average_entry,leverage,isolated_margin,accumulated_funding " +
                "FROM paper_positions WHERE symbol=?",
            arrayOf(symbol)
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else doubleArrayOf(
                cursor.getDouble(0), cursor.getDouble(1), cursor.getDouble(2),
                cursor.getDouble(3), cursor.getDouble(4)
            )
        }
        db.insertOrThrow("paper_position_events", null, ContentValues().apply {
            put("symbol", symbol)
            put("event_time", eventTime)
            put("event_order", eventOrder)
            put("event_type", eventType)
            put("quantity", state?.get(0) ?: 0.0)
            put("average_entry", state?.get(1) ?: 0.0)
            put("leverage", state?.get(2) ?: 1.0)
            put("isolated_margin", state?.get(3) ?: 0.0)
            put("accumulated_funding", state?.get(4) ?: 0.0)
        })
    }

    private fun createAutomationStatusTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS paper_automation_status (
            id INTEGER PRIMARY KEY CHECK(id=1),
            status TEXT NOT NULL,
            last_attempt_at INTEGER,
            last_success_at INTEGER,
            consecutive_failures INTEGER NOT NULL DEFAULT 0,
            last_error TEXT
        )""")
    }

    private fun createFundingTables(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS paper_funding_cursors (
            symbol TEXT PRIMARY KEY,
            last_funding_time INTEGER NOT NULL
        )""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS paper_funding_payments (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            symbol TEXT NOT NULL,
            funding_time INTEGER NOT NULL,
            position_quantity REAL NOT NULL,
            mark_price REAL NOT NULL,
            funding_rate REAL NOT NULL,
            payment REAL NOT NULL,
            requested_payment REAL NOT NULL DEFAULT 0.0,
            UNIQUE(symbol,funding_time)
        )""")
    }

    private fun createSettingsTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS paper_settings (
            id INTEGER PRIMARY KEY CHECK(id=1),
            position_fraction REAL NOT NULL DEFAULT 0.20,
            leverage REAL NOT NULL DEFAULT 1.0,
            fees_enabled INTEGER NOT NULL DEFAULT 1,
            open_fee_rate REAL NOT NULL DEFAULT 0.0007,
            close_fee_rate REAL NOT NULL DEFAULT 0.0007,
            stop_loss_percent REAL,
            max_exposure_multiple REAL NOT NULL DEFAULT 200.0,
            drawdown_guard_percent REAL NOT NULL DEFAULT 15.0
        )""")
        db.insertWithOnConflict("paper_settings", null, ContentValues().apply {
            put("id", 1); put("position_fraction", 0.20); put("leverage", 1.0)
            put("fees_enabled", 1); put("open_fee_rate", 0.0007); put("close_fee_rate", 0.0007)
            put("max_exposure_multiple", 200.0); put("drawdown_guard_percent", 15.0)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    private fun ensureColumn(
        db: SQLiteDatabase,
        table: String,
        column: String,
        declaration: String
    ) {
        val exists = db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(1).equals(column, ignoreCase = true)) found = true
            }
            found
        }
        if (!exists) db.execSQL("ALTER TABLE $table ADD COLUMN $column $declaration")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // Version 1 databases may predate leverage persistence.
            ensureColumn(db, "paper_positions", "leverage", "REAL NOT NULL DEFAULT 1.0")
            createSettingsTable(db)
        }
        if (oldVersion < 3) {
            ensureColumn(db, "paper_positions", "isolated_margin", "REAL NOT NULL DEFAULT 0.0")
            ensureColumn(db, "paper_positions", "accumulated_funding", "REAL NOT NULL DEFAULT 0.0")
            db.execSQL("UPDATE paper_positions SET isolated_margin=ABS(quantity*average_entry)/MAX(leverage,1.0) WHERE isolated_margin<=0")
        }
        if (oldVersion < 4) {
            // Older installs may not have had the funding audit tables created yet.
            createFundingTables(db)
            ensureColumn(db, "paper_funding_payments", "requested_payment", "REAL NOT NULL DEFAULT 0.0")
            db.execSQL("UPDATE paper_funding_payments SET requested_payment=payment")
        }
        if (oldVersion < 5) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS offline_replay_checkpoint (
                id INTEGER PRIMARY KEY CHECK(id=1),
                last_processed_market_time INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                status TEXT NOT NULL
            )""")
        }
        if (oldVersion < 6) {
            ensureColumn(db, "paper_settings", "stop_loss_percent", "REAL")
        }
        if (oldVersion < 7) {
            ensureColumn(db, "paper_settings", "max_exposure_multiple", "REAL NOT NULL DEFAULT 200.0")
            ensureColumn(db, "paper_settings", "drawdown_guard_percent", "REAL NOT NULL DEFAULT 15.0")
        }
        if (oldVersion < 8) createAutomationStatusTable(db)
        if (oldVersion < 9) {
            createPositionEventsTable(db)
            // An upgraded open position is a trustworthy snapshot only from its
            // persisted updated_at onward. Earlier history remains unrecoverable.
            db.execSQL("""INSERT INTO paper_position_events(
                symbol,event_time,event_type,quantity,average_entry,leverage,
                isolated_margin,accumulated_funding
            )
            SELECT symbol,
                MAX(updated_at,COALESCE(
                    (SELECT MAX(funding_time) FROM paper_funding_payments p
                     WHERE p.symbol=paper_positions.symbol),
                    updated_at
                )),
                'MIGRATION_SNAPSHOT',quantity,average_entry,leverage,
                isolated_margin,accumulated_funding
            FROM paper_positions""")
        }
        if (oldVersion < 10) {
            ensureColumn(db, "paper_position_events", "event_order", "INTEGER NOT NULL DEFAULT 0")
            db.execSQL("DROP INDEX IF EXISTS index_paper_position_events_symbol_time")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS index_paper_position_events_symbol_time " +
                    "ON paper_position_events(symbol,event_time,event_order,id)"
            )
        }
        if (oldVersion < 11) createCashAdjustmentsTable(db)
        if (oldVersion < 12) createPositionCyclesTable(db)
    }

    private fun createPositionCyclesTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS paper_position_cycles (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            symbol TEXT NOT NULL,
            direction INTEGER NOT NULL CHECK(direction IN (-1,1)),
            opened_at INTEGER NOT NULL,
            closed_at INTEGER,
            net_pnl REAL NOT NULL DEFAULT 0.0,
            gross_realized_pnl REAL NOT NULL DEFAULT 0.0,
            fees REAL NOT NULL DEFAULT 0.0,
            funding_pnl REAL NOT NULL DEFAULT 0.0,
            is_complete INTEGER NOT NULL DEFAULT 1,
            close_reason TEXT
        )""")
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS index_paper_position_cycles_open_symbol " +
                "ON paper_position_cycles(symbol) WHERE closed_at IS NULL"
        )
        // A position already open during upgrade has no fully auditable opening
        // cost history. Keep it as an incomplete active cycle and exclude it from
        // win-rate statistics even after it eventually closes.
        db.execSQL("""INSERT INTO paper_position_cycles(
            symbol,direction,opened_at,net_pnl,gross_realized_pnl,fees,
            funding_pnl,is_complete
        )
        SELECT p.symbol,CASE WHEN p.quantity>0 THEN 1 ELSE -1 END,p.updated_at,
            p.accumulated_funding,0.0,0.0,p.accumulated_funding,0
        FROM paper_positions p
        WHERE ABS(p.quantity)>=1e-12
          AND NOT EXISTS (
              SELECT 1 FROM paper_position_cycles c
              WHERE c.symbol=p.symbol AND c.closed_at IS NULL
          )""")
    }

    private fun createCashAdjustmentsTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS paper_cash_adjustments (
            id TEXT PRIMARY KEY,
            amount REAL NOT NULL,
            reason TEXT NOT NULL,
            created_at INTEGER NOT NULL UNIQUE,
            cash_after REAL NOT NULL
        )""")
    }

    private fun createPositionCycle(
        db: SQLiteDatabase,
        symbol: String,
        direction: Int,
        openedAt: Long,
        openingFee: Double
    ) {
        require(symbol.isNotBlank() && direction in setOf(-1, 1) && openedAt > 0L)
        require(openingFee.isFinite() && openingFee >= 0.0)
        db.insertOrThrow("paper_position_cycles", null, ContentValues().apply {
            put("symbol", symbol)
            put("direction", direction)
            put("opened_at", openedAt)
            put("net_pnl", -openingFee)
            put("gross_realized_pnl", 0.0)
            put("fees", openingFee)
            put("funding_pnl", 0.0)
            put("is_complete", 1)
        })
    }

    private fun updateOpenPositionCycle(
        db: SQLiteDatabase,
        symbol: String,
        eventTime: Long,
        realizedDelta: Double = 0.0,
        feeDelta: Double = 0.0,
        fundingDelta: Double = 0.0,
        closeReason: String? = null
    ) {
        require(eventTime > 0L && realizedDelta.isFinite() &&
            feeDelta.isFinite() && feeDelta >= 0.0 && fundingDelta.isFinite())
        val cycle = db.rawQuery(
            "SELECT id,opened_at,net_pnl,gross_realized_pnl,fees,funding_pnl " +
                "FROM paper_position_cycles WHERE symbol=? AND closed_at IS NULL",
            arrayOf(symbol)
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else doubleArrayOf(
                cursor.getLong(0).toDouble(), cursor.getLong(1).toDouble(),
                cursor.getDouble(2), cursor.getDouble(3), cursor.getDouble(4),
                cursor.getDouble(5)
            )
        } ?: throw IllegalStateException(
            "No active audited position cycle exists for $symbol; cycle accounting stopped."
        )
        check(eventTime >= cycle[1].toLong()) {
            "Position-cycle event predates its recorded opening; cycle accounting stopped."
        }
        val nextGross = cycle[3] + realizedDelta
        val nextFees = cycle[4] + feeDelta
        val nextFunding = cycle[5] + fundingDelta
        val nextNet = cycle[2] + realizedDelta - feeDelta + fundingDelta
        require(nextGross.isFinite() && nextFees.isFinite() &&
            nextFunding.isFinite() && nextNet.isFinite()) {
            "Position-cycle accounting overflowed; the ledger transaction was rejected."
        }
        val values = ContentValues().apply {
            put("net_pnl", nextNet)
            put("gross_realized_pnl", nextGross)
            put("fees", nextFees)
            put("funding_pnl", nextFunding)
            if (closeReason != null) {
                put("closed_at", eventTime)
                put("close_reason", closeReason)
            }
        }
        val updated = db.update(
            "paper_position_cycles", values,
            "id=? AND closed_at IS NULL", arrayOf(cycle[0].toLong().toString())
        )
        check(updated == 1) {
            "Position cycle changed during accounting; the ledger transaction was rejected."
        }
    }

    private fun recordPositionCycleAdjustment(
        db: SQLiteDatabase,
        symbol: String,
        currentQuantity: Double,
        nextQuantity: Double,
        adjustment: PaperPositionAdjustment,
        eventTime: Long
    ) {
        val wasOpen = abs(currentQuantity) >= 1e-12
        val remainsOpen = abs(nextQuantity) >= 1e-12
        val reversed = wasOpen && remainsOpen && currentQuantity * nextQuantity < 0.0
        if (!wasOpen) {
            check(adjustment.closingQuantity == 0.0 && adjustment.openingQuantity > 0.0)
            createPositionCycle(
                db, symbol, if (nextQuantity > 0.0) 1 else -1,
                eventTime, adjustment.openingFee
            )
            return
        }

        if (adjustment.closingQuantity > 0.0) {
            updateOpenPositionCycle(
                db, symbol, eventTime,
                realizedDelta = adjustment.realizedPnl,
                feeDelta = adjustment.closingFee,
                closeReason = if (!remainsOpen || reversed) {
                    if (reversed) "REVERSED" else "CLOSED"
                } else null
            )
        }
        if (adjustment.openingQuantity > 0.0) {
            if (reversed) {
                createPositionCycle(
                    db, symbol, if (nextQuantity > 0.0) 1 else -1,
                    eventTime, adjustment.openingFee
                )
            } else {
                updateOpenPositionCycle(
                    db, symbol, eventTime, feeDelta = adjustment.openingFee
                )
            }
        }
    }

    private fun netCashAdjustmentsAt(db: SQLiteDatabase, timestamp: Long): Double =
        db.rawQuery(
            "SELECT COALESCE(SUM(amount),0) FROM paper_cash_adjustments WHERE created_at<=?",
            arrayOf(timestamp.toString())
        ).use { cursor -> cursor.moveToFirst(); cursor.getDouble(0) }

    fun cashAdjustments(): List<PaperCashAdjustment> =
        readableDatabase.rawQuery(
            "SELECT id,amount,reason,created_at,cash_after FROM paper_cash_adjustments ORDER BY created_at DESC",
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(
                    PaperCashAdjustment(
                        id = cursor.getString(0),
                        amount = cursor.getDouble(1),
                        reason = cursor.getString(2),
                        createdAt = cursor.getLong(3),
                        cashAfter = cursor.getDouble(4)
                    )
                )
            }
        }

    /**
     * Adds or withdraws virtual cash without rewriting trade history.
     * Adjustments are accepted only with automation off, no open positions and a
     * healthy replay checkpoint, so they cannot silently alter an active margin wallet.
     */
    fun adjustCash(amount: Double, reason: String) {
        require(amount.isFinite() && amount != 0.0) {
            "Cash adjustment must be a finite, non-zero amount."
        }
        val cleanReason = reason.trim()
        require(cleanReason.isNotEmpty() && cleanReason.length <= 200) {
            "A reason of 1–200 characters is required."
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val account = db.rawQuery(
                "SELECT cash,auto_enabled FROM paper_account WHERE id=1", null
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getDouble(0) to (cursor.getInt(1) == 1)
            } ?: throw IllegalStateException("Create a virtual account before adjusting cash.")
            check(!account.second) { "Disable automatic paper trading before adjusting cash." }
            val openPositionCount = db.rawQuery(
                "SELECT COUNT(*) FROM paper_positions", null
            ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
            check(openPositionCount == 0) {
                "Close all open positions before adjusting virtual cash."
            }
            val checkpoint = db.rawQuery(
                "SELECT last_processed_market_time,status FROM offline_replay_checkpoint WHERE id=1",
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getLong(0) to cursor.getString(1)
            }
            val checkpointTime = checkpoint?.takeIf { it.second == "READY" }?.first
                ?: throw IllegalStateException(
                    "Historical replay must be healthy before adjusting virtual cash."
                )
            val nextCash = account.first + amount
            require(account.first.isFinite() && nextCash.isFinite() && nextCash > 0.0) {
                "The adjustment must leave a positive, finite cash balance."
            }
            val lastSnapshotAt = db.rawQuery(
                "SELECT COALESCE(MAX(timestamp),0) FROM paper_snapshots", null
            ).use { cursor -> cursor.moveToFirst(); cursor.getLong(0) }
            check(lastSnapshotAt < Long.MAX_VALUE && checkpointTime < Long.MAX_VALUE) {
                "Stored market timestamps are out of range; cash adjustment stopped."
            }
            val now = maxOf(System.currentTimeMillis(), lastSnapshotAt + 1L, checkpointTime + 1L)
            val adjustment = PaperCashAdjustment(
                id = UUID.randomUUID().toString(),
                amount = amount,
                reason = cleanReason,
                createdAt = now,
                cashAfter = nextCash
            )
            // Bump the account generation so an already-running worker from
            // before this adjustment cannot settle against the changed cash balance.
            db.execSQL(
                "UPDATE paper_account SET cash=?,created_at=? WHERE id=1",
                arrayOf(nextCash, now)
            )
            db.insertOrThrow("paper_cash_adjustments", null, ContentValues().apply {
                put("id", adjustment.id)
                put("amount", adjustment.amount)
                put("reason", adjustment.reason)
                put("created_at", adjustment.createdAt)
                put("cash_after", adjustment.cashAfter)
            })
            // With no positions and automation disabled, advancing the checkpoint
            // prevents pre-adjustment empty-market history from being replayed later.
            db.execSQL(
                "UPDATE offline_replay_checkpoint SET last_processed_market_time=?,updated_at=?,status='READY' WHERE id=1",
                arrayOf(now, now)
            )
            val netAdjustments = db.rawQuery(
                "SELECT COALESCE(SUM(amount),0) FROM paper_cash_adjustments", null
            ).use { cursor -> cursor.moveToFirst(); cursor.getDouble(0) }
            val performanceEquity = nextCash - netAdjustments
            require(performanceEquity.isFinite() && performanceEquity > 0.0) {
                "The adjustment would make performance equity invalid."
            }
            db.insertOrThrow("paper_snapshots", null, ContentValues().apply {
                put("timestamp", now)
                put("equity", nextCash)
                put("roi", performanceEquity / db.rawQuery(
                    "SELECT initial_cash FROM paper_account WHERE id=1", null
                ).use { cursor -> cursor.moveToFirst(); cursor.getDouble(0) } - 1.0)
                put("gross_exposure", 0.0)
            })
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun automationStatus(): PaperAutomationStatus? =
        readableDatabase.rawQuery(
            "SELECT status,last_attempt_at,last_success_at,consecutive_failures,last_error FROM paper_automation_status WHERE id=1",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else PaperAutomationStatus(
                cursor.getString(0),
                if (cursor.isNull(1)) null else cursor.getLong(1),
                if (cursor.isNull(2)) null else cursor.getLong(2),
                cursor.getInt(3),
                if (cursor.isNull(4)) null else cursor.getString(4)
            )
        }

    private fun updateAutomationStatus(
        status: String,
        attemptAt: Long?,
        successAt: Long?,
        failures: Int,
        error: String?,
        expectedAccountGeneration: Long? = null
    ) {
        require(status in setOf("RUNNING", "SUCCEEDED", "RETRYING", "INTERRUPTED", "STOPPED"))
        require(failures >= 0)
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (expectedAccountGeneration != null) {
                val currentGeneration = db.rawQuery(
                    "SELECT created_at FROM paper_account WHERE id=1", null
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
                if (currentGeneration != expectedAccountGeneration) return
            }
            val values = ContentValues().apply {
                put("id", 1)
                put("status", status)
                if (attemptAt == null) putNull("last_attempt_at") else put("last_attempt_at", attemptAt)
                if (successAt == null) putNull("last_success_at") else put("last_success_at", successAt)
                put("consecutive_failures", failures)
                if (error == null) putNull("last_error") else put("last_error", error.take(1000))
            }
            db.insertWithOnConflict(
                "paper_automation_status", null, values, SQLiteDatabase.CONFLICT_REPLACE
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun recordAutomationStarted(
        at: Long = System.currentTimeMillis(),
        expectedAccountGeneration: Long? = null
    ) {
        val previous = automationStatus()
        updateAutomationStatus(
            "RUNNING", at, previous?.lastSuccessAt,
            previous?.consecutiveFailures ?: 0, previous?.lastError,
            expectedAccountGeneration
        )
    }

    fun recordAutomationSucceeded(
        at: Long = System.currentTimeMillis(),
        expectedAccountGeneration: Long? = null
    ) {
        updateAutomationStatus("SUCCEEDED", at, at, 0, null, expectedAccountGeneration)
    }

    fun recordAutomationFailure(
        message: String,
        at: Long = System.currentTimeMillis(),
        expectedAccountGeneration: Long? = null
    ) {
        val previous = automationStatus()
        updateAutomationStatus(
            "RETRYING", at, previous?.lastSuccessAt,
            (previous?.consecutiveFailures ?: 0) + 1,
            message.ifBlank { "Background paper-trading task failed without an error message." },
            expectedAccountGeneration
        )
    }

    fun recordAutomationInterrupted(
        message: String,
        at: Long = System.currentTimeMillis(),
        expectedAccountGeneration: Long? = null
    ) {
        val previous = automationStatus()
        updateAutomationStatus(
            "INTERRUPTED", at, previous?.lastSuccessAt,
            (previous?.consecutiveFailures ?: 0) + 1,
            message.ifBlank { "Background paper-trading task was interrupted." },
            expectedAccountGeneration
        )
    }

    fun recordAutomationStopped(expectedAccountGeneration: Long? = null) {
        val previous = automationStatus()
        updateAutomationStatus(
            "STOPPED", previous?.lastAttemptAt, previous?.lastSuccessAt,
            previous?.consecutiveFailures ?: 0, previous?.lastError,
            expectedAccountGeneration
        )
    }

    fun settings(): PaperTradingSettings = readableDatabase.rawQuery(
        "SELECT position_fraction,leverage,fees_enabled,open_fee_rate,close_fee_rate,stop_loss_percent,max_exposure_multiple,drawdown_guard_percent FROM paper_settings WHERE id=1",
        null
    ).use { cursor ->
        if (!cursor.moveToFirst()) PaperTradingSettings() else PaperTradingSettings(
            cursor.getDouble(0), cursor.getDouble(1), cursor.getInt(2) == 1,
            cursor.getDouble(3), cursor.getDouble(4),
            if (cursor.isNull(5)) null else cursor.getDouble(5),
            cursor.getDouble(6), cursor.getDouble(7)
        )
    }

    fun updateSettings(settings: PaperTradingSettings) {
        settings.validate()
        writableDatabase.insertWithOnConflict("paper_settings", null, ContentValues().apply {
            put("id", 1); put("position_fraction", settings.positionFraction)
            put("leverage", settings.leverage); put("fees_enabled", if (settings.feesEnabled) 1 else 0)
            put("open_fee_rate", settings.openFeeRate); put("close_fee_rate", settings.closeFeeRate)
            if (settings.stopLossPercent == null) putNull("stop_loss_percent")
            else put("stop_loss_percent", settings.stopLossPercent)
            put("max_exposure_multiple", settings.maxExposureMultiple)
            put("drawdown_guard_percent", settings.drawdownGuardPercent)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * Applies new risk settings and moves the replay watermark to the same
     * effective-time boundary in one transaction. A crash can therefore never
     * leave new settings paired with an old checkpoint (or vice versa).
     */
    fun updateSettingsAtReplayBoundary(
        settings: PaperTradingSettings,
        eventTime: Long,
        expectedAccountGeneration: Long
    ): Boolean {
        settings.validate()
        require(eventTime > 0L)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val generation = db.rawQuery(
                "SELECT created_at FROM paper_account WHERE id=1", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
            if (generation != expectedAccountGeneration) return false
            val checkpoint = db.rawQuery(
                "SELECT last_processed_market_time,status FROM offline_replay_checkpoint WHERE id=1",
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getLong(0) to cursor.getString(1)
            } ?: return false
            if (checkpoint.second != "READY") return false
            // Settings may only become effective at an already-settled market
            // boundary. Advancing this watermark here would silently skip the
            // candles between the old checkpoint and the requested effective time,
            // including funding, stop-loss and liquidation checks for open positions.
            if (eventTime != checkpoint.first) return false
            db.insertWithOnConflict("paper_settings", null, ContentValues().apply {
                put("id", 1); put("position_fraction", settings.positionFraction)
                put("leverage", settings.leverage); put("fees_enabled", if (settings.feesEnabled) 1 else 0)
                put("open_fee_rate", settings.openFeeRate); put("close_fee_rate", settings.closeFeeRate)
                if (settings.stopLossPercent == null) putNull("stop_loss_percent")
                else put("stop_loss_percent", settings.stopLossPercent)
                put("max_exposure_multiple", settings.maxExposureMultiple)
                put("drawdown_guard_percent", settings.drawdownGuardPercent)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            val updated = db.update(
                "offline_replay_checkpoint",
                ContentValues().apply { put("updated_at", System.currentTimeMillis()) },
                "id=1 AND last_processed_market_time=? AND status='READY'",
                arrayOf(checkpoint.first.toString())
            )
            check(updated == 1) {
                "Replay checkpoint changed while risk settings were being applied."
            }
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    fun createAccount(initialCash: Double, currency: String = "USDT") {
        require(initialCash.isFinite() && initialCash > 0.0) { "Initial virtual capital must be positive." }
        val values = ContentValues().apply {
            put("id", 1)
            put("initial_cash", initialCash)
            put("cash", initialCash)
            put("quote_currency", currency.uppercase())
            put("created_at", System.currentTimeMillis())
            put("auto_enabled", 0)
        }
        writableDatabase.beginTransaction()
        try {
            writableDatabase.insertOrThrow("paper_account", null, values)
            val now = System.currentTimeMillis()
            writableDatabase.insertOrThrow("paper_snapshots", null, ContentValues().apply {
                put("timestamp", now)
                put("equity", initialCash)
                put("roi", 0.0)
                put("gross_exposure", 0.0)
            })
            writableDatabase.insertOrThrow("offline_replay_checkpoint", null, ContentValues().apply {
                put("id", 1); put("last_processed_market_time", now)
                put("updated_at", now); put("status", "READY")
            })
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }


    /** Resets virtual capital and all paper-trading history while preserving risk settings. */
    fun resetAccount(initialCash: Double, currency: String = "USDT") {
        require(initialCash.isFinite() && initialCash > 0.0) {
            "Initial virtual capital must be positive."
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val previousGeneration = db.rawQuery(
                "SELECT created_at FROM paper_account WHERE id=1", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            // Strictly monotonic even if two resets occur within the same millisecond.
            val now = maxOf(System.currentTimeMillis(), previousGeneration + 1L)
            db.execSQL(
                "UPDATE paper_account SET initial_cash=?,cash=?,quote_currency=?,created_at=?,auto_enabled=0,auto_symbol=NULL WHERE id=1",
                arrayOf(initialCash, initialCash, currency.uppercase(), now)
            )
            db.delete("offline_replay_checkpoint", null, null)
            db.delete("paper_automation_status", null, null)
            listOf(
                "paper_positions", "paper_trades", "paper_decisions",
                "paper_snapshots", "paper_funding_cursors", "paper_funding_payments",
                "paper_position_events", "paper_cash_adjustments",
                "paper_position_cycles"
            ).forEach { table -> db.delete(table, null, null) }
            db.insertOrThrow("paper_snapshots", null, ContentValues().apply {
                put("timestamp", now); put("equity", initialCash)
                put("roi", 0.0); put("gross_exposure", 0.0)
            })
            db.insertOrThrow("offline_replay_checkpoint", null, ContentValues().apply {
                put("id", 1); put("last_processed_market_time", now)
                put("updated_at", now); put("status", "READY")
            })
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Initializes a replay checkpoint only once. Existing checkpoints are never
     * overwritten by a later app launch, otherwise offline time would be lost.
     */
    fun initializeReplayCheckpointIfMissing(marketTime: Long? = null) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            // For an upgraded legacy account, never default the watermark to "now":
            // that would silently discard every market bar since the last snapshot.
            val initialTime = marketTime ?: run {
                val latestLedgerEvent = db.rawQuery(
                    """SELECT MAX(event_time) FROM (
                        SELECT timestamp AS event_time FROM paper_snapshots
                        UNION ALL SELECT created_at AS event_time FROM paper_trades
                        UNION ALL SELECT updated_at AS event_time FROM paper_positions
                        UNION ALL SELECT funding_time AS event_time FROM paper_funding_payments
                    )""".trimIndent(), null
                ).use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
                }
                val accountCreatedAt = db.rawQuery(
                    "SELECT created_at FROM paper_account WHERE id=1", null
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
                OfflineReplayPlanner.legacyCheckpointTime(latestLedgerEvent, accountCreatedAt)
            }
            require(initialTime > 0L) { "A valid legacy replay starting point is required." }
            val now = System.currentTimeMillis()
            db.insertWithOnConflict(
                "offline_replay_checkpoint", null, ContentValues().apply {
                    put("id", 1)
                    put("last_processed_market_time", initialTime)
                    put("updated_at", now)
                    put("status", "READY")
                }, SQLiteDatabase.CONFLICT_IGNORE
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun replayCheckpoint(): OfflineReplayCheckpoint? =
        readableDatabase.rawQuery(
            "SELECT last_processed_market_time,updated_at,status FROM offline_replay_checkpoint WHERE id=1",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else OfflineReplayCheckpoint(
                cursor.getLong(0), cursor.getLong(1), cursor.getString(2)
            )
        }

    /**
     * Applies one bounded offline replay batch and advances its checkpoint in the
     * same SQLite transaction. If any candle handler fails, every ledger mutation
     * performed by the batch and the checkpoint update are rolled back together.
     *
     * The handler must process each candle in chronological order and must not
     * perform network I/O. It may call this store's transactional settlement APIs;
     * SQLite's nested transaction stack keeps those writes inside this outer unit.
     */
    fun applyReplayBatch(
        expectedCheckpointTime: Long,
        endTime: Long,
        intervalMillis: Long,
        candles: List<Candle>,
        processCandle: (Candle) -> Unit
    ): Long {
        val throughTime = OfflineReplayPlanner.validateBatch(
            expectedCheckpointTime, endTime, intervalMillis, candles
        )
        val db = writableDatabase
        db.beginTransaction()
        try {
            val current = db.rawQuery(
                "SELECT last_processed_market_time,status FROM offline_replay_checkpoint WHERE id=1",
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getLong(0) to cursor.getString(1)
            } ?: throw IllegalStateException("Offline replay checkpoint is missing.")
            check(current.first == expectedCheckpointTime && current.second == "READY") {
                "Offline replay checkpoint changed or is blocked; reload before replay."
            }

            candles.forEach(processCandle)

            val updated = db.update(
                "offline_replay_checkpoint",
                ContentValues().apply {
                    put("last_processed_market_time", throughTime)
                    put("updated_at", System.currentTimeMillis())
                    put("status", "READY")
                },
                "id=1 AND last_processed_market_time=? AND status='READY'",
                arrayOf(expectedCheckpointTime.toString())
            )
            check(updated == 1) { "Offline replay checkpoint compare-and-set failed." }
            db.setTransactionSuccessful()
            return throughTime
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Atomically processes time-aligned multi-symbol frames and advances the
     * replay watermark only after every frame has settled successfully.
     * The callback must process each frame synchronously on this transaction.
     */
    fun applySynchronizedReplayBatch(
        expectedCheckpointTime: Long,
        endTime: Long,
        intervalMillis: Long,
        symbols: List<String>,
        frames: List<SynchronizedReplayFrame>,
        expectedAccountGeneration: Long? = null,
        processFrame: (SynchronizedReplayFrame) -> Unit
    ): Long {
        val throughTime = OfflineReplayPlanner.validateSynchronizedBatch(
            expectedCheckpointTime, endTime, intervalMillis, symbols, frames
        )
        val db = writableDatabase
        db.beginTransaction()
        try {
            val current = db.rawQuery(
                "SELECT last_processed_market_time,status FROM offline_replay_checkpoint WHERE id=1",
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getLong(0) to cursor.getString(1)
            } ?: throw IllegalStateException("Offline replay checkpoint is missing.")
            check(current.first == expectedCheckpointTime && current.second == "READY") {
                "Offline replay checkpoint changed or is blocked; reload before replay."
            }
            if (expectedAccountGeneration != null) {
                val currentGeneration = db.rawQuery(
                    "SELECT created_at FROM paper_account WHERE id=1", null
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
                check(currentGeneration == expectedAccountGeneration) {
                    "Virtual account was reset during replay; stale batch was rejected."
                }
            }

            frames.forEach(processFrame)

            val updated = db.update(
                "offline_replay_checkpoint",
                ContentValues().apply {
                    put("last_processed_market_time", throughTime)
                    put("updated_at", System.currentTimeMillis())
                    put("status", "READY")
                },
                "id=1 AND last_processed_market_time=? AND status='READY'",
                arrayOf(expectedCheckpointTime.toString())
            )
            check(updated == 1) { "Synchronized replay checkpoint compare-and-set failed." }
            db.setTransactionSuccessful()
            return throughTime
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Settles one already-validated historical frame inside the caller's replay
     * transaction. Funding is applied at its exchange mark prices first; when
     * OHLC cannot establish whether an intrabar liquidation preceded a funding
     * event, this ordering is deliberately conservative for isolated risk.
     *
     * Historical AI entries are handled by the replay coordinator separately;
     * this method only settles existing positions, funding, liquidations and
     * the frame equity snapshot.
     */
    /**
     * Closes positions whose configured stop has crossed. When forcedStopPrices
     * is supplied, it contains the conservative historical stop fill references
     * selected from a closed OHLC bar; otherwise current mark prices are checked.
     */
    fun closeStopLossPositions(
        markPrices: Map<String, Double>,
        spreadBpsBySymbol: Map<String, Double> = emptyMap(),
        marketTimeMillis: Long = System.currentTimeMillis(),
        forcedStopPrices: Map<String, Double>? = null,
        recordSnapshot: Boolean = true,
        positionEventOrder: Int = 0
    ): List<String> {
        require(marketTimeMillis > 0L)
        markPrices.forEach { (symbol, mark) ->
            require(symbol.isNotBlank() && mark.isFinite() && mark > 0.0)
        }
        forcedStopPrices?.forEach { (symbol, price) ->
            require(symbol in markPrices && price.isFinite() && price > 0.0)
        }
        spreadBpsBySymbol.forEach { (symbol, spread) ->
            require(symbol in markPrices && spread.isFinite() && spread in 0.0..19_999.0)
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val feeSettings = settings()
            val stopLossPercent = feeSettings.stopLossPercent
            if (stopLossPercent == null) {
                db.setTransactionSuccessful()
                return emptyList()
            }
            val account = db.rawQuery(
                "SELECT initial_cash,cash FROM paper_account WHERE id=1", null
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getDouble(0) to cursor.getDouble(1)
            } ?: return emptyList()
            require(account.first.isFinite() && account.first > 0.0 && account.second.isFinite())
            var cash = account.second
            val openPositions = positions()
            PaperRiskRules.requirePositionMarkPrices(openPositions, markPrices)
            val stopped = mutableListOf<String>()
            openPositions.forEach { position ->
                val mark = markPrices.getValue(position.symbol)
                val stopPrice = OfflineReplayPlanner.stopLossPrice(position, stopLossPercent)!!
                val forcedFillReference = forcedStopPrices?.get(position.symbol)
                val crossed = forcedFillReference != null ||
                    if (position.quantity > 0.0) mark <= stopPrice else mark >= stopPrice
                if (!crossed) return@forEach
                val fillReference = forcedFillReference ?: mark
                val side = if (position.quantity > 0.0) "SELL" else "BUY"
                val spread = PaperRiskRules.requireObservedSpreadBps(spreadBpsBySymbol[position.symbol])
                val executionPrice = PaperRiskRules.estimatedFillPrice(fillReference, side, spread)
                val quantity = abs(position.quantity)
                val notional = quantity * executionPrice
                val realized = position.quantity * (executionPrice - position.averageEntry)
                val closeFee = if (feeSettings.feesEnabled) notional * feeSettings.closeFeeRate else 0.0
                require(
                    executionPrice.isFinite() && executionPrice > 0.0 &&
                        notional.isFinite() && realized.isFinite() &&
                        closeFee.isFinite() && closeFee >= 0.0
                ) { "Stop-loss fill calculation is invalid; settlement stopped." }
                cash += realized - closeFee
                require(cash.isFinite()) { "Post-stop-loss account cash is invalid." }
                val decisionId = UUID.randomUUID().toString()
                db.insertOrThrow("paper_decisions", null, ContentValues().apply {
                    put("id", decisionId); put("symbol", position.symbol)
                    put("signal", "STOP_LOSS"); put("probability_up", 0.5)
                    put("action", "STOP_LOSS")
                    put(
                        "rationale",
                        "Configured stop-loss: threshold=$stopPrice; fillReference=$fillReference; execution=$executionPrice; spreadBps=$spread; realized=$realized; closeFee=$closeFee"
                    )
                    put("source_open_time", marketTimeMillis); put("created_at", marketTimeMillis)
                })
                db.insertOrThrow("paper_trades", null, ContentValues().apply {
                    put("symbol", position.symbol); put("side", "STOP_LOSS_$side")
                    put("quantity", quantity); put("price", executionPrice)
                    put("notional", notional); put("fee", closeFee)
                    put("realized_pnl", realized); put("signal", "STOP_LOSS")
                    put("decision_id", decisionId); put("created_at", marketTimeMillis)
                })
                db.delete("paper_positions", "symbol=?", arrayOf(position.symbol))
                updateOpenPositionCycle(
                    db, position.symbol, marketTimeMillis,
                    realizedDelta = realized, feeDelta = closeFee,
                    closeReason = "STOP_LOSS"
                )
                recordPositionEvent(db, position.symbol, marketTimeMillis, "STOP_LOSS", positionEventOrder)
                stopped += position.symbol
            }
            if (stopped.isNotEmpty()) {
                db.execSQL("UPDATE paper_account SET cash=? WHERE id=1", arrayOf(cash))
                if (recordSnapshot) {
                    val remaining = positions()
                    var unrealized = 0.0
                    var exposure = 0.0
                    remaining.forEach { position ->
                        val mark = markPrices[position.symbol]
                            ?: throw IllegalStateException("Fresh mark price unavailable for remaining position ${position.symbol}.")
                        unrealized += position.quantity * (mark - position.averageEntry)
                        exposure += abs(position.quantity * mark)
                    }
                    val equity = cash + unrealized
                    require(unrealized.isFinite() && exposure.isFinite() && equity.isFinite())
                    db.insertOrThrow("paper_snapshots", null, ContentValues().apply {
                        put("timestamp", marketTimeMillis); put("equity", equity)
                        put("roi", (equity - netCashAdjustmentsAt(db, marketTimeMillis)) / account.first - 1.0)
                        put("gross_exposure", exposure)
                    })
                }
            }
            db.setTransactionSuccessful()
            return stopped
        } finally {
            db.endTransaction()
        }
    }

    fun settleReplayFrame(
        frame: SynchronizedReplayFrame,
        spreadBpsBySymbol: Map<String, Double> = emptyMap(),
        maintenanceMarginRate: Double = 0.005,
        liquidationFeeRate: Double = 0.005,
        recordSnapshot: Boolean = true,
        maintenanceTiers: List<MaintenanceMarginTier> = emptyList()
    ): List<String> {
        require(frame.openTime > 0L && frame.closeTime >= frame.openTime)
        require(frame.tradeCandles.isNotEmpty() &&
            frame.tradeCandles.keys == frame.markCandles.keys
        ) { "Replay frame must contain aligned trade and mark candles." }
        require(frame.fundingEventsBySymbol.isEmpty() ||
            frame.fundingEventsBySymbol.keys == frame.tradeCandles.keys
        ) { "Replay funding events must cover every frame symbol." }
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.0..0.25)
        require(liquidationFeeRate.isFinite() && liquidationFeeRate in 0.0..0.05)
        PaperRiskRules.maintenanceTierForNotional(0.0, maintenanceTiers, maintenanceMarginRate)
        spreadBpsBySymbol.forEach { (symbol, spread) ->
            require(symbol in frame.tradeCandles && spread.isFinite() && spread in 0.0..19_999.0)
        }
        frame.markCandles.forEach { (symbol, candle) ->
            require(
                candle.openTime == frame.openTime && candle.closeTime == frame.closeTime &&
                    candle.open.isFinite() && candle.high.isFinite() &&
                    candle.low.isFinite() && candle.close.isFinite() &&
                    candle.open > 0.0 && candle.high >= maxOf(candle.open, candle.close, candle.low) &&
                    candle.low > 0.0 && candle.low <= minOf(candle.open, candle.close, candle.high)
            ) { "Invalid replay mark candle for $symbol." }
        }

        val db = writableDatabase
        db.beginTransaction()
        try {
            frame.fundingEventsBySymbol.forEach { (symbol, events) ->
                require(events.zipWithNext().all { (a, b) -> a.fundingTime < b.fundingTime }) {
                    "Replay funding events must be strictly chronological for $symbol."
                }
                require(events.all { it.fundingTime >= frame.openTime && it.fundingTime <= frame.closeTime }) {
                    "Replay funding event falls outside its frame for $symbol."
                }
            }
            val carriedPositions = positions()
            OfflineReplayPlanner.validateFundingEventBoundaries(
                frame.openTime, frame.closeTime,
                carriedPositions.map { it.symbol }.toSet(),
                frame.fundingEventsBySymbol
            )
            val orderedFunding = OfflineReplayPlanner.orderedFundingEvents(frame.fundingEventsBySymbol)
            // Same-timestamp event phases are explicit and persisted in event_order:
            // open funding=10, opening-gap risk=20, close intrabar risk=10,
            // close funding=20, post-funding liquidation=30, AI close execution=40.
            // An event strictly inside a candle with an open position is rejected:
            // OHLC cannot establish whether it preceded a stop/liquidation touch.
            orderedFunding.filter { it.second.fundingTime == frame.openTime }
                .forEach { (symbol, event) ->
                    applyFunding(symbol, listOf(event), frame.markCandles.getValue(symbol).open, eventOrder = 10)
                }

            // Funding at the candle open is an exchange-time event, not an
            // end-of-bar estimate. Recheck every carried position immediately
            // at its opening Mark Price after the funding ledger has changed.
            // This also catches a gap liquidation before any intrabar OHLC path.
            val openingMarks = frame.markCandles.mapValues { it.value.open } +
                orderedFunding
                    .filter { it.second.fundingTime == frame.openTime && it.second.markPrice > 0.0 }
                    .associate { it.first to it.second.markPrice }
            val liquidatedAtOpen = if (positions().isEmpty()) emptyList() else {
                liquidateBreachedPositions(
                    markPrices = openingMarks,
                    maintenanceMarginRate = maintenanceMarginRate,
                    liquidationFeeRate = liquidationFeeRate,
                    spreadBpsBySymbol = spreadBpsBySymbol,
                    maintenanceTiers = maintenanceTiers,
                    marketTimeMillis = frame.openTime,
                    recordSnapshot = false,
                    positionEventOrder = 20
                )
            }

            val currentPositions = positions()
            val stopLossPercent = settings().stopLossPercent
            val exits = currentPositions.associate { position ->
                val candle = frame.markCandles[position.symbol]
                    ?: throw IllegalStateException(
                        "Historical mark candle missing for open position ${position.symbol}."
                    )
                position.symbol to OfflineReplayPlanner.evaluatePositionRisk(
                    position, candle, stopLossPercent, maintenanceMarginRate, maintenanceTiers
                )
            }

            val riskMarks = currentPositions.associate { position ->
                val candle = frame.markCandles.getValue(position.symbol)
                val exit = exits[position.symbol]
                val conservativeMark = when (exit?.reason) {
                    ReplayExitReason.LIQUIDATION -> {
                        val trigger = exit!!.triggerPrice
                        val gapFill = if (position.quantity > 0.0 && candle.open <= trigger) {
                            candle.open
                        } else if (position.quantity < 0.0 && candle.open >= trigger) {
                            candle.open
                        } else trigger
                        if (position.quantity > 0.0) gapFill * (1.0 - 1e-9)
                        else gapFill * (1.0 + 1e-9)
                    }
                    ReplayExitReason.STOP_LOSS -> exit!!.triggerPrice
                    null -> candle.close
                }
                position.symbol to conservativeMark
            }

            val intrabarTierNotionalBySymbol = exits.mapNotNull { (symbol, exit) ->
                if (exit?.reason != ReplayExitReason.LIQUIDATION) return@mapNotNull null
                val position = currentPositions.first { it.symbol == symbol }
                val candle = frame.markCandles.getValue(symbol)
                symbol to kotlin.math.abs(position.quantity * candle.high)
            }.toMap()
            val liquidated = if (riskMarks.isEmpty()) emptyList() else {
                liquidateBreachedPositions(
                    markPrices = riskMarks,
                    liquidationFeeRate = liquidationFeeRate,
                    spreadBpsBySymbol = spreadBpsBySymbol,
                    maintenanceTiers = maintenanceTiers,
                    maintenanceTierNotionalBySymbol = intrabarTierNotionalBySymbol,
                    marketTimeMillis = frame.closeTime,
                    recordSnapshot = false,
                    positionEventOrder = 10
                )
            }
            val forcedStopPrices = exits.mapNotNull { (symbol, exit) ->
                if (exit?.reason != ReplayExitReason.STOP_LOSS) return@mapNotNull null
                val position = currentPositions.first { it.symbol == symbol }
                val candle = frame.markCandles.getValue(symbol)
                val gapFill = if (position.quantity > 0.0 && candle.open <= exit.triggerPrice) {
                    candle.open
                } else if (position.quantity < 0.0 && candle.open >= exit.triggerPrice) {
                    candle.open
                } else exit.triggerPrice
                symbol to gapFill
            }.toMap()
            val stopped = if (forcedStopPrices.isEmpty()) emptyList() else {
                closeStopLossPositions(
                    markPrices = frame.markCandles.mapValues { it.value.close },
                    spreadBpsBySymbol = spreadBpsBySymbol,
                    marketTimeMillis = frame.closeTime,
                    forcedStopPrices = forcedStopPrices,
                    recordSnapshot = false,
                    positionEventOrder = 10
                )
            }

            // Funding exactly at candle close is applied only after intrabar
            // liquidation/stop processing. Interior events for carried positions
            // were rejected above; events for flat symbols are safe to cursor.
            orderedFunding.filter { it.second.fundingTime > frame.openTime }
                .forEach { (symbol, event) ->
                    applyFunding(symbol, listOf(event), frame.markCandles.getValue(symbol).close, eventOrder = 20)
                }

            // A close-boundary funding debit can itself breach isolated maintenance.
            // Recheck remaining positions at the event's historical mark (not a
            // substituted current price) immediately after the funding ledger write.
            val closeFundingMarks = orderedFunding
                .filter { it.second.fundingTime == frame.closeTime && it.second.markPrice > 0.0 }
                .associate { it.first to it.second.markPrice }
            val postFundingMarks = frame.markCandles.mapValues { it.value.close } + closeFundingMarks
            val liquidatedAfterFunding = if (positions().isEmpty()) emptyList() else {
                liquidateBreachedPositions(
                    markPrices = postFundingMarks,
                    liquidationFeeRate = liquidationFeeRate,
                    spreadBpsBySymbol = spreadBpsBySymbol,
                    maintenanceTiers = maintenanceTiers,
                    marketTimeMillis = frame.closeTime,
                    recordSnapshot = false,
                    positionEventOrder = 30
                )
            }

            // Auto-replay normally records its frame snapshot in executeForecast.
            // If risk settlement forced an exit, the coordinator skips that forecast,
            // so this frame must still persist its final post-exit equity exactly once.
            if (recordSnapshot || liquidatedAtOpen.isNotEmpty() || liquidated.isNotEmpty() || stopped.isNotEmpty() || liquidatedAfterFunding.isNotEmpty()) {
                recordMarkToMarketSnapshot(
                    markPrices = frame.markCandles.mapValues { it.value.close },
                    minimumIntervalMillis = 0L,
                    marketTimeMillis = frame.closeTime
                )
            }
            db.setTransactionSuccessful()
            return (liquidatedAtOpen + liquidated + stopped + liquidatedAfterFunding).distinct()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Moves the replay watermark forward after a user-initiated live execution.
     * This prevents a position opened mid-candle from being retroactively exposed
     * to the earlier part of that candle's OHLC range.
     */
    fun advanceReplayCheckpointTo(eventTime: Long): Boolean {
        require(eventTime > 0L)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val current = db.rawQuery(
                "SELECT last_processed_market_time,status FROM offline_replay_checkpoint WHERE id=1",
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getLong(0) to cursor.getString(1)
            } ?: return false
            if (current.second != "READY") return false
            if (eventTime <= current.first) {
                db.setTransactionSuccessful()
                return true
            }
            val updated = db.update(
                "offline_replay_checkpoint",
                ContentValues().apply {
                    put("last_processed_market_time", eventTime)
                    put("updated_at", System.currentTimeMillis())
                },
                "id=1 AND last_processed_market_time=? AND status='READY'",
                arrayOf(current.first.toString())
            )
            check(updated == 1) { "Replay checkpoint changed during live-event watermark update." }
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    fun advanceReplayCheckpoint(
        expectedTime: Long,
        newTime: Long,
        expectedAccountGeneration: Long? = null
    ): Boolean {
        require(expectedTime > 0L && newTime > expectedTime)
        val values = ContentValues().apply {
            put("last_processed_market_time", newTime)
            put("updated_at", System.currentTimeMillis())
        }
        // A generic watermark advance must never clear a BLOCKED state. When
        // called by replay, bind it to the account epoch so a reset cannot let
        // stale work advance the newly-created account's checkpoint.
        val where = buildString {
            append("id=1 AND last_processed_market_time=? AND status='READY'")
            if (expectedAccountGeneration != null) {
                append(" AND EXISTS (SELECT 1 FROM paper_account WHERE id=1 AND created_at=?)")
            }
        }
        val args = if (expectedAccountGeneration == null) {
            arrayOf(expectedTime.toString())
        } else {
            arrayOf(expectedTime.toString(), expectedAccountGeneration.toString())
        }
        return writableDatabase.update("offline_replay_checkpoint", values, where, args) == 1
    }

    fun markReplayBlocked(
        expectedTime: Long,
        expectedAccountGeneration: Long? = null
    ): Boolean {
        require(expectedTime > 0L)
        val values = ContentValues().apply {
            put("updated_at", System.currentTimeMillis())
            put("status", "BLOCKED")
        }
        val where = buildString {
            append("id=1 AND last_processed_market_time=? AND status='READY'")
            if (expectedAccountGeneration != null) {
                append(" AND EXISTS (SELECT 1 FROM paper_account WHERE id=1 AND created_at=?)")
            }
        }
        val args = if (expectedAccountGeneration == null) {
            arrayOf(expectedTime.toString())
        } else {
            arrayOf(expectedTime.toString(), expectedAccountGeneration.toString())
        }
        return writableDatabase.update("offline_replay_checkpoint", values, where, args) == 1
    }

    /** Stable account epoch used to reject stale background work after a reset. */
    fun accountGeneration(): Long? = readableDatabase.rawQuery(
        "SELECT created_at FROM paper_account WHERE id=1", null
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }

    fun account(): PaperAccount? = readableDatabase.rawQuery(
        "SELECT initial_cash,cash,quote_currency,auto_enabled,auto_symbol FROM paper_account WHERE id=1", null
    ).use { cursor ->
        if (!cursor.moveToFirst()) null else PaperAccount(
            cursor.getDouble(0), cursor.getDouble(1), cursor.getString(2), cursor.getInt(3) == 1,
            if (cursor.isNull(4)) null else cursor.getString(4)
        )
    }

    fun setAutoEnabled(enabled: Boolean, symbol: String? = null) {
        if (account() == null) return
        if (enabled) require(symbol in setOf("BTCUSDT", "ETHUSDT")) {
            "Automatic paper trading requires BTCUSDT or ETHUSDT."
        }
        initializeReplayCheckpointIfMissing()
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            if (enabled) {
                val checkpointState = db.rawQuery(
                    "SELECT last_processed_market_time,status FROM offline_replay_checkpoint WHERE id=1",
                    null
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) to cursor.getString(1) else null
                }
                check(checkpointState?.second == "READY") {
                    "Automatic paper trading cannot start while offline replay is blocked."
                }
                val hasOpenPositions = db.rawQuery(
                    "SELECT EXISTS(SELECT 1 FROM paper_positions)", null
                ).use { cursor -> cursor.moveToFirst() && cursor.getInt(0) == 1 }
                // Enabling moves the strategy watermark to "now" so past
                // candles are not traded retroactively. Even a short gap is unsafe
                // when positions are open: it would skip their intervening stop,
                // funding and liquidation checks.
                val replayIsStale = checkpointState != null &&
                    now > checkpointState.first
                check(!hasOpenPositions || !replayIsStale) {
                    "Settle the existing positions with risk-only offline replay before enabling automatic trading."
                }
            }
            db.execSQL(
                "UPDATE paper_account SET auto_enabled=?,auto_symbol=? WHERE id=1",
                arrayOf(if (enabled) 1 else 0, if (enabled) symbol else null)
            )
            // Enabling starts a new strategy interval. Disabling deliberately keeps
            // the watermark so the next risk-only replay can still settle open positions.
            // Never clear a blocked checkpoint or move its failure watermark.
            db.execSQL(
                """UPDATE offline_replay_checkpoint
                   SET last_processed_market_time=CASE
                       WHEN ?=1 AND status<>'BLOCKED' THEN ?
                       ELSE last_processed_market_time
                   END,
                   updated_at=?,
                   status=CASE WHEN status='BLOCKED' THEN 'BLOCKED' ELSE 'READY' END
                   WHERE id=1""".trimIndent(),
                arrayOf(if (enabled) 1 else 0, now, now)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun positions(): List<PaperPosition> = readableDatabase.rawQuery(
        "SELECT symbol,quantity,average_entry,leverage,isolated_margin,accumulated_funding FROM paper_positions ORDER BY symbol", null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(PaperPosition(
                cursor.getString(0), cursor.getDouble(1), cursor.getDouble(2), cursor.getDouble(3),
                cursor.getDouble(4), cursor.getDouble(5)
            ))
        }
    }

    fun trades(limit: Int = 100): List<PaperTrade> = readableDatabase.rawQuery(
        "SELECT id,symbol,side,quantity,price,fee,realized_pnl,signal,created_at " +
            "FROM paper_trades ORDER BY id DESC LIMIT ?", arrayOf(limit.coerceIn(1, 1000).toString())
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(PaperTrade(
                cursor.getLong(0), cursor.getString(1), cursor.getString(2),
                cursor.getDouble(3), cursor.getDouble(4), cursor.getDouble(5),
                cursor.getDouble(6), cursor.getString(7), cursor.getLong(8)
            ))
        }
    }

    fun decisions(limit: Int = 100): List<PaperDecision> = readableDatabase.rawQuery(
        "SELECT id,symbol,signal,probability_up,action,rationale,source_open_time,created_at " +
            "FROM paper_decisions ORDER BY created_at DESC LIMIT ?", arrayOf(limit.coerceIn(1, 1000).toString())
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(PaperDecision(
                cursor.getString(0), cursor.getString(1), cursor.getString(2),
                cursor.getDouble(3), cursor.getString(4), cursor.getString(5), cursor.getLong(6), cursor.getLong(7)
            ))
        }
    }

    fun applyFunding(
        symbol: String,
        rows: List<FundingObservation>,
        fallbackMark: Double,
        eventOrder: Int = 0
    ): Double {
        require(symbol.isNotBlank())
        require(fallbackMark.isFinite() && fallbackMark > 0.0)
        require(eventOrder >= 0)
        // Live and replay callers share this ledger boundary. Reject duplicate
        // timestamps here as well as at the network/planner boundary so a
        // malformed direct caller cannot silently discard a conflicting event.
        OfflineReplayPlanner.validateUniqueFundingEvents(rows)
        val db = writableDatabase
        db.beginTransaction()
        try {
            var latest = db.rawQuery(
                "SELECT last_funding_time FROM paper_funding_cursors WHERE symbol=?",
                arrayOf(symbol)
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            var total = 0.0

            rows.sortedBy { it.fundingTime }.forEach { event ->
                require(event.fundingTime > 0L && event.fundingRate.isFinite())
                val alreadyBooked = db.rawQuery(
                    "SELECT 1 FROM paper_funding_payments WHERE symbol=? AND funding_time=? LIMIT 1",
                    arrayOf(symbol, event.fundingTime.toString())
                ).use { it.moveToFirst() }
                if (alreadyBooked) {
                    latest = maxOf(latest, event.fundingTime)
                    return@forEach
                }
                if (event.fundingTime <= latest) {
                    throw IllegalStateException(
                        "Funding cursor for " + symbol + " passed " + event.fundingTime +
                            " without an audit payment row; ledger reconciliation is required."
                    )
                }

                data class PositionSnapshot(
                    val quantity: Double,
                    val averageEntry: Double,
                    val leverage: Double,
                    val isolatedMargin: Double,
                    val accumulatedFunding: Double
                )
                val sameTimeUnorderedOrConflicting = db.rawQuery(
                    "SELECT 1 FROM paper_position_events WHERE symbol=? AND event_time=? " +
                        "AND (event_order=0 OR event_order=?) LIMIT 1",
                    arrayOf(symbol, event.fundingTime.toString(), eventOrder.toString())
                ).use { it.moveToFirst() }
                if (sameTimeUnorderedOrConflicting) {
                    throw IllegalStateException(
                        "Position and funding events share timestamp " + event.fundingTime +
                            " without a unique ordering phase for " + symbol + ". Settlement is paused."
                    )
                }
                val previous = db.rawQuery(
                    """SELECT quantity,average_entry,leverage,isolated_margin,accumulated_funding
                    FROM paper_position_events
                    WHERE symbol=? AND (event_time<? OR (event_time=? AND event_order<?))
                    ORDER BY event_time DESC,event_order DESC,id DESC LIMIT 1""".trimIndent(),
                    arrayOf(
                        symbol, event.fundingTime.toString(), event.fundingTime.toString(),
                        eventOrder.toString()
                    )
                ).use { cursor ->
                    if (!cursor.moveToFirst()) null else PositionSnapshot(
                        cursor.getDouble(0), cursor.getDouble(1), cursor.getDouble(2),
                        cursor.getDouble(3), cursor.getDouble(4)
                    )
                }
                val nextMutation = db.rawQuery(
                    """SELECT 1 FROM paper_position_events
                    WHERE symbol=? AND (event_time>? OR (event_time=? AND event_order>?))
                    LIMIT 1""".trimIndent(),
                    arrayOf(
                        symbol, event.fundingTime.toString(), event.fundingTime.toString(),
                        eventOrder.toString()
                    )
                ).use { it.moveToFirst() }

                if (previous == null) {
                    val legacyTradeBeforeEvent = db.rawQuery(
                        "SELECT 1 FROM paper_trades WHERE symbol=? AND created_at<=? LIMIT 1",
                        arrayOf(symbol, event.fundingTime.toString())
                    ).use { it.moveToFirst() }
                    val anyTradeHistory = db.rawQuery(
                        "SELECT 1 FROM paper_trades WHERE symbol=? LIMIT 1",
                        arrayOf(symbol)
                    ).use { it.moveToFirst() }
                    val firstFutureEventType = db.rawQuery(
                        "SELECT event_type FROM paper_position_events " +
                            "WHERE symbol=? AND (event_time>? OR (event_time=? AND event_order>?)) " +
                            "ORDER BY event_time,event_order,id LIMIT 1",
                        arrayOf(
                            symbol, event.fundingTime.toString(), event.fundingTime.toString(),
                            eventOrder.toString()
                        )
                    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    val futureOpenProvesFlatBeforeEvent =
                        firstFutureEventType == "OPEN" && !legacyTradeBeforeEvent
                    if (legacyTradeBeforeEvent || (anyTradeHistory && !futureOpenProvesFlatBeforeEvent)) {
                        throw IllegalStateException(
                            "No trustworthy position snapshot exists before funding time " +
                                event.fundingTime + " for " + symbol +
                                "; legacy history cannot be reconstructed safely."
                        )
                    }
                }

                val snapshot = previous?.takeIf { abs(it.quantity) >= 1e-12 }
                if (snapshot != null && nextMutation) {
                    throw IllegalStateException(
                        "Funding time " + event.fundingTime + " for " + symbol +
                            " precedes a later position mutation; chronological replay is required."
                    )
                }
                if (snapshot != null && !nextMutation) {
                    val current = db.rawQuery(
                        "SELECT quantity,average_entry,leverage,isolated_margin,accumulated_funding " +
                            "FROM paper_positions WHERE symbol=?",
                        arrayOf(symbol)
                    ).use { cursor ->
                        if (!cursor.moveToFirst()) null else doubleArrayOf(
                            cursor.getDouble(0), cursor.getDouble(1), cursor.getDouble(2),
                            cursor.getDouble(3), cursor.getDouble(4)
                        )
                    }
                    if (current == null ||
                        abs(current[0] - snapshot.quantity) > 1e-10 ||
                        abs(current[1] - snapshot.averageEntry) > 1e-8 ||
                        abs(current[2] - snapshot.leverage) > 1e-8 ||
                        abs(current[3] - snapshot.isolatedMargin) > 1e-8 ||
                        abs(current[4] - snapshot.accumulatedFunding) > 1e-8
                    ) {
                        throw IllegalStateException(
                            "Current position for " + symbol +
                                " no longer matches its latest trusted snapshot; funding settlement is paused."
                        )
                    }
                }

                val quantity = snapshot?.quantity ?: 0.0
                val mark = PaperRiskRules.resolveFundingMarkPrice(
                    observedMarkPrice = event.markPrice,
                    fallbackMarkPrice = fallbackMark,
                    hasOpenPosition = snapshot != null
                )
                val requestedPayment = if (snapshot == null) 0.0
                    else -quantity * mark * event.fundingRate
                val isolatedWallet = if (snapshot == null) 0.0 else {
                    PaperRiskRules.isolatedWalletBalanceAtMark(
                        snapshot.quantity, snapshot.averageEntry, snapshot.isolatedMargin,
                        snapshot.accumulatedFunding, mark
                    ) ?: throw IllegalStateException("Funding wallet calculation is invalid for $symbol.")
                }
                val payment = PaperRiskRules.settleFundingPayment(
                    requestedPayment, isolatedWallet
                )
                val nextTotal = total + payment
                require(nextTotal.isFinite()) {
                    "Accumulated funding settlement overflowed; the ledger transaction was rejected."
                }
                val nextCash = if (snapshot != null && payment != 0.0) {
                    val currentCash = db.rawQuery(
                        "SELECT cash FROM paper_account WHERE id=1", null
                    ).use { cursor ->
                        if (!cursor.moveToFirst()) {
                            throw IllegalStateException("Virtual account is missing during funding settlement.")
                        }
                        cursor.getDouble(0)
                    }
                    val candidate = currentCash + payment
                    require(currentCash.isFinite() && candidate.isFinite()) {
                        "Funding settlement would make account cash non-finite; settlement was rejected."
                    }
                    candidate
                } else null
                db.insertOrThrow("paper_funding_payments", null, ContentValues().apply {
                    put("symbol", symbol); put("funding_time", event.fundingTime)
                    put("position_quantity", quantity); put("mark_price", mark)
                    put("funding_rate", event.fundingRate); put("payment", payment)
                    put("requested_payment", requestedPayment)
                })
                if (snapshot != null && payment != 0.0) {
                    val updatedFunding = snapshot.accumulatedFunding + payment
                    require(updatedFunding.isFinite()) { "Funding balance became invalid." }
                    db.execSQL("UPDATE paper_account SET cash=? WHERE id=1", arrayOf(nextCash))
                    db.execSQL("UPDATE paper_positions SET accumulated_funding=? WHERE symbol=?",
                        arrayOf(updatedFunding, symbol))
                    total = nextTotal
                }
                // Preserve the position state at the funding timestamp. The current
                // database row may already represent a later OPEN when this event
                // is being backfilled for a previously flat interval.
                val fundingSnapshot = snapshot?.let {
                    doubleArrayOf(
                        it.quantity, it.averageEntry, it.leverage, it.isolatedMargin,
                        it.accumulatedFunding + payment
                    )
                }
                recordPositionEvent(
                    db, symbol, event.fundingTime, "FUNDING", eventOrder,
                    snapshotOverride = fundingSnapshot,
                    snapshotOverrideProvided = true
                )
                if (snapshot != null && payment != 0.0) {
                    updateOpenPositionCycle(
                        db, symbol, event.fundingTime, fundingDelta = payment
                    )
                }
                latest = event.fundingTime
            }

            if (latest > 0L) {
                db.insertWithOnConflict("paper_funding_cursors", null, ContentValues().apply {
                    put("symbol", symbol); put("last_funding_time", latest)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
            return total
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Shared pre-trade settlement for manual and automatic execution.
     * Funding, liquidation and snapshots use the same fresh mark-price set.
     */
    fun settleMarketCycle(
        markPrices: Map<String, Double>,
        fundingRowsBySymbol: Map<String, List<FundingObservation>>,
        spreadBpsBySymbol: Map<String, Double> = emptyMap(),
        marketTimeMillis: Long = System.currentTimeMillis(),
        expectedAccountGeneration: Long? = null
    ): List<String> {
        require(marketTimeMillis > 0L) { "A valid market event time is required." }
        require(markPrices.isNotEmpty()) { "Fresh mark prices are required for risk settlement." }
        PaperRiskRules.requireFundingSymbolsCovered(
            fundingSymbols = fundingRowsBySymbol.keys,
            markPriceSymbols = markPrices.keys
        )
        markPrices.forEach { (symbol, mark) ->
            require(symbol.isNotBlank() && mark.isFinite() && mark > 0.0)
        }
        val db = writableDatabase
        // Funding, forced closes, cash updates and the resulting equity snapshot
        // must commit as one unit. The called store methods use nested SQLite
        // transactions; an outer rollback therefore also undoes their inner work.
        db.beginTransaction()
        try {
            if (expectedAccountGeneration != null) {
                val currentGeneration = db.rawQuery(
                    "SELECT created_at FROM paper_account WHERE id=1", null
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
                check(currentGeneration == expectedAccountGeneration) {
                    "Virtual account was reset while background settlement was pending."
                }
            }
            val missingMarks = positions().map { it.symbol }.filterNot { it in markPrices }
            if (missingMarks.isNotEmpty()) {
                throw IllegalStateException(
                    "Fresh mark price unavailable for open positions: ${missingMarks.joinToString()}."
                )
            }
            markPrices.forEach { (symbol, mark) ->
                applyFunding(symbol, fundingRowsBySymbol[symbol].orEmpty(), mark, eventOrder = 10)
            }
            val liquidated = liquidateBreachedPositions(
                markPrices = markPrices,
                spreadBpsBySymbol = spreadBpsBySymbol,
                marketTimeMillis = marketTimeMillis,
                recordSnapshot = false,
                positionEventOrder = 20
            )
            val stopped = closeStopLossPositions(
                markPrices = markPrices,
                spreadBpsBySymbol = spreadBpsBySymbol,
                marketTimeMillis = marketTimeMillis,
                recordSnapshot = false,
                positionEventOrder = 20
            )
            recordMarkToMarketSnapshot(
                markPrices, minimumIntervalMillis = 0L, marketTimeMillis = marketTimeMillis
            )
            db.setTransactionSuccessful()
            return liquidated + stopped
        } finally {
            db.endTransaction()
        }
    }


    /**
     * Executes a user-triggered live paper cycle as one SQLite transaction.
     * Funding/risk settlement, the AI-derived order, and the replay watermark
     * either commit together or roll back together.
     */
    fun executeManualCycleAtomically(
        symbol: String,
        signal: String,
        probabilityUp: Double,
        tradePrice: Double,
        sourceOpenTime: Long,
        markPrices: Map<String, Double>,
        markPriceUpdatedAt: Map<String, Long>,
        fundingRowsBySymbol: Map<String, List<FundingObservation>>,
        spreadBpsBySymbol: Map<String, Double>,
        marketTimeMillis: Long,
        maximumMarkAgeMillis: Long,
        expectedReturn: Double
    ): ManualPaperCycleResult {
        require(symbol in setOf("BTCUSDT", "ETHUSDT"))
        require(marketTimeMillis > 0L && maximumMarkAgeMillis > 0L)
        require(expectedReturn.isFinite() && expectedReturn in -0.95..0.95)
        require(markPrices.isNotEmpty())
        require(markPriceUpdatedAt.keys.containsAll(markPrices.keys))
        markPrices.forEach { (marketSymbol, mark) ->
            val updatedAt = markPriceUpdatedAt[marketSymbol]
                ?: throw IllegalStateException("Mark-price timestamp is missing for $marketSymbol.")
            val age = marketTimeMillis - updatedAt
            require(mark.isFinite() && mark > 0.0 && age in 0L..maximumMarkAgeMillis) {
                "Mark price is stale or invalid for $marketSymbol; no paper cycle was applied."
            }
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val checkpoint = db.rawQuery(
                "SELECT last_processed_market_time,status FROM offline_replay_checkpoint WHERE id=1",
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getLong(0) to cursor.getString(1)
            } ?: throw IllegalStateException("Replay checkpoint is missing.")
            check(checkpoint.second == "READY") {
                "Replay checkpoint is BLOCKED; manual execution is stopped."
            }
            val missingMarks = positions().map { it.symbol }.filterNot { it in markPrices }
            check(missingMarks.isEmpty()) {
                "Fresh mark price unavailable for open positions: ${missingMarks.joinToString()}."
            }

            val forcedExits = settleMarketCycle(
                markPrices = markPrices,
                fundingRowsBySymbol = fundingRowsBySymbol,
                spreadBpsBySymbol = spreadBpsBySymbol,
                marketTimeMillis = marketTimeMillis
            )
            val execution = if (symbol in forcedExits) {
                PaperExecution(
                    "RISK_EXIT", false, null,
                    "This symbol triggered simulated liquidation or stop-loss; no new position was opened."
                )
            } else {
                executeForecast(
                    symbol = symbol,
                    signal = signal,
                    probabilityUp = probabilityUp,
                    price = tradePrice,
                    sourceOpenTime = sourceOpenTime,
                    spreadBps = spreadBpsBySymbol[symbol],
                    markPrices = markPrices,
                    marketTimeMillis = marketTimeMillis,
                    positionEventOrder = 40,
                    expectedReturn = expectedReturn
                )
            }

            val nextWatermark = maxOf(checkpoint.first, marketTimeMillis)
            if (nextWatermark > checkpoint.first) {
                val updated = db.update(
                    "offline_replay_checkpoint",
                    ContentValues().apply {
                        put("last_processed_market_time", nextWatermark)
                        put("updated_at", System.currentTimeMillis())
                    },
                    "id=1 AND last_processed_market_time=? AND status='READY'",
                    arrayOf(checkpoint.first.toString())
                )
                check(updated == 1) {
                    "Replay checkpoint changed during manual execution; the entire paper cycle was rolled back."
                }
            }
            db.setTransactionSuccessful()
            return ManualPaperCycleResult(forcedExits, execution)
        } finally {
            db.endTransaction()
        }
    }

    fun executeForecast(
        symbol: String,
        signal: String,
        probabilityUp: Double,
        price: Double,
        sourceOpenTime: Long,
        confidenceThreshold: Double = 0.62,
        targetFraction: Double? = null,
        leverage: Double? = null,
        feeBps: Double? = null,
        feesEnabled: Boolean? = null,
        openFeeRate: Double? = null,
        closeFeeRate: Double? = null,
        spreadBps: Double? = null,
        markPrices: Map<String, Double> = emptyMap(),
        requireAutoEnabled: Boolean = false,
        marketTimeMillis: Long = System.currentTimeMillis(),
        positionEventOrder: Int = 0,
        expectedReturn: Double
    ): PaperExecution {
        require(symbol.isNotBlank() && symbol == symbol.trim() && symbol.length <= 32 &&
            symbol.none { it.isISOControl() }) {
            "A non-empty, normalized market symbol is required."
        }
        require(signal.isNotBlank() && signal.length <= 64 && signal.none { it.isISOControl() }) {
            "A non-empty, valid decision signal is required."
        }
        require(sourceOpenTime > 0L) { "A valid source candle open time is required." }
        require(marketTimeMillis > 0L) { "A valid market event time is required." }
        require(positionEventOrder >= 0) { "Position event order cannot be negative." }
        require(price.isFinite() && price > 0.0 && probabilityUp.isFinite() && probabilityUp in 0.0..1.0)
        require(spreadBps == null || (spreadBps.isFinite() && spreadBps in 0.0..19_999.0))
        require(confidenceThreshold in 0.5..0.99)
        require(expectedReturn.isFinite() && expectedReturn in -0.95..0.95) {
            "A finite model expected-return estimate is required for every AI-derived paper execution."
        }
        require(feeBps == null || (feeBps.isFinite() && feeBps >= 0.0))
        val db = writableDatabase
        db.beginTransaction()
        try {
            // Read the risk configuration only after acquiring the ledger write
            // transaction. This prevents a worker from using stale settings if the
            // user saves new risk limits concurrently with an execution.
            val saved = settings()
            val effectiveTargetFraction = targetFraction ?: saved.positionFraction
            val effectiveLeverage = leverage ?: saved.leverage
            val effectiveFeesEnabled = feesEnabled ?: saved.feesEnabled
            val effectiveOpenFeeRate = openFeeRate ?: feeBps?.div(10_000.0) ?: saved.openFeeRate
            val effectiveCloseFeeRate = closeFeeRate ?: feeBps?.div(10_000.0) ?: saved.closeFeeRate
            require(effectiveTargetFraction.isFinite() && effectiveTargetFraction in 0.01..1.0)
            require(effectiveLeverage.isFinite() && effectiveLeverage in 1.0..200.0)
            require(effectiveOpenFeeRate.isFinite() && effectiveOpenFeeRate in 0.0..0.10)
            require(effectiveCloseFeeRate.isFinite() && effectiveCloseFeeRate in 0.0..0.10)
            val account = db.rawQuery(
                "SELECT initial_cash,cash FROM paper_account WHERE id=1", null
            ).use { cursor ->
                if (!cursor.moveToFirst()) throw IllegalStateException("Create a virtual account first.")
                cursor.getDouble(0) to cursor.getDouble(1)
            }
            if (requireAutoEnabled) {
                val autoState = db.rawQuery(
                    "SELECT auto_enabled,auto_symbol FROM paper_account WHERE id=1", null
                ).use { cursor ->
                    if (!cursor.moveToFirst()) false to null
                    else (cursor.getInt(0) == 1) to
                        (if (cursor.isNull(1)) null else cursor.getString(1))
                }
                if (!autoState.first || autoState.second != symbol) {
                    db.setTransactionSuccessful()
                    return PaperExecution("HOLD", false, null, "Automatic trading was disabled or its symbol changed before execution.")
                }
            }
            val initialCash = account.first
            val cash = account.second
            require(initialCash.isFinite() && initialCash > 0.0 && cash.isFinite()) {
                "Stored virtual account values are invalid; trading stopped."
            }
            val existing = db.rawQuery(
                "SELECT quantity,average_entry,leverage FROM paper_positions WHERE symbol=?",
                arrayOf(symbol)
            ).use { cursor ->
                if (!cursor.moveToFirst()) Triple(0.0, 0.0, effectiveLeverage)
                else Triple(cursor.getDouble(0), cursor.getDouble(1), cursor.getDouble(2))
            }
            val current = existing.first
            val existingLedger = db.rawQuery(
                "SELECT isolated_margin,accumulated_funding FROM paper_positions WHERE symbol=?",
                arrayOf(symbol)
            ).use { cursor ->
                if (!cursor.moveToFirst()) 0.0 to 0.0
                else cursor.getDouble(0) to cursor.getDouble(1)
            }
            val existingMargin = existingLedger.first
            val existingFunding = existingLedger.second
            require(
                current.isFinite() && existing.second.isFinite() &&
                    existing.third.isFinite() && existing.third in 1.0..200.0 &&
                    existingMargin.isFinite() && existingMargin >= 0.0 &&
                    existingFunding.isFinite()
            ) { "Stored position values are invalid; trading stopped." }
            // Execution price determines fills and fees; mark price determines
            // unrealized equity, exposure and margin. Historical replay supplies
            // distinct trade-close and mark-close values for the same candle.
            val symbolMark = markPrices[symbol]?.takeIf { it.isFinite() && it > 0.0 }
                ?: if (abs(current) < 1e-12) price
                else throw IllegalStateException("Fresh mark price unavailable for open position $symbol.")
            val portfolioMarks = markPrices + (symbol to symbolMark)
            val portfolioUnrealized = db.rawQuery(
                "SELECT symbol,quantity,average_entry FROM paper_positions", null
            ).use { cursor ->
                var total = 0.0
                while (cursor.moveToNext()) {
                    val positionSymbol = cursor.getString(0)
                    val mark = portfolioMarks[positionSymbol]
                        ?: throw IllegalStateException("Fresh mark price unavailable for open position $positionSymbol.")
                    require(mark.isFinite() && mark > 0.0)
                    total += cursor.getDouble(1) * (mark - cursor.getDouble(2))
                }
                total
            }
            require(portfolioUnrealized.isFinite()) {
                "Portfolio unrealized PnL is invalid; trading stopped."
            }
            val equity = cash + portfolioUnrealized
            if (!equity.isFinite() || equity <= 0.0) {
                throw IllegalStateException("Virtual equity is invalid or depleted; trading stopped.")
            }

            // Drawdown protection must use the same external-cash-flow-neutral
            // equity series as the account summary. Raw snapshots contain deposits
            // and withdrawals, so comparing them directly can hide real trading losses.
            val netCashAdjustments = netCashAdjustmentsAt(db, Long.MAX_VALUE)
            val performanceEquity = equity - netCashAdjustments
            require(performanceEquity.isFinite() && performanceEquity > 0.0) {
                "Cash-flow-adjusted performance equity is invalid; trading stopped."
            }
            val highWatermark = db.rawQuery(
                """SELECT MAX(s.equity - COALESCE((
                    SELECT SUM(a.amount) FROM paper_cash_adjustments a
                    WHERE a.created_at <= s.timestamp
                ),0)) FROM paper_snapshots s""".trimIndent(),
                null
            ).use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    max(initialCash, cursor.getDouble(0))
                } else initialCash
            }
            require(highWatermark.isFinite() && highWatermark > 0.0) {
                "Account equity history is invalid; trading stopped."
            }
            val drawdownHalt =
                performanceEquity / highWatermark - 1.0 <= -(saved.drawdownGuardPercent / 100.0)
            // Liquidation is settled by the shared mark-price risk pass before this
            // executor is called. Signal mapping must not fabricate a second trigger.
            val normalizedSignal = signal.uppercase()
            // The ledger boundary never permits a directional AI order to bypass
            // the expected-return/cost check, including non-worker/manual callers.
            // A missing live order book is not a zero-spread market. Without an
            // observed spread, directional entries fail the cost gate and remain HOLD.
            val costGatePassed = spreadBps != null && PaperRiskRules.hasPositiveExpectedNetReturn(
                normalizedSignal, expectedReturn, effectiveFeesEnabled,
                effectiveOpenFeeRate, effectiveCloseFeeRate, spreadBps
            )
            val estimatedRoundTripCost = spreadBps?.let {
                (if (effectiveFeesEnabled) effectiveOpenFeeRate + effectiveCloseFeeRate else 0.0) +
                    it / 10_000.0
            }
            val directionalExpectedNetReturn = estimatedRoundTripCost?.let { cost ->
                when (normalizedSignal) {
                    "BULLISH_BIAS", "UP" -> expectedReturn - cost
                    "BEARISH_BIAS", "DOWN" -> -expectedReturn - cost
                    else -> null
                }
            }
            val alreadyProcessed = db.rawQuery(
                "SELECT 1 FROM paper_decisions WHERE symbol=? AND source_open_time=? LIMIT 1",
                arrayOf(symbol, sourceOpenTime.toString())
            ).use { it.moveToFirst() }
            if (alreadyProcessed) {
                db.setTransactionSuccessful()
                return PaperExecution("HOLD", false, null, "This closed candle has already been processed.")
            }
            val direction: Int? = if (drawdownHalt) 0 else PaperRiskRules.directionForSignal(
                if (costGatePassed) normalizedSignal else "NO_EDGE",
                probabilityUp, confidenceThreshold
            )
            val target = when (direction) {
                null -> current
                0 -> 0.0
                else -> direction * equity * effectiveTargetFraction * effectiveLeverage / price
            }
            require(target.isFinite()) { "Target position is not finite; trading stopped." }
            val delta = target - current
            require(delta.isFinite()) { "Order quantity is not finite; trading stopped." }
            val forcedExit = direction == 0 && abs(current) > 1e-12
            val action = if (direction == null || (!forcedExit && abs(delta * price) < max(1.0, equity * 0.005))) {
                "HOLD"
            } else if (delta > 0) "BUY" else "SELL"

            val decisionId = UUID.randomUUID().toString()
            val rationale = "signal=$normalizedSignal; pUp=$probabilityUp; expectedReturn=$expectedReturn; estimatedRoundTripCost=$estimatedRoundTripCost; expectedNetReturn=$directionalExpectedNetReturn; costGatePassed=$costGatePassed; target=$target; current=$current; leverage=$effectiveLeverage; confidenceThreshold=$confidenceThreshold; drawdownHalt=$drawdownHalt"
            db.insertOrThrow("paper_decisions", null, ContentValues().apply {
                put("id", decisionId); put("symbol", symbol); put("signal", normalizedSignal)
                put("probability_up", probabilityUp); put("action", action)
                put("rationale", rationale); put("source_open_time", sourceOpenTime)
                put("created_at", marketTimeMillis)
            })

            var orderId: Long? = null
            if (action != "HOLD") {
                val quantity = abs(delta)
                val executionSpread = PaperRiskRules.requireObservedSpreadBps(spreadBps)
                val executionPrice = PaperRiskRules.estimatedFillPrice(price, action, executionSpread)
                val notional = quantity * executionPrice
                require(
                    quantity.isFinite() && quantity > 0.0 &&
                        executionPrice.isFinite() && executionPrice > 0.0 &&
                        notional.isFinite()
                ) { "Calculated order values are invalid; trading stopped." }
                val signedDelta = if (action == "BUY") quantity else -quantity
                val adjustment = PaperRiskRules.adjustPosition(
                    currentQuantity = current,
                    averageEntry = existing.second,
                    currentLeverage = existing.third.coerceIn(1.0, 200.0),
                    isolatedMargin = existingMargin,
                    accumulatedFunding = existingFunding,
                    signedDelta = signedDelta,
                    executionPrice = executionPrice,
                    requestedLeverage = effectiveLeverage,
                    feesEnabled = effectiveFeesEnabled,
                    openFeeRate = effectiveOpenFeeRate,
                    closeFeeRate = effectiveCloseFeeRate
                )
                val nextQuantity = adjustment.quantity
                val fee = adjustment.totalFee
                val realized = adjustment.realizedPnl
                val nextEntry = adjustment.averageEntry
                val nextLeverage = adjustment.leverage
                val nextMargin = adjustment.isolatedMargin
                if (abs(nextQuantity) >= 1e-12 && nextMargin <= 0.0) {
                    throw IllegalArgumentException("Opening fees consume the isolated margin budget.")
                }
                val nextFunding = adjustment.accumulatedFunding
                val nextCash = cash + realized - fee
                require(nextCash.isFinite() && fee.isFinite() && fee >= 0.0 && realized.isFinite()) {
                    "Trade accounting values are invalid; trading stopped."
                }
                val currentSymbolUnrealized = current * (symbolMark - existing.second)
                val nextUnrealized = portfolioUnrealized - currentSymbolUnrealized +
                    nextQuantity * (symbolMark - nextEntry)
                val nextEquity = nextCash + nextUnrealized
                require(nextUnrealized.isFinite() && nextEquity.isFinite()) {
                    "Post-trade equity is invalid; trading stopped."
                }
                val otherRisk = db.rawQuery(
                    "SELECT symbol,quantity,average_entry,leverage FROM paper_positions WHERE symbol<>?",
                    arrayOf(symbol)
                ).use { cursor ->
                    var grossTotal = 0.0
                    var marginTotal = 0.0
                    while (cursor.moveToNext()) {
                        val otherSymbol = cursor.getString(0)
                        val otherMark = portfolioMarks[otherSymbol]
                            ?: throw IllegalStateException("Fresh mark price unavailable for open position $otherSymbol.")
                        require(otherMark.isFinite() && otherMark > 0.0)
                        val exposure = abs(cursor.getDouble(1) * otherMark)
                        val positionLeverage = cursor.getDouble(3).coerceIn(1.0, 200.0)
                        grossTotal += exposure
                        marginTotal += exposure / positionLeverage
                    }
                    grossTotal to marginTotal
                }
                val gross = abs(nextQuantity * symbolMark) + otherRisk.first
                val requiredMargin = abs(nextQuantity * symbolMark) / nextLeverage + otherRisk.second
                require(gross.isFinite() && requiredMargin.isFinite()) {
                    "Portfolio risk calculation is invalid; trading stopped."
                }
                val previousGross = abs(current * symbolMark) + otherRisk.first
                val increasesPortfolioRisk = gross > previousGross + 1e-8
                if (nextEquity <= 0 || (increasesPortfolioRisk &&
                        (gross > nextEquity * saved.maxExposureMultiple + 1e-8 ||
                            requiredMargin > nextEquity + 1e-8))
                ) throw IllegalArgumentException(
                    "Order exceeds available virtual margin or the " +
                        saved.maxExposureMultiple + "x portfolio exposure limit."
                )

                db.execSQL("UPDATE paper_account SET cash=? WHERE id=1", arrayOf(nextCash))
                if (abs(nextQuantity) < 1e-12) {
                    db.delete("paper_positions", "symbol=?", arrayOf(symbol))
                } else {
                    db.insertWithOnConflict("paper_positions", null, ContentValues().apply {
                        put("symbol", symbol); put("quantity", nextQuantity); put("average_entry", nextEntry)
                        put("leverage", nextLeverage); put("isolated_margin", nextMargin)
                        put("accumulated_funding", nextFunding)
                        put("updated_at", marketTimeMillis)
                    }, SQLiteDatabase.CONFLICT_REPLACE)
                }
                recordPositionEvent(
                    db, symbol, marketTimeMillis,
                    when {
                        abs(current) < 1e-12 -> "OPEN"
                        abs(nextQuantity) < 1e-12 -> "CLOSE"
                        current * nextQuantity < 0.0 -> "REVERSE"
                        abs(nextQuantity) > abs(current) -> "INCREASE"
                        else -> "REDUCE"
                    },
                    positionEventOrder
                )
                recordPositionCycleAdjustment(
                    db, symbol, current, nextQuantity, adjustment, marketTimeMillis
                )
                orderId = db.insertOrThrow("paper_trades", null, ContentValues().apply {
                    put("symbol", symbol); put("side", action); put("quantity", quantity); put("price", executionPrice)
                    put("notional", notional); put("fee", fee); put("realized_pnl", realized)
                    put("signal", normalizedSignal); put("decision_id", decisionId)
                    put("created_at", marketTimeMillis)
                })
            }
            val afterCash = db.rawQuery("SELECT cash FROM paper_account WHERE id=1", null).use {
                if (it.moveToFirst()) it.getDouble(0) else cash
            }
            var finalUnrealized = 0.0
            var exposure = 0.0
            db.rawQuery("SELECT symbol,quantity,average_entry FROM paper_positions", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val positionSymbol = cursor.getString(0)
                    val mark = portfolioMarks[positionSymbol]
                        ?: throw IllegalStateException("Fresh mark price unavailable for open position $positionSymbol.")
                    require(mark.isFinite() && mark > 0.0)
                    val positionQuantity = cursor.getDouble(1)
                    finalUnrealized += positionQuantity * (mark - cursor.getDouble(2))
                    exposure += abs(positionQuantity * mark)
                }
            }
            val finalEquity = afterCash + finalUnrealized
            require(
                afterCash.isFinite() && finalUnrealized.isFinite() &&
                    finalEquity.isFinite() && exposure.isFinite()
            ) { "Final account snapshot is invalid; trading stopped." }
            db.insertOrThrow("paper_snapshots", null, ContentValues().apply {
                put("timestamp", marketTimeMillis); put("equity", finalEquity)
                put("roi", (finalEquity - netCashAdjustmentsAt(db, marketTimeMillis)) / initialCash - 1.0); put("gross_exposure", exposure)
            })
            db.setTransactionSuccessful()
            return PaperExecution(action, orderId != null, orderId, rationale)
        } finally {
            db.endTransaction()
        }
    }


    /**
     * Stores a throttled mark-to-market equity point even when no trade is executed.
     * Returns false when a fresh mark is unavailable or the throttle window has not elapsed.
     */
    fun recordMarkToMarketSnapshot(
        markPrices: Map<String, Double>,
        minimumIntervalMillis: Long = 300_000L,
        marketTimeMillis: Long = System.currentTimeMillis()
    ): Boolean {
        require(marketTimeMillis > 0L) { "A valid market event time is required." }
        require(minimumIntervalMillis >= 0L)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val account = db.rawQuery(
                "SELECT initial_cash,cash FROM paper_account WHERE id=1", null
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getDouble(0) to cursor.getDouble(1)
            } ?: return false
            require(account.first.isFinite() && account.first > 0.0 && account.second.isFinite()) {
                "Stored account values are invalid; snapshot was not recorded."
            }
            val positions = db.rawQuery(
                "SELECT symbol,quantity,average_entry FROM paper_positions", null
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(
                        Triple(cursor.getString(0), cursor.getDouble(1), cursor.getDouble(2))
                    )
                }
            }
            var unrealized = 0.0
            var grossExposure = 0.0
            positions.forEach { position ->
                val mark = markPrices[position.first] ?: return false
                if (!mark.isFinite() || mark <= 0.0 ||
                    !position.second.isFinite() || !position.third.isFinite()
                ) return false
                unrealized += position.second * (mark - position.third)
                grossExposure += abs(position.second * mark)
            }
            if (!unrealized.isFinite() || !grossExposure.isFinite()) return false
            val now = marketTimeMillis
            val lastTimestamp = db.rawQuery(
                "SELECT timestamp FROM paper_snapshots ORDER BY id DESC LIMIT 1", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            if (!PaperRiskRules.shouldRecordSnapshot(
                    lastTimestamp, now, minimumIntervalMillis
                )
            ) {
                db.setTransactionSuccessful()
                return false
            }
            val equity = account.second + unrealized
            if (!equity.isFinite()) return false
            db.insertOrThrow("paper_snapshots", null, ContentValues().apply {
                put("timestamp", now); put("equity", equity)
                put("roi", (equity - netCashAdjustmentsAt(db, now)) / account.first - 1.0)
                put("gross_exposure", grossExposure)
            })
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Reads every summary input in one SQLite read transaction. Without this snapshot,
     * a concurrent worker commit could mix pre-trade cash with post-trade positions.
     */
    fun summary(markPrices: Map<String, Double>): PaperSummary? {
        val db = readableDatabase
        db.beginTransaction()
        try {
            val currentAccount = db.rawQuery(
                "SELECT initial_cash,cash,quote_currency,auto_enabled,auto_symbol FROM paper_account WHERE id=1",
                null
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else PaperAccount(
                    cursor.getDouble(0), cursor.getDouble(1), cursor.getString(2),
                    cursor.getInt(3) == 1, if (cursor.isNull(4)) null else cursor.getString(4)
                )
            } ?: return null
            val currentPositions = db.rawQuery(
                "SELECT symbol,quantity,average_entry,leverage,isolated_margin,accumulated_funding FROM paper_positions ORDER BY symbol",
                null
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(PaperPosition(
                        cursor.getString(0), cursor.getDouble(1), cursor.getDouble(2),
                        cursor.getDouble(3), cursor.getDouble(4), cursor.getDouble(5)
                    ))
                }
            }
            val totals = db.rawQuery(
                "SELECT COALESCE(SUM(realized_pnl),0),COALESCE(SUM(fee),0) FROM paper_trades", null
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getDouble(0) to cursor.getDouble(1)
                else 0.0 to 0.0
            }
            val fundingPnl = db.rawQuery(
                "SELECT COALESCE(SUM(payment),0) FROM paper_funding_payments", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getDouble(0) else 0.0 }
            val snapshotEquities = db.rawQuery(
                """SELECT s.equity - COALESCE((
                    SELECT SUM(a.amount) FROM paper_cash_adjustments a
                    WHERE a.created_at <= s.timestamp
                ),0) FROM paper_snapshots s ORDER BY s.id""".trimIndent(), null
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getDouble(0))
                }
            }
            val netCashAdjustments = db.rawQuery(
                "SELECT COALESCE(SUM(amount),0) FROM paper_cash_adjustments", null
            ).use { cursor -> cursor.moveToFirst(); cursor.getDouble(0) }
            val cycleStats = db.rawQuery(
                """SELECT
                    COUNT(*),
                    COALESCE(SUM(CASE WHEN net_pnl > 0.00000001 THEN 1 ELSE 0 END),0),
                    COALESCE(SUM(CASE WHEN net_pnl < -0.00000001 THEN 1 ELSE 0 END),0),
                    COALESCE(SUM(CASE WHEN ABS(net_pnl) <= 0.00000001 THEN 1 ELSE 0 END),0)
                FROM paper_position_cycles
                WHERE closed_at IS NOT NULL AND is_complete=1""".trimIndent(),
                null
            ).use { cursor ->
                cursor.moveToFirst()
                intArrayOf(cursor.getInt(0), cursor.getInt(1), cursor.getInt(2), cursor.getInt(3))
            }
            val result = PaperSummaryCalculator.calculate(
                account = currentAccount,
                positions = currentPositions,
                markPrices = markPrices,
                grossRealizedPnl = totals.first,
                fees = totals.second,
                fundingPnl = fundingPnl,
                snapshotEquities = snapshotEquities,
                netCashAdjustments = netCashAdjustments,
                closedCycles = cycleStats[0],
                winningCycles = cycleStats[1],
                losingCycles = cycleStats[2],
                breakevenCycles = cycleStats[3]
            )
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }


    /**
     * Checks isolated-position maintenance margin using mark prices and optional
     * contract-specific tiers. Forced fills use the observed half-spread estimate.
     * This remains an educational approximation, not an exchange liquidation engine.
     */
    fun liquidateBreachedPositions(
        markPrices: Map<String, Double>,
        maintenanceMarginRate: Double = 0.005,
        liquidationFeeRate: Double = 0.005,
        spreadBpsBySymbol: Map<String, Double> = emptyMap(),
        maintenanceTiers: List<MaintenanceMarginTier> = emptyList(),
        marketTimeMillis: Long = System.currentTimeMillis(),
        recordSnapshot: Boolean = true,
        positionEventOrder: Int = 0,
        maintenanceTierNotionalBySymbol: Map<String, Double> = emptyMap()
    ): List<String> {
        require(marketTimeMillis > 0L) { "A valid market event time is required." }
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.0..0.25)
        require(liquidationFeeRate.isFinite() && liquidationFeeRate in 0.0..0.05)
        val db = writableDatabase
        val liquidated = mutableListOf<String>()
        db.beginTransaction()
        try {
            val cashAtStart = db.rawQuery(
                "SELECT cash FROM paper_account WHERE id=1", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getDouble(0) else null }
                ?: return emptyList()
            require(cashAtStart.isFinite()) { "Stored account cash is invalid; liquidation stopped." }
            var cash = cashAtStart
            val feeSettings = settings()
            val openPositions = db.rawQuery(
                "SELECT symbol,quantity,average_entry,leverage,isolated_margin,accumulated_funding FROM paper_positions", null
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(
                        PaperPosition(cursor.getString(0), cursor.getDouble(1),
                            cursor.getDouble(2), cursor.getDouble(3),
                            cursor.getDouble(4), cursor.getDouble(5))
                    )
                }
            }
            PaperRiskRules.requirePositionMarkPrices(openPositions, markPrices)
            require(maintenanceTierNotionalBySymbol.keys.all { symbol -> openPositions.any { it.symbol == symbol } })
            maintenanceTierNotionalBySymbol.values.forEach { notional ->
                require(notional.isFinite() && notional > 0.0)
            }
            openPositions.forEach { position ->
                val mark = markPrices.getValue(position.symbol)
                require(
                    position.quantity.isFinite() && position.quantity != 0.0 &&
                        position.averageEntry.isFinite() && position.averageEntry > 0.0 &&
                        position.leverage.isFinite() && position.leverage in 1.0..200.0 &&
                        position.isolatedMargin.isFinite() && position.isolatedMargin >= 0.0 &&
                        position.accumulatedFunding.isFinite()
                ) { "Stored position values are invalid; liquidation stopped." }
                val quantity = position.quantity
                val notional = abs(quantity * mark)
                val isolatedMargin = position.isolatedMargin
                val unrealized = quantity * (mark - position.averageEntry)
                val isolatedEquity = isolatedMargin + position.accumulatedFunding + unrealized
                require(
                    notional.isFinite() && unrealized.isFinite() && isolatedEquity.isFinite()
                ) { "Isolated-wallet calculation is invalid; liquidation stopped." }
                val tier = PaperRiskRules.maintenanceTierForNotional(
                    maintenanceTierNotionalBySymbol[position.symbol] ?: notional,
                    maintenanceTiers, maintenanceMarginRate
                )
                val maintenance = (notional * tier.maintenanceMarginRate - tier.maintenanceAmount).coerceAtLeast(0.0)
                if (!PaperRiskRules.isLiquidationBreached(
                    quantity, position.averageEntry, mark,
                    position.leverage.coerceIn(1.0, 200.0), tier.maintenanceMarginRate,
                    isolatedMargin = isolatedMargin,
                    accumulatedFunding = position.accumulatedFunding,
                    maintenanceAmount = tier.maintenanceAmount
                )) return@forEach

                val closeSide = if (quantity > 0.0) "SELL" else "BUY"
                val spreadBps = PaperRiskRules.requireObservedSpreadBps(spreadBpsBySymbol[position.symbol])
                val executionPrice = PaperRiskRules.estimatedFillPrice(mark, closeSide, spreadBps)
                val executionNotional = abs(quantity * executionPrice)
                val realized = quantity * (executionPrice - position.averageEntry)
                val closeFee = if (feeSettings.feesEnabled) executionNotional * feeSettings.closeFeeRate else 0.0
                val liquidationFee = notional * liquidationFeeRate
                require(
                    executionNotional.isFinite() && realized.isFinite() &&
                        closeFee.isFinite() && liquidationFee.isFinite()
                ) { "Liquidation fill calculation is invalid; liquidation stopped." }
                val settlement = PaperRiskRules.settleIsolatedLiquidation(
                    realized, closeFee, liquidationFee,
                    (isolatedMargin + position.accumulatedFunding).coerceAtLeast(0.0)
                )
                val netRealized = settlement.first
                val chargedFees = settlement.second
                require(netRealized.isFinite() && chargedFees.isFinite() && chargedFees >= 0.0) {
                    "Liquidation settlement is invalid; liquidation stopped."
                }
                cash += netRealized
                require(cash.isFinite()) { "Post-liquidation account cash is invalid." }
                val decisionId = UUID.randomUUID().toString()
                val now = marketTimeMillis
                val side = closeSide
                db.insertOrThrow("paper_decisions", null, ContentValues().apply {
                    put("id", decisionId); put("symbol", position.symbol)
                    put("signal", "LIQUIDATION"); put("probability_up", 0.5)
                    put("action", "LIQUIDATION")
                    put("rationale", "Mark-price isolated margin breach: isolatedEquity=$isolatedEquity; maintenance=$maintenance; mark=$mark; estimatedFill=$executionPrice; spreadBps=$spreadBps; grossRealized=$realized; simulatedLiquidationFee=$liquidationFee; chargedFees=$chargedFees; bookedNet=$netRealized")
                    put("source_open_time", now); put("created_at", now)
                })
                db.insertOrThrow("paper_trades", null, ContentValues().apply {
                    put("symbol", position.symbol); put("side", "LIQUIDATION_$side")
                    put("quantity", abs(quantity)); put("price", executionPrice)
                    put("notional", executionNotional); put("fee", chargedFees)
                    put("realized_pnl", netRealized + chargedFees); put("signal", "LIQUIDATION")
                    put("decision_id", decisionId); put("created_at", now)
                })
                updateOpenPositionCycle(
                    db, position.symbol, now,
                    realizedDelta = netRealized + chargedFees,
                    feeDelta = chargedFees,
                    closeReason = "LIQUIDATION"
                )
                db.delete("paper_positions", "symbol=?", arrayOf(position.symbol))
                recordPositionEvent(db, position.symbol, now, "LIQUIDATION", positionEventOrder)
                liquidated += position.symbol
            }
            if (liquidated.isNotEmpty()) {
                db.execSQL("UPDATE paper_account SET cash=? WHERE id=1", arrayOf(cash))
                val initial = db.rawQuery(
                    "SELECT initial_cash FROM paper_account WHERE id=1", null
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getDouble(0) else 0.0 }
                val remaining = db.rawQuery(
                    "SELECT symbol,quantity,average_entry FROM paper_positions", null
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(
                            Triple(cursor.getString(0), cursor.getDouble(1), cursor.getDouble(2))
                        )
                    }
                }
                var remainingUnrealized = 0.0
                var remainingGross = 0.0
                val hasAllRemainingMarks = remaining.all { position ->
                    val remainingMark = markPrices[position.first]
                    if (remainingMark == null || !remainingMark.isFinite() || remainingMark <= 0.0) {
                        false
                    } else {
                        remainingUnrealized += position.second * (remainingMark - position.third)
                        remainingGross += abs(position.second * remainingMark)
                        true
                    }
                }
                if (recordSnapshot && hasAllRemainingMarks) {
                    val snapshotEquity = cash + remainingUnrealized
                    require(
                        remainingUnrealized.isFinite() && remainingGross.isFinite() &&
                            snapshotEquity.isFinite()
                    ) { "Post-liquidation snapshot is invalid; liquidation stopped." }
                    db.insertOrThrow("paper_snapshots", null, ContentValues().apply {
                        put("timestamp", marketTimeMillis); put("equity", snapshotEquity)
                        put("roi", if (initial > 0.0) {
                            (snapshotEquity - netCashAdjustmentsAt(db, marketTimeMillis)) / initial - 1.0
                        } else 0.0)
                        put("gross_exposure", remainingGross)
                    })
                }
            }
            db.setTransactionSuccessful()
            return liquidated
        } finally {
            db.endTransaction()
        }
    }


}

package com.moxquant.app.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "candles", primaryKeys = ["symbol", "interval", "openTime"])
data class CandleEntity(
    val symbol: String,
    val interval: String,
    val openTime: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val closeTime: Long
)

@Entity(tableName = "mark_price_candles", primaryKeys = ["symbol", "interval", "openTime"])
data class MarkPriceCandleEntity(
    val symbol: String,
    val interval: String,
    val openTime: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val closeTime: Long
)

@Entity(tableName = "ticker_snapshots")
data class TickerEntity(
    @PrimaryKey val symbol: String,
    val lastPrice: Double,
    val priceChangePercent: Double,
    val highPrice: Double,
    val lowPrice: Double,
    val quoteVolume: Double,
    val markPrice: Double,
    val indexPrice: Double,
    val fundingRate: Double,
    val openInterest: Double,
    val spreadBps: Double?,
    val updatedAt: Long
)

@Dao
interface MarketDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putCandles(rows: List<CandleEntity>)

    @Query("SELECT * FROM candles WHERE symbol = :symbol AND interval = :interval ORDER BY openTime DESC LIMIT 300")
    suspend fun candles(symbol: String, interval: String): List<CandleEntity>

    @Query("SELECT * FROM candles WHERE symbol = :symbol AND interval = :interval ORDER BY openTime ASC")
    suspend fun allCandles(symbol: String, interval: String): List<CandleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMarkCandles(rows: List<MarkPriceCandleEntity>)

    /**
     * Keep the two price domains for a replay symbol in one Room transaction.
     * A process death must not leave a newly cached trade series paired with
     * an older mark-price series (or vice versa).
     */
    @Transaction
    suspend fun putReplayPricePair(
        tradeRows: List<CandleEntity>,
        markRows: List<MarkPriceCandleEntity>
    ) {
        require(tradeRows.isNotEmpty() && markRows.isNotEmpty())
        require(tradeRows.map { it.openTime } == markRows.map { it.openTime }) {
            "Replay trade and mark-price cache rows must have identical timestamps."
        }
        putCandles(tradeRows)
        putMarkCandles(markRows)
    }

    @Query("SELECT * FROM mark_price_candles WHERE symbol = :symbol AND interval = :interval AND openTime >= :fromTime AND closeTime <= :toTime ORDER BY openTime ASC")
    suspend fun markCandles(symbol: String, interval: String, fromTime: Long, toTime: Long): List<MarkPriceCandleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putTicker(ticker: TickerEntity)

    /**
     * REST refreshes and WebSocket persistence can finish out of order. Serialize
     * the compare-and-write so an older exchange Mark Price timestamp cannot
     * replace a newer cached snapshot.
     */
    @Transaction
    suspend fun putTickerIfNotOlder(value: TickerEntity) {
        val current = ticker(value.symbol)
        if (current == null || value.updatedAt >= current.updatedAt) {
            putTicker(value)
        }
    }

    @Query("SELECT * FROM ticker_snapshots WHERE symbol = :symbol LIMIT 1")
    suspend fun ticker(symbol: String): TickerEntity?

    @Query("DELETE FROM candles WHERE openTime < :cutoff")
    suspend fun pruneCandles(cutoff: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putNews(rows: List<NewsEntity>)

    @Query("SELECT * FROM news_items ORDER BY publishedAt DESC LIMIT 200")
    suspend fun recentNews(): List<NewsEntity>

    @Query("DELETE FROM news_items WHERE publishedAt < :cutoff")
    suspend fun pruneNews(cutoff: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putFunding(rows: List<FundingEntity>)

    /** Writes the complete synchronized replay funding cache in one transaction. */
    @Transaction
    suspend fun putReplayFundingBatch(rowsBySymbol: Map<String, List<FundingEntity>>) {
        require(rowsBySymbol.isNotEmpty())
        rowsBySymbol.forEach { (symbol, rows) ->
            require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
            require(rows.all { it.symbol == symbol })
            if (rows.isNotEmpty()) putFunding(rows)
        }
    }

    @Query("SELECT * FROM funding_observations WHERE symbol = :symbol ORDER BY fundingTime ASC")
    suspend fun funding(symbol: String): List<FundingEntity>

    @Query("SELECT MAX(fundingTime) FROM funding_observations WHERE symbol = :symbol")
    suspend fun latestFundingTime(symbol: String): Long?

    @Query("DELETE FROM funding_observations WHERE fundingTime < :cutoff")
    suspend fun pruneFunding(cutoff: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putOpenInterest(rows: List<OpenInterestEntity>)

    @Query("SELECT * FROM open_interest_observations WHERE symbol = :symbol AND period = :period ORDER BY timestamp ASC")
    suspend fun openInterest(symbol: String, period: String): List<OpenInterestEntity>

    @Query("DELETE FROM open_interest_observations WHERE timestamp < :cutoff")
    suspend fun pruneOpenInterest(cutoff: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertForecastIfAbsent(record: ForecastEntity): Long

    @Query("SELECT * FROM forecast_records WHERE symbol = :symbol AND interval = :interval ORDER BY sourceOpenTime DESC LIMIT 200")
    suspend fun recentForecasts(symbol: String, interval: String): List<ForecastEntity>

    @Query("SELECT * FROM forecast_records ORDER BY sourceOpenTime DESC, id DESC LIMIT :limit")
    suspend fun recentForecastsPage(limit: Int): List<ForecastEntity>

    @Query("SELECT * FROM forecast_records WHERE sourceOpenTime < :beforeTime OR (sourceOpenTime = :beforeTime AND id < :beforeId) ORDER BY sourceOpenTime DESC, id DESC LIMIT :limit")
    suspend fun forecastPageBefore(beforeTime: Long, beforeId: String, limit: Int): List<ForecastEntity>

    @Query("SELECT * FROM forecast_records WHERE evaluatedAt IS NULL ORDER BY sourceOpenTime ASC")
    suspend fun allPendingForecasts(): List<ForecastEntity>

    @Query("SELECT COUNT(*) FROM forecast_records")
    suspend fun forecastCount(): Int

    @Query("SELECT * FROM forecast_records WHERE symbol = :symbol AND interval = :interval AND evaluatedAt IS NULL")
    suspend fun pendingForecasts(symbol: String, interval: String): List<ForecastEntity>

    @Query("UPDATE forecast_records SET actualReturn = :actualReturn, actualDirection = :actualDirection, evaluatedAt = :evaluatedAt WHERE id = :id AND evaluatedAt IS NULL")
    suspend fun evaluateForecast(id: String, actualReturn: Double, actualDirection: Int, evaluatedAt: Long): Int

    @Query("DELETE FROM forecast_records WHERE sourceOpenTime < :cutoff")
    suspend fun pruneForecasts(cutoff: Long)
}

@Entity(tableName = "news_items")
data class NewsEntity(
    @PrimaryKey val id: String,
    val sourceFeed: String,
    val title: String,
    val url: String,
    val publishedAt: Long,
    val assets: String,
    val sentimentScore: Double,
    @ColumnInfo(defaultValue = "''") val description: String = ""
)

@Entity(tableName = "funding_observations", primaryKeys = ["symbol", "fundingTime"])
data class FundingEntity(
    val symbol: String,
    val fundingTime: Long,
    val fundingRate: Double,
    val markPrice: Double
)

@Entity(tableName = "open_interest_observations", primaryKeys = ["symbol", "period", "timestamp"])
data class OpenInterestEntity(
    val symbol: String,
    val period: String,
    val timestamp: Long,
    val openInterest: Double,
    val openInterestValue: Double
)

@Entity(tableName = "forecast_records")
data class ForecastEntity(
    @PrimaryKey val id: String,
    val symbol: String,
    val interval: String,
    val horizon: Int,
    val sourceOpenTime: Long,
    val sourcePrice: Double,
    val probabilityUp: Double,
    val expectedReturn: Double,
    val expectedPrice: Double,
    val lowerPrice: Double,
    val upperPrice: Double,
    val signal: String,
    val actualReturn: Double?,
    val actualDirection: Int?,
    val evaluatedAt: Long?,
    val marketRegime: String? = null,
    val riskLevel: String? = null,
    val supportPrice: Double? = null,
    val resistancePrice: Double? = null
)

@Database(entities = [CandleEntity::class, TickerEntity::class, NewsEntity::class, FundingEntity::class, OpenInterestEntity::class, ForecastEntity::class, MarkPriceCandleEntity::class], version = 8, exportSchema = false)
abstract class MoxDatabase : RoomDatabase() {
    abstract fun marketDao(): MarketDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("""CREATE TABLE IF NOT EXISTS news_items (
                    id TEXT NOT NULL PRIMARY KEY,
                    sourceFeed TEXT NOT NULL,
                    title TEXT NOT NULL,
                    url TEXT NOT NULL,
                    publishedAt INTEGER NOT NULL,
                    assets TEXT NOT NULL,
                    sentimentScore REAL NOT NULL
                )""")
            }
        }
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("""CREATE TABLE IF NOT EXISTS funding_observations (
                    symbol TEXT NOT NULL, fundingTime INTEGER NOT NULL, fundingRate REAL NOT NULL,
                    markPrice REAL NOT NULL, PRIMARY KEY(symbol, fundingTime)
                )""")
                database.execSQL("""CREATE TABLE IF NOT EXISTS open_interest_observations (
                    symbol TEXT NOT NULL, period TEXT NOT NULL, timestamp INTEGER NOT NULL,
                    openInterest REAL NOT NULL, openInterestValue REAL NOT NULL,
                    PRIMARY KEY(symbol, period, timestamp)
                )""")
            }
        }
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("""CREATE TABLE IF NOT EXISTS forecast_records (
                    id TEXT NOT NULL PRIMARY KEY, symbol TEXT NOT NULL, interval TEXT NOT NULL,
                    horizon INTEGER NOT NULL, sourceOpenTime INTEGER NOT NULL, sourcePrice REAL NOT NULL,
                    probabilityUp REAL NOT NULL, expectedReturn REAL NOT NULL, expectedPrice REAL NOT NULL,
                    lowerPrice REAL NOT NULL, upperPrice REAL NOT NULL, signal TEXT NOT NULL,
                    actualReturn REAL, actualDirection INTEGER, evaluatedAt INTEGER
                )""")
            }
        }
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("""CREATE TABLE IF NOT EXISTS mark_price_candles (
                    symbol TEXT NOT NULL, interval TEXT NOT NULL, openTime INTEGER NOT NULL,
                    open REAL NOT NULL, high REAL NOT NULL, low REAL NOT NULL, close REAL NOT NULL,
                    closeTime INTEGER NOT NULL, PRIMARY KEY(symbol, interval, openTime)
                )""")
            }
        }
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE forecast_records ADD COLUMN marketRegime TEXT")
                database.execSQL("ALTER TABLE forecast_records ADD COLUMN riskLevel TEXT")
            }
        }
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE news_items ADD COLUMN description TEXT NOT NULL DEFAULT ''")
            }
        }
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE forecast_records ADD COLUMN supportPrice REAL")
                database.execSQL("ALTER TABLE forecast_records ADD COLUMN resistancePrice REAL")
            }
        }
        @Volatile private var INSTANCE: MoxDatabase? = null

        fun get(context: Context): MoxDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                MoxDatabase::class.java,
                "mox-market.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8).build().also { INSTANCE = it }
        }
    }
}

/**
 * Validates market observations at the persistence boundary as well as at the
 * network boundary. This prevents alternate callers or future sync paths from
 * poisoning the local cache with rows that downstream analytics would reject.
 */
internal object MarketCacheValidation {
    fun candles(symbol: String, interval: String, rows: List<Candle>): List<Candle> {
        require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
        val unique = OfflineReplayPlanner.validateUniqueCandles(rows)
        require(unique.isNotEmpty() && unique.all { MarketRepository.isValidCandle(it, interval) }) {
            "Refusing to cache empty or malformed trade-price candle history."
        }
        return unique
    }

    fun markPriceCandles(symbol: String, interval: String, rows: List<Candle>): List<Candle> {
        require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
        val unique = OfflineReplayPlanner.validateUniqueCandles(rows)
        require(unique.isNotEmpty() && unique.all { MarketRepository.isValidCandle(it, interval) }) {
            "Refusing to cache empty or malformed Mark Price candle history."
        }
        return unique
    }

    fun funding(symbol: String, rows: List<FundingObservation>): List<FundingObservation> {
        require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
        OfflineReplayPlanner.validateUniqueFundingEvents(rows)
        return rows.sortedBy { it.fundingTime }
    }

    fun openInterest(
        symbol: String,
        period: String,
        rows: List<OpenInterestObservation>
    ): List<OpenInterestObservation> {
        require(symbol.matches(Regex("[A-Z0-9]{3,20}")))
        require(period in setOf("5m", "15m", "30m", "1h", "2h", "4h"))
        return OfflineReplayPlanner.validateUniqueOpenInterestObservations(rows)
    }

    fun ticker(value: MarketTicker): MarketTicker {
        require(value.symbol.matches(Regex("[A-Z0-9]{3,20}")))
        require(value.updatedAt > 0L)
        require(value.lastPrice.isFinite() && value.lastPrice > 0.0)
        require(value.markPrice.isFinite() && value.markPrice > 0.0)
        require(value.indexPrice.isFinite() && value.indexPrice > 0.0)
        require(value.highPrice.isFinite() && value.highPrice > 0.0)
        require(value.lowPrice.isFinite() && value.lowPrice > 0.0)
        require(value.highPrice >= value.lowPrice)
        require(value.priceChangePercent.isFinite())
        require(value.quoteVolume.isFinite() && value.quoteVolume >= 0.0)
        require(value.fundingRate.isFinite())
        require(value.openInterest.isFinite() && value.openInterest >= 0.0)
        require(value.spreadBps == null || value.spreadBps.isFinite() && value.spreadBps >= 0.0)
        return value
    }
}

class LocalMarketStore(context: Context) {
    private val dao = MoxDatabase.get(context).marketDao()

    suspend fun saveMarkPriceCandles(symbol: String, interval: String, rows: List<Candle>) {
        val validated = MarketCacheValidation.markPriceCandles(symbol, interval, rows)
        dao.putMarkCandles(validated.map {
            MarkPriceCandleEntity(symbol, interval, it.openTime, it.open, it.high, it.low, it.close, it.closeTime)
        })
    }

    /** Atomically persists the validated trade/mark pair used by offline replay. */
    suspend fun saveReplayPricePair(
        symbol: String,
        interval: String,
        tradeRows: List<Candle>,
        markRows: List<Candle>
    ) {
        require(interval.isNotBlank())
        val validatedTradeRows = MarketCacheValidation.candles(symbol, interval, tradeRows)
        val validatedMarkRows = MarketCacheValidation.markPriceCandles(symbol, interval, markRows)
        require(validatedTradeRows.map { it.openTime } == validatedMarkRows.map { it.openTime }) {
            "Replay trade and mark-price cache rows must have identical timestamps."
        }
        dao.putReplayPricePair(
            validatedTradeRows.map {
                CandleEntity(symbol, interval, it.openTime, it.open, it.high, it.low, it.close, it.volume, it.closeTime)
            },
            validatedMarkRows.map {
                MarkPriceCandleEntity(symbol, interval, it.openTime, it.open, it.high, it.low, it.close, it.closeTime)
            }
        )
    }

    suspend fun loadMarkPriceCandles(
        symbol: String, interval: String, fromTime: Long, toTime: Long
    ): List<Candle> = dao.markCandles(symbol, interval, fromTime, toTime).map {
        Candle(it.openTime, it.open, it.high, it.low, it.close, 0.0, it.closeTime)
    }

    suspend fun saveTicker(value: MarketTicker) {
        val validated = MarketCacheValidation.ticker(value)
        dao.putTickerIfNotOlder(TickerEntity(
            validated.symbol, validated.lastPrice, validated.priceChangePercent, validated.highPrice,
            validated.lowPrice, validated.quoteVolume, validated.markPrice, validated.indexPrice,
            validated.fundingRate, validated.openInterest, validated.spreadBps, validated.updatedAt
        ))
    }

    suspend fun loadTicker(symbol: String): MarketTicker? = dao.ticker(symbol)?.let {
        MarketTicker(
            it.symbol, it.lastPrice, it.priceChangePercent, it.highPrice, it.lowPrice,
            it.quoteVolume, it.markPrice, it.indexPrice, it.fundingRate,
            it.openInterest, it.spreadBps, it.updatedAt
        )
    }

    suspend fun saveCandles(symbol: String, interval: String, rows: List<Candle>) {
        val validated = MarketCacheValidation.candles(symbol, interval, rows)
        dao.putCandles(validated.map {
            CandleEntity(symbol, interval, it.openTime, it.open, it.high, it.low, it.close, it.volume, it.closeTime)
        })
        dao.pruneCandles(System.currentTimeMillis() - 1100L * 24 * 60 * 60 * 1000)
    }

    suspend fun loadCandles(symbol: String, interval: String): List<Candle> =
        dao.candles(symbol, interval).asReversed().map {
            Candle(it.openTime, it.open, it.high, it.low, it.close, it.volume, it.closeTime)
        }

    suspend fun loadAllCandles(symbol: String, interval: String): List<Candle> =
        dao.allCandles(symbol, interval).map {
            Candle(it.openTime, it.open, it.high, it.low, it.close, it.volume, it.closeTime)
        }

    suspend fun saveNews(rows: List<NewsHeadline>) {
        val validated = OfflineReplayPlanner.normalizeNewsObservations(rows)
        dao.putNews(validated.map {
            NewsEntity(it.id, it.sourceFeed, it.title, it.url, it.publishedAt, it.assets, it.sentimentScore, it.description)
        })
        dao.pruneNews(System.currentTimeMillis() - 180L * 24 * 60 * 60 * 1000)
    }

    suspend fun loadNews(): List<NewsHeadline> = dao.recentNews().map {
        NewsHeadline(it.id, it.sourceFeed, it.title, it.url, it.publishedAt, it.assets, it.sentimentScore, it.description)
    }

    suspend fun saveFunding(symbol: String, rows: List<FundingObservation>) {
        val validated = MarketCacheValidation.funding(symbol, rows)
        dao.putFunding(validated.map { FundingEntity(symbol, it.fundingTime, it.fundingRate, it.markPrice) })
        dao.pruneFunding(System.currentTimeMillis() - 400L * 24 * 60 * 60 * 1000)
    }

    /**
     * Replay backfills must not be pruned by the rolling 400-day live-cache
     * policy before the offline ledger has consumed the requested interval.
     */
    suspend fun saveReplayFunding(symbol: String, rows: List<FundingObservation>) {
        val validated = MarketCacheValidation.funding(symbol, rows)
        dao.putFunding(validated.map { FundingEntity(symbol, it.fundingTime, it.fundingRate, it.markPrice) })
    }

    /**
     * Persists all symbols only after synchronized replay coverage validation.
     * The transaction prevents a process death from leaving a mixed-symbol
     * funding cache generation.
     */
    suspend fun saveReplayFundingBatch(rowsBySymbol: Map<String, List<FundingObservation>>) {
        require(rowsBySymbol.isNotEmpty())
        val entities = rowsBySymbol.mapValues { (symbol, rows) ->
            MarketCacheValidation.funding(symbol, rows).map {
                FundingEntity(symbol, it.fundingTime, it.fundingRate, it.markPrice)
            }
        }
        dao.putReplayFundingBatch(entities)
    }

    suspend fun loadFunding(symbol: String): List<FundingObservation> = dao.funding(symbol).map {
        FundingObservation(it.fundingTime, it.fundingRate, it.markPrice)
    }

    suspend fun latestFundingTime(symbol: String): Long? =
        dao.latestFundingTime(symbol)

    suspend fun saveOpenInterest(symbol: String, period: String, rows: List<OpenInterestObservation>) {
        val validated = MarketCacheValidation.openInterest(symbol, period, rows)
        dao.putOpenInterest(validated.map {
            OpenInterestEntity(symbol, period, it.timestamp, it.openInterest, it.openInterestValue)
        })
        dao.pruneOpenInterest(System.currentTimeMillis() - 35L * 24 * 60 * 60 * 1000)
    }

    suspend fun loadOpenInterest(symbol: String, period: String): List<OpenInterestObservation> =
        dao.openInterest(symbol, period).map {
            OpenInterestObservation(it.timestamp, it.openInterest, it.openInterestValue)
        }

    /** Inserts a forecast once; re-saving the same candle must never erase its evaluated outcome. */
    suspend fun saveForecast(record: ForecastRecord): Boolean {
        require(record.id.isNotBlank() && record.symbol.isNotBlank())
        require(record.sourceOpenTime > 0L && record.sourcePrice.isFinite() && record.sourcePrice > 0.0)
        require(record.probabilityUp.isFinite() && record.probabilityUp in 0.0..1.0)
        require(record.expectedReturn.isFinite() && record.expectedPrice.isFinite() &&
            record.lowerPrice.isFinite() && record.upperPrice.isFinite())
        val inserted = dao.insertForecastIfAbsent(ForecastEntity(
            record.id, record.symbol, record.interval, record.horizon, record.sourceOpenTime,
            record.sourcePrice, record.probabilityUp, record.expectedReturn, record.expectedPrice,
            record.lowerPrice, record.upperPrice, record.signal, record.actualReturn,
            record.actualDirection, record.evaluatedAt, record.marketRegime, record.riskLevel,
            record.supportPrice, record.resistancePrice
        )) != -1L
        if (inserted) {
            dao.pruneForecasts(System.currentTimeMillis() - 365L * 24 * 60 * 60 * 1000)
        }
        return inserted
    }

    private fun ForecastEntity.toRecord() = ForecastRecord(
        id, symbol, interval, horizon, sourceOpenTime, sourcePrice, probabilityUp,
        expectedReturn, expectedPrice, lowerPrice, upperPrice, signal, actualReturn,
        actualDirection, evaluatedAt, marketRegime ?: "UNKNOWN", riskLevel ?: "UNKNOWN",
        supportPrice, resistancePrice
    )

    suspend fun loadForecasts(symbol: String, interval: String): List<ForecastRecord> =
        dao.recentForecasts(symbol, interval).map { it.toRecord() }

    /** All symbols and candle intervals share one chronological history feed. */
    suspend fun loadForecastsPage(limit: Int = 100): List<ForecastRecord> =
        dao.recentForecastsPage(limit.coerceIn(1, 500)).map { it.toRecord() }

    suspend fun loadForecastsBefore(beforeTime: Long, beforeId: String, limit: Int = 100): List<ForecastRecord> =
        dao.forecastPageBefore(beforeTime, beforeId, limit.coerceIn(1, 500)).map { it.toRecord() }

    suspend fun forecastCount(): Int = dao.forecastCount()

    /** Evaluate each pending forecast using its own symbol, interval and horizon. */
    suspend fun evaluateAllPendingForecasts(
        evaluationTimeMillis: Long = System.currentTimeMillis()
    ): Int {
        require(evaluationTimeMillis > 0L)
        val pending = dao.allPendingForecasts()
        var evaluated = 0
        pending.groupBy { it.symbol to it.interval }.forEach groupLoop@ { (key, records) ->
            val (symbol, interval) = key
            val intervalMillis = when (interval) {
                "5m" -> 300_000L
                "15m" -> 900_000L
                "1h" -> 3_600_000L
                "4h" -> 14_400_000L
                "1d" -> 86_400_000L
                else -> return@groupLoop
            }
            val candles = dao.allCandles(symbol, interval).associate { entity ->
                entity.openTime to Candle(entity.openTime, entity.open, entity.high, entity.low, entity.close, entity.volume, entity.closeTime)
            }
            records.forEach recordLoop@ { record ->
                if (record.horizon !in 1..288) return@recordLoop
                val targetTime = record.sourceOpenTime + intervalMillis * record.horizon
                if (!hasCompleteForecastWindow(record.sourceOpenTime, record.horizon, intervalMillis, candles)) return@recordLoop
                val target = candles[targetTime] ?: return@recordLoop
                if (target.closeTime >= evaluationTimeMillis ||
                    !record.sourcePrice.isFinite() || record.sourcePrice <= 0.0) return@recordLoop
                val actualReturn = target.close / record.sourcePrice - 1.0
                if (!actualReturn.isFinite()) return@recordLoop
                val actualDirection = forecastOutcomeDirection(actualReturn)
                if (dao.evaluateForecast(record.id, actualReturn, actualDirection, evaluationTimeMillis) > 0) {
                    evaluated++
                }
            }
        }
        return evaluated
    }

    suspend fun evaluatePendingForecasts(
        symbol: String,
        interval: String,
        evaluationTimeMillis: Long = System.currentTimeMillis()
    ): Int {
        require(evaluationTimeMillis > 0L)
        val intervalMillis = when (interval) {
            "5m" -> 300_000L
            "15m" -> 900_000L
            "1h" -> 3_600_000L
            "4h" -> 14_400_000L
            "1d" -> 86_400_000L
            else -> return 0
        }
        val candles = dao.allCandles(symbol, interval).associate { entity ->
            entity.openTime to Candle(entity.openTime, entity.open, entity.high, entity.low, entity.close, entity.volume, entity.closeTime)
        }
        val pending = dao.pendingForecasts(symbol, interval)
        var evaluated = 0
        pending.forEach { record ->
            if (record.horizon !in 1..288) return@forEach
            val targetTime = record.sourceOpenTime + intervalMillis * record.horizon
            val target = candles[targetTime] ?: return@forEach
            // Require every candle in the forecast window; a missing intermediate
            // candle makes the outcome unscorable rather than silently gradeable.
            val completeWindow = hasCompleteForecastWindow(record.sourceOpenTime, record.horizon, intervalMillis, candles)
            if (!completeWindow || target.closeTime >= evaluationTimeMillis ||
                !record.sourcePrice.isFinite() || record.sourcePrice <= 0.0
            ) return@forEach
            val actualReturn = target.close / record.sourcePrice - 1.0
            if (!actualReturn.isFinite()) return@forEach
            val actualDirection = forecastOutcomeDirection(actualReturn)
            val updated = dao.evaluateForecast(record.id, actualReturn, actualDirection, evaluationTimeMillis)
            if (updated > 0) evaluated++
        }
        return evaluated
    }
}


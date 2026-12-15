package com.moxquant.app.model

import com.moxquant.app.data.Candle
import com.moxquant.app.data.FundingObservation
import com.moxquant.app.data.OpenInterestObservation
import com.moxquant.app.data.NewsHeadline
import com.moxquant.app.data.OfflineReplayPlanner
import com.moxquant.app.data.PaperPosition
import com.moxquant.app.data.MaintenanceMarginTier
import com.moxquant.app.data.PaperRiskRules
import com.moxquant.app.data.ReplayExitReason
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

data class TechnicalSnapshot(
    val rsi14: Double,
    val macdHistogram: Double,
    val bollingerPosition: Double,
    val atrPercent: Double,
    val volumeZScore: Double
)

data class MobileTrainingResult(
    val samples: Int,
    val holdoutAccuracy: Double,
    val majorityBaseline: Double,
    val brierScore: Double,
    val returnMae: Double,
    val validationReturnMae: Double,
    val validationReturnBaseline: Double,
    val holdoutReturnBaseline: Double,
    val returnForecastApproved: Boolean,
    val validationAccuracy: Double,
    val validationBaseline: Double,
    val validationBrier: Double,
    val edgeApproved: Boolean,
    val validationIndependentSamples: Int,
    val holdoutIndependentSamples: Int,
    val validationAccuracyLower95: Double,
    val validationAccuracyUpper95: Double,
    val validationCalibrationError: Double,
    val holdoutCalibrationError: Double,
    val holdoutAccuracyLower95: Double,
    val holdoutAccuracyUpper95: Double,
    val trainingUpRate: Double,
    val calibrationUpRate: Double,
    val validationUpRate: Double,
    val holdoutUpRate: Double
)

data class MobileBacktestResult(
    val trades: Int,
    val totalReturn: Double,
    val maxDrawdown: Double,
    val winRate: Double,
    val profitFactor: Double,
    val sharpe: Double,
    val edgeApproved: Boolean,
    val stopLosses: Int = 0,
    val liquidations: Int = 0,
    /** Trading fees as a percentage of starting account equity. */
    val feesPaidPctOfInitialEquity: Double = 0.0,
    /** Positive means net funding paid; negative means net funding received. */
    val fundingNetCostPctOfInitialEquity: Double = 0.0
)

internal data class BacktestRiskOutcome(
    val exitIndex: Int,
    val exitPrice: Double,
    val liquidation: Boolean,
    val stopLoss: Boolean,
    val accumulatedFunding: Double,
    /** Worst conservative mark-to-market PnL observed before the exit, including settled funding. */
    val worstUnrealizedPnl: Double,
    /** Best mark-to-market PnL observed; used as the intratrade high-water mark. */
    val bestUnrealizedPnl: Double
)

data class MobileForecast(
    val probabilityUp: Double,
    val expectedReturn: Double,
    val expectedPrice: Double,
    val lowerPrice: Double,
    val upperPrice: Double,
    val signal: String,
    val holdoutAccuracy: Double,
    val majorityBaseline: Double,
    val brierScore: Double,
    val returnMae: Double,
    val validationReturnMae: Double,
    val validationReturnBaseline: Double,
    val holdoutReturnBaseline: Double,
    val returnForecastApproved: Boolean,
    val validationAccuracy: Double,
    val validationBaseline: Double,
    val validationBrier: Double,
    val validationCalibrationError: Double,
    val holdoutCalibrationError: Double,
    val trainingUpRate: Double,
    val calibrationUpRate: Double,
    val validationUpRate: Double,
    val holdoutUpRate: Double,
    val validationIndependentSamples: Int,
    val holdoutIndependentSamples: Int,
    val atrPercent: Double,
    val realizedVolatilityPercent: Double,
    val marketRegime: String,
    val riskLevel: String,
    val atrPercentile: Double,
    val supportPrice: Double?,
    val resistancePrice: Double?,
    val contextGateReasons: List<String>,
    val sourceOpenTime: Long,
    val sourcePrice: Double
)

private data class Sample(val x: DoubleArray, val direction: Double, val futureReturn: Double, val candleIndex: Int)
private data class Indicators(
    val close: DoubleArray,
    val ema12: DoubleArray,
    val ema26: DoubleArray,
    val ema50: DoubleArray,
    val macdSignal: DoubleArray,
    val context: MobileContextFeatures
)
private data class PlattCalibration(
    val slope: Double,
    val intercept: Double,
    val fitSucceeded: Boolean
)
private data class ModelData(
    val asset: String,
    val horizon: Int,
    val intervalMillis: Long,
    /** Latest label close used by optimizer, probability calibration or residual calibration. */
    val modelFitThroughCloseTime: Long,
    /** Latest label close inspected by the final approval holdout. */
    val holdoutEvaluatedThroughCloseTime: Long,
    val means: DoubleArray,
    val scales: DoubleArray,
    val directionWeights: DoubleArray,
    val directionBias: Double,
    val calibrationA: Double,
    val calibrationB: Double,
    val calibrationFitSucceeded: Boolean,
    val returnWeights: DoubleArray,
    val returnBias: Double,
    val returnMean: Double,
    val returnScale: Double,
    val residualLow: Double,
    val residualHigh: Double,
    val accuracy: Double,
    val baseline: Double,
    val brier: Double,
    val validationAccuracy: Double,
    val validationBaseline: Double,
    val validationBrier: Double,
    val validationCalibrationError: Double,
    val holdoutCalibrationError: Double,
    val trainingUpRate: Double,
    val calibrationUpRate: Double,
    val validationUpRate: Double,
    val holdoutUpRate: Double,
    val returnMae: Double,
    val validationReturnMae: Double,
    val validationReturnBaseline: Double,
    val holdoutReturnBaseline: Double,
    val returnForecastApproved: Boolean,
    val validationIndependentSamples: Int,
    val holdoutIndependentSamples: Int,
    val validationEdgeApproved: Boolean,
    val edgeApproved: Boolean
)

object MobileQuantModel {
    const val DEFAULT_AI_CONFIDENCE_THRESHOLD = 0.62

    internal fun evaluationStartsAfterModelFit(
        modelFitThroughCloseTime: Long,
        evaluationSignalCloseTime: Long
    ): Boolean = modelFitThroughCloseTime > 0L &&
        evaluationSignalCloseTime > modelFitThroughCloseTime

    internal fun predictionIsAfterApprovalEvaluation(
        sourceCloseTime: Long,
        holdoutEvaluatedThroughCloseTime: Long
    ): Boolean = holdoutEvaluatedThroughCloseTime > 0L &&
        sourceCloseTime >= holdoutEvaluatedThroughCloseTime

    /** Backtests must start after both model fitting and the holdout approval decision. */
    internal fun backtestStartsAfterModelApproval(
        modelFitThroughCloseTime: Long,
        holdoutEvaluatedThroughCloseTime: Long,
        evaluationSignalCloseTime: Long
    ): Boolean = evaluationStartsAfterModelFit(
        modelFitThroughCloseTime, evaluationSignalCloseTime
    ) && predictionIsAfterApprovalEvaluation(
        evaluationSignalCloseTime, holdoutEvaluatedThroughCloseTime
    )

    /** Match live forecast approval to the stricter backtest entry contract. */
    internal fun approvalGateReasons(
        edgeApproved: Boolean,
        returnForecastApproved: Boolean
    ): List<String> = buildList {
        if (!edgeApproved) add("MODEL_EDGE_NOT_APPROVED")
        if (!returnForecastApproved) add("RETURN_FORECAST_NOT_APPROVED")
    }

    /** Direction and return heads must not issue contradictory directional signals. */
    internal fun returnDirectionConsistent(signal: String, expectedReturn: Double): Boolean {
        if (!expectedReturn.isFinite()) return false
        return when (signal.uppercase()) {
            "BULLISH_BIAS", "UP" -> expectedReturn > 0.0
            "BEARISH_BIAS", "DOWN" -> expectedReturn < 0.0
            else -> true
        }
    }

    /** Reject ambiguous or unusable funding observations before they become model features. */
    internal fun hasValidFundingObservations(rows: List<FundingObservation>): Boolean =
        runCatching { OfflineReplayPlanner.normalizeFundingObservations(rows) }.isSuccess

    internal fun fundingReturnCost(
        fundingQuoteAmountPerUnit: Double,
        entryPrice: Double,
        direction: Int
    ): Double {
        if (!fundingQuoteAmountPerUnit.isFinite() || !entryPrice.isFinite() ||
            entryPrice <= 0.0 || direction !in setOf(-1, 1)
        ) return Double.NaN
        return fundingQuoteAmountPerUnit / entryPrice * direction
    }

    internal fun rebaseExpectedReturnForEntry(
        sourceClose: Double,
        expectedReturnFromSourceClose: Double,
        entryPrice: Double
    ): Double {
        if (!sourceClose.isFinite() || sourceClose <= 0.0 ||
            !expectedReturnFromSourceClose.isFinite() ||
            expectedReturnFromSourceClose !in -0.95..0.95 ||
            !entryPrice.isFinite() || entryPrice <= 0.0
        ) return Double.NaN
        val targetPrice = sourceClose * (1.0 + expectedReturnFromSourceClose)
        if (!targetPrice.isFinite() || targetPrice <= 0.0) return Double.NaN
        return targetPrice / entryPrice - 1.0
    }

    /**
     * Offline replay forecasts from the preceding closed candle, settles the current
     * candle's risk/funding events, then executes the AI order at that candle's close.
     * Keep backtest entry/exit indices aligned with that same execution schedule.
     */
    internal fun backtestExecutionWindow(
        signalCandleIndex: Int,
        horizon: Int,
        candleCount: Int
    ): Pair<Int, Int>? {
        if (signalCandleIndex < 0 || horizon !in 1..288 || candleCount <= 0) return null
        val entryIndex = signalCandleIndex + 1
        // The forecast target remains signalIndex + horizon. Since replay executes
        // at the next candle close, horizon=1 has no post-entry target interval.
        val exitIndex = signalCandleIndex + horizon
        if (entryIndex >= candleCount || exitIndex <= entryIndex || exitIndex >= candleCount) return null
        return entryIndex to exitIndex
    }

    /**
     * Mark-price OHLC is the only accepted source for historical liquidation and
     * stop-risk evaluation. Every trade candle in the executable holdout window
     * must have exactly one timestamp- and close-time-aligned mark candle.
     */
    internal fun hasCompleteBacktestMarkPriceHistory(
        tradeCandles: List<Candle>,
        markCandles: List<Candle>,
        firstIndex: Int,
        lastIndex: Int
    ): Boolean {
        if (firstIndex < 0 || lastIndex < firstIndex || lastIndex >= tradeCandles.size) return false
        val marksByOpen = markCandles.groupBy { it.openTime }
        for (index in firstIndex..lastIndex) {
            val trade = tradeCandles[index]
            val matches = marksByOpen[trade.openTime] ?: return false
            if (matches.size != 1) return false
            val mark = matches.single()
            if (mark.closeTime != trade.closeTime ||
                !mark.open.isFinite() || !mark.high.isFinite() ||
                !mark.low.isFinite() || !mark.close.isFinite() ||
                mark.open <= 0.0 || mark.high <= 0.0 ||
                mark.low <= 0.0 || mark.close <= 0.0 ||
                mark.high < maxOf(mark.open, mark.close, mark.low) ||
                mark.low > minOf(mark.open, mark.close, mark.high)
            ) return false
        }
        return true
    }

    /**
     * Converts a directional price move into account-equity return using the
     * configured isolated-margin fraction and leverage. Fees, spread and funding
     * are charged on position notional, not on the whole account. Loss is capped
     * at the allocated isolated margin; intrabar liquidation is modeled separately.
     */
    internal fun backtestEquityReturn(
        marketReturn: Double,
        fundingReturnOnNotional: Double,
        positionFraction: Double,
        leverage: Double,
        openFeeBps: Double,
        closeFeeBps: Double,
        assumedSpreadBps: Double,
        feesEnabled: Boolean,
        exitNotionalRatio: Double = 1.0
    ): Double {
        val values = listOf(
            marketReturn, fundingReturnOnNotional, positionFraction, leverage,
            openFeeBps, closeFeeBps, assumedSpreadBps, exitNotionalRatio
        )
        if (values.any { !it.isFinite() } ||
            positionFraction !in 0.01..1.0 || leverage !in 1.0..200.0 ||
            openFeeBps < 0.0 || closeFeeBps < 0.0 || assumedSpreadBps < 0.0 ||
            exitNotionalRatio <= 0.0
        ) return Double.NaN
        val notionalToEquity = positionFraction * leverage
        // Opening costs use entry notional; closing costs use the actual exit
        // notional. The quoted spread is split across entry and exit half-spreads.
        val roundTripCost = (
            (if (feesEnabled) openFeeBps + closeFeeBps * exitNotionalRatio else 0.0) +
                assumedSpreadBps * (1.0 + exitNotionalRatio) / 2.0
        ) / 10_000.0
        val result = notionalToEquity * (marketReturn - fundingReturnOnNotional - roundTripCost)
        if (!result.isFinite()) return Double.NaN
        return result.coerceAtLeast(-positionFraction)
    }

    /**
     * Profit factor uses each trade's PnL converted to initial-account-equity units.
     * Returns are compounded in sequence so later trades carry their actual equity weight.
     */
    internal fun profitFactorFromCompoundedReturns(tradeReturns: List<Double>): Double {
        var equity = 1.0
        var grossWins = 0.0
        var grossLosses = 0.0
        for (tradeReturn in tradeReturns) {
            if (!tradeReturn.isFinite() || tradeReturn <= -1.0) return Double.NaN
            val pnlInInitialEquity = equity * tradeReturn
            if (!pnlInInitialEquity.isFinite()) return Double.NaN
            if (pnlInInitialEquity > 0.0) grossWins += pnlInInitialEquity
            else grossLosses -= pnlInInitialEquity
            equity *= 1.0 + tradeReturn
            if (!equity.isFinite() || equity <= 0.0 ||
                !grossWins.isFinite() || !grossLosses.isFinite()
            ) return Double.NaN
        }
        return when {
            grossLosses > 0.0 -> grossWins / grossLosses
            grossWins > 0.0 -> 99.0
            else -> 0.0
        }
    }

    /**
     * Applies the same isolated-wallet loss cap as PaperTradingStore liquidation.
     * Funding is a separate cash flow; it is added after liquidation settlement,
     * while opening fee has already reduced the isolated wallet at entry.
     */
    internal fun backtestLiquidationEquityReturn(
        grossRealizedPnl: Double,
        accumulatedFunding: Double,
        isolatedWalletBalance: Double,
        closingFee: Double,
        liquidationFee: Double,
        openingFee: Double,
        accountEquity: Double,
        entrySpreadCost: Double = 0.0
    ): Double {
        val values = listOf(
            grossRealizedPnl, accumulatedFunding, isolatedWalletBalance,
            closingFee, liquidationFee, openingFee, accountEquity, entrySpreadCost
        )
        if (values.any { !it.isFinite() } || isolatedWalletBalance < 0.0 ||
            closingFee < 0.0 || liquidationFee < 0.0 || openingFee < 0.0 ||
            accountEquity <= 0.0 || entrySpreadCost < 0.0
        ) return Double.NaN
        val settlement = PaperRiskRules.settleIsolatedLiquidation(
            grossRealizedPnl, closingFee, liquidationFee, isolatedWalletBalance
        )
        // Entry half-spread is an account-level execution cost, just like the
        // opening fee; it must also be charged on forced-liquidation exits.
        val accountDelta = settlement.first + accumulatedFunding - openingFee - entrySpreadCost
        val result = accountDelta / accountEquity
        return result.takeIf { it.isFinite() } ?: Double.NaN
    }

    /**
     * Backtest entry gate mirrors the live ledger's directional expected-net-return
     * check. Entry and exit fee rates are independent; assumedSpreadBps is a
     * round-trip spread assumption because historical bid/ask data is unavailable.
     */
    internal fun backtestPosition(
        probabilityUp: Double,
        expectedReturn: Double,
        modelApproved: Boolean,
        openFeeBps: Double,
        closeFeeBps: Double,
        feesEnabled: Boolean = true,
        assumedSpreadBps: Double = 4.0,
        marketRegime: String = "RANGE",
        marketRiskLevel: String = "NORMAL",
        nearSupport: Boolean = false,
        nearResistance: Boolean = false
    ): Int {
        if (!modelApproved || !probabilityUp.isFinite() || probabilityUp !in 0.0..1.0 ||
            !expectedReturn.isFinite() || expectedReturn !in -0.95..0.95 ||
            !openFeeBps.isFinite() || openFeeBps < 0.0 ||
            !closeFeeBps.isFinite() || closeFeeBps < 0.0 ||
            !assumedSpreadBps.isFinite() || assumedSpreadBps < 0.0
        ) return 0
        val direction = when {
            probabilityUp >= DEFAULT_AI_CONFIDENCE_THRESHOLD -> 1
            probabilityUp <= 1.0 - DEFAULT_AI_CONFIDENCE_THRESHOLD -> -1
            else -> 0
        }
        if (direction == 0) return 0
        val signal = if (direction > 0) "UP" else "DOWN"
        if (!returnDirectionConsistent(signal, expectedReturn)) return 0
        // Match live forecast context gates using only information available
        // at the signal candle; never calculate this from the full future series.
        if (marketRiskLevel == "HIGH") return 0
        if (direction > 0 && marketRegime == "TREND_DOWN") return 0
        if (direction < 0 && marketRegime == "TREND_UP") return 0
        if (direction > 0 && nearResistance) return 0
        if (direction < 0 && nearSupport) return 0
        val estimatedRoundTripCost = (
            (if (feesEnabled) openFeeBps + closeFeeBps else 0.0) + assumedSpreadBps
        ) / 10_000.0
        if (direction * expectedReturn <= estimatedRoundTripCost) return 0
        return direction
    }

    /** Require a meaningful (>=1%) MAE improvement over predicting zero return on both unseen slices. */
    internal fun returnForecastPasses(
        validationMae: Double,
        validationZeroBaselineMae: Double,
        holdoutMae: Double,
        holdoutZeroBaselineMae: Double
    ): Boolean {
        val values = listOf(validationMae, validationZeroBaselineMae, holdoutMae, holdoutZeroBaselineMae)
        if (values.any { !it.isFinite() || it < 0.0 }) return false
        if (validationZeroBaselineMae <= 1e-12 || holdoutZeroBaselineMae <= 1e-12) return false
        return validationMae <= validationZeroBaselineMae * 0.99 &&
            holdoutMae <= holdoutZeroBaselineMae * 0.99
    }

    /**
     * Approve directional edge only when the 95% Wilson lower bound clears the
     * majority-class baseline on the same chronological slice. A point estimate
     * that beats baseline by one or two observations is not sufficient evidence.
     * Brier score must also beat the prevalence-only probability baseline.
     */
    internal fun directionForecastPasses(
        accuracy: Double,
        majorityBaseline: Double,
        balancedAccuracy: Double,
        brierScore: Double,
        brierBaseline: Double,
        accuracyLower95: Double
    ): Boolean {
        val values = listOf(
            accuracy, majorityBaseline, balancedAccuracy,
            brierScore, brierBaseline, accuracyLower95
        )
        if (values.any { !it.isFinite() || it !in 0.0..1.0 }) return false
        if (brierBaseline <= 1e-12) return false
        return accuracy > majorityBaseline &&
            accuracyLower95 > majorityBaseline &&
            balancedAccuracy > 0.5 &&
            brierScore < brierBaseline
    }

    val featureNames = listOf(
        "return_1", "return_3", "return_6", "return_12", "return_24",
        "ema_12_distance", "ema_26_distance", "ema_50_distance",
        "rsi_14", "macd_histogram", "bollinger_position",
        "atr_percent", "volume_zscore", "realized_volatility_20",
        "candle_body_percent", "candle_range_percent",
        "funding_rate", "funding_zscore", "mark_basis", "oi_change_1h", "oi_zscore",
        "oi_available",
        "news_sentiment_1h", "news_count_1h", "news_sentiment_24h", "news_count_24h",
        "cross_asset_return_1", "cross_asset_return_12", "cross_asset_volatility_20",
        "cross_asset_ema20_distance", "cross_asset_correlation_20"
    )

    fun technicalSnapshot(candles: List<Candle>): TechnicalSnapshot? {
        if (candles.size < 51) return null
        val sorted = candles.sortedBy { it.openTime }
        if (hasConflictingDuplicateCandles(sorted)) return null
        val ordered = sorted.distinctBy { it.openTime }
        if (!validCandles(ordered)) return null
        val intervalMillis = inferIntervalMillis(ordered) ?: return null
        if (!hasContiguousWindow(ordered, ordered.lastIndex, 50, 0, intervalMillis)) return null
        val emptyContext = MobileContextBuilder.build(ordered, "BTC", emptyList(), emptyList(), emptyList())
        val features = featureAt(ordered, ordered.lastIndex, prepare(ordered, emptyContext)) ?: return null
        return TechnicalSnapshot(
            rsi14 = features[8] * 100.0,
            macdHistogram = features[9],
            bollingerPosition = features[10],
            atrPercent = features[11] * 100.0,
            volumeZScore = features[12]
        )
    }

    /** True only when a compatible local model passed both validation and holdout gates. */
    fun isTradingApproved(
        modelFile: File,
        asset: String,
        interval: String,
        horizon: Int
    ): Boolean {
        if (!modelFile.isFile || asset !in setOf("BTC", "ETH") || horizon !in 1..288) return false
        val intervalMillis = when (interval) {
            "5m" -> 300_000L
            "15m" -> 900_000L
            "1h" -> 3_600_000L
            "4h" -> 14_400_000L
            "1d" -> 86_400_000L
            else -> return false
        }
        val model = runCatching { decode(JSONObject(modelFile.readText(Charsets.UTF_8))) }
            .getOrNull() ?: return false
        return model.asset == asset && model.intervalMillis == intervalMillis &&
            model.horizon == horizon && model.edgeApproved && model.returnForecastApproved
    }

    fun train(
        candles: List<Candle>,
        horizon: Int,
        modelFile: File,
        asset: String = "BTC",
        fundingRows: List<FundingObservation> = emptyList(),
        openInterestRows: List<OpenInterestObservation> = emptyList(),
        newsRows: List<NewsHeadline> = emptyList(),
        otherAssetCandles: List<Candle> = emptyList()
    ): MobileTrainingResult {
        require(horizon in 1..288) { "Forecast horizon must be between 1 and 288 candles" }
        val minimumCandles = max(1_300 + horizon, 1_101 * horizon + 150)
        require(candles.size >= minimumCandles) { "At least $minimumCandles candles are required for this horizon and separate validation slices" }
        require(otherAssetCandles.size >= minimumCandles) { "Sync at least $minimumCandles paired BTC/ETH candles for cross-asset context" }
        require(asset in setOf("BTC", "ETH")) { "Asset must be BTC or ETH" }
        val sorted = candles.sortedBy { it.openTime }
        require(!hasConflictingDuplicateCandles(sorted)) {
            "Primary history contains conflicting candles at the same open time"
        }
        val ordered = sorted.distinctBy { it.openTime }
        require(validCandles(ordered)) { "Primary history contains invalid OHLCV candles" }
        require(hasRegularIntervals(ordered)) {
            "Primary history contains gaps; training requires contiguous candles"
        }
        require(validCandles(otherAssetCandles) && hasRegularIntervals(otherAssetCandles)) {
            "Paired-market history must contain valid, contiguous OHLCV candles"
        }
        require(hasValidFundingObservations(fundingRows)) {
            "Funding history contains invalid values or conflicting observations at one event time"
        }
        val intervalMillis = inferIntervalMillis(ordered)
            ?: throw IllegalArgumentException("Could not infer a valid candle interval")
        val context = MobileContextBuilder.build(ordered, asset, fundingRows, openInterestRows, newsRows, otherAssetCandles)
        val samples = buildSamples(ordered, horizon, context)
        require(
            hasPairedCandleAt(ordered[samples.first().candleIndex].closeTime, otherAssetCandles, intervalMillis) &&
                hasPairedCandleAt(ordered[samples.last().candleIndex].closeTime, otherAssetCandles, intervalMillis)
        ) { "Paired-market history must cover the full training and evaluation range" }
        // 100 non-overlapping outcome windows per calibration, validation and holdout
        // slice. This is a minimum evidence floor, not a claim that market outcomes
        // are fully independent or that the resulting accuracy will generalize.
        val minimumSamples = max(1_250, 1_100 * horizon + 100)
        require(samples.size >= minimumSamples) {
            "Need at least $minimumSamples valid samples for this horizon; sync a longer contiguous history"
        }

        val minimumIndependentRows = 100
        val minimumSliceSpan = horizon.coerceAtLeast(1) * (minimumIndependentRows + 1)
        val trainEnd = (samples.size * 0.65).toInt().coerceIn(350, samples.size - 250)
        val calibrationEnd = (samples.size * 0.75).toInt()
            .coerceAtLeast(trainEnd + minimumSliceSpan)
        val holdoutStart = (samples.size * 0.85).toInt()
            .coerceAtLeast(calibrationEnd + minimumSliceSpan)
        require(holdoutStart < samples.size) {
            "Not enough history for 100 non-overlapping calibration and validation windows plus a final holdout"
        }
        // Purge by actual source-candle indices, not sampled-row counts. This remains
        // correct when buildSamples() thins long histories to bound on-device memory.
        val calibrationBoundary = samples[calibrationEnd].candleIndex
        val validationBoundary = samples[holdoutStart].candleIndex
        // Keep chronological slice boundaries based on the complete candle timeline,
        // then admit only decision rows whose OI was available at that candle close.
        // This avoids evaluating a model on conditions in which live trading is gated.
        val trainRows = samples.subList(0, trainEnd).filter {
            it.candleIndex + horizon < samples[trainEnd].candleIndex &&
                context.openInterestAvailable[it.candleIndex]
        }
        val calibrationCandidates = samples.subList(trainEnd, calibrationEnd).filter {
            it.candleIndex + horizon < calibrationBoundary &&
                context.openInterestAvailable[it.candleIndex]
        }
        val validationCandidates = samples.subList(calibrationEnd, holdoutStart).filter {
            it.candleIndex + horizon < validationBoundary &&
                context.openInterestAvailable[it.candleIndex]
        }
        val holdoutCandidates = samples.subList(holdoutStart, samples.size).filter {
            context.openInterestAvailable[it.candleIndex]
        }
        val calibrationRows = nonOverlappingRows(calibrationCandidates, horizon)
        val validationRows = nonOverlappingRows(validationCandidates, horizon)
        val holdoutRows = nonOverlappingRows(holdoutCandidates, horizon)
        require(trainRows.size >= 250 && calibrationRows.size >= minimumIndependentRows &&
            validationRows.size >= minimumIndependentRows && holdoutRows.size >= minimumIndependentRows) {
            "Insufficient fresh open-interest coverage: need at least 250 training rows and 100 independent calibration, validation and holdout rows"
        }

        val means = DoubleArray(featureNames.size)
        val scales = DoubleArray(featureNames.size)
        for (j in featureNames.indices) {
            means[j] = trainRows.sumOf { it.x[j] } / trainRows.size
            val variance = trainRows.sumOf { (it.x[j] - means[j]) * (it.x[j] - means[j]) } / trainRows.size
            scales[j] = max(sqrt(variance), 1e-8)
        }

        val calibrationUpRate = calibrationRows.count { it.direction > 0.5 }.toDouble() / calibrationRows.size
        val validationUpRate = validationRows.count { it.direction > 0.5 }.toDouble() / validationRows.size
        val holdoutUpRate = holdoutRows.count { it.direction > 0.5 }.toDouble() / holdoutRows.size
        val positiveCount = trainRows.count { it.direction > 0.5 }
        val negativeCount = trainRows.size - positiveCount
        require(positiveCount > 10 && negativeCount > 10) { "Training history has too few examples in one direction" }
        val directionWeights = DoubleArray(featureNames.size)
        var directionBias = 0.0
        val stride = max(1, trainRows.size / 16_000)
        val usedRows = (0 until trainRows.size step stride).toList()
        // Report the exact class mix consumed by the optimizer after deterministic thinning.
        val trainingUpRate = usedRows.count { trainRows[it].direction > 0.5 }.toDouble() / usedRows.size
        val positiveWeight = usedRows.size / (2.0 * usedRows.count { trainRows[it].direction > .5 }.coerceAtLeast(1))
        val negativeWeight = usedRows.size / (2.0 * usedRows.count { trainRows[it].direction <= .5 }.coerceAtLeast(1))
        val trainingX = Array(usedRows.size) { row -> normalize(trainRows[usedRows[row]].x, means, scales) }
        val trainingDirections = DoubleArray(usedRows.size) { trainRows[usedRows[it]].direction }
        val trainingReturns = DoubleArray(usedRows.size) { trainRows[usedRows[it]].futureReturn }

        repeat(180) { iteration ->
            val gradients = DoubleArray(featureNames.size)
            var biasGradient = 0.0
            for (rowIndex in trainingX.indices) {
                val x = trainingX[rowIndex]
                val label = trainingDirections[rowIndex]
                val p = sigmoid(dot(directionWeights, x) + directionBias)
                val classWeight = if (label > .5) positiveWeight else negativeWeight
                val error = (p - label) * classWeight
                for (j in gradients.indices) gradients[j] += error * x[j]
                biasGradient += error
            }
            val learningRate = 0.045 / (1.0 + iteration * 0.004)
            for (j in directionWeights.indices) {
                val gradient = gradients[j] / trainingX.size + 0.001 * directionWeights[j]
                directionWeights[j] -= learningRate * gradient
            }
            directionBias -= learningRate * biasGradient / trainingX.size
        }

        val returnMean = trainRows.sumOf { it.futureReturn } / trainRows.size
        val returnVariance = trainRows.sumOf { (it.futureReturn - returnMean) * (it.futureReturn - returnMean) } / trainRows.size
        val returnScale = max(sqrt(returnVariance), 1e-7)
        val returnWeights = DoubleArray(featureNames.size)
        var returnBias = 0.0
        repeat(140) { iteration ->
            val gradients = DoubleArray(featureNames.size)
            var biasGradient = 0.0
            for (rowIndex in trainingX.indices) {
                val x = trainingX[rowIndex]
                val target = (trainingReturns[rowIndex] - returnMean) / returnScale
                val error = dot(returnWeights, x) + returnBias - target
                for (j in gradients.indices) gradients[j] += error * x[j]
                biasGradient += error
            }
            val learningRate = 0.025 / (1.0 + iteration * 0.003)
            for (j in returnWeights.indices) {
                returnWeights[j] -= learningRate * (gradients[j] / trainingX.size + 0.01 * returnWeights[j])
            }
            returnBias -= learningRate * biasGradient / trainingX.size
        }

        val calibration = fitPlatt(calibrationRows, means, scales, directionWeights, directionBias)
        val calibrationA = calibration.slope
        val calibrationB = calibration.intercept
        val calibrationFitSucceeded = calibration.fitSucceeded
        var validationCorrect = 0
        var validationTruePositive = 0
        var validationTrueNegative = 0
        var validationBrierSum = 0.0
        val validationCalibrationPoints = ArrayList<Pair<Double, Double>>(validationRows.size)
        val validationResiduals = ArrayList<Double>(validationRows.size)
        var validationReturnAbsoluteError = 0.0
        var validationZeroReturnAbsoluteError = 0.0
        validationRows.forEach { row ->
            val x = normalize(row.x, means, scales)
            val rawLogit = dot(directionWeights, x) + directionBias
            val probability = sigmoid(calibrationA * rawLogit + calibrationB)
            val predictedUp = probability >= .5
            val actualUp = row.direction > .5
            if (predictedUp == actualUp) validationCorrect++
            if (predictedUp && actualUp) validationTruePositive++
            if (!predictedUp && !actualUp) validationTrueNegative++
            validationBrierSum += (probability - row.direction) * (probability - row.direction)
            validationCalibrationPoints.add(probability to row.direction)
            val predictedReturn = (dot(returnWeights, x) + returnBias) * returnScale + returnMean
            validationResiduals.add(row.futureReturn - predictedReturn)
            validationReturnAbsoluteError += abs(predictedReturn - row.futureReturn)
            validationZeroReturnAbsoluteError += abs(row.futureReturn)
        }
        val validationCalibrationError = expectedCalibrationError(validationCalibrationPoints)
        val validationAccuracy = validationCorrect.toDouble() / validationRows.size
        val validationAccuracyInterval = wilsonInterval(validationCorrect, validationRows.size)
        val validationBrier = validationBrierSum / validationRows.size
        val validationPositive = validationRows.count { it.direction > .5 }.toDouble() / validationRows.size
        val validationNegative = 1.0 - validationPositive
        val validationBaseline = max(validationPositive, validationNegative)
        val validationBrierBaseline = validationPositive * validationNegative
        val validationBalancedAccuracy = if (validationPositive > 0.0 && validationNegative > 0.0) {
            (validationTruePositive / (validationPositive * validationRows.size) +
                validationTrueNegative / (validationNegative * validationRows.size)) / 2.0
        } else 0.0
        val validationEdgeApproved = calibrationFitSucceeded &&
            directionForecastPasses(
                validationAccuracy, validationBaseline, validationBalancedAccuracy,
                validationBrier, validationBrierBaseline, validationAccuracyInterval.first
            )
        val validationReturnMae = validationReturnAbsoluteError / validationRows.size
        val validationReturnBaseline = validationZeroReturnAbsoluteError / validationRows.size
        var correct = 0
        var truePositive = 0
        var trueNegative = 0
        var brier = 0.0
        var absoluteError = 0.0
        var holdoutZeroReturnAbsoluteError = 0.0
        val holdoutCalibrationPoints = ArrayList<Pair<Double, Double>>(holdoutRows.size)
        holdoutRows.forEach { row ->
            val x = normalize(row.x, means, scales)
            val rawLogit = dot(directionWeights, x) + directionBias
            val probability = sigmoid(calibrationA * rawLogit + calibrationB)
            val predictedUp = probability >= .5
            val actualUp = row.direction > .5
            val predictedReturn = (dot(returnWeights, x) + returnBias) * returnScale + returnMean
            if (predictedUp == actualUp) correct++
            if (predictedUp && actualUp) truePositive++
            if (!predictedUp && !actualUp) trueNegative++
            brier += (probability - row.direction) * (probability - row.direction)
            holdoutCalibrationPoints.add(probability to row.direction)
            absoluteError += abs(predictedReturn - row.futureReturn)
            holdoutZeroReturnAbsoluteError += abs(row.futureReturn)
        }
        val accuracy = correct.toDouble() / holdoutRows.size
        val holdoutAccuracyInterval = wilsonInterval(correct, holdoutRows.size)
        val brierScore = brier / holdoutRows.size
        val holdoutCalibrationError = expectedCalibrationError(holdoutCalibrationPoints)
        val returnMae = absoluteError / holdoutRows.size
        val holdoutReturnBaseline = holdoutZeroReturnAbsoluteError / holdoutRows.size
        val returnForecastApproved = returnForecastPasses(
            validationReturnMae, validationReturnBaseline, returnMae, holdoutReturnBaseline
        )
        val holdoutPositive = holdoutRows.count { it.direction > .5 }.toDouble() / holdoutRows.size
        val holdoutNegative = 1.0 - holdoutPositive
        val baseline = max(holdoutPositive, holdoutNegative)
        val holdoutBrierBaseline = holdoutPositive * holdoutNegative
        val holdoutBalancedAccuracy = if (holdoutPositive > 0.0 && holdoutNegative > 0.0) {
            (truePositive / (holdoutPositive * holdoutRows.size) +
                trueNegative / (holdoutNegative * holdoutRows.size)) / 2.0
        } else 0.0
        val holdoutEdgeApproved = directionForecastPasses(
            accuracy, baseline, holdoutBalancedAccuracy,
            brierScore, holdoutBrierBaseline, holdoutAccuracyInterval.first
        )
        val directionEdgeApproved = calibrationFitSucceeded && validationEdgeApproved && holdoutEdgeApproved
        // The regression head is an independent trading dependency: it must beat a
        // zero-return forecast on both chronological validation and untouched holdout.
        val edgeApproved = directionEdgeApproved && returnForecastApproved
        // Parameters also consume calibration labels and validation residuals;
        // the backtest must begin after all fitted/calibrated slices, not just optimizer rows.
        val modelFitThroughCloseTime = ordered[
            maxOf(
                trainRows.maxOf { it.candleIndex + horizon },
                calibrationRows.maxOf { it.candleIndex + horizon },
                validationRows.maxOf { it.candleIndex + horizon }
            )
        ].closeTime
        // The final holdout is not fitted, but its outcomes decide whether the
        // model is approved. Historical inference must not be presented before
        // those approval observations have actually elapsed.
        val holdoutEvaluatedThroughCloseTime = ordered[
            holdoutRows.maxOf { it.candleIndex + horizon }
        ].closeTime
        // Fit empirical return bounds on validation residuals only. The holdout
        // remains unseen by interval calibration and stays reserved for evaluation.
        validationResiduals.sort()
        val model = ModelData(
            asset, horizon, intervalMillis, modelFitThroughCloseTime,
            holdoutEvaluatedThroughCloseTime,
            means, scales, directionWeights, directionBias, calibrationA, calibrationB, calibrationFitSucceeded,
            returnWeights, returnBias,
            returnMean, returnScale, quantile(validationResiduals, .10), quantile(validationResiduals, .90),
            accuracy, baseline, brierScore, validationAccuracy, validationBaseline, validationBrier,
            validationCalibrationError, holdoutCalibrationError,
            trainingUpRate, calibrationUpRate, validationUpRate, holdoutUpRate, returnMae,
            validationReturnMae, validationReturnBaseline, holdoutReturnBaseline, returnForecastApproved,
            validationRows.size, holdoutRows.size,
            validationEdgeApproved, edgeApproved
        )
        modelFile.parentFile?.mkdirs()
        val temp = File(modelFile.parentFile, modelFile.name + ".tmp")
        temp.writeText(encode(model).toString(), Charsets.UTF_8)
        val backup = File(modelFile.parentFile, modelFile.name + ".bak")
        if (backup.exists()) backup.delete()
        val hadPrevious = modelFile.exists()
        if (hadPrevious) check(modelFile.renameTo(backup)) { "Could not preserve the previous local model" }
        if (!temp.renameTo(modelFile)) {
            if (hadPrevious) backup.renameTo(modelFile)
            throw IllegalStateException("Could not atomically save the local model")
        }
        if (backup.exists()) backup.delete()
        return MobileTrainingResult(samples.size, accuracy, baseline, brierScore, returnMae,
            validationReturnMae, validationReturnBaseline, holdoutReturnBaseline, returnForecastApproved,
            validationAccuracy, validationBaseline, validationBrier, edgeApproved,
            validationRows.size, holdoutRows.size,
            validationAccuracyInterval.first, validationAccuracyInterval.second,
            validationCalibrationError, holdoutCalibrationError,
            holdoutAccuracyInterval.first, holdoutAccuracyInterval.second,
            trainingUpRate, calibrationUpRate, validationUpRate, holdoutUpRate)
    }

    /**
     * Replays isolated-position risk over aligned historical mark bars.
     * Funding observations must land on candle boundaries while a position is
     * open; ambiguous intrabar event ordering fails closed. Funding is capped
     * to the available isolated wallet exactly as it is in the paper ledger.
     */
    internal fun backtestRiskExit(
        tradeCandles: List<Candle>,
        markPriceCandles: List<Candle>,
        fundingEvents: List<FundingObservation>,
        entryIndex: Int,
        targetExitIndex: Int,
        initialPosition: PaperPosition,
        stopLossPercent: Double?,
        maintenanceMarginRate: Double = 0.005,
        maintenanceMarginTiers: List<MaintenanceMarginTier> = emptyList()
    ): BacktestRiskOutcome? {
        if (entryIndex < 0 || targetExitIndex <= entryIndex ||
            targetExitIndex >= tradeCandles.size || markPriceCandles.isEmpty()
        ) return null
        PaperRiskRules.maintenanceTierForNotional(0.0, maintenanceMarginTiers, maintenanceMarginRate)
        val marks = markPriceCandles.associateBy { it.openTime }
        if (marks.size != markPriceCandles.size) return null
        var position = initialPosition
        var worstUnrealizedPnl = 0.0
        var bestUnrealizedPnl = 0.0
        fun observeMark(price: Double) {
            val pnl = position.quantity * (price - position.averageEntry) + position.accumulatedFunding
            if (pnl.isFinite()) {
                worstUnrealizedPnl = minOf(worstUnrealizedPnl, pnl)
                bestUnrealizedPnl = maxOf(bestUnrealizedPnl, pnl)
            } else {
                worstUnrealizedPnl = Double.NaN
                bestUnrealizedPnl = Double.NaN
            }
        }
        var previousClose = tradeCandles[entryIndex].closeTime
        for (index in entryIndex + 1..targetExitIndex) {
            val trade = tradeCandles[index]
            val mark = marks[trade.openTime] ?: return null
            if (mark.closeTime != trade.closeTime) return null
            val events = fundingEvents.filter {
                it.fundingTime > previousClose && it.fundingTime <= mark.closeTime
            }
            if (events.any { it.fundingTime != mark.openTime && it.fundingTime != mark.closeTime }) return null
            fun applyFunding(event: FundingObservation): Boolean {
                if (!event.markPrice.isFinite() || event.markPrice <= 0.0 ||
                    !event.fundingRate.isFinite()) return false
                val requested = -position.quantity * event.markPrice * event.fundingRate
                if (!requested.isFinite()) return false
                val wallet = PaperRiskRules.isolatedWalletBalanceAtMark(
                    position.quantity, position.averageEntry, position.isolatedMargin,
                    position.accumulatedFunding, event.markPrice
                ) ?: return false
                // The paper ledger charges only what the isolated wallet can
                // cover. Keep the same partial-payment behavior here; the following
                // mark-risk check will liquidate a position whose remaining wallet
                // has fallen below maintenance.
                val settled = PaperRiskRules.settleFundingPayment(requested, wallet)
                val updatedFunding = position.accumulatedFunding + settled
                if (!updatedFunding.isFinite()) return false
                position = position.copy(accumulatedFunding = updatedFunding)
                return true
            }
            events.filter { it.fundingTime == mark.openTime }.forEach { if (!applyFunding(it)) return null }
            observeMark(mark.open)
            if (!worstUnrealizedPnl.isFinite()) return null
            val openTier = PaperRiskRules.maintenanceTierForNotional(
                kotlin.math.abs(position.quantity * mark.open), maintenanceMarginTiers, maintenanceMarginRate
            )
            if (PaperRiskRules.isLiquidationBreached(
                    position.quantity, position.averageEntry, mark.open,
                    position.leverage, openTier.maintenanceMarginRate,
                    position.isolatedMargin, position.accumulatedFunding,
                    openTier.maintenanceAmount
                )
            ) return BacktestRiskOutcome(
                index, mark.open, true, false, position.accumulatedFunding,
                maxOf(worstUnrealizedPnl, -position.isolatedMargin),
                bestUnrealizedPnl
            )
            val exit = OfflineReplayPlanner.evaluatePositionRisk(
                position, mark, stopLossPercent, maintenanceMarginRate, maintenanceMarginTiers
            )
            if (exit != null) {
                val gap = if (position.quantity > 0.0) mark.open <= exit.triggerPrice
                    else mark.open >= exit.triggerPrice
                val fillPrice = if (gap) mark.open else exit.triggerPrice
                // OHLC does not reveal whether the favorable extreme preceded the
                // adverse trigger. Count it first to avoid understating peak-to-trough risk.
                observeMark(if (position.quantity > 0.0) mark.high else mark.low)
                observeMark(fillPrice)
                val exitPnl = if (exit.reason == ReplayExitReason.LIQUIDATION) {
                    maxOf(worstUnrealizedPnl, -position.isolatedMargin)
                } else worstUnrealizedPnl
                return BacktestRiskOutcome(
                    index, fillPrice,
                    exit.reason == ReplayExitReason.LIQUIDATION,
                    exit.reason == ReplayExitReason.STOP_LOSS,
                    position.accumulatedFunding,
                    exitPnl,
                    bestUnrealizedPnl
                )
            }
            // Track both extremes. For drawdown, the favorable extreme is treated
            // as the high-water mark before the adverse extreme; OHLC cannot prove
            // their order, so this is deliberately conservative.
            observeMark(if (position.quantity > 0.0) mark.high else mark.low)
            observeMark(if (position.quantity > 0.0) mark.low else mark.high)
            if (!worstUnrealizedPnl.isFinite()) return null
            events.filter { it.fundingTime == mark.closeTime }.forEach { if (!applyFunding(it)) return null }
            observeMark(mark.close)
            if (!worstUnrealizedPnl.isFinite()) return null
            val closeTier = PaperRiskRules.maintenanceTierForNotional(
                kotlin.math.abs(position.quantity * mark.close), maintenanceMarginTiers, maintenanceMarginRate
            )
            if (PaperRiskRules.isLiquidationBreached(
                    position.quantity, position.averageEntry, mark.close,
                    position.leverage, closeTier.maintenanceMarginRate,
                    position.isolatedMargin, position.accumulatedFunding,
                    closeTier.maintenanceAmount
                )
            ) return BacktestRiskOutcome(
                index, mark.close, true, false, position.accumulatedFunding,
                maxOf(worstUnrealizedPnl, -position.isolatedMargin),
                bestUnrealizedPnl
            )
            previousClose = mark.closeTime
        }
        return BacktestRiskOutcome(
            targetExitIndex, tradeCandles[targetExitIndex].close, false, false,
            position.accumulatedFunding, worstUnrealizedPnl, bestUnrealizedPnl
        )
    }

    fun backtest(
        candles: List<Candle>,
        horizon: Int,
        modelFile: File,
        asset: String = "BTC",
        fundingRows: List<FundingObservation> = emptyList(),
        openInterestRows: List<OpenInterestObservation> = emptyList(),
        newsRows: List<NewsHeadline> = emptyList(),
        otherAssetCandles: List<Candle> = emptyList(),
        markPriceCandles: List<Candle> = emptyList(),
        openFeeBps: Double = 7.0,
        closeFeeBps: Double = 7.0,
        feesEnabled: Boolean = true,
        assumedSpreadBps: Double = 4.0,
        positionFraction: Double = 0.20,
        leverage: Double = 1.0,
        stopLossPercent: Double? = null,
        maintenanceMarginRate: Double = 0.005,
        liquidationFeeRate: Double = 0.005,
        maintenanceMarginTiers: List<MaintenanceMarginTier> = emptyList()
    ): MobileBacktestResult? {
        require(horizon in 1..288) { "Forecast horizon must be between 1 and 288 candles" }
        if (!openFeeBps.isFinite() || openFeeBps < 0.0 ||
            !closeFeeBps.isFinite() || closeFeeBps < 0.0 ||
            !assumedSpreadBps.isFinite() || assumedSpreadBps < 0.0
        ) {
            throw IllegalArgumentException("Entry/exit fees and assumed spread must be finite, non-negative basis points")
        }
        require(positionFraction.isFinite() && positionFraction in 0.01..1.0) {
            "Backtest position fraction must be between 1% and 100%."
        }
        require(leverage.isFinite() && leverage in 1.0..200.0) {
            "Backtest leverage must be between 1x and 200x."
        }
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.0..0.25)
        require(liquidationFeeRate.isFinite() && liquidationFeeRate in 0.0..0.05)
        PaperRiskRules.maintenanceTierForNotional(0.0, maintenanceMarginTiers, maintenanceMarginRate)
        require(stopLossPercent == null ||
            (stopLossPercent.isFinite() && stopLossPercent in 0.1..99.0)) {
            "Backtest stop-loss distance must be between 0.1% and 99%, or disabled."
        }
        if (!modelFile.isFile || candles.size < 700 || otherAssetCandles.size < 700) return null
        val sorted = candles.sortedBy { it.openTime }
        if (hasConflictingDuplicateCandles(sorted)) return null
        val ordered = sorted.distinctBy { it.openTime }
        if (!validCandles(ordered) || !validCandles(otherAssetCandles) ||
            !hasRegularIntervals(otherAssetCandles)) return null
        // Exact duplicate rows from overlapping history pages are harmless, but
        // conflicting observations at one event time make features/replay ambiguous.
        if (!hasValidFundingObservations(fundingRows)) return null
        val model = runCatching { decode(JSONObject(modelFile.readText(Charsets.UTF_8))) }.getOrNull() ?: return null
        val intervalMillis = inferIntervalMillis(ordered) ?: return null
        if (model.asset != asset || model.horizon != horizon || model.intervalMillis != intervalMillis) return null
        val context = MobileContextBuilder.build(ordered, asset, fundingRows, openInterestRows, newsRows, otherAssetCandles)
        val marketContexts = mobileMarketContexts(ordered)
        val samples = buildSamples(ordered, horizon, context)
        if (samples.isEmpty() ||
            !hasPairedCandleAt(ordered[samples.first().candleIndex].closeTime, otherAssetCandles, intervalMillis) ||
            !hasPairedCandleAt(ordered[samples.last().candleIndex].closeTime, otherAssetCandles, intervalMillis)
        ) return null
        if (samples.size < max(700, 500 + 10 * horizon)) return null
        val trainEnd = (samples.size * .65).toInt().coerceIn(350, samples.size - 250)
        val calibrationEnd = (samples.size * .75).toInt().coerceAtLeast(trainEnd + horizon + 50)
        val holdoutStart = (samples.size * .85).toInt().coerceAtLeast(calibrationEnd + horizon + 50)
        if (holdoutStart >= samples.size) return null
        val firstHoldoutSignalCloseTime = ordered[samples[holdoutStart].candleIndex].closeTime
        if (!backtestStartsAfterModelApproval(
                model.modelFitThroughCloseTime,
                model.holdoutEvaluatedThroughCloseTime,
                firstHoldoutSignalCloseTime
            )) return null
        val firstWindow = backtestExecutionWindow(
            samples[holdoutStart].candleIndex, horizon, ordered.size
        ) ?: return null
        val lastWindow = backtestExecutionWindow(
            samples.last().candleIndex, horizon, ordered.size
        ) ?: return null
        val firstEntryIndex = firstWindow.first
        val lastExitIndex = lastWindow.second
        if (!hasCompleteBacktestMarkPriceHistory(
                ordered, markPriceCandles, firstEntryIndex, lastExitIndex
            )) return null
        val firstFundingTime = ordered[firstEntryIndex].closeTime
        if (firstFundingTime == Long.MAX_VALUE) return null
        if (!hasFundingCoverage(
                fundingRows, firstFundingTime + 1L, ordered[lastExitIndex].closeTime
            )) return null
        val fundingEvents = fundingRows.distinctBy { it.fundingTime }.sortedBy { it.fundingTime }
        val netReturns = ArrayList<Double>()
        var sizingEquity = 1.0
        var peakEquity = 1.0
        var maxDrawdown = 0.0
        var stopLossCount = 0
        var liquidationCount = 0
        // The backtest starts with normalized equity=1.0, so these quote-currency
        // cash flows are also fractions of initial account equity.
        var totalFeesPaid = 0.0
        var totalFundingNetCost = 0.0
        var index = holdoutStart
        var nextAllowedCandleIndex = 0
        while (index < samples.size) {
            val candleIndex = samples[index].candleIndex
            // Match live inference: a backtest must not open a position when
            // the signal-time OI observation is absent or stale.
            if (!context.openInterestAvailable[candleIndex]) {
                index++
                continue
            }
            if (candleIndex < nextAllowedCandleIndex) {
                index++
                continue
            }
            val executionWindow = backtestExecutionWindow(candleIndex, horizon, ordered.size) ?: break
            val entryIndex = executionWindow.first
            val exitIndex = executionWindow.second
            val x = normalize(samples[index].x, model.means, model.scales)
            val rawLogit = dot(model.directionWeights, x) + model.directionBias
            val probability = sigmoid(model.calibrationA * rawLogit + model.calibrationB)
            val expectedReturnFromSignalClose = (
                (dot(model.returnWeights, x) + model.returnBias) * model.returnScale + model.returnMean
            ).coerceIn(-0.95, 0.95)
            val entry = ordered[entryIndex]
            val entryPrice = entry.close
            // The model forecasts from the signal candle close, while replay
            // executes at the next candle close. Rebase the predicted target price
            // onto that simulated fill reference before applying the live-style cost gate.
            val expectedReturnFromEntry = rebaseExpectedReturnForEntry(
                ordered[candleIndex].close, expectedReturnFromSignalClose, entryPrice
            )
            // Do not inspect future risk bars unless the signal actually opens a position.
            val marketContext = marketContexts[candleIndex]
            val position = backtestPosition(
                probability, expectedReturnFromEntry,
                model.edgeApproved && model.returnForecastApproved,
                openFeeBps, closeFeeBps, feesEnabled, assumedSpreadBps,
                marketContext.regime, marketContext.riskLevel,
                marketContext.nearSupport, marketContext.nearResistance
            )
            if (position != 0 && entryPrice > 0.0) {
                val positionNotional = sizingEquity * positionFraction * leverage
                val openingFee = if (feesEnabled) positionNotional * openFeeBps / 10_000.0 else 0.0
                val isolatedMargin = positionNotional / leverage - openingFee
                if (!positionNotional.isFinite() || positionNotional <= 0.0 ||
                    !isolatedMargin.isFinite() || isolatedMargin <= 0.0
                ) return null
                val simulatedPosition = PaperPosition(
                    symbol = asset, quantity = position * positionNotional / entryPrice,
                    averageEntry = entryPrice, leverage = leverage,
                    isolatedMargin = isolatedMargin, accumulatedFunding = 0.0
                )
                val riskOutcome = backtestRiskExit(
                    ordered, markPriceCandles, fundingEvents, entryIndex, exitIndex,
                    simulatedPosition, stopLossPercent,
                    maintenanceMarginRate, maintenanceMarginTiers
                ) ?: return null
                val entrySpreadCost = positionNotional * (assumedSpreadBps / 2.0) / 10_000.0
                val entryEquityAfterCosts = sizingEquity - openingFee - entrySpreadCost
                val interimEquity = entryEquityAfterCosts + riskOutcome.worstUnrealizedPnl
                val intratradePeak = entryEquityAfterCosts + riskOutcome.bestUnrealizedPnl
                if (!interimEquity.isFinite() || interimEquity <= 0.0 ||
                    !intratradePeak.isFinite() || intratradePeak <= 0.0
                ) return null
                peakEquity = max(peakEquity, intratradePeak)
                maxDrawdown = max(maxDrawdown, (peakEquity - interimEquity) / peakEquity)
                val exit = ordered[riskOutcome.exitIndex]
                val exitPrice = riskOutcome.exitPrice
                if (exitPrice <= 0.0) return null
                val marketReturn = if (position > 0) {
                    exitPrice / entryPrice - 1.0
                } else {
                    (entryPrice - exitPrice) / entryPrice
                }
                if (!marketReturn.isFinite()) return null
                // Use funding actually settled by the ordered risk replay. This
                // excludes close-boundary funding when an intrabar exit happened first.
                val fundingReturnOnNotional = -riskOutcome.accumulatedFunding / positionNotional
                val fundingNetCostForTrade = -riskOutcome.accumulatedFunding
                if (!fundingReturnOnNotional.isFinite() || !fundingNetCostForTrade.isFinite()) return null
                if (riskOutcome.liquidation) liquidationCount++
                else if (riskOutcome.stopLoss) stopLossCount++
                val tradeFeesPaid: Double
                val netReturn = if (riskOutcome.liquidation) {
                    val side = if (position > 0) "SELL" else "BUY"
                    val liquidationFill = PaperRiskRules.estimatedFillPrice(
                        exitPrice, side, assumedSpreadBps
                    )
                    val closingNotional = kotlin.math.abs(
                        simulatedPosition.quantity * liquidationFill
                    )
                    val markNotional = kotlin.math.abs(
                        simulatedPosition.quantity * exitPrice
                    )
                    val closingFee = if (feesEnabled) closingNotional * closeFeeBps / 10_000.0 else 0.0
                    val liquidationFee = markNotional * liquidationFeeRate
                    val grossRealized = simulatedPosition.quantity * (liquidationFill - entryPrice)
                    val isolatedWallet = (
                        simulatedPosition.isolatedMargin + riskOutcome.accumulatedFunding
                    ).coerceAtLeast(0.0)
                    val chargedLiquidationFees = PaperRiskRules.settleIsolatedLiquidation(
                        grossRealized, closingFee, liquidationFee, isolatedWallet
                    ).second
                    tradeFeesPaid = openingFee + chargedLiquidationFees
                    backtestLiquidationEquityReturn(
                        grossRealizedPnl = grossRealized,
                        accumulatedFunding = riskOutcome.accumulatedFunding,
                        isolatedWalletBalance = isolatedWallet,
                        closingFee = closingFee,
                        liquidationFee = liquidationFee,
                        openingFee = openingFee,
                        accountEquity = sizingEquity,
                        entrySpreadCost = entrySpreadCost
                    )
                } else {
                    val closingFee = if (feesEnabled) {
                        positionNotional * (exitPrice / entryPrice) * closeFeeBps / 10_000.0
                    } else 0.0
                    tradeFeesPaid = openingFee + closingFee
                    backtestEquityReturn(
                        marketReturn = marketReturn,
                        fundingReturnOnNotional = fundingReturnOnNotional,
                        positionFraction = positionFraction,
                        leverage = leverage,
                        openFeeBps = openFeeBps,
                        closeFeeBps = closeFeeBps,
                        assumedSpreadBps = assumedSpreadBps,
                        feesEnabled = feesEnabled,
                        exitNotionalRatio = exitPrice / entryPrice
                    )
                }
                if (!netReturn.isFinite() || !tradeFeesPaid.isFinite() || tradeFeesPaid < 0.0) return null
                totalFeesPaid += tradeFeesPaid
                totalFundingNetCost += fundingNetCostForTrade
                if (!totalFeesPaid.isFinite() || !totalFundingNetCost.isFinite()) return null
                netReturns.add(netReturn)
                sizingEquity *= 1.0 + netReturn
                if (!sizingEquity.isFinite() || sizingEquity <= 0.0) return null
                peakEquity = max(peakEquity, sizingEquity)
                maxDrawdown = max(maxDrawdown, (peakEquity - sizingEquity) / peakEquity)
                nextAllowedCandleIndex = riskOutcome.exitIndex
            }
            index++
        }
        var equity = 1.0
        netReturns.forEach { value -> equity *= 1.0 + value }
        val winRate = if (netReturns.isEmpty()) 0.0 else netReturns.count { it > 0 }.toDouble() / netReturns.size
        val average = if (netReturns.isEmpty()) 0.0 else netReturns.average()
        val variance = if (netReturns.size < 2) 0.0 else
            netReturns.sumOf { (it - average) * (it - average) } / (netReturns.size - 1)
        val deviation = sqrt(variance)
        val sharpe = if (deviation > 1e-12) average / deviation * sqrt(netReturns.size.toDouble()) else 0.0
        val profitFactor = profitFactorFromCompoundedReturns(netReturns)
        if (!profitFactor.isFinite()) return null
        return MobileBacktestResult(
            netReturns.size, equity - 1.0, maxDrawdown, winRate, profitFactor, sharpe,
            model.edgeApproved && model.returnForecastApproved,
            stopLosses = stopLossCount,
            liquidations = liquidationCount,
            feesPaidPctOfInitialEquity = totalFeesPaid * 100.0,
            fundingNetCostPctOfInitialEquity = totalFundingNetCost * 100.0
        )
    }

    internal fun lowerBoundForTest(values: LongArray, target: Long): Int = lowerBound(values, target)
    internal fun upperBoundForTest(values: LongArray, target: Long): Int = upperBound(values, target)

    private fun lowerBound(values: LongArray, target: Long): Int {
        var low = 0
        var high = values.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (values[middle] < target) low = middle + 1 else high = middle
        }
        return low
    }

    private fun upperBound(values: LongArray, target: Long): Int {
        var low = 0
        var high = values.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (values[middle] <= target) low = middle + 1 else high = middle
        }
        return low
    }

    private fun hasFundingCoverage(
        fundingRows: List<FundingObservation>,
        startTime: Long,
        endTime: Long
    ): Boolean {
        if (fundingRows.isEmpty() || startTime > endTime) return false
        val maximumGap = 12L * 60L * 60L * 1000L
        val times = fundingRows.asSequence().map { it.fundingTime }.distinct().sorted().toList()
        val previous = times.lastOrNull { it <= startTime } ?: return false
        if (startTime - previous > maximumGap) return false
        var last = previous
        for (time in times) {
            if (time <= previous || time > endTime) continue
            if (time - last > maximumGap) return false
            last = time
        }
        return endTime - last <= maximumGap
    }

    fun predict(
        candles: List<Candle>, horizon: Int, modelFile: File, asset: String = "BTC",
        fundingRows: List<FundingObservation> = emptyList(),
        openInterestRows: List<OpenInterestObservation> = emptyList(),
        newsRows: List<NewsHeadline> = emptyList(),
        otherAssetCandles: List<Candle> = emptyList()
    ): MobileForecast? {
        require(horizon in 1..288) { "Forecast horizon must be between 1 and 288 candles" }
        if (!modelFile.isFile || candles.size < 60 || otherAssetCandles.size < 700) return null
        val model = runCatching { decode(JSONObject(modelFile.readText(Charsets.UTF_8))) }.getOrNull() ?: return null
        val sorted = candles.sortedBy { it.openTime }
        if (hasConflictingDuplicateCandles(sorted)) return null
        val ordered = sorted.distinctBy { it.openTime }
        if (!validCandles(ordered) || !validCandles(otherAssetCandles) ||
            !hasRegularIntervals(otherAssetCandles)) return null
        if (!hasValidFundingObservations(fundingRows)) return null
        val intervalMillis = inferIntervalMillis(ordered) ?: return null
        if (model.asset != asset || model.horizon != horizon || model.intervalMillis != intervalMillis) return null
        if (!hasPairedCandleAt(ordered.last().closeTime, otherAssetCandles, intervalMillis)) return null
        if (!hasContiguousWindow(ordered, ordered.lastIndex, 50, 0, intervalMillis)) return null
        val context = MobileContextBuilder.build(ordered, asset, fundingRows, openInterestRows, newsRows, otherAssetCandles)
        val xRaw = featureAt(ordered, ordered.size - 1, prepare(ordered, context)) ?: return null
        val x = normalize(xRaw, model.means, model.scales)
        val rawLogit = dot(model.directionWeights, x) + model.directionBias
        val probability = sigmoid(model.calibrationA * rawLogit + model.calibrationB)
        val expectedReturn = ((dot(model.returnWeights, x) + model.returnBias) * model.returnScale + model.returnMean)
            .coerceIn(-0.95, 0.95)
        val sourceCandle = ordered.lastOrNull() ?: return null
        if (!predictionIsAfterApprovalEvaluation(
                sourceCandle.closeTime, model.holdoutEvaluatedThroughCloseTime
            )
        ) return null
        val lastPrice = sourceCandle.close
        val marketContext = mobileMarketContext(ordered)
        val gateReasons = approvalGateReasons(
            model.edgeApproved, model.returnForecastApproved
        ).toMutableList()
        val candidateSignal = when {
            gateReasons.isNotEmpty() -> "NO_EDGE"
            probability >= DEFAULT_AI_CONFIDENCE_THRESHOLD -> "BULLISH_BIAS"
            probability <= 1.0 - DEFAULT_AI_CONFIDENCE_THRESHOLD -> "BEARISH_BIAS"
            else -> "NO_EDGE"
        }
        if (candidateSignal != "NO_EDGE") {
            if (!context.openInterestAvailable.last()) {
                gateReasons.add("OPEN_INTEREST_UNAVAILABLE")
            }
            if (!returnDirectionConsistent(candidateSignal, expectedReturn)) {
                gateReasons.add("RETURN_DIRECTION_CONFLICT")
            }
            if (marketContext.riskLevel == "HIGH") gateReasons.add("HIGH_VOLATILITY")
            if (candidateSignal == "BULLISH_BIAS" && marketContext.regime == "TREND_DOWN") {
                gateReasons.add("CONFLICTING_TREND")
            }
            if (candidateSignal == "BEARISH_BIAS" && marketContext.regime == "TREND_UP") {
                gateReasons.add("CONFLICTING_TREND")
            }
            if (candidateSignal == "BULLISH_BIAS" && marketContext.nearResistance) {
                gateReasons.add("NEAR_RESISTANCE")
            }
            if (candidateSignal == "BEARISH_BIAS" && marketContext.nearSupport) {
                gateReasons.add("NEAR_SUPPORT")
            }
        }
        val signal = if (gateReasons.isEmpty()) candidateSignal else "NO_EDGE"
        return MobileForecast(
            probability, expectedReturn, lastPrice * (1.0 + expectedReturn),
            max(lastPrice * (1.0 + expectedReturn + model.residualLow), 0.01),
            max(lastPrice * (1.0 + expectedReturn + model.residualHigh),
                max(lastPrice * (1.0 + expectedReturn + model.residualLow), 0.01)),
            signal, model.accuracy, model.baseline, model.brier, model.returnMae,
            model.validationReturnMae, model.validationReturnBaseline, model.holdoutReturnBaseline,
            model.returnForecastApproved, model.validationAccuracy, model.validationBaseline, model.validationBrier,
            model.validationCalibrationError, model.holdoutCalibrationError,
            model.trainingUpRate, model.calibrationUpRate, model.validationUpRate, model.holdoutUpRate,
            model.validationIndependentSamples, model.holdoutIndependentSamples,
            xRaw[11] * 100.0, xRaw[13] * 100.0,
            marketContext.regime, marketContext.riskLevel, marketContext.atrPercentile,
            marketContext.support, marketContext.resistance, gateReasons,
            sourceCandle.openTime, sourceCandle.close
        )
    }

    internal data class MobileMarketContext(
        val regime: String,
        val riskLevel: String,
        val atrPercentile: Double,
        val support: Double?,
        val resistance: Double?,
        val nearSupport: Boolean,
        val nearResistance: Boolean
    )

    private fun mobileMarketContext(candles: List<Candle>): MobileMarketContext =
        mobileMarketContexts(candles).last()

    /**
     * One-pass historical context snapshots. Each index is computed only from
     * candles at or before that index, preventing future candles from influencing
     * backtest volatility, trend, support, or resistance filters.
     */
    internal fun mobileMarketContexts(candles: List<Candle>): List<MobileMarketContext> {
        if (candles.isEmpty()) return emptyList()
        val close = DoubleArray(candles.size) { candles[it].close }
        val ema12 = ema(candles, close, 12)
        val ema26 = ema(candles, close, 26)
        val ema50 = ema(candles, close, 50)
        val atr = DoubleArray(candles.size)
        for (i in 14 until candles.size) {
            var total = 0.0
            for (j in i - 13..i) {
                val previous = close[j - 1]
                total += max(candles[j].high - candles[j].low,
                    max(abs(candles[j].high - previous), abs(candles[j].low - previous)))
            }
            atr[i] = total / 14.0
        }
        return candles.indices.map { last ->
            val start = max(14, last - 95)
            val trailing = (start..last).map { atr[it] / max(close[it], 1e-12) }
                .filter { it.isFinite() && it >= 0.0 }
            val currentAtrPercent = atr[last] / max(close[last], 1e-12)
            val percentile = if (trailing.isEmpty()) 0.0 else
                trailing.count { it < currentAtrPercent }.toDouble() / trailing.size
            val volatilityThreshold = trailing.sorted()
                .getOrNull(((trailing.size - 1) * 0.90).toInt()) ?: 0.0
            val highVolatility = trailing.size >= 24 && currentAtrPercent > volatilityThreshold
            val emaSpread = abs(ema12[last] - ema50[last]) / max(close[last], 1e-12)
            val regime = when {
                emaSpread >= 0.001 && ema12[last] > ema26[last] && ema26[last] > ema50[last] -> "TREND_UP"
                emaSpread >= 0.001 && ema12[last] < ema26[last] && ema26[last] < ema50[last] -> "TREND_DOWN"
                else -> "RANGE"
            }
            val priorStart = max(0, last - 50)
            val priorIndices = priorStart until last
            val priorHighs = priorIndices.map { candles[it].high }.filter { it >= close[last] }
            val priorLows = priorIndices.map { candles[it].low }.filter { it <= close[last] }
            val resistance = priorHighs.minOrNull()
            val support = priorLows.maxOrNull()
            val atrPrice = atr[last]
            val nearResistance = resistance != null && atrPrice > 0.0 &&
                resistance - close[last] <= 0.5 * atrPrice
            val nearSupport = support != null && atrPrice > 0.0 &&
                close[last] - support <= 0.5 * atrPrice
            MobileMarketContext(
                regime, if (highVolatility) "HIGH" else "NORMAL", percentile * 100.0,
                support, resistance, nearSupport, nearResistance
            )
        }
    }

    /**
     * Ten equal-width probability bins. ECE is the sample-weighted absolute gap
     * between mean predicted probability and observed frequency; it is descriptive,
     * not a guarantee and not used as a standalone approval threshold.
     */
    private fun expectedCalibrationError(points: List<Pair<Double, Double>>): Double {
        if (points.isEmpty()) return 1.0
        var weightedGap = 0.0
        for (bin in 0 until 10) {
            val lower = bin / 10.0
            val upper = (bin + 1) / 10.0
            val bucket = points.filter { (probability, _) ->
                probability >= lower && (probability < upper || (bin == 9 && probability <= 1.0))
            }
            if (bucket.isNotEmpty()) {
                val meanProbability = bucket.sumOf { it.first } / bucket.size
                val observedRate = bucket.sumOf { it.second } / bucket.size
                weightedGap += bucket.size.toDouble() / points.size * abs(meanProbability - observedRate)
            }
        }
        return weightedGap.coerceIn(0.0, 1.0)
    }

    /** Wilson 95% interval: uncertainty diagnostic, never a promise of future accuracy. */
    private fun wilsonInterval(successes: Int, total: Int): Pair<Double, Double> {
        if (total <= 0) return 0.0 to 1.0
        val z = 1.959963984540054
        val p = successes.toDouble() / total
        val z2 = z * z
        val denominator = 1.0 + z2 / total
        val center = (p + z2 / (2.0 * total)) / denominator
        val margin = z * sqrt((p * (1.0 - p) / total) + z2 / (4.0 * total * total)) / denominator
        return (center - margin).coerceIn(0.0, 1.0) to (center + margin).coerceIn(0.0, 1.0)
    }

    /**
     * Keep at most one scored example per forecast horizon. Consecutive labels otherwise
     * share most of their future candles and overstate the amount of independent evidence.
     */
    private fun nonOverlappingRows(rows: List<Sample>, horizon: Int): List<Sample> {
        val spacing = horizon.coerceAtLeast(1)
        var nextAllowedCandle = Int.MIN_VALUE
        return rows.filter { row ->
            if (row.candleIndex < nextAllowedCandle) {
                false
            } else {
                nextAllowedCandle = row.candleIndex + spacing
                true
            }
        }
    }

    private fun buildSamples(candles: List<Candle>, horizon: Int, context: MobileContextFeatures): List<Sample> {
        val rows = ArrayList<Sample>()
        val intervalMillis = inferIntervalMillis(candles) ?: return rows
        val indicators = prepare(candles, context)
        // Bound sample-object and feature-vector memory on long 5m histories.
        // Deterministic chronological thinning preserves ordering and all split boundaries.
        val candidateCount = (candles.size - 50 - horizon).coerceAtLeast(1)
        val sampleStride = max(1, (candidateCount + 49_999) / 50_000)
        for (i in 50 until candles.size - horizon step sampleStride) {
            require(hasContiguousWindow(candles, i, 50, horizon, intervalMillis)) {
                "Candle history contains gaps inside a training or evaluation window; recollect contiguous history"
            }
            val x = featureAt(candles, i, indicators)
                ?: throw IllegalArgumentException("A selected training row contains invalid or non-finite features")
            val futureReturn = candles[i + horizon].close / candles[i].close - 1.0
            require(futureReturn.isFinite()) { "A selected training row has a non-finite future return" }
            rows.add(Sample(x, if (futureReturn > 0) 1.0 else 0.0, futureReturn, i))
        }
        return rows
    }

    private fun hasPairedCandleAt(
        decisionCloseTime: Long,
        pairedCandles: List<Candle>,
        intervalMillis: Long
    ): Boolean {
        if (inferIntervalMillis(pairedCandles) != intervalMillis) return false
        val latestCompleted = pairedCandles.asSequence()
            .filter { it.closeTime <= decisionCloseTime }
            .maxOfOrNull { it.closeTime } ?: return false
        return latestCompleted == decisionCloseTime
    }

    private fun hasRegularIntervals(candles: List<Candle>): Boolean {
        if (candles.size < 2 ||
            candles.zipWithNext().any { (first, second) -> second.openTime <= first.openTime }
        ) return false
        val interval = inferIntervalMillis(candles) ?: return false
        return candles.zipWithNext().all { (first, second) ->
            second.openTime - first.openTime == interval
        }
    }


    private fun hasConflictingDuplicateCandles(sortedCandles: List<Candle>): Boolean {
        for (index in 1 until sortedCandles.size) {
            val previous = sortedCandles[index - 1]
            val current = sortedCandles[index]
            if (previous.openTime == current.openTime && previous != current) return true
        }
        return false
    }

    private fun validCandles(candles: List<Candle>): Boolean {
        if (candles.size < 2) return false
        val interval = inferIntervalMillis(candles) ?: return false
        return candles.all {
            it.openTime >= 0L && it.closeTime >= it.openTime &&
                it.openTime % interval == 0L && it.closeTime - it.openTime == interval - 1L &&
                it.open.isFinite() && it.high.isFinite() && it.low.isFinite() &&
                it.close.isFinite() && it.volume.isFinite() &&
                it.open > 0.0 && it.high > 0.0 && it.low > 0.0 && it.close > 0.0 &&
                it.volume >= 0.0 &&
                it.high >= maxOf(it.open, it.close, it.low) &&
                it.low <= minOf(it.open, it.close, it.high)
        }
    }

    private fun inferIntervalMillis(candles: List<Candle>): Long? {
        if (candles.size < 2) return null
        val frequencies = HashMap<Long, Int>()
        for (i in 1 until minOf(candles.size, 2_000)) {
            val delta = candles[i].openTime - candles[i - 1].openTime
            if (delta > 0) frequencies[delta] = (frequencies[delta] ?: 0) + 1
        }
        return frequencies.maxByOrNull { it.value }?.key
    }

    private fun hasContiguousWindow(
        candles: List<Candle>, index: Int, lookback: Int, horizon: Int, intervalMillis: Long
    ): Boolean {
        val first = index - lookback
        val last = index + horizon
        if (first < 0 || last >= candles.size) return false
        for (i in first + 1..last) {
            if (candles[i].openTime - candles[i - 1].openTime != intervalMillis) return false
        }
        return true
    }

    private fun prepare(candles: List<Candle>, context: MobileContextFeatures): Indicators {
        val close = DoubleArray(candles.size) { candles[it].close }
        val ema12 = ema(candles, close, 12)
        val ema26 = ema(candles, close, 26)
        val ema50 = ema(candles, close, 50)
        val macd = DoubleArray(close.size) { ema12[it] - ema26[it] }
        return Indicators(close, ema12, ema26, ema50, ema(candles, macd, 9), context)
    }

    private fun featureAt(candles: List<Candle>, i: Int, indicators: Indicators): DoubleArray? {
        if (i < 50 || i >= candles.size) return null
        val close = indicators.close
        val ema12 = indicators.ema12
        val ema26 = indicators.ema26
        val ema50 = indicators.ema50
        val macdSignal = indicators.macdSignal
        val context = indicators.context
        var gainSum = 0.0
        var lossSum = 0.0
        for (j in i - 13..i) {
            val change = close[j] - close[j - 1]
            gainSum += max(change, 0.0)
            lossSum += max(-change, 0.0)
        }
        val averageGain = gainSum / 14.0
        val averageLoss = lossSum / 14.0
        val rsi = when {
            averageLoss <= 1e-12 && averageGain <= 1e-12 -> 50.0
            averageLoss <= 1e-12 -> 100.0
            else -> 100.0 - 100.0 / (1.0 + averageGain / averageLoss)
        }
        var closeSum = 0.0
        for (j in i - 19..i) closeSum += close[j]
        val mean = closeSum / 20.0
        var closeVariance = 0.0
        for (j in i - 19..i) closeVariance += (close[j] - mean) * (close[j] - mean)
        val std = sqrt(closeVariance / 20.0)
        val bollinger = if (std > 1e-12) (close[i] - mean) / (4.0 * std) + .5 else .5
        var atr = 0.0
        for (j in i - 13..i) {
            val previous = close[j - 1]
            atr += max(candles[j].high - candles[j].low,
                max(abs(candles[j].high - previous), abs(candles[j].low - previous)))
        }
        atr /= 14.0
        var volumeSum = 0.0
        for (j in i - 19..i) volumeSum += candles[j].volume
        val volumeMean = volumeSum / 20.0
        var volumeVariance = 0.0
        for (j in i - 19..i) volumeVariance += (candles[j].volume - volumeMean) * (candles[j].volume - volumeMean)
        val volumeStd = sqrt(volumeVariance / 20.0)
        val volumeZ = if (volumeStd > 1e-12) (candles[i].volume - volumeMean) / volumeStd else 0.0
        var returnSum = 0.0
        for (j in i - 19..i) returnSum += close[j] / close[j - 1] - 1.0
        val returnMean = returnSum / 20.0
        var returnVariance = 0.0
        for (j in i - 19..i) {
            val value = close[j] / close[j - 1] - 1.0
            returnVariance += (value - returnMean) * (value - returnMean)
        }
        val realizedVol = sqrt(returnVariance / 20.0)
        val current = candles[i]
        val closePrice = max(current.close, 1e-12)
        val featureVector = doubleArrayOf(
            close[i] / close[i - 1] - 1.0,
            close[i] / close[i - 3] - 1.0,
            close[i] / close[i - 6] - 1.0,
            close[i] / close[i - 12] - 1.0,
            close[i] / close[i - 24] - 1.0,
            close[i] / ema12[i] - 1.0,
            close[i] / ema26[i] - 1.0,
            close[i] / ema50[i] - 1.0,
            rsi / 100.0,
            ((ema12[i] - ema26[i]) - macdSignal[i]) / closePrice,
            bollinger,
            atr / closePrice,
            volumeZ,
            realizedVol,
            (current.close - current.open) / max(current.open, 1e-12),
            (current.high - current.low) / closePrice,
            context.fundingRate[i], context.fundingZScore[i], context.markBasis[i],
            context.openInterestChange1h[i], context.openInterestZScore[i],
            if (context.openInterestAvailable[i]) 1.0 else 0.0,
            context.newsSentiment1h[i], context.newsCount1h[i],
            context.newsSentiment24h[i], context.newsCount24h[i],
            context.crossAssetReturn1[i], context.crossAssetReturn12[i],
            context.crossAssetVolatility20[i], context.crossAssetEma20Distance[i],
            context.crossAssetCorrelation20[i]
        )
        return featureVector.takeIf { values -> values.all { it.isFinite() } }
    }

    /**
     * Reset recursive indicators after a missing candle interval. A gap outside a
     * selected sample's 50-bar window must not leave stale pre-gap EMA state in its
     * otherwise-contiguous feature window.
     */
    private fun ema(candles: List<Candle>, values: DoubleArray, period: Int): DoubleArray {
        val output = DoubleArray(values.size)
        if (values.isEmpty()) return output
        require(candles.size == values.size && period > 0)
        val intervalMillis = inferIntervalMillis(candles)
        val alpha = 2.0 / (period + 1.0)
        output[0] = values[0]
        for (i in 1 until values.size) {
            val contiguous = intervalMillis != null &&
                candles[i].openTime - candles[i - 1].openTime == intervalMillis
            output[i] = if (contiguous) {
                alpha * values[i] + (1.0 - alpha) * output[i - 1]
            } else {
                values[i]
            }
        }
        return output
    }

    private fun fitPlatt(
        rows: List<Sample>,
        means: DoubleArray,
        scales: DoubleArray,
        weights: DoubleArray,
        bias: Double
    ): PlattCalibration {
        // Calibration must use the naturally distributed, unweighted calibration slice.
        // Its empirical class prevalence lets the intercept correct the prior shift caused
        // by class-weighted base-model training.
        if (rows.size < 50 || rows.count { it.direction > .5 } < 10 ||
            rows.count { it.direction <= .5 } < 10) return PlattCalibration(1.0, 0.0, false)
        val logits = DoubleArray(rows.size) { index ->
            val x = normalize(rows[index].x, means, scales)
            dot(weights, x) + bias
        }
        if (logits.any { !it.isFinite() }) return PlattCalibration(1.0, 0.0, false)
        val labels = DoubleArray(rows.size) { rows[it].direction }
        val logitMean = logits.average()
        val logitVariance = logits.sumOf { (it - logitMean) * (it - logitMean) } / logits.size
        val logitScale = sqrt(logitVariance)
        // A near-constant base score contains no useful scale information to calibrate.
        if (!logitMean.isFinite() || !logitScale.isFinite() || logitScale < 1e-8) {
            return PlattCalibration(1.0, 0.0, false)
        }
        val standardized = DoubleArray(logits.size) { (logits[it] - logitMean) / logitScale }
        var normalizedSlope = 1.0
        var normalizedIntercept = 0.0
        repeat(300) { iteration ->
            var slopeGradient = 0.0
            var interceptGradient = 0.0
            for (index in standardized.indices) {
                val error = sigmoid(normalizedSlope * standardized[index] + normalizedIntercept) - labels[index]
                slopeGradient += error * standardized[index]
                interceptGradient += error
            }
            // Standardizing logits bounds gradient scale; a decaying step avoids runaway updates.
            val learningRate = 0.08 / (1.0 + iteration * 0.002)
            normalizedSlope -= learningRate *
                (slopeGradient / rows.size + 0.001 * (normalizedSlope - 1.0))
            normalizedIntercept -= learningRate * interceptGradient / rows.size
            normalizedSlope = normalizedSlope.coerceIn(0.05, 10.0)
            normalizedIntercept = normalizedIntercept.coerceIn(-10.0, 10.0)
        }
        val rawSlope = normalizedSlope / logitScale
        val rawIntercept = normalizedIntercept - rawSlope * logitMean
        if (!rawSlope.isFinite() || !rawIntercept.isFinite()) return PlattCalibration(1.0, 0.0, false)
        // Keep serialized coefficients finite and prevent extreme calibration transforms.
        return PlattCalibration(
            rawSlope.coerceIn(0.001, 100.0),
            rawIntercept.coerceIn(-50.0, 50.0),
            true
        )
    }

    private fun normalize(x: DoubleArray, means: DoubleArray, scales: DoubleArray) =
        DoubleArray(x.size) { ((x[it] - means[it]) / scales[it]).coerceIn(-8.0, 8.0) }

    private fun dot(a: DoubleArray, b: DoubleArray): Double {
        var sum = 0.0
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }

    private fun sigmoid(value: Double): Double {
        val z = value.coerceIn(-30.0, 30.0)
        return 1.0 / (1.0 + exp(-z))
    }

    private fun quantile(sorted: List<Double>, q: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val index = ((sorted.size - 1) * q).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[index]
    }

    private fun encode(model: ModelData) = JSONObject()
        .put("version", 14)
        .put("asset", model.asset)
        .put("horizon", model.horizon)
        .put("intervalMillis", model.intervalMillis)
        .put("modelFitThroughCloseTime", model.modelFitThroughCloseTime)
        .put("holdoutEvaluatedThroughCloseTime", model.holdoutEvaluatedThroughCloseTime)
        .put("features", JSONArray(featureNames))
        .put("means", JSONArray(model.means.toList()))
        .put("scales", JSONArray(model.scales.toList()))
        .put("directionWeights", JSONArray(model.directionWeights.toList()))
        .put("directionBias", model.directionBias)
        .put("calibrationA", model.calibrationA)
        .put("calibrationB", model.calibrationB)
        .put("calibrationFitSucceeded", model.calibrationFitSucceeded)
        .put("returnWeights", JSONArray(model.returnWeights.toList()))
        .put("returnBias", model.returnBias)
        .put("returnMean", model.returnMean)
        .put("returnScale", model.returnScale)
        .put("residualLow", model.residualLow)
        .put("residualHigh", model.residualHigh)
        .put("accuracy", model.accuracy)
        .put("baseline", model.baseline)
        .put("brier", model.brier)
        .put("validationAccuracy", model.validationAccuracy)
        .put("validationBaseline", model.validationBaseline)
        .put("validationBrier", model.validationBrier)
        .put("validationCalibrationError", model.validationCalibrationError)
        .put("holdoutCalibrationError", model.holdoutCalibrationError)
        .put("trainingUpRate", model.trainingUpRate)
        .put("calibrationUpRate", model.calibrationUpRate)
        .put("validationUpRate", model.validationUpRate)
        .put("holdoutUpRate", model.holdoutUpRate)
        .put("returnMae", model.returnMae)
        .put("validationReturnMae", model.validationReturnMae)
        .put("validationReturnBaseline", model.validationReturnBaseline)
        .put("holdoutReturnBaseline", model.holdoutReturnBaseline)
        .put("returnForecastApproved", model.returnForecastApproved)
        .put("validationIndependentSamples", model.validationIndependentSamples)
        .put("holdoutIndependentSamples", model.holdoutIndependentSamples)
        .put("validationEdgeApproved", model.validationEdgeApproved)
        .put("edgeApproved", model.edgeApproved)

    private fun decode(json: JSONObject): ModelData {
        fun array(name: String) = json.getJSONArray(name).let { values ->
            DoubleArray(values.length()) { values.getDouble(it) }
        }
        val modelVersion = json.optInt("version")
        require(modelVersion == 14) { "Unsupported local model version; retraining is required" }
        val storedFeatures = json.getJSONArray("features")
        require(storedFeatures.length() == featureNames.size && featureNames.indices.all { storedFeatures.getString(it) == featureNames[it] }) {
            "Local model feature schema does not match this app version"
        }
        return ModelData(
            json.getString("asset"), json.getInt("horizon"), json.getLong("intervalMillis"),
            json.getLong("modelFitThroughCloseTime"), json.getLong("holdoutEvaluatedThroughCloseTime"),
            array("means"), array("scales"), array("directionWeights"), json.getDouble("directionBias"),
            json.getDouble("calibrationA"), json.getDouble("calibrationB"),
            json.optBoolean("calibrationFitSucceeded", false), array("returnWeights"), json.getDouble("returnBias"), json.getDouble("returnMean"),
            json.getDouble("returnScale"), json.getDouble("residualLow"), json.getDouble("residualHigh"),
            json.getDouble("accuracy"), json.getDouble("baseline"), json.getDouble("brier"),
            json.getDouble("validationAccuracy"), json.getDouble("validationBaseline"),
            json.getDouble("validationBrier"),
            json.getDouble("validationCalibrationError"), json.getDouble("holdoutCalibrationError"),
            json.getDouble("trainingUpRate"), json.getDouble("calibrationUpRate"),
            json.getDouble("validationUpRate"), json.getDouble("holdoutUpRate"),
            json.getDouble("returnMae"),
            if (modelVersion >= 11) json.getDouble("validationReturnMae") else 0.0,
            if (modelVersion >= 11) json.getDouble("validationReturnBaseline") else 0.0,
            if (modelVersion >= 11) json.getDouble("holdoutReturnBaseline") else 0.0,
            modelVersion >= 11 && json.optBoolean("returnForecastApproved", false),
            json.getInt("validationIndependentSamples"), json.getInt("holdoutIndependentSamples"),
            json.getBoolean("validationEdgeApproved"), modelVersion >= 11 && json.getBoolean("edgeApproved")
        ).also { model ->
            require(
                model.asset in setOf("BTC", "ETH") && model.horizon in 1..288 &&
                    model.intervalMillis in setOf(300_000L, 900_000L, 3_600_000L, 14_400_000L, 86_400_000L)
            ) { "Local model market metadata is invalid" }
            val arrays = listOf(model.means, model.scales, model.directionWeights, model.returnWeights)
            require(arrays.all { it.size == featureNames.size && it.all { value -> value.isFinite() } }) {
                "Local model feature arrays are invalid"
            }
            require(model.scales.all { it > 0.0 }) { "Local model scales must be positive" }
            val scalars = listOf(
                model.directionBias, model.calibrationA, model.calibrationB, model.returnBias,
                model.returnMean, model.returnScale, model.residualLow, model.residualHigh,
                model.accuracy, model.baseline, model.brier, model.validationAccuracy,
                model.validationBaseline, model.validationBrier,
                model.validationCalibrationError, model.holdoutCalibrationError,
                model.trainingUpRate, model.calibrationUpRate, model.validationUpRate, model.holdoutUpRate,
                model.returnMae, model.validationReturnMae,
                model.validationReturnBaseline, model.holdoutReturnBaseline
            )
            require(scalars.all { value -> value.isFinite() }) { "Local model contains non-finite values" }
            require(
                model.trainingUpRate in 0.0..1.0 && model.calibrationUpRate in 0.0..1.0 &&
                    model.validationUpRate in 0.0..1.0 && model.holdoutUpRate in 0.0..1.0
            ) { "Local model class-balance diagnostics are invalid" }
            require(
                model.modelFitThroughCloseTime > 0L &&
                    model.holdoutEvaluatedThroughCloseTime >= model.modelFitThroughCloseTime &&
                    model.returnScale > 0.0 && model.returnMae >= 0.0 &&
                    model.validationIndependentSamples >= 100 && model.holdoutIndependentSamples >= 100 &&
                    model.calibrationA > 0.0 && model.residualLow <= model.residualHigh &&
                    (!model.edgeApproved || (model.validationEdgeApproved && model.calibrationFitSucceeded &&
                        model.returnForecastApproved))
            ) { "Local model calibration or approval state is invalid" }
            require(listOf(model.accuracy, model.baseline, model.brier, model.validationAccuracy,
                model.validationBaseline, model.validationBrier,
                model.validationCalibrationError, model.holdoutCalibrationError).all { it in 0.0..1.0 }) {
                "Local model evaluation metrics are outside valid ranges"
            }
        }
    }
}

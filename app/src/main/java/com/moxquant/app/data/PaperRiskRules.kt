package com.moxquant.app.data

import kotlin.math.abs

/**
 * One maintenance-margin bracket, ordered by maxNotional.
 * maintenanceAmount is the cumulative deduction used by tiered margin formulas.
 */
data class MaintenanceMarginTier(
    val maxNotional: Double,
    val maintenanceMarginRate: Double,
    val maintenanceAmount: Double = 0.0
) {
    fun validate() {
        require(maxNotional.isFinite() && maxNotional > 0.0)
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.0..0.25)
        require(maintenanceAmount.isFinite() && maintenanceAmount >= 0.0)
    }
}

/**
 * Deterministic risk math for virtual perpetual trading.
 * Tier inputs must be sourced from the selected contract's current exchange bracket table.
 * This is still an estimate: it does not reproduce exchange insurance, ADL, cross-margin,
 * mark-price feeds, or every exchange-specific liquidation adjustment.
 */
data class PaperRiskConfig(
    val positionFraction: Double = 0.20,
    val leverage: Double = 1.0,
    val feesEnabled: Boolean = true,
    val openFeeRate: Double = 0.001,
    val closeFeeRate: Double = 0.001,
    val maintenanceMarginRate: Double = 0.005,
    val maintenanceMarginTiers: List<MaintenanceMarginTier> = emptyList(),
    val liquidationFeeRate: Double = 0.005
) {
    fun validate() {
        require(positionFraction.isFinite() && positionFraction in 0.01..1.0) {
            "Position size must be between 1% and 100% of equity."
        }
        require(leverage.isFinite() && leverage in 1.0..200.0) {
            "Leverage must be between 1x and 200x."
        }
        require(openFeeRate.isFinite() && openFeeRate in 0.0..0.10)
        require(closeFeeRate.isFinite() && closeFeeRate in 0.0..0.10)
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.0..0.25)
        require(liquidationFeeRate.isFinite() && liquidationFeeRate in 0.0..0.05)
        maintenanceMarginTiers.forEach { it.validate() }
        require(maintenanceMarginTiers.zipWithNext().all { (a, b) ->
            a.maxNotional < b.maxNotional &&
                b.maintenanceMarginRate >= a.maintenanceMarginRate &&
                b.maintenanceAmount >= a.maintenanceAmount
        }) { "Maintenance-margin tiers must be ordered with non-decreasing rates and deductions." }
    }
}

data class PaperOrderEstimate(
    val notional: Double,
    val requiredMargin: Double,
    val openingFee: Double,
    val closingFee: Double,
    val estimatedRoundTripFees: Double,
    val estimatedLiquidationPrice: Double?,
    val maintenanceMarginRate: Double = 0.0,
    val maintenanceAmount: Double = 0.0
)


data class PaperPositionAdjustment(
    val quantity: Double,
    val averageEntry: Double,
    val leverage: Double,
    val isolatedMargin: Double,
    val accumulatedFunding: Double,
    val closingQuantity: Double,
    val openingQuantity: Double,
    val realizedPnl: Double,
    val closingFee: Double,
    val openingFee: Double
) {
    val totalFee: Double get() = closingFee + openingFee
}

object PaperRiskRules {
    /** A checkpoint may advance only from its exact READY watermark. */
    fun canAdvanceReplayCheckpoint(
        status: String,
        currentTime: Long,
        expectedTime: Long,
        newTime: Long
    ): Boolean = status == "READY" && currentTime == expectedTime &&
        expectedTime > 0L && newTime > expectedTime

    /** Snapshots must be strictly chronological and unique per market timestamp. */
    fun shouldRecordSnapshot(
        lastTimestamp: Long,
        marketTimestamp: Long,
        minimumIntervalMillis: Long
    ): Boolean {
        require(lastTimestamp >= 0L && marketTimestamp > 0L)
        require(minimumIntervalMillis >= 0L)
        if (marketTimestamp <= lastTimestamp) return false
        return marketTimestamp - lastTimestamp >= minimumIntervalMillis
    }

    /** Refuse funding events whose symbol has no synchronized mark-price stream. */
    fun requireFundingSymbolsCovered(
        fundingSymbols: Set<String>,
        markPriceSymbols: Set<String>
    ) {
        val missing = fundingSymbols.filterNot { it in markPriceSymbols }
        check(missing.isEmpty()) {
            "Funding history has no synchronized mark-price stream for: ${missing.joinToString()}."
        }
    }

    /** Refuse risk settlement if even one open position lacks a valid mark price. */
    fun requirePositionMarkPrices(
        positions: List<PaperPosition>,
        markPrices: Map<String, Double>
    ) {
        val missing = positions.map { it.symbol }.filterNot { it in markPrices }
        check(missing.isEmpty()) {
            "Fresh mark price unavailable for open positions: ${missing.joinToString()}."
        }
        positions.forEach { position ->
            val mark = markPrices.getValue(position.symbol)
            require(mark.isFinite() && mark > 0.0) {
                "Invalid mark price for open position ${position.symbol}; risk settlement stopped."
            }
        }
    }

    /**
     * Historical funding must use the mark price captured with that funding event.
     * A current ticker is only a harmless storage fallback when no position exists;
     * using it for an open position would rewrite historical funding economics.
     */
    fun resolveFundingMarkPrice(
        observedMarkPrice: Double,
        fallbackMarkPrice: Double,
        hasOpenPosition: Boolean
    ): Double {
        require(fallbackMarkPrice.isFinite() && fallbackMarkPrice > 0.0)
        if (observedMarkPrice.isFinite() && observedMarkPrice > 0.0) {
            return observedMarkPrice
        }
        if (hasOpenPosition) {
            throw IllegalStateException(
                "Historical funding mark price is unavailable for an open position; settlement was not applied."
            )
        }
        return fallbackMarkPrice
    }

    private fun tierFor(notional: Double, config: PaperRiskConfig): MaintenanceMarginTier {
        if (config.maintenanceMarginTiers.isEmpty()) {
            return MaintenanceMarginTier(
                maxNotional = Double.MAX_VALUE,
                maintenanceMarginRate = config.maintenanceMarginRate,
                maintenanceAmount = 0.0
            )
        }
        return config.maintenanceMarginTiers.firstOrNull { notional <= it.maxNotional }
            ?: throw IllegalArgumentException("Position exceeds the configured maintenance-margin brackets.")
    }


    fun maintenanceTierForNotional(
        notional: Double,
        tiers: List<MaintenanceMarginTier>,
        fallbackRate: Double = 0.005
    ): MaintenanceMarginTier {
        require(notional.isFinite() && notional >= 0.0)
        require(fallbackRate.isFinite() && fallbackRate in 0.0..0.25)
        tiers.forEach { it.validate() }
        require(tiers.zipWithNext().all { (a, b) ->
            a.maxNotional < b.maxNotional &&
                b.maintenanceMarginRate >= a.maintenanceMarginRate &&
                b.maintenanceAmount >= a.maintenanceAmount
        }) { "Maintenance tiers must be ordered and non-decreasing." }
        if (tiers.isEmpty()) return MaintenanceMarginTier(Double.MAX_VALUE, fallbackRate, 0.0)
        // Existing positions can grow beyond their entry bracket as mark price moves.
        // Use the highest configured tier for liquidation rather than skipping the check.
        return tiers.firstOrNull { notional <= it.maxNotional } ?: tiers.last()
    }



    /**
     * Applies one signed fill to an isolated position. Margin and funding are allocated
     * proportionally on reductions, retained on same-side adds, and reset on a flip.
     */
    fun adjustPosition(
        currentQuantity: Double,
        averageEntry: Double,
        currentLeverage: Double,
        isolatedMargin: Double,
        accumulatedFunding: Double,
        signedDelta: Double,
        executionPrice: Double,
        requestedLeverage: Double,
        feesEnabled: Boolean,
        openFeeRate: Double,
        closeFeeRate: Double
    ): PaperPositionAdjustment {
        require(currentQuantity.isFinite() && averageEntry.isFinite())
        require(currentQuantity == 0.0 || averageEntry > 0.0) {
            "An open position must have a positive average entry price."
        }
        require(currentLeverage.isFinite() && currentLeverage in 1.0..200.0)
        require(isolatedMargin.isFinite() && isolatedMargin >= 0.0)
        require(accumulatedFunding.isFinite())
        require(signedDelta.isFinite() && signedDelta != 0.0)
        require(executionPrice.isFinite() && executionPrice > 0.0)
        require(requestedLeverage.isFinite() && requestedLeverage in 1.0..200.0)
        require(openFeeRate.isFinite() && openFeeRate in 0.0..0.10)
        require(closeFeeRate.isFinite() && closeFeeRate in 0.0..0.10)

        val fillQuantity = abs(signedDelta)
        val nextQuantity = currentQuantity + signedDelta
        val closing = if (currentQuantity * signedDelta < 0.0) {
            minOf(abs(currentQuantity), fillQuantity)
        } else 0.0
        val opening = (fillQuantity - closing).coerceAtLeast(0.0)
        val closeFee = if (feesEnabled) closing * executionPrice * closeFeeRate else 0.0
        val openFee = if (feesEnabled) opening * executionPrice * openFeeRate else 0.0
        val realized = if (closing > 0.0) {
            closing * (executionPrice - averageEntry) * if (currentQuantity >= 0.0) 1.0 else -1.0
        } else 0.0

        val nextEntry = when {
            abs(nextQuantity) < 1e-12 -> 0.0
            currentQuantity == 0.0 || currentQuantity * nextQuantity < 0.0 -> executionPrice
            currentQuantity * signedDelta >= 0.0 ->
                (abs(currentQuantity) * averageEntry + fillQuantity * executionPrice) / abs(nextQuantity)
            else -> averageEntry
        }
        val nextMarginBeforeFee = when {
            abs(nextQuantity) < 1e-12 -> 0.0
            currentQuantity == 0.0 || currentQuantity * nextQuantity < 0.0 ->
                abs(nextQuantity * executionPrice) / requestedLeverage
            currentQuantity * signedDelta >= 0.0 ->
                isolatedMargin + opening * executionPrice / requestedLeverage
            else -> isolatedMargin * (abs(nextQuantity) / abs(currentQuantity))
        }
        val nextLeverage = when {
            abs(nextQuantity) < 1e-12 -> requestedLeverage
            currentQuantity == 0.0 || currentQuantity * nextQuantity < 0.0 -> requestedLeverage
            currentQuantity * signedDelta >= 0.0 -> {
                val marginBeforeFee = isolatedMargin + opening * executionPrice / requestedLeverage
                (abs(nextQuantity * executionPrice) / marginBeforeFee).coerceIn(1.0, 200.0)
            }
            else -> currentLeverage
        }
        val nextFunding = when {
            abs(nextQuantity) < 1e-12 || currentQuantity * nextQuantity < 0.0 -> 0.0
            currentQuantity == 0.0 -> 0.0
            abs(nextQuantity) < abs(currentQuantity) ->
                accumulatedFunding * (abs(nextQuantity) / abs(currentQuantity))
            else -> accumulatedFunding
        }
        // Finite inputs can still overflow during quantity, notional, fee,
        // weighted-entry or proportional-ledger arithmetic. Reject the entire
        // mutation before a caller can persist a partially corrupted position.
        require(
            nextQuantity.isFinite() && nextEntry.isFinite() &&
                nextMarginBeforeFee.isFinite() && nextLeverage.isFinite() &&
                nextFunding.isFinite() && closeFee.isFinite() &&
                openFee.isFinite() && realized.isFinite()
        ) { "Position adjustment overflowed; the virtual ledger was not changed." }
        require(opening == 0.0 || (nextMarginBeforeFee > 0.0 && openFee < nextMarginBeforeFee)) {
            "Opening fee consumes the entire isolated margin budget; the adjustment was rejected."
        }
        return PaperPositionAdjustment(
            quantity = nextQuantity,
            averageEntry = nextEntry,
            leverage = nextLeverage,
            isolatedMargin = (nextMarginBeforeFee - openFee).coerceAtLeast(0.0),
            accumulatedFunding = nextFunding,
            closingQuantity = closing,
            openingQuantity = opening,
            realizedPnl = realized,
            closingFee = closeFee,
            openingFee = openFee
        )
    }

    /** Funding debits may consume, but never overdraw, an isolated position wallet. */
    /**
     * Rejects directional entries whose forecasted move does not exceed estimated
     * round-trip fees and the full quoted spread. Rejected signals map to HOLD.
     */
    fun hasPositiveExpectedNetReturn(
        signal: String,
        expectedReturn: Double,
        feesEnabled: Boolean,
        openFeeRate: Double,
        closeFeeRate: Double,
        spreadBps: Double
    ): Boolean {
        require(expectedReturn.isFinite() && expectedReturn in -0.95..0.95)
        require(openFeeRate.isFinite() && openFeeRate in 0.0..0.10)
        require(closeFeeRate.isFinite() && closeFeeRate in 0.0..0.10)
        require(spreadBps.isFinite() && spreadBps in 0.0..19_999.0)
        val direction = when (signal.uppercase()) {
            "BULLISH_BIAS", "UP" -> 1.0
            "BEARISH_BIAS", "DOWN" -> -1.0
            else -> return true
        }
        val roundTripCosts = (if (feesEnabled) openFeeRate + closeFeeRate else 0.0) +
            spreadBps / 10_000.0
        return direction * expectedReturn > roundTripCosts
    }

    /**
     * Maps a model signal to a target side. null means preserve the current
     * position (HOLD/NO_EDGE/low confidence); zero is reserved for explicit exits.
     */
    fun directionForSignal(
        signal: String,
        probabilityUp: Double,
        confidenceThreshold: Double
    ): Int? {
        require(probabilityUp.isFinite() && probabilityUp in 0.0..1.0)
        require(confidenceThreshold.isFinite() && confidenceThreshold in 0.5..0.99)
        return when (signal.uppercase()) {
            "BULLISH_BIAS", "UP" -> if (probabilityUp >= confidenceThreshold) 1 else null
            "BEARISH_BIAS", "DOWN" -> if (probabilityUp <= 1.0 - confidenceThreshold) -1 else null
            "CLOSE", "EXIT", "FLAT" -> 0
            else -> null
        }
    }

    fun settleFundingPayment(requestedPayment: Double, isolatedWalletBalance: Double): Double {
        require(requestedPayment.isFinite())
        require(isolatedWalletBalance.isFinite() && isolatedWalletBalance >= 0.0)
        return if (requestedPayment < 0.0) maxOf(requestedPayment, -isolatedWalletBalance)
        else requestedPayment
    }

    /**
     * Available isolated wallet at a funding mark, before applying that event.
     * A null result means the position or mark inputs are invalid/overflowed.
     */
    fun isolatedWalletBalanceAtMark(
        quantity: Double,
        averageEntry: Double,
        isolatedMargin: Double,
        accumulatedFunding: Double,
        markPrice: Double
    ): Double? {
        if (!quantity.isFinite() || quantity == 0.0 ||
            !averageEntry.isFinite() || averageEntry <= 0.0 ||
            !isolatedMargin.isFinite() || isolatedMargin < 0.0 ||
            !accumulatedFunding.isFinite() ||
            !markPrice.isFinite() || markPrice <= 0.0
        ) return null
        val unrealized = quantity * (markPrice - averageEntry)
        val wallet = isolatedMargin + accumulatedFunding + unrealized
        if (!unrealized.isFinite() || !wallet.isFinite()) return null
        return wallet.coerceAtLeast(0.0)
    }

    /**
     * Live execution must never silently turn a missing order book into a zero-cost fill.
     * Historical replay supplies its separately documented fixed spread assumption.
     */
    fun requireObservedSpreadBps(spreadBps: Double?): Double {
        check(spreadBps != null) {
            "Current bid/ask spread is unavailable; simulated execution was stopped."
        }
        require(spreadBps.isFinite() && spreadBps in 0.0..19_999.0) {
            "Current bid/ask spread is invalid; simulated execution was stopped."
        }
        return spreadBps
    }

    /** Conservative half-spread market-fill estimate for a forced close. */
    fun estimatedFillPrice(markPrice: Double, orderSide: String, spreadBps: Double): Double {
        require(markPrice.isFinite() && markPrice > 0.0)
        require(orderSide == "BUY" || orderSide == "SELL")
        require(spreadBps.isFinite() && spreadBps in 0.0..19_999.0)
        val halfSpread = spreadBps / 20_000.0
        val fill = markPrice * if (orderSide == "BUY") 1.0 + halfSpread else 1.0 - halfSpread
        require(fill.isFinite() && fill > 0.0)
        return fill
    }

    /** Net liquidation loss cannot exceed the remaining isolated wallet balance. */
    fun settleIsolatedLiquidation(
        grossRealizedPnl: Double,
        closingFee: Double,
        liquidationFee: Double,
        isolatedWalletBalance: Double
    ): Pair<Double, Double> {
        require(grossRealizedPnl.isFinite())
        require(closingFee.isFinite() && closingFee >= 0.0)
        require(liquidationFee.isFinite() && liquidationFee >= 0.0)
        require(isolatedWalletBalance.isFinite() && isolatedWalletBalance >= 0.0)
        val requestedFees = closingFee + liquidationFee
        require(requestedFees.isFinite()) { "Liquidation fee total overflowed; settlement was rejected." }
        val netPnl = maxOf(grossRealizedPnl - requestedFees, -isolatedWalletBalance)
        val chargedFees = (grossRealizedPnl - netPnl).coerceAtLeast(0.0)
        return netPnl to chargedFees
    }

    /**
     * Isolated-position estimate. Long and short formulas include the opening fee
     * and tier cumulative maintenance amount. The closing fee is shown separately
     * because it is not normally deducted from isolated wallet balance at entry.
     */
    fun estimate(
        equity: Double,
        entryPrice: Double,
        side: Int,
        config: PaperRiskConfig
    ): PaperOrderEstimate {
        config.validate()
        require(equity.isFinite() && equity > 0.0)
        require(entryPrice.isFinite() && entryPrice > 0.0)
        require(side == 1 || side == -1)

        val notional = equity * config.positionFraction * config.leverage
        val margin = notional / config.leverage
        require(notional.isFinite() && margin.isFinite() && margin > 0.0) {
            "Order notional or required margin overflowed; the estimate was rejected."
        }
        require(margin <= equity + 1e-8) { "Insufficient virtual margin." }

        val openFee = if (config.feesEnabled) notional * config.openFeeRate else 0.0
        val closeFee = if (config.feesEnabled) notional * config.closeFeeRate else 0.0
        val roundTripFees = openFee + closeFee
        val tier = tierFor(notional, config)
        val quantity = notional / entryPrice
        require(
            openFee.isFinite() && closeFee.isFinite() && roundTripFees.isFinite() &&
                quantity.isFinite() && quantity > 0.0
        ) { "Order quantity or fee calculation overflowed; the estimate was rejected." }
        require(openFee < margin) {
            "Opening fee consumes the entire isolated margin budget; the estimate was rejected."
        }
        val openingFeePerUnit = openFee / quantity
        val marginPerUnit = margin / quantity
        val maintenancePerUnit = tier.maintenanceAmount / quantity
        require(
            openingFeePerUnit.isFinite() && marginPerUnit.isFinite() &&
                maintenancePerUnit.isFinite()
        ) { "Per-unit risk calculation overflowed; the estimate was rejected." }
        val liquidation = if (config.leverage <= 1.0) null else {
            val walletPerUnitAfterOpenFee = marginPerUnit - openingFeePerUnit
            val raw = if (side > 0) {
                (entryPrice - walletPerUnitAfterOpenFee - maintenancePerUnit) /
                    (1.0 - tier.maintenanceMarginRate)
            } else {
                (entryPrice + walletPerUnitAfterOpenFee + maintenancePerUnit) /
                    (1.0 + tier.maintenanceMarginRate)
            }
            raw.takeIf { it.isFinite() && it > 0.0 }
        }
        return PaperOrderEstimate(
            notional, margin, openFee, closeFee, roundTripFees, liquidation,
            tier.maintenanceMarginRate, tier.maintenanceAmount
        )
    }

    fun feeForExecution(
        openingNotional: Double,
        closingNotional: Double,
        config: PaperRiskConfig
    ): Pair<Double, Double> {
        config.validate()
        require(openingNotional.isFinite() && openingNotional >= 0.0)
        require(closingNotional.isFinite() && closingNotional >= 0.0)
        if (!config.feesEnabled) return 0.0 to 0.0
        val openingFee = openingNotional * config.openFeeRate
        val closingFee = closingNotional * config.closeFeeRate
        require(openingFee.isFinite() && closingFee.isFinite()) {
            "Execution fee calculation overflowed; the order was rejected."
        }
        return openingFee to closingFee
    }

    /**
     * Returns true when the isolated wallet equity has reached maintenance margin.
     * The isolated wallet is approximated as entry notional / leverage plus unrealized PnL.
     */
    fun isLiquidationBreached(
        quantity: Double,
        entryPrice: Double,
        markPrice: Double,
        leverage: Double,
        maintenanceMarginRate: Double,
        isolatedMargin: Double? = null,
        accumulatedFunding: Double = 0.0,
        maintenanceAmount: Double = 0.0
    ): Boolean {
        require(quantity.isFinite() && quantity != 0.0)
        require(entryPrice.isFinite() && entryPrice > 0.0)
        require(markPrice.isFinite() && markPrice > 0.0)
        require(leverage.isFinite() && leverage in 1.0..200.0)
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.0..0.25)
        require(isolatedMargin == null || (isolatedMargin.isFinite() && isolatedMargin >= 0.0))
        require(accumulatedFunding.isFinite())
        require(maintenanceAmount.isFinite() && maintenanceAmount >= 0.0)
        val marginBalance = isolatedMargin ?: abs(quantity * entryPrice) / leverage
        val unrealized = quantity * (markPrice - entryPrice)
        val isolatedEquity = marginBalance + accumulatedFunding + unrealized
        val markNotional = abs(quantity * markPrice)
        val maintenance = (markNotional * maintenanceMarginRate - maintenanceAmount).coerceAtLeast(0.0)
        require(
            marginBalance.isFinite() && unrealized.isFinite() &&
                isolatedEquity.isFinite() && markNotional.isFinite() && maintenance.isFinite()
        ) { "Liquidation calculation overflowed; risk settlement must stop." }
        return isolatedEquity <= maintenance
    }



    /** Estimates the mark price where the persisted isolated wallet reaches maintenance margin. */
    fun estimateLiquidationPrice(
        quantity: Double,
        entryPrice: Double,
        isolatedMargin: Double,
        accumulatedFunding: Double,
        maintenanceMarginRate: Double = 0.005,
        maintenanceAmount: Double = 0.0
    ): Double? {
        require(quantity.isFinite() && quantity != 0.0)
        require(entryPrice.isFinite() && entryPrice > 0.0)
        require(isolatedMargin.isFinite() && isolatedMargin >= 0.0)
        require(accumulatedFunding.isFinite())
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.0..0.25)
        require(maintenanceAmount.isFinite() && maintenanceAmount >= 0.0)
        val side = if (quantity > 0.0) 1.0 else -1.0
        val denominator = quantity * (1.0 - side * maintenanceMarginRate)
        val price = (quantity * entryPrice - isolatedMargin - accumulatedFunding - maintenanceAmount) / denominator
        return price.takeIf { it.isFinite() && it > 0.0 }
    }


}

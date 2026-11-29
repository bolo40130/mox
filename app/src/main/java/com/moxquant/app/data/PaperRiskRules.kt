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
    val maintenanceMarginTiers: List<MaintenanceMarginTier> = emptyList()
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
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.001..0.10)
        maintenanceMarginTiers.forEach { it.validate() }
        require(maintenanceMarginTiers.zipWithNext().all { (a, b) ->
            a.maxNotional < b.maxNotional
        }) { "Maintenance-margin tiers must be strictly ordered by maximum notional." }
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

object PaperRiskRules {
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
        require(margin <= equity + 1e-8) { "Insufficient virtual margin." }

        val openFee = if (config.feesEnabled) notional * config.openFeeRate else 0.0
        val closeFee = if (config.feesEnabled) notional * config.closeFeeRate else 0.0
        val tier = tierFor(notional, config)
        val quantity = notional / entryPrice
        val openingFeePerUnit = if (quantity > 0.0) openFee / quantity else 0.0
        val marginPerUnit = margin / quantity
        val maintenancePerUnit = tier.maintenanceAmount / quantity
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
            notional, margin, openFee, closeFee, openFee + closeFee, liquidation,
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
        return openingNotional * config.openFeeRate to closingNotional * config.closeFeeRate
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
        accumulatedFunding: Double = 0.0
    ): Boolean {
        require(quantity.isFinite() && quantity != 0.0)
        require(entryPrice.isFinite() && entryPrice > 0.0)
        require(markPrice.isFinite() && markPrice > 0.0)
        require(leverage.isFinite() && leverage in 1.0..200.0)
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.001..0.10)
        require(isolatedMargin == null || (isolatedMargin.isFinite() && isolatedMargin > 0.0))
        require(accumulatedFunding.isFinite())
        val marginBalance = isolatedMargin ?: abs(quantity * entryPrice) / leverage
        val unrealized = quantity * (markPrice - entryPrice)
        val isolatedEquity = marginBalance + accumulatedFunding + unrealized
        val maintenance = abs(quantity * markPrice) * maintenanceMarginRate
        return isolatedEquity <= maintenance
    }



    /** Estimates the mark price where the persisted isolated wallet reaches maintenance margin. */
    fun estimateLiquidationPrice(
        quantity: Double,
        entryPrice: Double,
        isolatedMargin: Double,
        accumulatedFunding: Double,
        maintenanceMarginRate: Double = 0.005
    ): Double? {
        require(quantity.isFinite() && quantity != 0.0)
        require(entryPrice.isFinite() && entryPrice > 0.0)
        require(isolatedMargin.isFinite() && isolatedMargin > 0.0)
        require(accumulatedFunding.isFinite())
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.001..0.10)
        val side = if (quantity > 0.0) 1.0 else -1.0
        val denominator = quantity * (1.0 - side * maintenanceMarginRate)
        val price = (quantity * entryPrice - isolatedMargin - accumulatedFunding) / denominator
        return price.takeIf { it.isFinite() && it > 0.0 }
    }


}

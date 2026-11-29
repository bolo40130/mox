package com.moxquant.app.data

/**
 * Deterministic risk math for virtual perpetual trading.
 * This is a simplified educational model, not an exchange liquidation engine.
 */
data class PaperRiskConfig(
    val positionFraction: Double = 0.20,
    val leverage: Double = 1.0,
    val feesEnabled: Boolean = true,
    val openFeeRate: Double = 0.001,
    val closeFeeRate: Double = 0.001,
    val maintenanceMarginRate: Double = 0.005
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
    }
}

data class PaperOrderEstimate(
    val notional: Double,
    val requiredMargin: Double,
    val openingFee: Double,
    val closingFee: Double,
    val estimatedRoundTripFees: Double,
    val estimatedLiquidationPrice: Double?
)

object PaperRiskRules {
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
        val maintenance = config.maintenanceMarginRate
        val liquidation = if (config.leverage <= 1.0) null else {
            val adverseMove = (1.0 / config.leverage) - maintenance -
                (if (config.feesEnabled) config.openFeeRate else 0.0)
            if (adverseMove <= 0.0) entryPrice else {
                entryPrice * (1.0 - side * adverseMove)
            }
        }
        return PaperOrderEstimate(
            notional, margin, openFee, closeFee, openFee + closeFee, liquidation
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
}

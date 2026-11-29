package com.moxquant.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PaperRiskRulesTest {
    @Test fun supportsMaximumTwoHundredXAndCalculatesMargin() {
        val result = PaperRiskRules.estimate(
            10_000.0, 50_000.0, 1, PaperRiskConfig(positionFraction = 0.20, leverage = 200.0)
        )
        assertEquals(400_000.0, result.notional, 0.001)
        assertEquals(2_000.0, result.requiredMargin, 0.001)
        assertNotNull(result.estimatedLiquidationPrice)
    }

    @Test fun tenPercentEachSideProducesTwentyPercentRoundTripFee() {
        val result = PaperRiskRules.estimate(
            10_000.0, 50_000.0, 1,
            PaperRiskConfig(positionFraction = 0.20, leverage = 1.0,
                openFeeRate = 0.10, closeFeeRate = 0.10)
        )
        assertEquals(200.0, result.openingFee, 0.001)
        assertEquals(200.0, result.closingFee, 0.001)
        assertEquals(400.0, result.estimatedRoundTripFees, 0.001)
    }

    @Test fun disabledFeesAreZero() {
        val result = PaperRiskRules.estimate(
            10_000.0, 50_000.0, -1,
            PaperRiskConfig(feesEnabled = false, openFeeRate = 0.10, closeFeeRate = 0.10)
        )
        assertEquals(0.0, result.estimatedRoundTripFees, 0.0)
    }

    @Test fun rejectsLeverageAboveTwoHundred() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.estimate(10_000.0, 50_000.0, 1, PaperRiskConfig(leverage = 201.0))
        }
    }

    @Test fun rejectsInvalidPositionFraction() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperRiskRules.estimate(10_000.0, 50_000.0, 1, PaperRiskConfig(positionFraction = 1.1))
        }
    }

    @Test fun oneTimesHasNoEstimatedLiquidationPrice() {
        val result = PaperRiskRules.estimate(10_000.0, 50_000.0, -1, PaperRiskConfig())
        assertNull(result.estimatedLiquidationPrice)
    }

    @Test fun separatesOpeningAndClosingFeesForPartialClose() {
        val fees = PaperRiskRules.feeForExecution(
            openingNotional = 1_000.0,
            closingNotional = 500.0,
            config = PaperRiskConfig(openFeeRate = 0.01, closeFeeRate = 0.02)
        )
        assertEquals(10.0, fees.first, 0.001)
        assertEquals(10.0, fees.second, 0.001)
    }
}

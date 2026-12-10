package com.moxquant.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PaperTradingSettingsTest {
    @Test fun defaultsAreConservativeAndFeesAreSeparate() {
        val settings = PaperTradingSettings()
        settings.validate()
        assertEquals(0.20, settings.positionFraction, 0.000001)
        assertEquals(1.0, settings.leverage, 0.000001)
        assertEquals(0.0007, settings.openFeeRate, 0.000001)
        assertEquals(0.0007, settings.closeFeeRate, 0.000001)
        assertEquals(null, settings.stopLossPercent)
        assertEquals(200.0, settings.maxExposureMultiple, 0.000001)
        assertEquals(15.0, settings.drawdownGuardPercent, 0.000001)
    }

    @Test fun sharedRiskConfigCarriesPersistedSizingAndFeeSettings() {
        val settings = PaperTradingSettings(
            positionFraction = 0.35,
            leverage = 8.0,
            feesEnabled = false,
            openFeeRate = 0.0012,
            closeFeeRate = 0.0018
        )
        val config = settings.toPaperRiskConfig()
        config.validate()
        assertEquals(0.35, config.positionFraction, 0.000001)
        assertEquals(8.0, config.leverage, 0.000001)
        assertEquals(false, config.feesEnabled)
        assertEquals(0.0012, config.openFeeRate, 0.000001)
        assertEquals(0.0018, config.closeFeeRate, 0.000001)
        assertEquals(0.005, config.maintenanceMarginRate, 0.000001)
        assertEquals(0.005, config.liquidationFeeRate, 0.000001)
        assertEquals(emptyList<MaintenanceMarginTier>(), config.maintenanceMarginTiers)
    }

    @Test fun sharedRiskConfigValidatesCustomTierAndLiquidationFeeInputs() {
        val tier = MaintenanceMarginTier(100_000.0, 0.01, 50.0)
        val config = PaperTradingSettings().toPaperRiskConfig(
            maintenanceMarginRate = 0.0075,
            maintenanceMarginTiers = listOf(tier),
            liquidationFeeRate = 0.006
        )
        assertEquals(0.0075, config.maintenanceMarginRate, 0.000001)
        assertEquals(listOf(tier), config.maintenanceMarginTiers)
        assertEquals(0.006, config.liquidationFeeRate, 0.000001)
        assertThrows(IllegalArgumentException::class.java) {
            PaperTradingSettings().toPaperRiskConfig(liquidationFeeRate = 0.051)
        }
    }

    @Test fun acceptsTwoHundredTimesAsConfiguredMaximum() {
        PaperTradingSettings(leverage = 200.0).validate()
    }

    @Test fun rejectsLeverageAboveTwoHundred() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperTradingSettings(leverage = 200.01).validate()
        }
    }

    @Test fun rejectsPositionFractionOutsideOneToOneHundredPercent() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperTradingSettings(positionFraction = 0.0).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaperTradingSettings(positionFraction = 1.01).validate()
        }
    }

    @Test fun rejectsFeeRateAboveTenPercent() {
        assertThrows(IllegalArgumentException::class.java) {
            PaperTradingSettings(openFeeRate = 0.1001).validate()
        }
    }

    @Test fun stopLossIsOptionalAndValidatesConfiguredPercentages() {
        PaperTradingSettings().validate()
        PaperTradingSettings(stopLossPercent = 0.1).validate()
        PaperTradingSettings(stopLossPercent = 99.0).validate()
        assertThrows(IllegalArgumentException::class.java) {
            PaperTradingSettings(stopLossPercent = 0.09).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaperTradingSettings(stopLossPercent = 100.0).validate()
        }
    }

    @Test fun portfolioExposureAndDrawdownGuardsValidateTheirRanges() {
        PaperTradingSettings(maxExposureMultiple = 1.0, drawdownGuardPercent = 1.0).validate()
        PaperTradingSettings(maxExposureMultiple = 200.0, drawdownGuardPercent = 90.0).validate()
        assertThrows(IllegalArgumentException::class.java) {
            PaperTradingSettings(maxExposureMultiple = 0.99).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaperTradingSettings(maxExposureMultiple = 200.01).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaperTradingSettings(drawdownGuardPercent = 0.99).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            PaperTradingSettings(drawdownGuardPercent = 90.01).validate()
        }
    }

    @Test fun zeroFeesCanBeConfiguredWithoutDisablingTheSetting() {
        PaperTradingSettings(openFeeRate = 0.0, closeFeeRate = 0.0).validate()
    }
}

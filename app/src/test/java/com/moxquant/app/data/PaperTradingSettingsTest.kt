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

    @Test fun zeroFeesCanBeConfiguredWithoutDisablingTheSetting() {
        PaperTradingSettings(openFeeRate = 0.0, closeFeeRate = 0.0).validate()
    }
}

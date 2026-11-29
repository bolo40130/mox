package com.moxquant.app.model

import com.moxquant.app.data.Candle
import java.io.File
import java.nio.file.Files
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileQuantModelTest {
    @Test
    fun trainsAndReloadsLocalModelFromChronologicalCandles() {
        val random = Random(20261129)
        val candles = (0 until 2_500).map { index ->
            val previous = 100.0 + (index - 1).coerceAtLeast(0) * 0.001 +
                sin((index - 1).coerceAtLeast(0) / 17.0) * 1.8 +
                random.nextDouble(-0.08, 0.08)
            val close = 100.0 + index * 0.001 + sin(index / 17.0) * 1.8 +
                random.nextDouble(-0.08, 0.08)
            Candle(
                openTime = index * 300_000L,
                open = previous,
                high = maxOf(previous, close) + random.nextDouble(0.01, 0.15),
                low = minOf(previous, close) - random.nextDouble(0.01, 0.15),
                close = close,
                volume = random.nextDouble(10.0, 100.0),
                closeTime = (index + 1) * 300_000L - 1L
            )
        }
        val directory = Files.createTempDirectory("mox-mobile-model").toFile()
        val modelFile = File(directory, "BTCUSDT_5m_4.json")

        val result = MobileQuantModel.train(candles, 4, modelFile)
        val forecast = MobileQuantModel.predict(candles, 4, modelFile)

        assertTrue(modelFile.isFile)
        assertTrue(result.samples > 1_000)
        assertTrue(result.holdoutAccuracy in 0.0..1.0)
        assertTrue(result.brierScore.isFinite())
        assertTrue(forecast != null)
        assertTrue(forecast!!.probabilityUp in 0.0..1.0)
        assertTrue(forecast.expectedPrice.isFinite())
        assertTrue(forecast.lowerPrice.isFinite())
        assertTrue(forecast.upperPrice.isFinite())
        assertTrue(forecast.signal in setOf("NO_EDGE", "BULLISH_BIAS", "BEARISH_BIAS"))

        directory.deleteRecursively()
    }
}

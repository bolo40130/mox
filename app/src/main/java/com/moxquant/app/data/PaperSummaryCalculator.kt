package com.moxquant.app.data

import kotlin.math.abs
import kotlin.math.max

/** Pure portfolio-summary calculation so account math can be tested without Android/SQLite. */
internal object PaperSummaryCalculator {
    fun calculate(
        account: PaperAccount,
        positions: List<PaperPosition>,
        markPrices: Map<String, Double>,
        grossRealizedPnl: Double,
        fees: Double,
        fundingPnl: Double,
        snapshotEquities: List<Double>
    ): PaperSummary? {
        if (!account.initialCash.isFinite() || account.initialCash <= 0.0 ||
            !account.cash.isFinite() || !grossRealizedPnl.isFinite() ||
            !fees.isFinite() || fees < 0.0 || !fundingPnl.isFinite()
        ) return null

        var unrealized = 0.0
        var grossExposure = 0.0
        positions.forEach { position ->
            val mark = markPrices[position.symbol] ?: return null
            if (!mark.isFinite() || mark <= 0.0 ||
                !position.quantity.isFinite() || !position.averageEntry.isFinite()
            ) return null
            unrealized += position.quantity * (mark - position.averageEntry)
            grossExposure += abs(position.quantity * mark)
        }
        if (!unrealized.isFinite() || !grossExposure.isFinite()) return null

        var peak = 0.0
        var maxDrawdown = 0.0
        snapshotEquities.forEach { snapshotEquity ->
            if (!snapshotEquity.isFinite()) return null
            peak = max(peak, snapshotEquity)
            if (peak > 0.0) maxDrawdown = minOf(maxDrawdown, snapshotEquity / peak - 1.0)
        }

        val equity = account.cash + unrealized
        if (!equity.isFinite()) return null
        return PaperSummary(
            initialCash = account.initialCash,
            cash = account.cash,
            equity = equity,
            unrealizedPnl = unrealized,
            realizedPnl = grossRealizedPnl - fees,
            fees = fees,
            fundingPnl = fundingPnl,
            roi = equity / account.initialCash - 1.0,
            maxDrawdown = maxDrawdown,
            grossExposure = grossExposure
        )
    }
}

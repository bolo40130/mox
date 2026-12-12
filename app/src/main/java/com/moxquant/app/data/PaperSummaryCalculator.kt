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
        // Snapshot equities must already have external cash flows removed,
        // as PaperTradingStore.summary() does using each snapshot's timestamp.
        snapshotEquities: List<Double>,
        netCashAdjustments: Double = 0.0,
        closedCycles: Int = 0,
        winningCycles: Int = 0,
        losingCycles: Int = 0,
        breakevenCycles: Int = 0
    ): PaperSummary? {
        if (!account.initialCash.isFinite() || account.initialCash <= 0.0 ||
            !account.cash.isFinite() || !grossRealizedPnl.isFinite() ||
            !fees.isFinite() || fees < 0.0 || !fundingPnl.isFinite() ||
            !netCashAdjustments.isFinite() || closedCycles < 0 ||
            winningCycles < 0 || losingCycles < 0 || breakevenCycles < 0 ||
            winningCycles + losingCycles + breakevenCycles != closedCycles
        ) return null

        var unrealized = 0.0
        var grossExposure = 0.0
        positions.forEach { position ->
            val mark = markPrices[position.symbol] ?: return null
            if (position.symbol.isBlank() ||
                !mark.isFinite() || mark <= 0.0 ||
                !position.quantity.isFinite() || abs(position.quantity) < 1e-12 ||
                !position.averageEntry.isFinite() || position.averageEntry <= 0.0 ||
                !position.leverage.isFinite() || position.leverage !in 1.0..200.0 ||
                !position.isolatedMargin.isFinite() || position.isolatedMargin < 0.0 ||
                !position.accumulatedFunding.isFinite()
            ) return null
            unrealized += position.quantity * (mark - position.averageEntry)
            grossExposure += abs(position.quantity * mark)
        }
        if (!unrealized.isFinite() || !grossExposure.isFinite()) return null

        val equity = account.cash + unrealized
        val performanceEquity = equity - netCashAdjustments
        if (!equity.isFinite() || equity <= 0.0 ||
            !performanceEquity.isFinite() || performanceEquity <= 0.0
        ) return null

        // The initial deposit anchors the first drawdown interval, while the
        // live mark-to-market equity is always the newest point. Otherwise a
        // loss between throttled snapshots is invisible to the risk summary.
        var peak = account.initialCash
        var maxDrawdown = 0.0
        snapshotEquities.forEach { snapshotEquity ->
            if (!snapshotEquity.isFinite() || snapshotEquity <= 0.0) return null
            peak = max(peak, snapshotEquity)
            maxDrawdown = minOf(maxDrawdown, snapshotEquity / peak - 1.0)
        }
        peak = max(peak, performanceEquity)
        maxDrawdown = minOf(maxDrawdown, performanceEquity / peak - 1.0)
        val netRealizedPnl = grossRealizedPnl - fees
        // External deposits/withdrawals change cash, not trading performance.
        val roi = performanceEquity / account.initialCash - 1.0
        if (!netRealizedPnl.isFinite() || !roi.isFinite() || !maxDrawdown.isFinite()) {
            return null
        }
        return PaperSummary(
            initialCash = account.initialCash,
            cash = account.cash,
            equity = equity,
            unrealizedPnl = unrealized,
            realizedPnl = netRealizedPnl,
            fees = fees,
            fundingPnl = fundingPnl,
            roi = roi,
            maxDrawdown = maxDrawdown,
            grossExposure = grossExposure,
            closedCycles = closedCycles,
            winningCycles = winningCycles,
            losingCycles = losingCycles,
            breakevenCycles = breakevenCycles
        )
    }
}

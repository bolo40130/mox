package com.moxquant.app.data

data class OfflineReplayWindow(
    val fromOpenTime: Long,
    val throughCloseTime: Long,
    val candles: List<Candle>
)

data class SynchronizedReplayFrame(
    val openTime: Long,
    val closeTime: Long,
    val tradeCandles: Map<String, Candle>,
    val markCandles: Map<String, Candle>,
    /** Funding events retain their exchange timestamps and historical mark prices. */
    val fundingEventsBySymbol: Map<String, List<FundingObservation>> = emptyMap()
)

data class SynchronizedReplayWindow(
    val symbols: List<String>,
    val fromOpenTime: Long,
    val throughCloseTime: Long,
    val frames: List<SynchronizedReplayFrame>
)

enum class ReplayExitReason { LIQUIDATION, STOP_LOSS }

data class ReplayIntrabarExit(
    val reason: ReplayExitReason,
    /** Conservative executable threshold; OHLC cannot reveal the exact path. */
    val triggerPrice: Double
)

/**
 * Builds a deterministic, gap-free replay window from fully closed mark-price bars.
 * The checkpoint is a wall-clock watermark; the first bar begins at the next
 * interval boundary after it. Incomplete trailing bars are deliberately ignored.
 */
object OfflineReplayPlanner {
    fun plan(
        checkpointTime: Long,
        endTime: Long,
        intervalMillis: Long,
        markCandles: List<Candle>
    ): OfflineReplayWindow {
        require(checkpointTime > 0L)
        require(endTime > checkpointTime)
        require(intervalMillis > 0L)
        val firstOpen = Math.multiplyExact(checkpointTime / intervalMillis + 1L, intervalMillis)
        val closedBarCount = endTime / intervalMillis
        val lastOpen = if (closedBarCount <= 0L) 0L else
            Math.multiplyExact(closedBarCount - 1L, intervalMillis)
        if (firstOpen > lastOpen) {
            return OfflineReplayWindow(firstOpen, firstOpen - 1L, emptyList())
        }

        val byOpen = markCandles
            .filter { it.openTime in firstOpen..lastOpen && it.closeTime < endTime }
            .groupBy { it.openTime }
        val expectedCount = ((lastOpen - firstOpen) / intervalMillis + 1L)
        require(expectedCount <= 250_000L) { "Replay window is too large; split it into smaller batches." }

        val ordered = ArrayList<Candle>(expectedCount.toInt())
        var openTime = firstOpen
        while (openTime <= lastOpen) {
            val matches = byOpen[openTime]
            require(matches?.size == 1) {
                "Historical mark-price gap or duplicate at $openTime; replay is blocked."
            }
            val candle = matches.single()
            require(isValidMarkPriceCandle(candle, intervalMillis)) {
                "Invalid historical mark-price candle at $openTime; replay is blocked."
            }
            ordered.add(candle)
            openTime = Math.addExact(openTime, intervalMillis)
        }
        return OfflineReplayWindow(
            fromOpenTime = firstOpen,
            throughCloseTime = ordered.last().closeTime,
            candles = ordered
        )
    }

    /**
     * Validates a single bounded batch before any ledger writes begin.
     * Returns the final fully-closed candle timestamp used as the new watermark.
     */
    fun validateBatch(
        checkpointTime: Long,
        endTime: Long,
        intervalMillis: Long,
        candles: List<Candle>,
        maxCandles: Int = 1_000
    ): Long {
        require(checkpointTime > 0L && endTime > checkpointTime && intervalMillis > 0L)
        require(maxCandles in 1..10_000)
        require(candles.isNotEmpty()) { "An empty replay batch cannot advance the checkpoint." }
        require(candles.size <= maxCandles) { "Replay batch exceeds the safe transaction size." }
        var expectedOpen = Math.multiplyExact(checkpointTime / intervalMillis + 1L, intervalMillis)
        candles.forEach { candle ->
            require(
                candle.openTime == expectedOpen &&
                    candle.closeTime == expectedOpen + intervalMillis - 1L &&
                    candle.closeTime < endTime &&
                    candle.open.isFinite() && candle.high.isFinite() &&
                    candle.low.isFinite() && candle.close.isFinite() &&
                    candle.open > 0.0 && candle.high > 0.0 &&
                    candle.low > 0.0 && candle.close > 0.0 &&
                    candle.high >= maxOf(candle.open, candle.close, candle.low) &&
                    candle.low <= minOf(candle.open, candle.close, candle.high)
            ) { "Replay batch is incomplete, out of order, or contains an invalid candle at ${candle.openTime}." }
            expectedOpen = Math.addExact(expectedOpen, intervalMillis)
        }
        return candles.last().closeTime
    }

    /**
     * Binance omits open-interest intervals with no trades. A page smaller
     * than the requested limit is not necessarily the final page.
     */
    fun isOpenInterestHistoryComplete(
        pageSize: Int,
        nextCursor: Long,
        endTime: Long
    ): Boolean {
        require(pageSize >= 0 && nextCursor > 0L && endTime > 0L)
        return pageSize == 0 || nextCursor >= endTime
    }

    /** Advance OI pagination by a whole observation period, not one millisecond. */
    fun nextOpenInterestHistoryCursor(
        currentCursor: Long,
        lastTimestamp: Long,
        periodMillis: Long
    ): Long {
        require(currentCursor > 0L && lastTimestamp >= currentCursor && periodMillis > 0L)
        return nextHistoryPageCursor(currentCursor, Math.addExact(lastTimestamp, periodMillis))
    }

    /** Reject a paginated history response that cannot move the request cursor forward. */
    fun nextHistoryPageCursor(currentCursor: Long, nextCursor: Long): Long {
        require(currentCursor > 0L && nextCursor > currentCursor) {
            "Historical data pagination did not advance; refusing to accept a partial history."
        }
        return nextCursor
    }

    fun requiresOfflineReplayContinuation(
        skippedReason: String?,
        hasMoreClosedFrames: Boolean
    ): Boolean = skippedReason != null || hasMoreClosedFrames

    /** Disabled accounts need a replay-only WorkManager retry when catch-up is incomplete or fails. */
    fun shouldScheduleReplayOnlyContinuation(
        autoTradingEnabled: Boolean,
        replayIncomplete: Boolean
    ): Boolean = !autoTradingEnabled && replayIncomplete

    /** True when a bounded replay run has not yet reached the latest closed candle. */
    fun hasRemainingClosedFrames(
        processedThroughTime: Long,
        lastClosedOpenTime: Long
    ): Boolean = processedThroughTime < lastClosedOpenTime

    /** Validate a complete, aligned historical Mark Price candle. */
    fun isValidMarkPriceCandle(candle: Candle, intervalMillis: Long): Boolean =
        intervalMillis > 0L && candle.openTime >= 0L &&
            candle.openTime % intervalMillis == 0L &&
            candle.closeTime >= candle.openTime &&
            candle.closeTime - candle.openTime == intervalMillis - 1L &&
            candle.open.isFinite() && candle.high.isFinite() &&
            candle.low.isFinite() && candle.close.isFinite() &&
            candle.open > 0.0 && candle.high > 0.0 &&
            candle.low > 0.0 && candle.close > 0.0 &&
            candle.high >= maxOf(candle.open, candle.close, candle.low) &&
            candle.low <= minOf(candle.open, candle.close, candle.high)

    /**
     * Builds time-aligned frames for every symbol with an open position or an
     * enabled strategy. Both trade-price and mark-price OHLC are mandatory:
     * trade bars drive simulated decision/fill prices, while mark bars drive
     * funding and liquidation risk. A gap in either series blocks the entire
     * synchronized window instead of allowing symbols to drift out of time.
     */
    fun planSynchronized(
        checkpointTime: Long,
        endTime: Long,
        intervalMillis: Long,
        tradeCandlesBySymbol: Map<String, List<Candle>>,
        markCandlesBySymbol: Map<String, List<Candle>>
    ): SynchronizedReplayWindow {
        require(tradeCandlesBySymbol.isNotEmpty()) {
            "At least one symbol is required for synchronized replay."
        }
        val symbols = tradeCandlesBySymbol.keys.sorted()
        require(symbols.all { it.matches(Regex("[A-Z0-9]{3,20}")) }) {
            "Replay contains an invalid market symbol."
        }
        require(markCandlesBySymbol.keys == tradeCandlesBySymbol.keys) {
            "Trade-price and mark-price histories must cover exactly the same symbols."
        }

        val perSymbol = symbols.associateWith { symbol ->
            val marks = plan(
                checkpointTime, endTime, intervalMillis,
                markCandlesBySymbol.getValue(symbol)
            )
            val tradeRows = tradeCandlesBySymbol.getValue(symbol)
            val tradeByOpen = tradeRows
                .filter { it.openTime in marks.fromOpenTime..marks.throughCloseTime }
                .groupBy { it.openTime }
            val tradeBars = marks.candles.map { mark ->
                val matches = tradeByOpen[mark.openTime]
                require(matches?.size == 1) {
                    "Historical trade-price gap or duplicate for $symbol at ${mark.openTime}; replay is blocked."
                }
                val trade = matches.single()
                require(isValidClosedCandle(trade, mark.openTime, intervalMillis)) {
                    "Invalid historical trade-price candle for $symbol at ${mark.openTime}; replay is blocked."
                }
                trade
            }
            marks to tradeBars
        }

        val reference = perSymbol.values.first().first
        if (reference.candles.isEmpty()) {
            return SynchronizedReplayWindow(
                symbols, reference.fromOpenTime, reference.throughCloseTime, emptyList()
            )
        }
        perSymbol.forEach { (symbol, pair) ->
            require(
                pair.first.candles.map { it.openTime } == reference.candles.map { it.openTime } &&
                    pair.first.throughCloseTime == reference.throughCloseTime
            ) { "Historical mark-price series for $symbol is not aligned with the replay window." }
        }

        val frames = reference.candles.indices.map { index ->
            val markMap = symbols.associateWith { perSymbol.getValue(it).first.candles[index] }
            val tradeMap = symbols.associateWith { perSymbol.getValue(it).second[index] }
            SynchronizedReplayFrame(
                openTime = reference.candles[index].openTime,
                closeTime = reference.candles[index].closeTime,
                tradeCandles = tradeMap,
                markCandles = markMap
            )
        }
        return SynchronizedReplayWindow(
            symbols, reference.fromOpenTime, reference.throughCloseTime, frames
        )
    }

    private fun isValidClosedCandle(
        candle: Candle,
        expectedOpenTime: Long,
        intervalMillis: Long
    ): Boolean = candle.openTime == expectedOpenTime &&
        candle.closeTime == expectedOpenTime + intervalMillis - 1L &&
        candle.open.isFinite() && candle.high.isFinite() &&
        candle.low.isFinite() && candle.close.isFinite() &&
        candle.volume.isFinite() && candle.open > 0.0 &&
        candle.high > 0.0 && candle.low > 0.0 &&
        candle.close > 0.0 && candle.volume >= 0.0 &&
        candle.high >= maxOf(candle.open, candle.close, candle.low) &&
        candle.low <= minOf(candle.open, candle.close, candle.high)

    /**
     * Attaches exact funding events to the first replay frame whose close covers
     * the event timestamp. Events are never shifted to the current price/time.
     * A zero historical mark is retained as "missing"; the ledger must reject
     * it if a position is open at that funding event.
     */
    /**
     * Flattens a frame's per-symbol funding observations into one deterministic
     * exchange-time sequence. Symbol is the stable tie-breaker when exchanges
     * report equal timestamps for different contracts.
     */
    /**
     * OHLC cannot locate a funding event within a candle's price path. For a
     * position carried into the frame, only boundary events are deterministic:
     * open-time funding precedes the bar, close-time funding follows intrabar risk.
     * An interior event requires finer-grained market data and blocks this frame.
     */
    fun validateFundingEventBoundaries(
        frameOpenTime: Long,
        frameCloseTime: Long,
        openPositionSymbols: Set<String>,
        eventsBySymbol: Map<String, List<FundingObservation>>
    ) {
        require(frameOpenTime > 0L && frameCloseTime >= frameOpenTime)
        eventsBySymbol.forEach { (symbol, events) ->
            events.forEach { event ->
                require(event.fundingTime in frameOpenTime..frameCloseTime) {
                    "Funding event for $symbol falls outside its replay frame."
                }
                require(!(symbol in openPositionSymbols &&
                    event.fundingTime > frameOpenTime && event.fundingTime < frameCloseTime)) {
                    "Funding event for open position $symbol falls inside an OHLC candle; finer-grained replay data is required."
                }
            }
        }
    }

    fun orderedFundingEvents(
        eventsBySymbol: Map<String, List<FundingObservation>>
    ): List<Pair<String, FundingObservation>> = eventsBySymbol
        .flatMap { (symbol, events) -> events.map { symbol to it } }
        .sortedWith(compareBy<Pair<String, FundingObservation>> { it.second.fundingTime }
            .thenBy { it.first })

    // Binance USD-M perpetual funding intervals are at most eight hours; a longer
    // observed gap can conceal a missing settlement event and must block replay.
    const val MAX_FUNDING_EVENT_GAP_MILLIS: Long = 8L * 60L * 60L * 1000L

    /**
     * Validate OI observations before feature construction or cache persistence.
     * Exact page-overlap duplicates collapse; conflicting values at one timestamp fail closed.
     */
    fun validateUniqueOpenInterestObservations(
        observations: List<OpenInterestObservation>
    ): List<OpenInterestObservation> {
        val ordered = observations.sortedBy { it.timestamp }
        val validated = ArrayList<OpenInterestObservation>(ordered.size)
        ordered.forEach { row ->
            require(row.timestamp > 0L && row.openInterest.isFinite() &&
                row.openInterestValue.isFinite() && row.openInterest > 0.0 && row.openInterestValue > 0.0
            ) { "Historical open-interest data contains an invalid observation." }
            val previous = validated.lastOrNull()
            if (previous != null && previous.timestamp == row.timestamp) {
                require(previous == row) {
                    "Conflicting open-interest observations share the same timestamp."
                }
            } else {
                validated.add(row)
            }
        }
        return validated
    }

    /** Validate one exchange page without sorting away malformed page order or bounds. */
    fun validateFundingHistoryPage(
        observations: List<FundingObservation>,
        startInclusive: Long,
        endExclusive: Long
    ): List<FundingObservation> {
        require(startInclusive > 0L && endExclusive > startInclusive)
        validateUniqueFundingEvents(observations)
        require(observations.all { it.fundingTime in startInclusive until endExclusive }) {
            "Funding history page contains an event outside the requested cursor window."
        }
        require(observations.zipWithNext().all { (a, b) -> a.fundingTime < b.fundingTime }) {
            "Funding history page is not in strict chronological order."
        }
        return observations
    }

    /** Validate one OI page before its last timestamp is trusted as the next cursor. */
    fun validateOpenInterestHistoryPage(
        observations: List<OpenInterestObservation>,
        startInclusive: Long,
        endExclusive: Long
    ): List<OpenInterestObservation> {
        require(startInclusive > 0L && endExclusive > startInclusive)
        observations.forEach { row ->
            require(row.timestamp > 0L && row.openInterest.isFinite() &&
                row.openInterestValue.isFinite() && row.openInterest > 0.0 && row.openInterestValue > 0.0
            ) { "Historical open-interest data contains an invalid observation." }
        }
        require(observations.all { it.timestamp in startInclusive until endExclusive }) {
            "Open-interest history page contains an observation outside the requested cursor window."
        }
        require(observations.zipWithNext().all { (a, b) -> a.timestamp < b.timestamp }) {
            "Open-interest history page is not in strict chronological order."
        }
        return observations
    }

    /**
     * Normalize model-context funding observations. Exact duplicates from
     * overlapping sources collapse to one event; conflicting same-time rows
     * and invalid feature values fail closed. Replay ledger ingestion remains
     * stricter and uses validateUniqueFundingEvents().
     */
    fun normalizeFundingObservations(
        observations: List<FundingObservation>
    ): List<FundingObservation> {
        val ordered = observations.sortedBy { it.fundingTime }
        val normalized = ArrayList<FundingObservation>(ordered.size)
        ordered.forEach { event ->
            require(event.fundingTime > 0L && event.fundingRate.isFinite() &&
                // Historical funding responses can legitimately omit the
                // settlement mark price (reported as zero). The funding rate
                // remains a valid feature; mark-basis stays unavailable.
                event.markPrice.isFinite() && event.markPrice >= 0.0 &&
                (event.fundingRate * event.markPrice).isFinite()
            ) { "Model funding context contains an invalid observation." }
            val previous = normalized.lastOrNull()
            if (previous != null && previous.fundingTime == event.fundingTime) {
                require(previous == event) {
                    "Conflicting model funding observations share the same timestamp."
                }
            } else {
                normalized.add(event)
            }
        }
        return normalized
    }

    /**
     * Normalize news observations before they enter the local cache or model
     * features. Exact duplicate IDs from overlapping feed pages are harmless;
     * conflicting content for one ID is ambiguous and must fail closed.
     */
    fun normalizeNewsObservations(observations: List<NewsHeadline>): List<NewsHeadline> {
        val byId = LinkedHashMap<String, NewsHeadline>()
        observations.forEach { row ->
            require(row.id.isNotBlank() && row.id.length <= 128)
            require(row.title.isNotBlank() && row.title.length <= 500)
            require(row.url.isNotBlank() && isSafeNewsUrl(row.url))
            require(row.publishedAt > 0L)
            require(row.sentimentScore.isFinite() && row.sentimentScore in -1.0..1.0)
            require(row.description.length <= 2_000)
            val assets = row.assets.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            require(assets.all { it == "BTC" || it == "ETH" } &&
                assets.distinct().size == assets.size
            ) { "News context contains unsupported or ambiguous asset tags." }
            val previous = byId.putIfAbsent(row.id, row)
            require(previous == null || previous == row) {
                "Conflicting news observations share the same identifier."
            }
        }
        return byId.values.sortedBy { it.publishedAt }
    }

    /** Reject duplicate or malformed exchange funding rows before cache persistence. */
    fun validateUniqueFundingEvents(observations: List<FundingObservation>) {
        require(observations.map { it.fundingTime }.distinct().size == observations.size) {
            "Duplicate funding events prevent reliable replay reconciliation."
        }
        observations.forEach { event ->
            require(event.fundingTime > 0L && event.fundingRate.isFinite() &&
                event.markPrice.isFinite() && event.markPrice >= 0.0
            ) { "Historical funding data contains an invalid event." }
        }
    }

    /**
     * A successful HTTP response with an empty/partial array is not proof that
     * no funding occurred. Require a prior observation and bounded event gaps
     * across the replay interval before allowing its market checkpoint to move.
     * Very early synthetic timestamps are exempt from the prior-event requirement.
     */
    fun validateFundingHistoryCoverage(
        checkpointTime: Long,
        throughTime: Long,
        observations: List<FundingObservation>,
        maxGapMillis: Long = MAX_FUNDING_EVENT_GAP_MILLIS
    ) {
        require(checkpointTime > 0L && throughTime >= checkpointTime)
        require(maxGapMillis > 0L)
        val times = observations.map { it.fundingTime }.distinct().sorted()
        require(times.size == observations.size) { "Duplicate funding events prevent coverage validation." }
        require(times.all { it > 0L }) { "Funding history contains an invalid timestamp." }
        val prior = times.lastOrNull { it <= checkpointTime }
        if (checkpointTime > maxGapMillis) {
            require(prior != null && checkpointTime - prior <= maxGapMillis) {
                "Funding history does not cover the replay checkpoint; replay is blocked."
            }
        }
        var previous = prior ?: checkpointTime
        times.filter { it > checkpointTime && it <= throughTime }.forEach { time ->
            require(time - previous <= maxGapMillis) {
                "Funding history contains a settlement gap; replay is blocked."
            }
            previous = time
        }
        require(throughTime - previous <= maxGapMillis) {
            "Funding history does not cover the end of the replay window; replay is blocked."
        }
    }

    fun attachFundingEvents(
        window: SynchronizedReplayWindow,
        checkpointTime: Long,
        fundingBySymbol: Map<String, List<FundingObservation>>
    ): SynchronizedReplayWindow {
        require(checkpointTime > 0L)
        require(fundingBySymbol.keys == window.symbols.toSet()) {
            "Funding history must cover exactly the synchronized replay symbols."
        }
        if (window.frames.isEmpty()) return window
        val eventsBySymbol = window.symbols.associateWith { symbol ->
            val rows = fundingBySymbol.getValue(symbol)
            try {
                validateUniqueFundingEvents(rows)
            } catch (failure: IllegalArgumentException) {
                throw IllegalArgumentException("Invalid funding history for $symbol: ${failure.message}", failure)
            }
            validateFundingHistoryCoverage(checkpointTime, window.throughCloseTime, rows)
            rows.sortedBy { it.fundingTime }.filter { event ->
                // An event exactly at the checkpoint is a coverage anchor only.
                // The checkpoint advances atomically with settlement, so replay starts strictly after it.
                event.fundingTime > checkpointTime &&
                    event.fundingTime <= window.throughCloseTime
            }
        }
        val frames = window.frames.mapIndexed { index, frame ->
            val previousClose = if (index == 0) checkpointTime else window.frames[index - 1].closeTime
            val events = window.symbols.associateWith { symbol ->
                eventsBySymbol.getValue(symbol).filter {
                    it.fundingTime > previousClose && it.fundingTime <= frame.closeTime
                }
            }
            frame.copy(fundingEventsBySymbol = events)
        }
        return window.copy(frames = frames)
    }

    /**
     * Validates the exact pre-checkpoint candle window used for historical AI
     * inference. A merely non-empty response is insufficient: every expected
     * interval must be present exactly once, including the immediately prior
     * fully closed signal candle.
     */
    fun validateContextHistory(
        candles: List<Candle>,
        firstOpenTime: Long,
        lastOpenTime: Long,
        intervalMillis: Long
    ): List<Candle> {
        require(intervalMillis > 0L && firstOpenTime >= 0L &&
            lastOpenTime >= firstOpenTime &&
            firstOpenTime % intervalMillis == 0L &&
            lastOpenTime % intervalMillis == 0L
        ) { "Historical AI context bounds are invalid." }
        val expectedCount = (lastOpenTime - firstOpenTime) / intervalMillis + 1L
        require(expectedCount <= 5_000L) { "Historical AI context window is too large." }
        val ordered = candles.sortedBy { it.openTime }
        require(ordered.size.toLong() == expectedCount) {
            "Historical AI context contains missing or duplicate candles; inference is blocked."
        }
        var expectedOpen = firstOpenTime
        ordered.forEach { candle ->
            require(isValidClosedCandle(candle, expectedOpen, intervalMillis)) {
                "Historical AI context is incomplete or invalid at $expectedOpen."
            }
            expectedOpen = Math.addExact(expectedOpen, intervalMillis)
        }
        return ordered
    }

    /**
     * Validates a complete synchronized batch before any account mutation.
     * Every frame must contain exactly the requested symbols in both price
     * domains, with identical contiguous open/close timestamps.
     */
    fun validateSynchronizedBatch(
        checkpointTime: Long,
        endTime: Long,
        intervalMillis: Long,
        symbols: List<String>,
        frames: List<SynchronizedReplayFrame>,
        maxFrames: Int = 1_000
    ): Long {
        require(checkpointTime > 0L && endTime > checkpointTime && intervalMillis > 0L)
        require(symbols.isNotEmpty() && symbols == symbols.distinct().sorted())
        require(symbols.all { it.matches(Regex("[A-Z0-9]{3,20}")) })
        require(maxFrames in 1..10_000)
        require(frames.isNotEmpty() && frames.size <= maxFrames)
        var expectedOpen = Math.multiplyExact(checkpointTime / intervalMillis + 1L, intervalMillis)
        val tradeBySymbol = symbols.associateWith { ArrayList<Candle>(frames.size) }
        val markBySymbol = symbols.associateWith { ArrayList<Candle>(frames.size) }
        frames.forEachIndexed { index, frame ->
            require(frame.openTime == expectedOpen &&
                frame.closeTime == Math.addExact(expectedOpen, intervalMillis - 1L) &&
                frame.closeTime < endTime
            ) { "Synchronized replay frames are incomplete or out of order." }
            require(frame.tradeCandles.keys == symbols.toSet() &&
                frame.markCandles.keys == symbols.toSet()
            ) { "Every frame must contain trade and mark candles for every symbol." }
            require(frame.fundingEventsBySymbol.isEmpty() ||
                frame.fundingEventsBySymbol.keys == symbols.toSet()
            ) { "Funding events must cover exactly the synchronized replay symbols." }
            val previousClose = if (index == 0) checkpointTime else frames[index - 1].closeTime
            frame.fundingEventsBySymbol.forEach { (symbol, events) ->
                require(events.map { it.fundingTime }.distinct().size == events.size) {
                    "Duplicate funding events for $symbol in one replay frame."
                }
                require(events.zipWithNext().all { (a, b) -> a.fundingTime < b.fundingTime }) {
                    "Funding events must be in strict chronological order."
                }
                events.forEach { event ->
                    require(event.fundingTime > previousClose && event.fundingTime <= frame.closeTime &&
                        event.fundingRate.isFinite() && event.markPrice.isFinite() && event.markPrice >= 0.0
                    ) { "Funding event for $symbol is outside its replay frame or invalid." }
                }
            }
            symbols.forEach { symbol ->
                val trade = frame.tradeCandles.getValue(symbol)
                val mark = frame.markCandles.getValue(symbol)
                require(isValidClosedCandle(trade, expectedOpen, intervalMillis)) {
                    "Invalid trade-price candle for $symbol at $expectedOpen."
                }
                require(isValidClosedCandle(mark, expectedOpen, intervalMillis)) {
                    "Invalid mark-price candle for $symbol at $expectedOpen."
                }
                tradeBySymbol.getValue(symbol).add(trade)
                markBySymbol.getValue(symbol).add(mark)
            }
            expectedOpen = Math.addExact(expectedOpen, intervalMillis)
        }
        var lastClose = 0L
        symbols.forEach { symbol ->
            val tradeClose = validateBatch(
                checkpointTime, endTime, intervalMillis, tradeBySymbol.getValue(symbol), maxFrames
            )
            val markClose = validateBatch(
                checkpointTime, endTime, intervalMillis, markBySymbol.getValue(symbol), maxFrames
            )
            require(tradeClose == markClose)
            lastClose = tradeClose
        }
        return lastClose
    }

    /**
     * OHLC alone cannot reveal whether a bar touched its high or low first.
     * If both liquidation and stop thresholds were crossed in one bar, choose
     * liquidation first so the replay never assumes the more favorable outcome.
     */
    /**
     * Side-aware intrabar risk check. Longs are exposed to the bar low and
     * shorts to the bar high. If both thresholds are crossed, liquidation
     * wins regardless of the unknowable intrabar path.
     */
    fun intrabarExit(
        candle: Candle,
        signedQuantity: Double,
        liquidationPrice: Double?,
        stopPrice: Double?
    ): ReplayIntrabarExit? {
        require(signedQuantity.isFinite() && signedQuantity != 0.0)
        require(candle.low.isFinite() && candle.high.isFinite() &&
            candle.low > 0.0 && candle.high >= candle.low
        ) { "Invalid mark-price range for intrabar risk evaluation." }
        fun crossed(level: Double?): Boolean {
            if (level == null) return false
            require(level.isFinite() && level > 0.0) { "Risk threshold must be a positive finite price." }
            return if (signedQuantity > 0.0) candle.low <= level else candle.high >= level
        }
        return when {
            crossed(liquidationPrice) -> ReplayIntrabarExit(
                ReplayExitReason.LIQUIDATION, liquidationPrice!!
            )
            crossed(stopPrice) -> ReplayIntrabarExit(ReplayExitReason.STOP_LOSS, stopPrice!!)
            else -> null
        }
    }

    /** Stop price is optional; a null percentage means stop-loss is disabled. */
    fun stopLossPrice(position: PaperPosition, stopLossPercent: Double?): Double? {
        if (stopLossPercent == null) return null
        require(stopLossPercent.isFinite() && stopLossPercent in 0.1..99.0)
        require(position.quantity.isFinite() && position.quantity != 0.0)
        require(position.averageEntry.isFinite() && position.averageEntry > 0.0)
        val price = if (position.quantity > 0.0) {
            position.averageEntry * (1.0 - stopLossPercent / 100.0)
        } else {
            position.averageEntry * (1.0 + stopLossPercent / 100.0)
        }
        require(price.isFinite() && price > 0.0)
        return price
    }

    /**
     * Returns the conservative liquidation trigger touched by a closed mark bar.
     * The current v1.0 simulator uses the default 0.5% maintenance rate here;
     * the ledger settlement rechecks the breach before booking the forced close.
     */
    fun liquidationTriggerPrice(
        position: PaperPosition,
        candle: Candle,
        maintenanceMarginRate: Double = 0.005,
        maintenanceMarginTiers: List<MaintenanceMarginTier> = emptyList()
    ): Double? {
        require(position.quantity.isFinite() && position.quantity != 0.0)
        require(position.averageEntry.isFinite() && position.averageEntry > 0.0)
        require(position.leverage.isFinite() && position.leverage in 1.0..200.0)
        require(position.isolatedMargin.isFinite() && position.isolatedMargin >= 0.0)
        require(position.accumulatedFunding.isFinite())
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.0..0.25)
        val margin = position.isolatedMargin.takeIf { it > 0.0 }
            ?: kotlin.math.abs(position.quantity * position.averageEntry) / position.leverage
        // Use the bar's maximum notional to select the most conservative bracket
        // when OHLC does not reveal the exact intrabar path.
        val tier = PaperRiskRules.maintenanceTierForNotional(
            kotlin.math.abs(position.quantity * candle.high), maintenanceMarginTiers, maintenanceMarginRate
        )
        val liquidationPrice = PaperRiskRules.estimateLiquidationPrice(
            position.quantity, position.averageEntry, margin, position.accumulatedFunding,
            tier.maintenanceMarginRate, tier.maintenanceAmount
        ) ?: return null
        return intrabarExit(candle, position.quantity, liquidationPrice, null)
            ?.takeIf { it.reason == ReplayExitReason.LIQUIDATION }
            ?.triggerPrice
    }

    /**
     * Evaluates both stop-loss and liquidation against one historical mark-price bar.
     * Liquidation is intentionally evaluated first by intrabarExit when both levels
     * are crossed; OHLC data cannot establish a safer intrabar ordering.
     */
    fun evaluatePositionRisk(
        position: PaperPosition,
        markCandle: Candle,
        stopLossPercent: Double?,
        maintenanceMarginRate: Double = 0.005,
        maintenanceMarginTiers: List<MaintenanceMarginTier> = emptyList()
    ): ReplayIntrabarExit? {
        require(position.quantity.isFinite() && position.quantity != 0.0)
        require(position.averageEntry.isFinite() && position.averageEntry > 0.0)
        require(position.leverage.isFinite() && position.leverage in 1.0..200.0)
        require(position.isolatedMargin.isFinite() && position.isolatedMargin >= 0.0)
        require(position.accumulatedFunding.isFinite())
        require(markCandle.open.isFinite() && markCandle.high.isFinite() &&
            markCandle.low.isFinite() && markCandle.close.isFinite() &&
            markCandle.open > 0.0 && markCandle.high > 0.0 &&
            markCandle.low > 0.0 && markCandle.close > 0.0 &&
            markCandle.high >= maxOf(markCandle.open, markCandle.close, markCandle.low) &&
            markCandle.low <= minOf(markCandle.open, markCandle.close, markCandle.high)
        ) { "Invalid historical mark-price candle; position risk evaluation is blocked." }
        require(maintenanceMarginRate.isFinite() && maintenanceMarginRate in 0.0..0.25)

        val liquidationPrice = liquidationTriggerPrice(
            position, markCandle, maintenanceMarginRate, maintenanceMarginTiers
        )
        val stopPrice = stopLossPrice(position, stopLossPercent)
        return intrabarExit(markCandle, position.quantity, liquidationPrice, stopPrice)
    }

    /**
     * Legacy direction-agnostic helper retained for existing callers/tests.
     * New replay settlement must use intrabarExit with the position side.
     */
    @Deprecated("Use side-aware intrabarExit with the signed position quantity.")
    fun conservativeExit(
        candle: Candle,
        liquidationPrice: Double?,
        stopPrice: Double?
    ): String? {
        fun crossed(level: Double?): Boolean =
            level != null && level.isFinite() && level > 0.0 &&
                candle.low <= level && candle.high >= level
        return when {
            crossed(liquidationPrice) -> "LIQUIDATION"
            crossed(stopPrice) -> "STOP_LOSS"
            else -> null
        }
    }

    /**
     * The first replay frame begins at the next interval boundary after the
     * checkpoint. Its immediately preceding candle may close after a wall-clock
     * checkpoint, but is still fully closed before replay starts and is therefore
     * valid model context. Return that frame boundary as the exclusive history end.
     */
    fun replayContextEndExclusive(checkpointTime: Long, intervalMillis: Long): Long {
        require(checkpointTime > 0L && intervalMillis > 0L)
        return Math.multiplyExact(
            Math.addExact(checkpointTime / intervalMillis, 1L),
            intervalMillis
        )
    }

    /**
     * The current replay frame opens immediately after the source candle closes.
     * Its own final OHLC values are not available at decision time and must not
     * enter the historical model feature window.
     */
    fun forecastSourceOpenTime(frameOpenTime: Long, intervalMillis: Long): Long {
        require(frameOpenTime > 0L && intervalMillis > 0L)
        val sourceOpen = Math.subtractExact(frameOpenTime, intervalMillis)
        require(sourceOpen > 0L) {
            "A preceding fully closed candle is required for historical AI inference."
        }
        return sourceOpen
    }

    /**
     * Rejects conflicting observations that share a candle open timestamp.
     * Byte-for-byte equivalent data-class duplicates are harmless and collapse
     * to one row; conflicting OHLCV/close-time values fail closed.
     */
    fun validateUniqueCandles(candles: List<Candle>): List<Candle> {
        val byOpenTime = candles.groupBy { it.openTime }
        byOpenTime.forEach { (openTime, rows) ->
            require(rows.all { it == rows.first() }) {
                "Conflicting historical candles share open time $openTime; market data is rejected."
            }
        }
        return byOpenTime.values.map { it.first() }.sortedBy { it.openTime }
    }

    /**
     * Chooses a safe starting watermark when upgrading an account created before
     * replay checkpoints existed. Prefer the latest persisted equity snapshot;
     * account creation time is only a fallback for an account with no snapshots.
     */
    fun legacyCheckpointTime(latestLedgerEventTime: Long?, accountCreatedAt: Long?): Long {
        return latestLedgerEventTime?.takeIf { it > 0L }
            ?: accountCreatedAt?.takeIf { it > 0L }
            ?: throw IllegalStateException("No persisted account timestamp is available for replay initialization.")
    }
}

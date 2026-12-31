package com.moxquant.app

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.work.*
import com.moxquant.app.data.*
import com.moxquant.app.model.MobileForecast
import com.moxquant.app.model.MobileBacktestResult
import com.moxquant.app.model.MobileQuantModel
import com.moxquant.app.worker.MarketSyncWorker
import com.moxquant.app.worker.NewsSyncWorker
import com.moxquant.app.worker.PaperTradingWorker
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import java.text.NumberFormat
import kotlin.math.abs
import java.util.concurrent.TimeUnit
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

private val Bg = Color(0xFF0B0E11)
private val Panel = Color(0xFF151A21)
private val PanelAlt = Color(0xFF1E2329)
private val Stroke = Color(0xFF2B3139)
private val TextMain = Color(0xFFEAECEF)
private val TextMuted = Color(0xFF848E9C)
private val Gold = Color(0xFFF0B90B)
private val Up = Color(0xFF0ECB81)
private val Down = Color(0xFFF6465D)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Prediction-first product: stop any paper-trading or offline-trading work
        // left by an older installation. Keep its local records intact for now.
        WorkManager.getInstance(this).cancelUniqueWork("mox-paper-trading")
        WorkManager.getInstance(this).cancelUniqueWork("mox-offline-replay-continuation")
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val request = PeriodicWorkRequestBuilder<MarketSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "mox-public-market-sync", ExistingPeriodicWorkPolicy.KEEP, request
        )
        val newsRequest = PeriodicWorkRequestBuilder<NewsSyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "mox-public-news-sync", ExistingPeriodicWorkPolicy.KEEP, newsRequest
        )
        setContent { MoxApp() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoxApp() {
    val context = LocalContext.current
    val localStore = remember { LocalMarketStore(context.applicationContext) }
    val repository = remember { MarketRepository(MarketApi(), localStore) }
    val newsApi = remember { NewsApi() }
    val scope = rememberCoroutineScope()
    val uiPreferences = remember { context.getSharedPreferences("mox-ui", android.content.Context.MODE_PRIVATE) }
    var isEnglish by remember { mutableStateOf(uiPreferences.getBoolean("english_ui", false)) }
    var symbol by remember { mutableStateOf("BTCUSDT") }
    var interval by remember { mutableStateOf("1h") }
    var forecastInterval by remember { mutableStateOf(uiPreferences.getString("forecast_interval", "1h") ?: "1h") }
    var historyDays by remember {
        mutableIntStateOf(uiPreferences.getInt("history_days", 180).coerceIn(30, 1095))
    }
    var page by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf(MarketScreenState()) }
    var historySyncMessage by remember { mutableStateOf<String?>(null) }
    var derivativesSyncMessage by remember { mutableStateOf<String?>(null) }
    var isHistorySyncing by remember { mutableStateOf(false) }
    var isDerivativesSyncing by remember { mutableStateOf(false) }
    var newsItems by remember { mutableStateOf(emptyList<NewsHeadline>()) }
    var newsLoading by remember { mutableStateOf(false) }
    var newsMessage by remember { mutableStateOf<String?>(null) }
    var horizon by remember { mutableIntStateOf(4) }
    var isTraining by remember { mutableStateOf(false) }
    var isRecordingForecast by remember { mutableStateOf(false) }
    var trainingMessage by remember { mutableStateOf<String?>(null) }
    var mobileForecast by remember { mutableStateOf<MobileForecast?>(null) }
    var forecastHistory by remember { mutableStateOf(emptyList<ForecastRecord>()) }
    var forecastHistoryTotal by remember { mutableIntStateOf(0) }
    var forecastHistoryCursorTime by remember { mutableLongStateOf(Long.MIN_VALUE) }
    var forecastHistoryCursorId by remember { mutableStateOf("") }
    var hasMoreForecastHistory by remember { mutableStateOf(false) }
    var isLoadingMoreForecastHistory by remember { mutableStateOf(false) }
    var mobileBacktest by remember { mutableStateOf<MobileBacktestResult?>(null) }
    var isBacktesting by remember { mutableStateOf(false) }
    var backtestMessage by remember { mutableStateOf<String?>(null) }
    val paperStore = remember { PaperTradingStore(context.applicationContext) }
    val replayCoordinator = remember { OfflineReplayCoordinator(repository, paperStore, localStore) }
    var paperAccount by remember { mutableStateOf<PaperAccount?>(null) }
    var paperSettings by remember { mutableStateOf(PaperTradingSettings()) }
    var paperSummary by remember { mutableStateOf<PaperSummary?>(null) }
    var paperMarkTickers by remember { mutableStateOf(emptyMap<String, MarketTicker>()) }
    var paperPositions by remember { mutableStateOf(emptyList<PaperPosition>()) }
    var paperTrades by remember { mutableStateOf(emptyList<PaperTrade>()) }
    var paperDecisions by remember { mutableStateOf(emptyList<PaperDecision>()) }
    var paperCashAdjustments by remember { mutableStateOf(emptyList<PaperCashAdjustment>()) }
    var paperMessage by remember { mutableStateOf<String?>(null) }
    var paperBusy by remember { mutableStateOf(false) }
    val replayCatchUpMutex = remember { Mutex() }
    var paperWorkInfo by remember { mutableStateOf<WorkInfo?>(null) }
    var paperAutomationStatus by remember { mutableStateOf<PaperAutomationStatus?>(null) }
    var lastPersistedStreamMarkAt by remember { mutableLongStateOf(0L) }
    var networkConnected by remember { mutableStateOf(false) }
    var paperOpenPositionMarksFresh by remember { mutableStateOf(true) }
    var paperModelApproved by remember { mutableStateOf(false) }
    var paperReplayReady by remember { mutableStateOf(false) }
    var paperInitialCapital by remember { mutableStateOf("10000") }
    var paperCashAdjustmentAmount by remember { mutableStateOf("100") }
    var paperCashAdjustmentReason by remember { mutableStateOf("Manual virtual capital adjustment") }
    var paperLoadedInitialCapital by remember { mutableStateOf<Double?>(null) }
    val modelFile = remember(symbol, forecastInterval, horizon) {
        File(context.filesDir, "models/" + symbol + "_" + forecastInterval + "_" + horizon + ".json")
    }

    suspend fun refreshMarket() {
        state = state.copy(isLoading = state.candles.isEmpty(), isRefreshing = true, error = null)
        if (state.candles.isEmpty()) {
            runCatching { repository.loadCached(symbol, interval) }.onSuccess {
                state = state.copy(
                    ticker = it.first,
                    candles = it.second,
                    lastUpdated = it.first?.updatedAt,
                    isOffline = true
                )
            }
        }
        try {
            val result = repository.refresh(symbol, interval)
            state = MarketScreenState(
                symbol = symbol, interval = interval, ticker = result.first,
                candles = result.second,
                lastUpdated = result.first.updatedAt,
                isOffline = false
            )
        } catch (e: Exception) {
            state = state.copy(isLoading = false, isRefreshing = false, isOffline = true,
                error = e.message ?: "Network unavailable")
        }
    }

    LaunchedEffect(symbol, interval) {
        state = MarketScreenState(symbol = symbol, interval = interval, isLoading = true)
        refreshMarket()
    }
    LaunchedEffect(symbol, forecastInterval, horizon) {
        mobileBacktest = null
        backtestMessage = null
    }
    suspend fun refreshPaperState() {
        val marketSnapshot = withContext(Dispatchers.IO) {
            val marketNow = System.currentTimeMillis()
            val currentTickers = listOf("BTCUSDT", "ETHUSDT").mapNotNull { marketSymbol ->
                localStore.loadTicker(marketSymbol)?.takeIf { ticker ->
                    ticker.markPrice.isFinite() && ticker.markPrice > 0.0 &&
                        marketNow - ticker.updatedAt in 0L..PAPER_MARK_PRICE_MAX_AGE_MILLIS
                }?.let { marketSymbol to it }
            }.toMap()
            val positionMarksFresh = paperStore.positions().all { position ->
                localStore.loadTicker(position.symbol)?.let { ticker ->
                    val age = marketNow - ticker.updatedAt
                    ticker.markPrice.isFinite() && ticker.markPrice > 0.0 &&
                        age in 0L..PAPER_MARK_PRICE_MAX_AGE_MILLIS
                } == true
            }
            // Dashboard refresh is intentionally read-only: funding, liquidation and
            // equity snapshots are advanced only by an explicit market settlement cycle.
            // Merely opening or refreshing this screen must never mutate the paper ledger.
            currentTickers to positionMarksFresh
        }
        val prices = marketSnapshot.first.mapValues { it.value.markPrice }
        paperMarkTickers = marketSnapshot.first
        paperOpenPositionMarksFresh = marketSnapshot.second
        val snapshot = withContext(Dispatchers.IO) {
            val account = paperStore.account()
            if (account != null) paperStore.initializeReplayCheckpointIfMissing()
            Triple(account, paperStore.positions(), paperStore.trades(100))
        }
        paperAccount = snapshot.first
        paperReplayReady = withContext(Dispatchers.IO) {
            paperStore.replayCheckpoint()?.status == "READY"
        }
        paperModelApproved = withContext(Dispatchers.IO) {
            val loadedAccount = snapshot.first
            val autoSymbol = loadedAccount?.takeIf { it.autoEnabled }?.autoSymbol
            if (autoSymbol == null) false else {
                val approvedFile = File(context.filesDir, "models/" + autoSymbol + "_1h_4.json")
                MobileQuantModel.isTradingApproved(
                    approvedFile, if (autoSymbol == "BTCUSDT") "BTC" else "ETH", "1h", 4
                )
            }
        }
        snapshot.first?.let { loadedAccount ->
            if (paperLoadedInitialCapital != loadedAccount.initialCash) {
                paperInitialCapital = String.format(Locale.US, "%.2f", loadedAccount.initialCash)
                paperLoadedInitialCapital = loadedAccount.initialCash
            }
        }
        paperPositions = snapshot.second
        paperTrades = snapshot.third
        paperDecisions = withContext(Dispatchers.IO) { paperStore.decisions(100) }
        paperCashAdjustments = withContext(Dispatchers.IO) { paperStore.cashAdjustments().take(10) }
        paperSummary = withContext(Dispatchers.IO) { paperStore.summary(prices) }
        paperSettings = withContext(Dispatchers.IO) { paperStore.settings() }
        paperAutomationStatus = withContext(Dispatchers.IO) { paperStore.automationStatus() }
    }

    // WorkManager persists across process death, but this KEEP reconciliation repairs
    // the rare case where the account says enabled while its unique periodic task is absent.
    LaunchedEffect(paperAccount?.autoEnabled, paperAccount?.autoSymbol, paperWorkInfo?.state) {
        val account = paperAccount
        val workState = paperWorkInfo?.state
        if (account?.autoEnabled == true &&
            (workState == null || workState == WorkInfo.State.CANCELLED || workState == WorkInfo.State.FAILED)
        ) {
            val request = PeriodicWorkRequestBuilder<PaperTradingWorker>(15, TimeUnit.MINUTES)
                .setInputData(Data.Builder().putString("symbol", account.autoSymbol).build())
                .setConstraints(Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "mox-paper-trading", ExistingPeriodicWorkPolicy.KEEP, request
            )
        }
    }
    fun scheduleOfflineReplayContinuation() {
        val request = OneTimeWorkRequestBuilder<PaperTradingWorker>()
            .setInputData(Data.Builder().putBoolean("replay_only", true).build())
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "mox-offline-replay-continuation", ExistingWorkPolicy.KEEP, request
        )
    }

    suspend fun runOfflineReplayCatchUp() {
        replayCatchUpMutex.lock()
        var autoTradingEnabledForRetry: Boolean? = null
        try {
            val hasAccount = withContext(Dispatchers.IO) { paperStore.account() != null }
            if (!hasAccount) return
            val account = withContext(Dispatchers.IO) { paperStore.account() } ?: return
            autoTradingEnabledForRetry = account.autoEnabled
            val replayModelFile = account.autoSymbol?.let { autoSymbol ->
                File(context.filesDir, "models/" + autoSymbol + "_1h_4.json")
            }
            val result = withContext(Dispatchers.IO) {
                replayCoordinator.catchUp(
                    modelFile = replayModelFile, horizon = 4,
                    riskConfig = paperStore.settings().toPaperRiskConfig()
                )
            }
            val replayIncomplete = OfflineReplayPlanner.requiresOfflineReplayContinuation(
                result.skippedReason, result.hasMoreClosedFrames
            )
            if (OfflineReplayPlanner.shouldScheduleReplayOnlyContinuation(
                    account.autoEnabled, replayIncomplete
                )
            ) {
                // Disabled automation has no periodic paper worker; retain a
                // network-constrained retry path for manual-position settlement.
                scheduleOfflineReplayContinuation()
            }
            when {
                result.skippedReason != null -> {
                    paperMessage = (if (isEnglish) "Offline settlement skipped: " else "离线结算暂未执行：") + result.skippedReason
                }
                result.hasMoreClosedFrames -> {
                    paperMessage = if (isEnglish) {
                        "Offline replay is continuing in bounded batches; live settlement remains paused."
                    } else {
                        "离线历史正在分批补算；完成全部历史 K 线前暂停实时结算。"
                    }
                }
                result.framesProcessed > 0 -> {
                    val forced = if (result.forcedExitSymbols.isEmpty()) "" else
                        (if (isEnglish) "; liquidation/stop-loss: " else "；强平/止损：") + result.forcedExitSymbols.joinToString()
                    paperMessage = (if (isEnglish) "Offline replay completed: " else "离线历史结算完成，补算 ") + result.framesProcessed +
                        (if (isEnglish) " candles" else " 根 K 线") + forced
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // If manual positions exist and startup replay failed before returning
            // a result, keep a retry queued for when connectivity is restored.
            if (autoTradingEnabledForRetry == false &&
                OfflineReplayPlanner.shouldScheduleReplayOnlyContinuation(
                    autoTradingEnabled = false, replayIncomplete = true
                )
            ) {
                scheduleOfflineReplayContinuation()
            }
            throw failure
        } finally {
            replayCatchUpMutex.unlock()
        }
    }

    LaunchedEffect(page, state.lastUpdated) {
        if (page == 1) newsItems = runCatching { localStore.loadNews() }.getOrDefault(emptyList())
        if (page == 4) {
            runCatching {
                runOfflineReplayCatchUp()
                refreshPaperState()
            }.onFailure {
                paperMessage = (if (isEnglish) "Offline settlement incomplete: " else "离线结算未完成：") + (it.message ?: if (isEnglish) "Unknown error" else "未知错误")
            }
        }
        if (page == 3) {
            runCatching { localStore.evaluateAllPendingForecasts() }
            val firstPage = runCatching { localStore.loadForecastsPage(100) }.getOrDefault(emptyList())
            forecastHistory = firstPage
            forecastHistoryTotal = runCatching { localStore.forecastCount() }.getOrDefault(firstPage.size)
            forecastHistoryCursorTime = firstPage.lastOrNull()?.sourceOpenTime ?: Long.MIN_VALUE
            forecastHistoryCursorId = firstPage.lastOrNull()?.id ?: ""
            hasMoreForecastHistory = firstPage.size == 100
        }
    }
    LaunchedEffect(symbol, forecastInterval, horizon, page) {
        trainingMessage = null
        if (page == 2 || page == 4) {
            mobileForecast = null
            val asset = if (symbol.startsWith("BTC")) "BTC" else "ETH"
            val otherSymbol = if (symbol.startsWith("BTC")) "ETHUSDT" else "BTCUSDT"
            val refreshDelay = when (forecastInterval) {
                "5m" -> 60_000L
                "15m" -> 120_000L
                "1h" -> 300_000L
                "4h" -> 900_000L
                "1d" -> 1_800_000L
                else -> 60_000L
            }
            do {
                var refreshWarning: String? = null
                if (page == 2) {
                    val primaryRefresh = runCatching { repository.refresh(symbol, forecastInterval) }
                    val pairedRefresh = runCatching { repository.refresh(otherSymbol, forecastInterval) }
                    if (primaryRefresh.isFailure || pairedRefresh.isFailure) {
                        refreshWarning = if (isEnglish) {
                            "Live candle refresh incomplete; forecast uses only locally cached completed candles."
                        } else {
                            "实时K线刷新不完整；预测仅使用本地已缓存且已收盘的K线。"
                        }
                    }
                }
                val modelNow = System.currentTimeMillis()
                val closedHistory = localStore.loadAllCandles(symbol, forecastInterval)
                    .filter { it.closeTime < modelNow }
                val pairedClosedHistory = localStore.loadAllCandles(otherSymbol, forecastInterval)
                    .filter { it.closeTime < modelNow }
                runCatching { localStore.evaluatePendingForecasts(symbol, forecastInterval) }
                val intervalMillis = when (forecastInterval) {
                    "5m" -> 300_000L
                    "15m" -> 900_000L
                    "1h" -> 3_600_000L
                    "4h" -> 14_400_000L
                    "1d" -> 86_400_000L
                    else -> 0L
                }
                val latestClosed = closedHistory.maxByOrNull { it.openTime }
                val latestAge = latestClosed?.let { modelNow - it.closeTime }
                val candleFresh = intervalMillis > 0L && latestAge != null &&
                    latestAge in 0L..(intervalMillis * 2L)
                val prediction = if (!candleFresh) null else withContext(Dispatchers.Default) {
                    runCatching {
                        // Optional context feeds are isolated consistently with one-tap training.
                        // A malformed cached feed must not make an otherwise valid model vanish.
                        val safeFunding = runCatching {
                            OfflineReplayPlanner.normalizeFundingObservations(localStore.loadFunding(symbol))
                        }.getOrElse { emptyList() }
                        val safeOpenInterest = runCatching {
                            OfflineReplayPlanner.validateUniqueOpenInterestObservations(
                                localStore.loadOpenInterest(symbol, "1h")
                            )
                        }.getOrElse { emptyList() }
                        val safeNews = runCatching {
                            OfflineReplayPlanner.normalizeNewsObservations(localStore.loadNews())
                        }.getOrElse { emptyList() }
                        MobileQuantModel.predict(
                            closedHistory, horizon, modelFile, asset,
                            safeFunding, safeOpenInterest, safeNews, pairedClosedHistory
                        )
                    }.getOrNull()
                }
                mobileForecast = prediction
                if (!candleFresh) {
                    trainingMessage = if (isEnglish) {
                        "Forecast paused: the latest completed candle is older than two intervals. Refresh market history before relying on a new signal."
                    } else {
                        "预测已暂停：最新已收盘K线超过两个周期未更新，请刷新行情后再参考新信号。"
                    }
                }
                if (prediction != null) {
                    isRecordingForecast = true
                    try {
                        val recordId = symbol + "_" + forecastInterval + "_" + horizon + "_" + prediction.sourceOpenTime
                        val inserted = withContext(Dispatchers.IO) {
                            localStore.saveForecast(ForecastRecord(
                                recordId, symbol, forecastInterval, horizon, prediction.sourceOpenTime, prediction.sourcePrice,
                                prediction.probabilityUp, prediction.expectedReturn, prediction.expectedPrice,
                                prediction.lowerPrice, prediction.upperPrice, prediction.signal,
                                null, null, null, prediction.marketRegime, prediction.riskLevel,
                                        prediction.supportPrice, prediction.resistancePrice
                            ))
                        }
                        if (inserted) {
                            trainingMessage = if (isEnglish) {
                                "Forecast automatically recorded. Its outcome will be evaluated when the exact future candle is available."
                            } else {
                                "预测已自动记录；对应未来K线到齐后会自动评估实际准确率。"
                            }
                        } else if (refreshWarning != null) {
                            trainingMessage = refreshWarning
                        }
                    } catch (e: Exception) {
                        trainingMessage = (if (isEnglish) "Forecast is visible but could not be saved to accuracy history: " else "预测已生成，但未能写入准确率历史：") +
                            (e.message ?: if (isEnglish) "database error" else "数据库错误")
                    } finally {
                        isRecordingForecast = false
                    }
                } else if (refreshWarning != null) {
                    trainingMessage = refreshWarning
                }
                if (page == 4) break
                kotlinx.coroutines.delay(refreshDelay)
            } while (true)
        }
    }

    val streamClient = remember { MarketStreamClient() }
    DisposableEffect(context) {
        val connectivity = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        fun updateNetworkState() {
            val network = connectivity.activeNetwork
            val capabilities = network?.let { connectivity.getNetworkCapabilities(it) }
            networkConnected = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = updateNetworkState()
            override fun onLost(network: Network) = updateNetworkState()
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
                updateNetworkState()
        }
        updateNetworkState()
        connectivity.registerDefaultNetworkCallback(callback)
        onDispose { runCatching { connectivity.unregisterNetworkCallback(callback) } }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWorkLiveData("mox-paper-trading")
        val observer = androidx.lifecycle.Observer<List<WorkInfo>> { infos ->
            paperWorkInfo = infos.firstOrNull {
                it.state != WorkInfo.State.CANCELLED && it.state != WorkInfo.State.FAILED
            } ?: infos.firstOrNull()
        }
        workInfos.observe(lifecycleOwner, observer)
        onDispose { workInfos.removeObserver(observer) }
    }
    LaunchedEffect(paperWorkInfo?.state, paperWorkInfo?.runAttemptCount) {
        if (paperAccount?.autoEnabled == true && paperWorkInfo?.state != WorkInfo.State.RUNNING) {
            runCatching { refreshPaperState() }
        }
    }
    DisposableEffect(symbol, interval, page, lifecycleOwner) {
        fun startStream() {
            if (page == 0) {
                streamClient.connect(symbol, interval) { update ->
                    val completedCandle = update.candle?.takeIf {
                        update.candleClosed && MarketRepository.isValidCandle(it, interval)
                    }
                    if (completedCandle != null) {
                        scope.launch { runCatching { localStore.saveCandles(symbol, interval, listOf(completedCandle)) } }
                    }
                    val current = state.ticker
                    val markReceivedAt = System.currentTimeMillis()
                    val applyMarkUpdate = isNewerMarkPriceUpdate(
                        current?.updatedAt ?: 0L, update.markPrice, update.markUpdatedAt ?: 0L
                    )
                    val updatedTicker = current?.copy(
                        lastPrice = update.lastPrice ?: current.lastPrice,
                        priceChangePercent = update.priceChangePercent ?: current.priceChangePercent,
                        highPrice = update.highPrice ?: current.highPrice,
                        lowPrice = update.lowPrice ?: current.lowPrice,
                        quoteVolume = update.quoteVolume ?: current.quoteVolume,
                        markPrice = if (applyMarkUpdate) update.markPrice!! else current.markPrice,
                        indexPrice = if (applyMarkUpdate) update.indexPrice ?: current.indexPrice else current.indexPrice,
                        fundingRate = if (applyMarkUpdate) update.fundingRate ?: current.fundingRate else current.fundingRate,
                        spreadBps = spreadAfterMarkPriceStreamUpdate(
                            current.spreadBps,
                            if (applyMarkUpdate) update.markPrice else null,
                            if (applyMarkUpdate) update.markUpdatedAt ?: 0L else 0L
                        ),
                        // Mark Price freshness is monotonic and follows exchange event time only.
                        updatedAt = if (applyMarkUpdate) update.markUpdatedAt!! else current.updatedAt
                    )
                    state = state.copy(
                        ticker = updatedTicker,
                        candles = update.candle?.let { incoming ->
                            val old = state.candles
                            if (old.lastOrNull()?.openTime == incoming.openTime) old.dropLast(1) + incoming
                            else (old + incoming).takeLast(300)
                        } ?: state.candles,
                        lastUpdated = markReceivedAt,
                        isOffline = false
                    )
                    // Persist the independently timestamped mark price so the background
                    // worker and account-risk dashboard can use the same fresh local quote.
                    if (update.markPrice != null && update.markUpdatedAt != null &&
                        updatedTicker != null &&
                        markReceivedAt - lastPersistedStreamMarkAt >= 5_000L
                    ) {
                        lastPersistedStreamMarkAt = markReceivedAt
                        scope.launch { runCatching { localStore.saveTicker(updatedTicker) } }
                    }
                }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> startStream()
                Lifecycle.Event.ON_STOP -> streamClient.close()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) startStream()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            streamClient.close()
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Gold, onPrimary = Bg, secondary = Up, background = Bg,
        surface = Panel, onSurface = TextMain, error = Down
    )) {
        Scaffold(
            containerColor = Bg,
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("◈", color = Gold, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("MOX QUANT", color = TextMain, fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                                Text(if (isEnglish) "Perpetual market analytics" else "永续合约行情分析", color = TextMuted,
                                    fontSize = 8.sp, letterSpacing = 1.sp)
                            }
                        }
                    },
                    actions = {
                        Surface(color = PanelAlt, shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.padding(end = 14.dp)) {
                            Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(6.dp).background(if (state.isOffline) Down else Up, CircleShape))
                                Spacer(Modifier.width(6.dp))
                                Text(if (isEnglish) { if (state.isOffline) "OFFLINE CACHE" else "LIVE MARKET" } else { if (state.isOffline) "离线缓存" else "实时行情" },
                                    color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg)
                )
            },
            bottomBar = {
                NavigationBar(containerColor = Panel, contentColor = TextMain) {
                    NavigationBarItem(selected = page == 0, onClick = { page = 0 },
                        icon = { Icon(Icons.Default.ShowChart, null) }, label = { Text(if (isEnglish) "Market" else "行情") })
                    NavigationBarItem(selected = page == 2, onClick = { page = 2 },
                        icon = { Icon(Icons.Default.Insights, null) }, label = { Text(if (isEnglish) "Forecast" else "预测") })
                    NavigationBarItem(selected = page == 3, onClick = { page = 3 },
                        icon = { Icon(Icons.Default.History, null) }, label = { Text(if (isEnglish) "History" else "记录") })
                    NavigationBarItem(selected = page == 5, onClick = { page = 5 },
                        icon = { Icon(Icons.Default.Settings, null) }, label = { Text(if (isEnglish) "Settings" else "设置") })
                }
            }
        ) { padding ->
            when (page) {
                0 -> MarketPage(state, symbol, interval, { symbol = it }, {
                    interval = it
                    historyDays = if (it == "1d") 730 else 180
                },
                    { scope.launch { refreshMarket() } }, Modifier.padding(padding), isEnglish = isEnglish)
                1 -> NewsPage(
                    items = newsItems, isLoading = newsLoading, message = newsMessage, isEnglish = isEnglish,
                    onRefresh = {
                        scope.launch {
                            newsLoading = true
                            newsMessage = null
                            runCatching {
                                val fetched = withContext(Dispatchers.IO) { newsApi.fetchLatest() }
                                localStore.saveNews(fetched)
                                localStore.loadNews()
                            }.onSuccess {
                                newsItems = it
                                newsMessage = if (isEnglish) "Updated " + it.size + " stored headlines" else "已更新并保存 " + it.size + " 条新闻"
                            }.onFailure { newsMessage = (if (isEnglish) "News refresh failed: " else "新闻更新失败：") + (it.message ?: if (isEnglish) "network error" else "网络错误") }
                            newsLoading = false
                        }
                    }, modifier = Modifier.padding(padding)
                )
                2 -> ForecastPage(
                    symbol = symbol, interval = forecastInterval, horizon = horizon, forecast = mobileForecast, isEnglish = isEnglish,
                    isTraining = isTraining, isRecordingForecast = isRecordingForecast, trainingMessage = trainingMessage,
                    modelSaved = modelFile.isFile,
                    onInterval = { next ->
                        forecastInterval = next
                        uiPreferences.edit().putString("forecast_interval", next).apply()
                    },
                    onHorizon = { horizon = it },
                    onRecord = {
                        val prediction = mobileForecast
                        if (!isRecordingForecast && prediction != null) scope.launch {
                            isRecordingForecast = true
                            try {
                                val recordId = symbol + "_" + forecastInterval + "_" + horizon + "_" + prediction.sourceOpenTime
                                val inserted = withContext(Dispatchers.IO) {
                                    localStore.saveForecast(ForecastRecord(
                                        recordId, symbol, forecastInterval, horizon, prediction.sourceOpenTime, prediction.sourcePrice,
                                        prediction.probabilityUp, prediction.expectedReturn, prediction.expectedPrice,
                                        prediction.lowerPrice, prediction.upperPrice, prediction.signal,
                                        null, null, null, prediction.marketRegime, prediction.riskLevel,
                                        prediction.supportPrice, prediction.resistancePrice
                                    ))
                                }
                                trainingMessage = if (inserted) {
                                    (if (isEnglish) "Forecast saved to local history for candle " else "预测已保存到本地历史，K线时间：") + prediction.sourceOpenTime
                                } else {
                                    if (isEnglish) "This candle's forecast is already recorded; its existing evaluation was preserved." else "这根 K 线的预测已记录过，原有评估结果已保留，没有重复覆盖。"
                                }
                            } catch (e: Exception) {
                                trainingMessage = (if (isEnglish) "Could not save forecast: " else "预测保存失败：") +
                                    (e.message ?: if (isEnglish) "database error" else "数据库错误")
                            } finally {
                                isRecordingForecast = false
                            }
                        }
                    },
                    onTrain = {
                        if (!isTraining) scope.launch {
                            val trainSymbol = symbol
                            val trainInterval = forecastInterval
                            val trainHorizon = horizon
                            val trainModelFile = modelFile
                            isTraining = true
                            trainingMessage = if (isEnglish) "Preparing local candle history..." else "正在准备本地K线历史数据..."
                            try {
                                val minimumCandles = maxOf(1_300 + trainHorizon, 1_101 * trainHorizon + 150)
                                val intervalMillis = when (trainInterval) {
                                    "5m" -> 300_000L
                                    "15m" -> 900_000L
                                    "1h" -> 3_600_000L
                                    "4h" -> 14_400_000L
                                    "1d" -> 86_400_000L
                                    else -> throw IllegalArgumentException("当前周期暂不支持本地训练")
                                }
                                val requiredHistoryDays = (
                                    (minimumCandles.toLong() * intervalMillis + 86_400_000L - 1L) /
                                        86_400_000L
                                    ).toInt() + 2
                                require(requiredHistoryDays <= 1_095) {
                                    "当前预测跨度至少需要约 $requiredHistoryDays 天连续历史，超过交易所最多 1095 天的K线范围。请改用更短周期或更短预测跨度。"
                                }
                                val otherSymbol = if (trainSymbol.startsWith("BTC")) "ETHUSDT" else "BTCUSDT"
                                var history = localStore.loadAllCandles(trainSymbol, trainInterval)
                                    .filter { it.closeTime < System.currentTimeMillis() }
                                    .sortedBy { it.openTime }
                                var otherHistory = localStore.loadAllCandles(otherSymbol, trainInterval)
                                    .filter { it.closeTime < System.currentTimeMillis() }
                                    .sortedBy { it.openTime }
                                val historyNeedsRefresh = trainingHistoryNeedsRefresh(
                                    history, minimumCandles, intervalMillis, System.currentTimeMillis()
                                )
                                val pairedHistoryNeedsRefresh = trainingHistoryNeedsRefresh(
                                    otherHistory, minimumCandles, intervalMillis, System.currentTimeMillis()
                                )
                                if (historyNeedsRefresh || pairedHistoryNeedsRefresh) {
                                    trainingMessage = if (isEnglish) {
                                        "Preparing both BTC and ETH histories (about $requiredHistoryDays days)..."
                                    } else {
                                        "正在自动补齐 BTC 和 ETH 的历史K线，预计下载约 $requiredHistoryDays 天..."
                                    }
                                    repository.syncHistory(trainSymbol, trainInterval, requiredHistoryDays)
                                    repository.syncHistory(otherSymbol, trainInterval, requiredHistoryDays)
                                    val refreshedAt = System.currentTimeMillis()
                                    history = localStore.loadAllCandles(trainSymbol, trainInterval)
                                        .filter { it.closeTime < refreshedAt }
                                        .sortedBy { it.openTime }
                                    otherHistory = localStore.loadAllCandles(otherSymbol, trainInterval)
                                        .filter { it.closeTime < refreshedAt }
                                        .sortedBy { it.openTime }
                                }
                                require(history.size >= minimumCandles &&
                                    hasContiguousTrainingHistory(history, intervalMillis)) {
                                    "$trainSymbol 历史K线不足或存在时间断档：${history.size}/$minimumCandles 根。已尝试重新同步；请检查网络后重试。"
                                }
                                require(otherHistory.size >= minimumCandles &&
                                    hasContiguousTrainingHistory(otherHistory, intervalMillis)) {
                                    "$otherSymbol 配对历史K线不足或存在时间断档：${otherHistory.size}/$minimumCandles 根。已尝试重新同步；请检查网络后重试。"
                                }
                                trainingMessage = if (isEnglish) {
                                    "Syncing funding and recent open interest (optional training features)..."
                                } else {
                                    "正在同步资金费率和最近持仓量（增强特征，不阻断训练）..."
                                }
                                val derivativesResult = repository.syncDerivatives(trainSymbol, 365)
                                val asset = if (trainSymbol.startsWith("BTC")) "BTC" else "ETH"
                                val rawFunding = localStore.loadFunding(trainSymbol)
                                val fundingValid = MobileQuantModel.hasValidFundingObservations(rawFunding)
                                val funding = if (fundingValid) rawFunding else emptyList()
                                val rawOpenInterest = localStore.loadOpenInterest(trainSymbol, "1h")
                                val openInterest = runCatching {
                                    OfflineReplayPlanner.validateUniqueOpenInterestObservations(rawOpenInterest)
                                }.getOrElse { emptyList() }
                                val rawNews = localStore.loadNews()
                                val archivedNews = runCatching {
                                    OfflineReplayPlanner.normalizeNewsObservations(rawNews)
                                }.getOrElse { emptyList() }
                                val cachedFundingWarning = if (!fundingValid && rawFunding.isNotEmpty()) {
                                    if (isEnglish) "Cached funding data was inconsistent and has been ignored for this training run."
                                    else "本地资金费率数据存在冲突，本次训练已暂时忽略这项可选数据。"
                                } else null
                                val cachedOiWarning = if (openInterest.isEmpty() && rawOpenInterest.isNotEmpty()) {
                                    if (isEnglish) "Cached open-interest data was invalid and has been ignored."
                                    else "本地持仓量数据格式或时间有冲突，本次训练已暂时忽略这项可选数据。"
                                } else null
                                val cachedNewsWarning = if (archivedNews.isEmpty() && rawNews.isNotEmpty()) {
                                    if (isEnglish) "Cached news data was invalid and has been ignored."
                                    else "本地新闻数据无法通过校验，本次训练已暂时忽略新闻特征。"
                                } else null
                                val oiWarning = derivativesResult.openInterestError?.let {
                                    if (isEnglish) "OI sync warning: $it. Directional signals stay gated until fresh OI is available."
                                    else "持仓量同步提示：$it。训练继续，但在获得最新持仓量前，方向性信号保持关闭。"
                                }
                                val fundingWarning = derivativesResult.fundingError?.let {
                                    if (isEnglish) "Funding sync warning: $it."
                                    else "资金费率同步提示：$it。"
                                }
                                val preparationWarning = listOfNotNull(
                                    fundingWarning, oiWarning, cachedFundingWarning, cachedOiWarning, cachedNewsWarning
                                ).joinToString(" ")
                                                if (symbol == trainSymbol && forecastInterval == trainInterval && horizon == trainHorizon) {
                                    trainingMessage = (if (isEnglish) {
                                        "Data ready: " + history.size + " primary candles, " + otherHistory.size +
                                            " paired candles, " + funding.size + " funding events and " +
                                            openInterest.size + " open-interest records. Training on this phone..."
                                    } else {
                                        "数据准备完成：" + history.size + " 根主行情K线、" + otherHistory.size +
                                            " 根配对K线、" + funding.size + " 条资金费率、" + openInterest.size +
                                            " 条持仓量。正在本机训练..."
                                    }) + (if (preparationWarning.isBlank()) "" else " " + preparationWarning)
                                }
                                val result = withContext(Dispatchers.Default) {
                                    MobileQuantModel.train(history, trainHorizon, trainModelFile, asset, funding, openInterest, archivedNews, otherHistory)
                                }
                                val prediction = withContext(Dispatchers.Default) {
                                    MobileQuantModel.predict(history, trainHorizon, trainModelFile, asset, funding, openInterest, archivedNews, otherHistory)
                                }
                                if (symbol == trainSymbol && forecastInterval == trainInterval && horizon == trainHorizon) {
                                    mobileForecast = prediction
                                    val approved = result.edgeApproved && result.returnForecastApproved
                                    trainingMessage = if (isEnglish) {
                                        (if (prediction == null) {
                                            "Model training completed and saved, but a new forecast is waiting for a later completed candle and data checks. "
                                        } else {
                                            "Training completed and saved on this phone. "
                                        }) + "Out-of-sample accuracy: " +
                                            String.format(Locale.US, "%.1f%%", result.holdoutAccuracy * 100) +
                                            " (simple baseline " + String.format(Locale.US, "%.1f%%", result.majorityBaseline * 100) + "). " +
                                            (if (approved) "The model passed its signal checks; this is not a profit guarantee." else "The model did not pass its signal checks, so it will remain NO EDGE rather than force a directional call.") +
                                            (if (preparationWarning.isBlank()) "" else " " + preparationWarning)
                                    } else {
                                        (if (prediction == null) {
                                            "模型训练完成并已保存，但需要等待后续新收盘K线通过时间隔离和数据检查后，才能生成新预测。"
                                        } else {
                                            "训练完成并已保存在本机。"
                                        }) + "样本外准确率 " +
                                            String.format(Locale.US, "%.1f%%", result.holdoutAccuracy * 100) +
                                            "，简单基线 " + String.format(Locale.US, "%.1f%%", result.majorityBaseline * 100) + "。 " +
                                            (if (approved) "模型通过了内部信号检验，但不代表保证盈利。" else "模型尚未通过信号检验，因此会保持 NO EDGE/观望，不会强行给出方向。") +
                                            (if (preparationWarning.isBlank()) "" else " " + preparationWarning)
                                    }
                                }
                            } catch (e: Exception) {
                                if (symbol == trainSymbol && forecastInterval == trainInterval && horizon == trainHorizon) {
                                    trainingMessage = (if (isEnglish) "Training failed: " else "模型训练失败：") + (e.message ?: if (isEnglish) "not enough valid data" else "有效数据不足")
                                }
                            } finally {
                                isTraining = false
                            }
                        }
                    }, modifier = Modifier.padding(padding)
                )
                3 -> HistoryPage(
                    records = forecastHistory, paperTrades = paperTrades, selectedHorizon = horizon,
                    totalRecords = forecastHistoryTotal, hasMoreRecords = hasMoreForecastHistory,
                    isLoadingMore = isLoadingMoreForecastHistory,
                    onLoadMore = {
                        if (hasMoreForecastHistory && !isLoadingMoreForecastHistory) scope.launch {
                            isLoadingMoreForecastHistory = true
                            val nextPage = runCatching {
                                localStore.loadForecastsBefore(forecastHistoryCursorTime, forecastHistoryCursorId, 100)
                            }.getOrDefault(emptyList())
                            forecastHistory = forecastHistory + nextPage
                            nextPage.lastOrNull()?.let { last ->
                                forecastHistoryCursorTime = last.sourceOpenTime
                                forecastHistoryCursorId = last.id
                            }
                            hasMoreForecastHistory = nextPage.size == 100
                            isLoadingMoreForecastHistory = false
                        }
                    },
                    backtest = mobileBacktest, isBacktesting = isBacktesting, isEnglish = isEnglish,
                    backtestMessage = backtestMessage,
                    onRunBacktest = {
                        if (!isBacktesting) scope.launch {
                            val testSymbol = symbol
                            val testInterval = forecastInterval
                            val testHorizon = horizon
                            val testModelFile = modelFile
                            // Snapshot Compose state on the UI coroutine before switching dispatchers.
                            val testPaperSettings = paperSettings
                            isBacktesting = true
                            backtestMessage = if (isEnglish) "Running chronological holdout simulation..." else "正在运行按时间顺序的样本外回测..."
                            try {
                                val backtestNow = System.currentTimeMillis()
                                val history = localStore.loadAllCandles(testSymbol, testInterval)
                                    .filter { it.closeTime < backtestNow }
                                val asset = if (testSymbol.startsWith("BTC")) "BTC" else "ETH"
                                val otherSymbol = if (testSymbol.startsWith("BTC")) "ETHUSDT" else "BTCUSDT"
                                val otherHistory = localStore.loadAllCandles(otherSymbol, testInterval)
                                    .filter { it.closeTime < backtestNow }
                                val markHistory = if (history.isEmpty()) emptyList() else {
                                    localStore.loadMarkPriceCandles(
                                        testSymbol, testInterval,
                                        history.first().openTime, history.last().closeTime
                                    )
                                }
                                val funding = localStore.loadFunding(testSymbol)
                                val openInterest = localStore.loadOpenInterest(testSymbol, "1h")
                                val archivedNews = localStore.loadNews()
                                val result = withContext(Dispatchers.Default) {
                                    MobileQuantModel.backtest(
                                        history, testHorizon, testModelFile, asset,
                                        funding, openInterest, archivedNews, otherHistory,
                                        openFeeBps = testPaperSettings.openFeeRate * 10_000.0,
                                        closeFeeBps = testPaperSettings.closeFeeRate * 10_000.0,
                                        markPriceCandles = markHistory,
                                        feesEnabled = testPaperSettings.feesEnabled,
                                        positionFraction = testPaperSettings.positionFraction,
                                        leverage = testPaperSettings.leverage,
                                        stopLossPercent = testPaperSettings.stopLossPercent,
                                        maintenanceMarginRate = testPaperSettings.toPaperRiskConfig().maintenanceMarginRate,
                                        liquidationFeeRate = testPaperSettings.toPaperRiskConfig().liquidationFeeRate,
                                        maintenanceMarginTiers = testPaperSettings.toPaperRiskConfig().maintenanceMarginTiers
                                    )
                                }
                                if (symbol == testSymbol && forecastInterval == testInterval && horizon == testHorizon) {
                                    mobileBacktest = result
                                    backtestMessage = if (result == null) {
                                        if (isEnglish) "Train a local model and sync complete paired trade/mark-price candles plus funding history for the full holdout window."
                                        else "请先训练本地模型，并同步完整的成交价/标记价格配对K线及覆盖样本外区间的资金费率历史。"
                                    } else {
                                        if (isEnglish) "Holdout simulation completed using " + result.trades + " trades."
                                        else "样本外模拟完成，共模拟 " + result.trades + " 笔交易。"
                                    }
                                }
                            } catch (e: Exception) {
                                if (symbol == testSymbol && interval == testInterval && horizon == testHorizon) {
                                    backtestMessage = (if (isEnglish) "Backtest failed: " else "回测失败：") + (e.message ?: if (isEnglish) "unknown error" else "未知错误")
                                }
                            } finally {
                                isBacktesting = false
                            }
                        }
                    }, modifier = Modifier.padding(padding)
                )
                4 -> PaperTradingPage(
                    account = paperAccount, summary = paperSummary, settings = paperSettings, isEnglish = isEnglish,
                    onSettingsChange = { nextSettings ->
                        if (!paperBusy) scope.launch {
                            paperBusy = true
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    val activeAccount = paperStore.account()
                                    val activeGeneration = paperStore.accountGeneration()
                                        ?: throw IllegalStateException(if (isEnglish) "Virtual account generation is unavailable." else "无法读取虚拟账户版本。")
                                    val activeModel = activeAccount?.autoSymbol?.let {
                                        File(context.filesDir, "models/" + it + "_1h_4.json")
                                    }
                                    val catchUp = replayCoordinator.catchUp(
                                        modelFile = activeModel, horizon = 4,
                                        expectedAccountGeneration = activeGeneration,
                                        riskConfig = paperStore.settings().toPaperRiskConfig()
                                    )
                                    check(catchUp.skippedReason == null && !catchUp.hasMoreClosedFrames) {
                                        catchUp.skippedReason ?: if (isEnglish) "Historical replay is still catching up; risk settings cannot be changed yet." else "历史回放仍在补算，暂不能修改风险参数。"
                                    }
                                    val settledBoundary = paperStore.replayCheckpoint()?.lastProcessedMarketTime
                                        ?: throw IllegalStateException(
                                            if (isEnglish) "Replay checkpoint is unavailable." else "历史回放检查点不可用。"
                                        )
                                    check(paperStore.updateSettingsAtReplayBoundary(
                                        nextSettings, settledBoundary, activeGeneration
                                    )) {
                                        if (isEnglish) "Account or replay state changed; risk settings were not applied." else "账户或历史回放状态已变化，未应用风险参数。"
                                    }
                                }
                                paperSettings = nextSettings
                                paperMessage = if (isEnglish) "Paper-trading settings saved at the latest settled market boundary; new risk parameters apply to subsequent replayed candles." else "模拟交易参数已保存；新风险参数从下一根待回放 K 线开始生效。"
                            }.onFailure { paperMessage = (if (isEnglish) "Settings save failed: " else "参数保存失败：") + (it.message ?: if (isEnglish) "Unknown error" else "未知错误") }
                            paperBusy = false
                        }
                    },
                    positions = paperPositions,
                    trades = paperTrades, decisions = paperDecisions, forecast = mobileForecast,
                    markTickers = paperMarkTickers,
                    markPrice = state.ticker?.let { ticker ->
                        ticker.markPrice.takeIf { price ->
                            price.isFinite() && price > 0.0 &&
                                System.currentTimeMillis() - ticker.updatedAt in 0L..PAPER_MARK_PRICE_MAX_AGE_MILLIS
                        }
                    },
                    initialCapital = paperInitialCapital, onInitialCapital = { paperInitialCapital = it },
                    adjustmentAmount = paperCashAdjustmentAmount,
                    onAdjustmentAmount = { paperCashAdjustmentAmount = it },
                    adjustmentReason = paperCashAdjustmentReason,
                    onAdjustmentReason = { paperCashAdjustmentReason = it },
                    cashAdjustments = paperCashAdjustments,
                    busy = paperBusy, message = paperMessage,
                    autoSupported = interval == "1h" && horizon == 4,
                    workInfo = paperWorkInfo,
                    automationRunStatus = paperAutomationStatus,
                    modelAvailable = paperModelApproved,
                    replayReady = paperReplayReady,
                    networkConnected = networkConnected,
                    openPositionMarksFresh = paperOpenPositionMarksFresh,
                    onAutoToggle = { enabled ->
                        if (!paperBusy) scope.launch {
                            paperBusy = true
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    if (enabled) {
                                        // Before enabling automation, settle any manual-position
                                        // history under the previous (disabled) strategy state.
                                        val catchUp = replayCoordinator.catchUp()
                                        check(catchUp.skippedReason == null && !catchUp.hasMoreClosedFrames) {
                                            catchUp.skippedReason ?: if (isEnglish) "Historical replay is still catching up." else "历史回放仍在补算。"
                                        }
                                        require(MobileQuantModel.isTradingApproved(
                                            modelFile, if (symbol == "BTCUSDT") "BTC" else "ETH", "1h", 4
                                        )) {
                                            if (isEnglish) "The local model must pass both validation and holdout gates before automatic trading can be enabled."
                                            else "本地模型必须同时通过验证集和独立样本外测试，才能开启自动交易。"
                                        }
                                        paperStore.setAutoEnabled(true, symbol)
                                    } else {
                                        // Disabling is always allowed, even if replay is blocked
                                        // or the local model has gone missing.
                                        val currentAccount = paperStore.account()
                                        val activeSymbol = currentAccount?.autoSymbol
                                        val activeModel = activeSymbol?.let {
                                            File(context.filesDir, "models/" + it + "_1h_4.json")
                                        }
                                        runCatching {
                                            replayCoordinator.catchUp(
                                                modelFile = activeModel, horizon = 4
                                            )
                                        }
                                        paperStore.setAutoEnabled(false)
                                    }
                                }
                                if (enabled) {
                                    val request = PeriodicWorkRequestBuilder<PaperTradingWorker>(15, TimeUnit.MINUTES)
                                        .setInputData(Data.Builder().putString("symbol", symbol).build())
                                        .setConstraints(Constraints.Builder()
                                            .setRequiredNetworkType(NetworkType.CONNECTED).build())
                                        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                                        .build()
                                    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                                        "mox-paper-trading", ExistingPeriodicWorkPolicy.UPDATE, request
                                    )
                                } else {
                                    WorkManager.getInstance(context).cancelUniqueWork("mox-paper-trading")
                                }
                                refreshPaperState()
                            }.onFailure { paperMessage = it.message ?: if (isEnglish) "Could not update automatic paper trading." else "自动模拟交易设置失败" }
                            paperBusy = false
                        }
                    },
                    onAdjustCash = { amount, reason ->
                        if (!paperBusy) scope.launch {
                            paperBusy = true
                            runCatching {
                                withContext(Dispatchers.IO) { paperStore.adjustCash(amount, reason) }
                                refreshPaperState()
                                paperMessage = if (isEnglish) {
                                    (if (amount > 0.0) "Added " else "Withdrew ") +
                                        String.format(Locale.US, "%.2f USDT", kotlin.math.abs(amount)) +
                                        " from virtual cash. Performance statistics exclude this external cash flow."
                                } else {
                                    (if (amount > 0.0) "已追加 " else "已扣减 ") +
                                        String.format(Locale.US, "%.2f USDT", kotlin.math.abs(amount)) +
                                        " 虚拟资金；收益率和回撤不会把这笔外部资金计作交易收益。"
                                }
                            }.onFailure {
                                paperMessage = (if (isEnglish) "Cash adjustment failed: " else "资金调整失败：") +
                                    (it.message ?: if (isEnglish) "Unknown error" else "未知错误")
                            }
                            paperBusy = false
                        }
                    },
                    onResetAccount = {
                        if (!paperBusy) scope.launch {
                            paperBusy = true
                            runCatching {
                                val capital = paperInitialCapital.toDouble()
                                withContext(Dispatchers.IO) { paperStore.resetAccount(capital, "USDT") }
                                WorkManager.getInstance(context).cancelUniqueWork("mox-paper-trading")
                                refreshPaperState()
                                paperMessage = if (isEnglish) "Paper account reset. Positions, trades and statistics were cleared; risk settings were kept." else "模拟账户已重置，历史交易和统计已清空，风险参数已保留。" 
                            }.onFailure { paperMessage = (if (isEnglish) "Reset failed: " else "重置失败：") + (it.message ?: if (isEnglish) "Unknown error" else "未知错误") }
                            paperBusy = false
                        }
                    },
                    onCreateAccount = {
                        if (!paperBusy) scope.launch {
                            paperBusy = true
                            runCatching {
                                val capital = paperInitialCapital.toDouble()
                                withContext(Dispatchers.IO) { paperStore.createAccount(capital, "USDT") }
                                refreshPaperState()
                            }.onFailure { paperMessage = it.message ?: if (isEnglish) "Could not create the paper account." else "无法创建模拟账户" }
                            paperBusy = false
                        }
                    },
                    onRunDecision = {
                        val prediction = mobileForecast
                        val executionNow = System.currentTimeMillis()
                        val markUpdatedAt = state.ticker?.updatedAt
                        val displayedPrice = state.ticker?.markPrice?.takeIf {
                            it.isFinite() && it > 0.0 && markUpdatedAt != null &&
                                executionNow - markUpdatedAt in 0L..PAPER_MARK_PRICE_MAX_AGE_MILLIS
                        }
                        if (!paperBusy && prediction != null && displayedPrice != null) scope.launch {
                            paperBusy = true
                            paperMessage = if (isEnglish) "AI is evaluating the signal and sizing the paper trade..." else "AI 正在评估信号并计算模拟仓位..."
                            runCatching {
                                val execution = withContext(Dispatchers.IO) {
                                    val activeAccount = paperStore.account()
                                    val activeModel = activeAccount?.autoSymbol?.let {
                                        File(context.filesDir, "models/" + it + "_1h_4.json")
                                    }
                                    val replay = replayCoordinator.catchUp(
                                        modelFile = activeModel, horizon = 4
                                    )
                                    check(replay.skippedReason == null && !replay.hasMoreClosedFrames) {
                                        replay.skippedReason ?: if (isEnglish) "Historical replay is still catching up; manual trading was stopped." else "历史回放仍在补算，已停止手动交易。"
                                    }
                                    val marketNow = System.currentTimeMillis()
                                    val currentTickers = listOf("BTCUSDT", "ETHUSDT").mapNotNull { marketSymbol ->
                                        localStore.loadTicker(marketSymbol)?.takeIf { ticker ->
                                            ticker.markPrice.isFinite() && ticker.markPrice > 0.0 &&
                                                marketNow - ticker.updatedAt in 0L..PAPER_MARK_PRICE_MAX_AGE_MILLIS
                                        }?.let { marketSymbol to it }
                                    }.toMap()
                                    val currentTicker = currentTickers[symbol]
                                        ?: throw IllegalStateException(if (isEnglish) "A fresh mark price is unavailable for this symbol; manual trading was stopped." else "当前交易币种缺少新鲜 Mark Price，已停止手动交易。")
                                    // Rebuild the manual signal only after catch-up. The forecast shown
                                    // before the user tapped may belong to an older or still-open candle.
                                    val closedHistory = localStore.loadAllCandles(symbol, interval)
                                        .filter { it.closeTime < marketNow }
                                    val pairedSymbol = if (symbol == "BTCUSDT") "ETHUSDT" else "BTCUSDT"
                                    val pairedClosedHistory = localStore.loadAllCandles(pairedSymbol, interval)
                                        .filter { it.closeTime < marketNow }
                                    val freshPrediction = withContext(Dispatchers.Default) {
                                        MobileQuantModel.predict(
                                            closedHistory, horizon, modelFile,
                                            if (symbol == "BTCUSDT") "BTC" else "ETH",
                                            localStore.loadFunding(symbol),
                                            localStore.loadOpenInterest(symbol, "1h"),
                                            localStore.loadNews(), pairedClosedHistory
                                        )
                                    } ?: throw IllegalStateException(
                                        if (isEnglish) "No valid AI forecast could be generated from the latest closed candle. Sync market data and check the local model." else "最新已收盘 K 线无法生成有效 AI 预测，请同步行情并检查本地模型。"
                                    )
                                    val latestClosed = closedHistory.maxByOrNull { it.openTime }
                                        ?: throw IllegalStateException(if (isEnglish) "No closed candle is available for manual trading." else "没有可用于手动交易的已收盘 K 线。")
                                    val signalIntervalMillis = when (interval) {
                                        "5m" -> 300_000L
                                        "15m" -> 900_000L
                                        "1h" -> 3_600_000L
                                        "4h" -> 14_400_000L
                                        "1d" -> 86_400_000L
                                        else -> 0L
                                    }
                                    val signalAge = System.currentTimeMillis() - latestClosed.closeTime
                                    check(signalIntervalMillis > 0L && signalAge in 0L..(signalIntervalMillis * 2L)) {
                                        if (isEnglish) "The latest completed candle is stale; manual AI execution was blocked." else "最新已收盘K线已过期，已阻止使用旧行情执行AI模拟交易。"
                                    }
                                    check(freshPrediction.sourceOpenTime == latestClosed.openTime) {
                                        if (isEnglish) "The AI forecast does not match the latest closed candle; a stale signal was blocked." else "AI 预测时间与最新已收盘 K 线不一致，已阻止使用过期信号。"
                                    }
                                    val currentMarks = currentTickers.mapValues { it.value.markPrice }
                                    val markUpdatedAt = currentTickers.mapValues { it.value.updatedAt }
                                    val spreads = currentTickers.mapNotNull { (marketSymbol, ticker) ->
                                        ticker.spreadBps?.takeIf { it.isFinite() && it >= 0.0 }
                                            ?.coerceAtMost(19_999.0)?.let { marketSymbol to it }
                                    }.toMap()
                                    val fundingRowsBySymbol = currentTickers.keys.associateWith {
                                        localStore.loadFunding(it)
                                    }
                                    // One outer database transaction now covers funding, forced exits,
                                    // AI order execution and replay checkpoint advancement.
                                    val settlementNow = System.currentTimeMillis()
                                    val cycle = paperStore.executeManualCycleAtomically(
                                        symbol = symbol,
                                        signal = freshPrediction.signal,
                                        probabilityUp = freshPrediction.probabilityUp,
                                        tradePrice = currentTicker.lastPrice,
                                        sourceOpenTime = freshPrediction.sourceOpenTime,
                                        markPrices = currentMarks,
                                        markPriceUpdatedAt = markUpdatedAt,
                                        fundingRowsBySymbol = fundingRowsBySymbol,
                                        spreadBpsBySymbol = spreads,
                                        marketTimeMillis = settlementNow,
                                        maximumMarkAgeMillis = PAPER_MARK_PRICE_MAX_AGE_MILLIS,
                                        expectedReturn = MobileQuantModel.rebaseExpectedReturnForEntry(
                                            freshPrediction.sourcePrice,
                                            freshPrediction.expectedReturn,
                                            currentTicker.lastPrice
                                        )
                                    )
                                    cycle.execution.copy(
                                        message = if (cycle.execution.action == "RISK_EXIT") {
                                            if (isEnglish) "This symbol triggered simulated liquidation or stop-loss; no new position will be opened in this cycle." else "该币种仓位已触发模拟强平或止损，本轮不再重新开仓。"
                                        } else cycle.execution.message
                                    )
                                }
                                refreshPaperState()
                                execution
                            }.onSuccess {
                                paperMessage = it.message
                            }.onFailure { paperMessage = (if (isEnglish) "Paper trade not executed: " else "模拟交易未执行：") + (it.message ?: if (isEnglish) "Unknown error" else "未知错误") }
                            paperBusy = false
                        }
                    },
                    onRefresh = {
                        scope.launch {
                            runCatching {
                                val refreshFailures = withContext(Dispatchers.IO) {
                                    val api = MarketApi()
                                    listOf("BTCUSDT", "ETHUSDT").mapNotNull { marketSymbol ->
                                        runCatching { localStore.saveTicker(api.fetchTicker(marketSymbol)) }
                                            .exceptionOrNull()?.let { marketSymbol to it }
                                    }
                                }
                                runOfflineReplayCatchUp()
                                refreshPaperState()
                                if (refreshFailures.isNotEmpty()) {
                                    val failedSymbols = refreshFailures.joinToString { it.first }
                                    paperMessage = (if (isEnglish) "Some live mark prices could not be refreshed: " else "部分实时标记价格刷新失败：") +
                                        failedSymbols + (if (isEnglish) ". Cached marks are accepted only while fresh." else "。仅在缓存仍处于有效时限内时才会继续使用。")
                                }
                            }.onFailure {
                                paperMessage = (if (isEnglish) "Paper refresh incomplete: " else "模拟账户刷新未完成：") + (it.message ?: if (isEnglish) "Unknown error" else "未知错误")
                            }
                        }
                    },
                    modifier = Modifier.padding(padding)
                )
                else -> SettingsPage(
                    modifier = Modifier.padding(padding), isEnglish = isEnglish,
                    onLanguageChange = { english ->
                        isEnglish = english
                        uiPreferences.edit().putBoolean("english_ui", english).apply()
                    }, symbol = symbol, interval = interval,
                    historyDays = historyDays, onHistoryDays = { days ->
                        val allowed = when (interval) {
                            "1d" -> setOf(365, 730, 1095)
                            "4h" -> setOf(180, 365, 730)
                            else -> setOf(30, 90, 180, 365)
                        }
                        if (days in allowed) {
                            historyDays = days
                            uiPreferences.edit().putInt("history_days", days).apply()
                        }
                    },
                    syncMessage = historySyncMessage,
                    derivativesMessage = derivativesSyncMessage,
                    isDerivativesSyncing = isDerivativesSyncing,
                    isHistorySyncing = isHistorySyncing,
                    onSyncDerivatives = {
                        if (!isDerivativesSyncing) scope.launch {
                            isDerivativesSyncing = true
                            derivativesSyncMessage = if (isEnglish) "Downloading up to 365 days of funding and 30 days of open-interest history..." else "正在下载最多 365 天资金费率和 30 天持仓量历史..."
                            try {
                                val result = repository.syncDerivatives(symbol, 365)
                                val fundingStatus = result.fundingCount?.let {
                                    if (isEnglish) "funding: $it saved" else "资金费率：已保存 $it 条"
                                } ?: (if (isEnglish) "funding failed: " else "资金费率失败：") +
                                    (result.fundingError ?: if (isEnglish) "unknown error" else "未知错误")
                                val oiStatus = result.openInterestCount?.let {
                                    if (isEnglish) "open interest: $it saved" else "持仓量：已保存 $it 条"
                                } ?: (if (isEnglish) "open interest failed: " else "持仓量失败：") +
                                    (result.openInterestError ?: if (isEnglish) "unknown error" else "未知错误")
                                derivativesSyncMessage = fundingStatus + " · " + oiStatus +
                                    if (result.hasAnyFailure) {
                                        if (isEnglish) " · partial sync; successful data was retained" else " · 部分同步成功，已成功的数据已保留"
                                    } else {
                                        if (isEnglish) " · sync complete" else " · 同步完成"
                                    }
                            } catch (e: Exception) {
                                derivativesSyncMessage = (if (isEnglish) "Derivatives sync failed: " else "衍生品数据同步失败：") + (e.message ?: if (isEnglish) "network error" else "网络错误")
                            } finally {
                                isDerivativesSyncing = false
                            }
                        }
                    },
                    onSyncHistory = {
                        if (!isHistorySyncing) scope.launch {
                            isHistorySyncing = true
                            historySyncMessage = if (isEnglish) "Downloading " + historyDays + " days of " + symbol + " " + interval + " history..." else "正在下载 " + symbol + " · " + interval + " 最近 " + historyDays + " 天历史行情..."
                            try {
                                val result = repository.syncHistory(symbol, interval, historyDays)
                                historySyncMessage = if (isEnglish) "Stored " + result.size + " historical candles on this device." else "已在本机保存 " + result.size + " 根历史K线。"
                            } catch (e: Exception) {
                                historySyncMessage = (if (isEnglish) "History sync failed: " else "历史行情同步失败：") + (e.message ?: if (isEnglish) "network error" else "网络错误")
                            } finally {
                                isHistorySyncing = false
                            }
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun PaperTradingPage(
    account: PaperAccount?,
    summary: PaperSummary?,
    settings: PaperTradingSettings,
    onSettingsChange: (PaperTradingSettings) -> Unit,
    positions: List<PaperPosition>,
    trades: List<PaperTrade>,
    decisions: List<PaperDecision>,
    forecast: MobileForecast?,
    markPrice: Double?,
    markTickers: Map<String, MarketTicker>,
    initialCapital: String,
    onInitialCapital: (String) -> Unit,
    adjustmentAmount: String,
    onAdjustmentAmount: (String) -> Unit,
    adjustmentReason: String,
    onAdjustmentReason: (String) -> Unit,
    cashAdjustments: List<PaperCashAdjustment>,
    busy: Boolean,
    message: String?,
    autoSupported: Boolean,
    workInfo: WorkInfo?,
    automationRunStatus: PaperAutomationStatus?,
    modelAvailable: Boolean,
    replayReady: Boolean,
    openPositionMarksFresh: Boolean,
    networkConnected: Boolean,
    onAutoToggle: (Boolean) -> Unit,
    onAdjustCash: (Double, String) -> Unit,
    onResetAccount: () -> Unit,
    onCreateAccount: () -> Unit,
    onRunDecision: () -> Unit,
    onRefresh: () -> Unit,
    isEnglish: Boolean = false,
    modifier: Modifier = Modifier
) {
    var draftSettings by remember(settings) { mutableStateOf(settings) }
    var stopLossText by remember(settings) {
        mutableStateOf(settings.stopLossPercent?.let { String.format(Locale.US, "%.2f", it) } ?: "")
    }
    var showResetConfirm by remember { mutableStateOf(false) }
    Column(
        modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (isEnglish) "AI paper-trading account" else "AI 模拟交易账户", color = TextMain, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(if (isEnglish) "Virtual funds · BTC / ETH perpetuals · no real orders" else "虚拟资金 · BTC / ETH 永续 · 不会发送真实订单", color = TextMuted, fontSize = 10.sp)
            }
            TextButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, null); Text(if (isEnglish) "Refresh" else "刷新") }
        }
        if (account == null) {
            Surface(color = Panel, shape = RoundedCornerShape(14.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Stroke)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (isEnglish) "Create virtual account" else "创建初始资金账户", color = TextMain, fontWeight = FontWeight.SemiBold)
                    Text(if (isEnglish) "Funds remain on this device and are used only to simulate trades, fees and PnL." else "这笔资金只存在手机本地，用于模拟买卖、手续费、盈亏和收益率。", color = TextMuted, fontSize = 11.sp)
                    OutlinedTextField(
                        value = initialCapital, onValueChange = onInitialCapital,
                        label = { Text(if (isEnglish) "Initial virtual funds (USDT)" else "初始虚拟资金 (USDT)") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = onCreateAccount, enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Bg)) {
                        Text(if (busy) { if (isEnglish) "Creating..." else "正在创建..." } else { if (isEnglish) "Create account" else "创建模拟账户" })
                    }
                    if (message != null) {
                        Text(message, color = Down, fontSize = 10.sp, lineHeight = 15.sp)
                    }
                }
            }
        } else {
            val value = summary
            Surface(color = Panel, shape = RoundedCornerShape(14.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Stroke)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (isEnglish) "Total account equity" else "虚拟账户总权益", color = TextMuted, fontSize = 11.sp)
                        Spacer(Modifier.weight(1f))
                        Text(account.quoteCurrency, color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Text(value?.let { compact(it.equity) } ?: compact(account.cash),
                        color = TextMain, fontSize = 29.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PaperMetric(if (isEnglish) "ROI" else "收益率", value?.let { String.format(Locale.US, "%+.2f%%", it.roi * 100) } ?: "—")
                        PaperMetric(if (isEnglish) "Cash" else "可用现金", value?.let { compact(it.cash) } ?: compact(account.cash))
                        PaperMetric(if (isEnglish) "Unrealized PnL" else "未实现盈亏", value?.let { String.format(Locale.US, "%+.2f", it.unrealizedPnl) } ?: "—")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PaperMetric(if (isEnglish) "Realized · after fees, excl. funding" else "已实现盈亏（扣手续费，不含资金费）", value?.let { String.format(Locale.US, "%+.2f", it.realizedPnl) } ?: "—")
                        PaperMetric(if (isEnglish) "Fees" else "手续费", value?.let { compact(it.fees) } ?: "—")
                        PaperMetric(if (isEnglish) "Max drawdown" else "最大回撤", value?.let { String.format(Locale.US, "%.2f%%", it.maxDrawdown * 100) } ?: "—")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PaperMetric(if (isEnglish) "Funding PnL" else "资金费率盈亏", value?.let { String.format(Locale.US, "%+.3f", it.fundingPnl) } ?: "—")
                        PaperMetric(if (isEnglish) "Exposure" else "总敞口", value?.let { compact(it.grossExposure) } ?: "—")
                        PaperMetric(if (isEnglish) "Currency" else "币种", account.quoteCurrency)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PaperMetric(if (isEnglish) "Audited closed cycles" else "有效平仓周期", value?.closedCycles?.toString() ?: "—")
                        PaperMetric(if (isEnglish) "Cycle win rate" else "持仓周期胜率", value?.winRate?.let { String.format(Locale.US, "%.1f%%", it * 100.0) } ?: "—")
                        PaperMetric(if (isEnglish) "W / L / BE" else "盈 / 亏 / 平", value?.let { "${it.winningCycles} / ${it.losingCycles} / ${it.breakevenCycles}" } ?: "—")
                    }
                    Text(
                        if (isEnglish) "Win rate is calculated from complete position lifecycles, including allocated opening/closing fees and funding. Break-even cycles are excluded from the win-rate denominator; legacy positions without a complete cost history are excluded." else "胜率按完整持仓周期统计，包含分摊后的开仓/平仓手续费和资金费。持平周期不计入胜率分母；缺少完整成本历史的旧持仓不纳入统计。",
                        color = TextMuted, fontSize = 8.sp, lineHeight = 12.sp
                    )
                    Divider(color = Stroke)
                    Text(if (isEnglish) "Virtual cash adjustment" else "虚拟资金调整", color = TextMain, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    Text(
                        if (isEnglish) "Deposits and withdrawals are audit-logged and excluded from trading return. Adjustments require automation off and no open positions." else "充值和扣款都会记录流水，并从交易收益统计中剔除。调整前必须关闭自动交易并平掉所有持仓。",
                        color = TextMuted, fontSize = 9.sp
                    )
                    OutlinedTextField(
                        value = adjustmentAmount,
                        onValueChange = onAdjustmentAmount,
                        label = { Text(if (isEnglish) "Amount (USDT)" else "调整金额 (USDT)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy
                    )
                    OutlinedTextField(
                        value = adjustmentReason,
                        onValueChange = onAdjustmentReason,
                        label = { Text(if (isEnglish) "Reason (required)" else "调整原因（必填）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy
                    )
                    val adjustmentValue = adjustmentAmount.toDoubleOrNull()
                    val canAdjustCash = !busy && positions.isEmpty() && !account.autoEnabled &&
                        adjustmentValue != null && adjustmentValue.isFinite() &&
                        adjustmentValue > 0.0 && adjustmentReason.isNotBlank()
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onAdjustCash(requireNotNull(adjustmentValue), adjustmentReason) },
                            enabled = canAdjustCash,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Bg)
                        ) { Text(if (isEnglish) "Add funds" else "追加资金") }
                        OutlinedButton(
                            onClick = { onAdjustCash(-requireNotNull(adjustmentValue), adjustmentReason) },
                            enabled = canAdjustCash,
                            modifier = Modifier.weight(1f)
                        ) { Text(if (isEnglish) "Withdraw" else "扣减资金") }
                    }
                    if (account.autoEnabled || positions.isNotEmpty()) {
                        Text(
                            if (isEnglish) "Close all positions and disable automation before adjusting cash." else "请先平掉全部持仓并关闭自动交易，才能调整资金。",
                            color = Down, fontSize = 9.sp
                        )
                    }
                    Text(
                        if (isEnglish) "Recent cash adjustment history" else "最近资金调整记录",
                        color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold
                    )
                    if (cashAdjustments.isEmpty()) {
                        Text(if (isEnglish) "No cash adjustments recorded." else "暂无资金调整记录。", color = TextMuted, fontSize = 9.sp)
                    } else {
                        cashAdjustments.take(5).forEach { adjustment ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(adjustment.reason, color = TextMain, fontSize = 10.sp)
                                    Text(
                                        java.text.DateFormat.getDateTimeInstance().format(java.util.Date(adjustment.createdAt)),
                                        color = TextMuted, fontSize = 8.sp
                                    )
                                }
                                Text(
                                    (if (adjustment.amount > 0.0) "+" else "") +
                                        String.format(Locale.US, "%.2f", adjustment.amount),
                                    color = if (adjustment.amount > 0.0) Up else Down,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    Text(
                        if (isEnglish) "ROI and drawdown exclude these external cash flows." else "收益率和最大回撤已剔除这些外部资金流。",
                        color = TextMuted, fontSize = 8.sp
                    )
                    Divider(color = Stroke)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (isEnglish) "Automatic paper trading" else "自动模拟交易", color = TextMain, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            Text(
                                if (account.autoEnabled) { if (isEnglish) "Enabled · " + (account.autoSymbol ?: "BTCUSDT") + " · scheduled every 15 min" else "已启用 · " + (account.autoSymbol ?: "BTCUSDT") + " · 每 15 分钟尝试执行" }
                                else if (autoSupported) { if (isEnglish) "Uses the 1h / 4-bar model for automatic paper trades" else "开启后按 1h / 4-bar 模型自动模拟买卖" }
                                else { if (isEnglish) "Automatic mode requires the 1h interval and 4-bar forecast" else "自动模式需要选择 1h 周期并使用 4-bar 预测" },
                                color = TextMuted, fontSize = 9.sp
                            )
                            val automationStatus = when {
                                !account.autoEnabled -> if (isEnglish) "Automation is off." else "自动交易已关闭。"
                                !modelAvailable -> if (isEnglish) "AI model is missing or has not passed validation and holdout approval; automatic decisions are paused." else "本地 AI 模型缺失或未通过验证集与样本外审批，自动决策已暂停。"
                                !replayReady -> if (isEnglish) "Historical replay is BLOCKED; automatic trading is paused until the data or ledger issue is resolved." else "历史回放处于阻塞状态，自动交易已暂停；需先处理行情或账本错误。"
                                !networkConnected -> if (isEnglish) "No validated internet connection; background sync is waiting for network recovery." else "当前没有可用网络，后台同步正在等待网络恢复。"
                                !openPositionMarksFresh -> if (isEnglish) "Open-position mark prices are stale or missing; risk settlement is paused until fresh data returns." else "持仓标记价格已过期或缺失，等待新行情后才会继续风险结算。"
                                workInfo == null -> if (isEnglish) "Worker is not currently queued." else "自动任务当前未排入队列。"
                                workInfo.state == WorkInfo.State.RUNNING -> if (isEnglish) "Worker is running now." else "后台任务正在执行。"
                                workInfo.state == WorkInfo.State.BLOCKED -> if (isEnglish) "Worker is blocked by another task." else "后台任务被其他任务阻塞。"
                                workInfo.state == WorkInfo.State.FAILED -> if (isEnglish) "Worker failed; automatic trading needs attention." else "后台任务已失败，需要检查自动交易状态。"
                                workInfo.state == WorkInfo.State.CANCELLED -> if (isEnglish) "Worker was cancelled; check the automation switch." else "后台任务已取消，请检查自动交易开关。"
                                workInfo.state == WorkInfo.State.ENQUEUED && workInfo.runAttemptCount > 0 ->
                                    if (isEnglish) "Retry queued · attempts: " + workInfo.runAttemptCount else "执行遇到问题，等待重试 · 已尝试 " + workInfo.runAttemptCount + " 次"
                                workInfo.state == WorkInfo.State.ENQUEUED -> if (isEnglish) "Scheduled; waiting for the system's next run window." else "已排队，等待系统安排下一次执行窗口。"
                                else -> if (isEnglish) "Latest worker run completed." else "最近一次后台任务已完成。"
                            }
                            val automationNeedsAttention = account.autoEnabled && (
                                !modelAvailable || !replayReady || !openPositionMarksFresh ||
                                    workInfo?.state == WorkInfo.State.FAILED
                            )
                            Text(automationStatus, color = if (automationNeedsAttention) Down else TextMuted, fontSize = 9.sp)
                            if (account.autoEnabled) {
                                automationRunStatus?.let { runStatus ->
                                    val persistedStatusLabel = when (runStatus.status) {
                                        "RUNNING" -> if (isEnglish) "Running" else "正在执行"
                                        "SUCCEEDED" -> if (isEnglish) "Succeeded" else "执行成功"
                                        "RETRYING" -> if (isEnglish) "Retrying" else "等待重试"
                                        "INTERRUPTED" -> if (isEnglish) "Interrupted" else "执行中断"
                                        "STOPPED" -> if (isEnglish) "Stopped" else "已停止"
                                        else -> runStatus.status
                                    }
                                    Text(
                                        (if (isEnglish) "Persisted worker status: " else "后台持久化状态：") + persistedStatusLabel,
                                        color = if (runStatus.consecutiveFailures > 0) Down else TextMuted,
                                        fontSize = 9.sp
                                    )
                                    runStatus.lastAttemptAt?.let { attemptAt ->
                                        Text(
                                            (if (isEnglish) "Last attempt: " else "最近尝试：") +
                                                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(attemptAt)),
                                            color = TextMuted, fontSize = 9.sp
                                        )
                                    }
                                    if (runStatus.consecutiveFailures > 0 && !runStatus.lastError.isNullOrBlank()) {
                                        Text(
                                            (if (isEnglish) "Last worker error · " else "后台任务最近错误 · ") +
                                                runStatus.lastError +
                                                (if (isEnglish) " · consecutive failures: " else " · 连续失败：") +
                                                runStatus.consecutiveFailures,
                                            color = Down, fontSize = 9.sp
                                        )
                                    }
                                    runStatus.lastSuccessAt?.let { successAt ->
                                        Text(
                                            (if (isEnglish) "Last successful run: " else "最近成功执行：") +
                                                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(successAt)),
                                            color = TextMuted, fontSize = 9.sp
                                        )
                                    }
                                }
                            }
                        }
                        Switch(
                            checked = account.autoEnabled,
                            onCheckedChange = onAutoToggle,
                            enabled = !busy && (account.autoEnabled || autoSupported)
                        )
                    }
                    OutlinedTextField(
                        value = initialCapital,
                        onValueChange = onInitialCapital,
                        label = { Text(if (isEnglish) "Reset initial virtual funds (USDT)" else "重置后的初始虚拟资金 (USDT)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy
                    )
                    TextButton(
                        onClick = { showResetConfirm = true },
                        enabled = !busy,
                        modifier = Modifier.align(Alignment.End)
                    ) { Text(if (isEnglish) "Reset account" else "重置模拟账户", color = Down) }
                }
            }
            if (showResetConfirm) {
                AlertDialog(
                    onDismissRequest = { showResetConfirm = false },
                    title = { Text(if (isEnglish) "Reset paper-trading account?" else "确认重置模拟账户？") },
                    text = { Text(if (isEnglish) "This resets virtual funds to the amount above and clears positions, trades, decisions, funding records and equity history. Risk settings are kept and automatic trading is disabled. This cannot be undone." else "将把虚拟资金重设为上方输入的金额，并清空全部持仓、交易、决策、资金费率记录和收益曲线。风险参数会保留，自动交易会关闭。此操作无法撤销。") },
                    confirmButton = {
                        TextButton(onClick = {
                            showResetConfirm = false
                            onResetAccount()
                        }) { Text(if (isEnglish) "Confirm reset" else "确认重置", color = Down) }
                    },
                    dismissButton = {
                        TextButton(onClick = { showResetConfirm = false }) { Text(if (isEnglish) "Cancel" else "取消") }
                    }
                )
            }

            Surface(color = Panel, shape = RoundedCornerShape(14.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Stroke)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(if (isEnglish) "Paper-trading risk settings" else "模拟交易风险参数", color = TextMain, fontWeight = FontWeight.SemiBold)
                    Text((if (isEnglish) "Initial margin budget: " else "初始保证金预算：") + String.format(Locale.US, "%.0f", draftSettings.positionFraction * 100) + (if (isEnglish) "% of equity" else "% 权益"),
                        color = TextMuted, fontSize = 10.sp)
                    Slider(
                        value = draftSettings.positionFraction.toFloat(),
                        onValueChange = { draftSettings = draftSettings.copy(positionFraction = it.toDouble()) },
                        valueRange = 0.01f..1.0f, steps = 98
                    )
                    Text(if (isEnglish) "Notional exposure = margin budget × leverage. For example, 20% margin at 200x can reach 40x account equity." else "名义仓位 = 保证金预算 × 杠杆；例如 20% 保证金预算配 200x，理论名义敞口可达权益的 40 倍。",
                        color = TextMuted, fontSize = 9.sp)
                    Text((if (isEnglish) "Leverage: " else "杠杆：") + String.format(Locale.US, "%.0f", draftSettings.leverage) + (if (isEnglish) "x (max 200x)" else "x（上限 200x）"),
                        color = TextMuted, fontSize = 10.sp)
                    Slider(
                        value = draftSettings.leverage.toFloat(),
                        onValueChange = { draftSettings = draftSettings.copy(leverage = it.toDouble()) },
                        valueRange = 1f..200f, steps = 198
                    )
                    Text((if (isEnglish) "Maximum portfolio exposure: " else "组合最大总敞口：") +
                        String.format(Locale.US, "%.0fx equity", draftSettings.maxExposureMultiple),
                        color = TextMuted, fontSize = 10.sp)
                    Slider(
                        value = draftSettings.maxExposureMultiple.toFloat(),
                        onValueChange = { draftSettings = draftSettings.copy(maxExposureMultiple = it.toDouble()) },
                        valueRange = 1f..200f, steps = 198
                    )
                    Text((if (isEnglish) "Drawdown guard: " else "回撤保护阈值：") +
                        String.format(Locale.US, "%.0f%%", draftSettings.drawdownGuardPercent),
                        color = TextMuted, fontSize = 10.sp)
                    Slider(
                        value = draftSettings.drawdownGuardPercent.toFloat(),
                        onValueChange = { draftSettings = draftSettings.copy(drawdownGuardPercent = it.toDouble()) },
                        valueRange = 1f..90f, steps = 88
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (isEnglish) "Enable fees" else "启用手续费", color = TextMain, fontSize = 11.sp)
                            Text(if (isEnglish) "Separate entry and exit fees" else "开仓和平仓分别计费", color = TextMuted, fontSize = 9.sp)
                        }
                        Switch(
                            checked = draftSettings.feesEnabled,
                            onCheckedChange = { draftSettings = draftSettings.copy(feesEnabled = it) }
                        )
                    }
                    Text((if (isEnglish) "Entry fee: " else "开仓费率：") + String.format(Locale.US, "%.3f", draftSettings.openFeeRate * 100) + "%",
                        color = TextMuted, fontSize = 10.sp)
                    Slider(
                        value = draftSettings.openFeeRate.toFloat(),
                        onValueChange = { draftSettings = draftSettings.copy(openFeeRate = it.toDouble()) },
                        valueRange = 0f..0.10f, steps = 99
                    )
                    Text((if (isEnglish) "Exit fee: " else "平仓费率：") + String.format(Locale.US, "%.3f", draftSettings.closeFeeRate * 100) + "%",
                        color = TextMuted, fontSize = 10.sp)
                    Slider(
                        value = draftSettings.closeFeeRate.toFloat(),
                        onValueChange = { draftSettings = draftSettings.copy(closeFeeRate = it.toDouble()) },
                        valueRange = 0f..0.10f, steps = 99
                    )
                    OutlinedTextField(
                        value = stopLossText,
                        onValueChange = { next ->
                            stopLossText = next
                            draftSettings = draftSettings.copy(
                                stopLossPercent = if (next.isBlank()) null else next.toDoubleOrNull()
                            )
                        },
                        label = { Text(if (isEnglish) "Stop-loss distance (%) · blank disables" else "止损幅度 (%)，留空关闭") },
                        singleLine = true,
                        isError = stopLossText.isNotBlank() &&
                            (stopLossText.toDoubleOrNull()?.let { it !in 0.1..99.0 } != false),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(if (isEnglish) "Stops are calculated from average entry: long positions trigger on a fall, shorts on a rise. Blank disables stop-loss; no default percentage is assumed." else "止损按开仓均价计算；多仓下跌触发、空仓上涨触发。留空表示不启用止损，不会自动套用默认百分比。",
                        color = TextMuted, fontSize = 9.sp)
                    Text(if (isEnglish) "The portfolio exposure cap is checked against total marked exposure whenever an order would increase risk; it does not automatically deleverage positions after market moves. 200x is the software maximum, not guaranteed exchange availability." else "新增或增加仓位时，会按标记价格检查组合全部持仓的总敞口；市场波动导致敞口自然上升时，不会自动替你减仓。200x 只是软件上限，不代表交易所实际可用。", color = Gold, fontSize = 9.sp)
                    Text(if (isEnglish) "The drawdown guard is configurable below. At the selected loss from the equity high-water mark, new directional exposure is blocked and the current auto-traded position is exited where possible." else "回撤保护阈值可在下方设置。组合净值从历史高点回撤达到该比例时，停止新增方向仓位，并尽可能退出当前自动交易标的仓位。", color = Gold, fontSize = 9.sp)
                    Text(if (isEnglish) "Liquidation and stop-loss checks run on market refresh and background jobs (about every 15 minutes), not continuously. Fast moves may skip simulated trigger prices. Use for simulation and stress testing only." else "强平和止损检查发生在行情刷新和自动任务执行时（自动任务约每 15 分钟），不是实时监控；快速波动可能跳过模拟触发价。请仅用于模拟与压力测试。",
                        color = Down, fontSize = 9.sp)
                    Button(
                        onClick = { onSettingsChange(draftSettings) },
                        enabled = !busy && draftSettings != settings &&
                            (stopLossText.isBlank() ||
                                stopLossText.toDoubleOrNull()?.let { it in 0.1..99.0 } == true),
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Bg)
                    ) { Text(if (isEnglish) "Save risk settings" else "保存模拟参数") }
                }
            }

            Surface(color = Panel, shape = RoundedCornerShape(14.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Stroke)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (isEnglish) "Latest AI signal" else "AI 最新判断", color = TextMain, fontWeight = FontWeight.SemiBold)
                    if (forecast == null) {
                        Text(if (isEnglish) "No valid forecast for this interval. Sync BTC / ETH history and train a model that passes validation." else "当前周期尚无可用模型预测。请先同步 BTC / ETH 历史数据并训练通过验证的模型。", color = TextMuted, fontSize = 11.sp)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(forecast.signal, color = when (forecast.signal) {
                                "BULLISH_BIAS" -> Up
                                "BEARISH_BIAS" -> Down
                                else -> Gold
                            }, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Text((if (isEnglish) "Probability up " else "上涨概率 ") + String.format(Locale.US, "%.1f%%", forecast.probabilityUp * 100),
                                color = TextMain, fontSize = 11.sp)
                        }
                        Text((if (isEnglish) "Reference mark price " else "当前参考价格 ") + (markPrice?.let { formatPrice(it) } ?: "—"),
                            color = TextMuted, fontSize = 10.sp)
                        if (markPrice == null) {
                            Text(
                                if (isEnglish) "A fresh mark price is unavailable. Refresh market data before executing a paper trade."
                                else "当前没有新鲜的 Mark Price，请先刷新行情，再执行模拟交易。",
                                color = Down, fontSize = 9.sp
                            )
                        }
                        Button(onClick = onRunDecision, enabled = !busy && markPrice != null,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Bg)) {
                            if (busy) CircularProgressIndicator(Modifier.size(15.dp), color = Bg, strokeWidth = 2.dp)
                            else Icon(Icons.Default.PlayArrow, null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (isEnglish) { if (busy) "Executing paper trade..." else "Run AI decision and simulate trade" } else { if (busy) "正在模拟执行..." else "运行一次 AI 判断并模拟买卖" })
                        }
                    }
                    if (message != null) Text(message, color = TextMuted, fontSize = 10.sp)
                    Text(if (isEnglish) "NO EDGE and low-confidence directional signals preserve the current position. Only an explicit exit signal or risk-control event closes it. Margin budget, leverage and fees use the saved settings above." else "NO EDGE 或低置信度方向信号均保持现有仓位；只有明确的退出信号或风控强制退出才会平仓。保证金预算、杠杆和开平仓手续费使用上方保存的参数。", color = TextMuted, fontSize = 9.sp)
                }
            }

            Text(if (isEnglish) "Open positions" else "当前持仓", color = TextMain, fontWeight = FontWeight.SemiBold)
            if (positions.isEmpty()) Text(if (isEnglish) "No open positions." else "目前空仓。", color = TextMuted, fontSize = 11.sp)
            positions.forEach { position ->
                Surface(color = Panel, shape = RoundedCornerShape(10.dp)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(position.symbol, color = TextMain, fontWeight = FontWeight.SemiBold)
                            Text((if (isEnglish) "Entry " else "均价 ") + formatPrice(position.averageEntry) + " · " + position.leverage + "x",
                                color = TextMuted, fontSize = 10.sp)
                            val positionTicker = markTickers[position.symbol]?.takeIf { ticker ->
                                val age = System.currentTimeMillis() - ticker.updatedAt
                                ticker.markPrice.isFinite() && ticker.markPrice > 0.0 &&
                                    age in 0L..PAPER_MARK_PRICE_MAX_AGE_MILLIS
                            }
                            val positionMark = positionTicker?.markPrice
                            val positionUnrealized = positionMark?.let { mark ->
                                (position.quantity * (mark - position.averageEntry)).takeIf { it.isFinite() }
                            }
                            Text(
                                if (positionMark == null || positionUnrealized == null) {
                                    if (isEnglish) "Mark / unrealized PnL unavailable · waiting for fresh mark price" else "标记价格 / 未实现盈亏暂不可用 · 等待新鲜 Mark Price"
                                } else {
                                    (if (isEnglish) "Mark " else "标记价 ") + formatPrice(positionMark) +
                                        (if (isEnglish) " · uPnL " else " · 未实现盈亏 ") +
                                        String.format(Locale.US, "%+.2f", positionUnrealized)
                                },
                                color = if (positionUnrealized == null) Gold else if (positionUnrealized >= 0.0) Up else Down,
                                fontSize = 9.sp
                            )
                            val liquidationEstimate = runCatching {
                                PaperRiskRules.estimateLiquidationPrice(
                                    quantity = position.quantity,
                                    entryPrice = position.averageEntry,
                                    isolatedMargin = position.isolatedMargin,
                                    accumulatedFunding = position.accumulatedFunding
                                )
                            }.getOrNull()
                            Text((if (isEnglish) "Isolated margin " else "逐仓保证金 ") + compact(position.isolatedMargin) +
                                (if (isEnglish) " · Funding " else " · 累计资金费 ") + String.format(Locale.US, "%+.3f", position.accumulatedFunding),
                                color = TextMuted, fontSize = 9.sp)
                            if (liquidationEstimate != null) {
                                Text((if (isEnglish) "Est. liquidation " else "模型估算强平价 ") + formatPrice(liquidationEstimate),
                                    color = Down, fontSize = 9.sp)
                            }
                            val stopLossEstimate = runCatching {
                                OfflineReplayPlanner.stopLossPrice(position, settings.stopLossPercent)
                            }.getOrNull()
                            if (stopLossEstimate != null) {
                                Text((if (isEnglish) "Stop-loss " else "配置止损价 ") + formatPrice(stopLossEstimate),
                                    color = Gold, fontSize = 9.sp)
                            }
                        }
                        Text(
                            (if (position.quantity > 0) { if (isEnglish) "LONG " else "多 " } else { if (isEnglish) "SHORT " else "空 " }) + String.format(Locale.US, "%.5f", abs(position.quantity)),
                            color = if (position.quantity > 0) Up else Down, fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Text(if (isEnglish) "Recent paper trades" else "最近模拟成交", color = TextMain, fontWeight = FontWeight.SemiBold)
            if (trades.isEmpty()) Text(if (isEnglish) "No trades yet." else "暂无成交记录。", color = TextMuted, fontSize = 11.sp)
            trades.take(20).forEach { trade ->
                Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(8.dp)).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(trade.symbol + " · " + trade.side, color = if (trade.side == "BUY") Up else Down,
                            fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text(formatPrice(trade.price) + " × " + String.format(Locale.US, "%.5f", trade.quantity),
                            color = TextMuted, fontSize = 9.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text((if (isEnglish) "Trade PnL · after fee" else "成交净盈亏（已扣手续费）") + " " + String.format(Locale.US, "%+.2f", trade.realizedPnl - trade.fee), color = TextMain, fontSize = 10.sp)
                        Text((if (isEnglish) "Fee " else "手续费 ") + String.format(Locale.US, "%.3f", trade.fee), color = TextMuted, fontSize = 9.sp)
                    }
                }
            }
            Text((if (isEnglish) "AI decisions (" else "AI 决策记录 (") + decisions.size + ")", color = TextMain, fontWeight = FontWeight.SemiBold)
            decisions.take(10).forEach { decision ->
                Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(8.dp)).padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(decision.symbol + " · " + decision.signal, color = TextMain, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.weight(1f))
                        Text(decision.action, color = TextMuted, fontSize = 10.sp)
                    }
                    Text("P(up) " + String.format(Locale.US, "%.1f%%", decision.probabilityUp * 100),
                        color = TextMuted, fontSize = 9.sp)
                    Text(decision.rationale, color = TextMuted, fontSize = 9.sp, maxLines = 2)
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun RowScope.PaperMetric(label: String, value: String) {
    Column(Modifier.weight(1f).background(PanelAlt, RoundedCornerShape(8.dp)).padding(8.dp)) {
        Text(label, color = TextMuted, fontSize = 8.sp)
        Text(value, color = TextMain, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MarketPage(
    state: MarketScreenState, symbol: String, interval: String,
    onSymbol: (String) -> Unit, onInterval: (String) -> Unit, onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    isEnglish: Boolean = false
) {
    val technical = remember(state.candles) { MobileQuantModel.technicalSnapshot(state.candles) }
    Column(modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("BTCUSDT", "ETHUSDT").forEach { pair ->
                val selected = symbol == pair
                Surface(onClick = { onSymbol(pair) }, color = if (selected) Color(0xFF332B12) else Panel,
                    shape = RoundedCornerShape(8.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) Gold else Stroke)) {
                    Text(pair, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        color = if (selected) Gold else TextMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.weight(1f))
            Button(onClick = onRefresh, enabled = !state.isRefreshing,
                colors = ButtonDefaults.buttonColors(containerColor = PanelAlt, contentColor = TextMain),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)) {
                if (state.isRefreshing) CircularProgressIndicator(Modifier.size(14.dp), color = Gold, strokeWidth = 2.dp)
                else Icon(Icons.Default.Refresh, null, Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text(if (isEnglish) "Refresh" else "刷新", fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(16.dp))
        val ticker = state.ticker
        Text(symbol, color = TextMuted, fontSize = 11.sp)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(ticker?.let { "$" + formatPrice(it.lastPrice) } ?: "—",
                color = TextMain, fontSize = 29.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            if (ticker != null) Text(String.format(Locale.US, "%+.2f%%", ticker.priceChangePercent),
                color = if (ticker.priceChangePercent >= 0) Up else Down,
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 5.dp))
        }
        Text((if (isEnglish) "24h rolling · Quote volume " else "24小时滚动 · 成交额 ") + (ticker?.let { "$" + compact(it.quoteVolume) } ?: "—"),
            color = TextMuted, fontSize = 10.sp)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricCard(if (isEnglish) "24H HIGH" else "24H 最高", ticker?.let { "$" + formatPrice(it.highPrice) } ?: "—", Modifier.weight(1f))
            MetricCard(if (isEnglish) "24H LOW" else "24H 最低", ticker?.let { "$" + formatPrice(it.lowPrice) } ?: "—", Modifier.weight(1f))
            MetricCard(if (isEnglish) "FUNDING RATE" else "资金费率", ticker?.let { String.format(Locale.US, "%.4f%%", it.fundingRate * 100) } ?: "—", Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricCard(if (isEnglish) "MARK PRICE" else "标记价格", ticker?.let { "$" + formatPrice(it.markPrice) } ?: "—", Modifier.weight(1f))
            MetricCard(if (isEnglish) "OPEN INTEREST" else "持仓量", ticker?.let { compact(it.openInterest) } ?: "—", Modifier.weight(1f))
            MetricCard(if (isEnglish) "BID-ASK SPREAD" else "买卖价差", ticker?.spreadBps?.let { String.format(Locale.US, "%.2f bps", it) } ?: "—", Modifier.weight(1f))
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (isEnglish) "Candlestick chart" else "K线图", color = TextMain, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = .8.sp)
            Spacer(Modifier.weight(1f))
            Text("BINANCE USDⓈ-M", color = TextMuted, fontSize = 9.sp)
        }
        Spacer(Modifier.height(9.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("5m", "15m", "1h", "4h", "1d").forEach { tf ->
                val selected = interval == tf
                Surface(onClick = { onInterval(tf) }, color = if (selected) Gold else Panel,
                    shape = RoundedCornerShape(6.dp)) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(tf, color = if (selected) Bg else TextMain, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(readableInterval(tf, isEnglish), color = if (selected) Bg else TextMuted, fontSize = 8.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (state.candles.isNotEmpty()) {
            CandleChart(state.candles.takeLast(110), Modifier.fillMaxWidth().height(270.dp), isEnglish)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (isEnglish) state.candles.size.toString() + " recent candles · latest bar may be open" else "最近 " + state.candles.size + " 根K线 · 当前柱可能尚未收盘", color = TextMuted, fontSize = 9.sp)
                Text(state.lastUpdated?.let {
                    (if (isEnglish) "Updated " else "更新时间 ") + java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(java.util.Date(it))
                } ?: if (isEnglish) "Cached" else "缓存数据", color = TextMuted, fontSize = 9.sp)
            }
            if (technical != null) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    MetricCard(if (isEnglish) "RSI 14" else "相对强弱 RSI", String.format(Locale.US, "%.1f", technical.rsi14), Modifier.weight(1f))
                    MetricCard(if (isEnglish) "MACD HIST" else "MACD 柱", String.format(Locale.US, "%.4f", technical.macdHistogram), Modifier.weight(1f))
                    MetricCard(if (isEnglish) "ATR %" else "真实波幅 ATR", String.format(Locale.US, "%.2f%%", technical.atrPercent), Modifier.weight(1f))
                    MetricCard(if (isEnglish) "BB POSITION" else "布林带位置", String.format(Locale.US, "%.2f", technical.bollingerPosition), Modifier.weight(1f))
                }
            }
        } else if (state.isLoading) {
            Box(Modifier.fillMaxWidth().height(250.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Gold)
            }
        } else {
            Box(Modifier.fillMaxWidth().height(200.dp).background(Panel, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center) {
                Text(if (isEnglish) "No cached candles yet. Connect and refresh." else "暂无缓存K线，请连接网络并刷新。", color = TextMuted, fontSize = 12.sp)
            }
        }
        if (state.error != null) {
            Spacer(Modifier.height(8.dp))
            Text((if (isEnglish) "Connection issue: " else "连接异常：") + state.error + (if (isEnglish) ". Showing cached data where available." else "。可用时显示本地缓存数据。"),
                color = Down, fontSize = 10.sp)
        }
        Spacer(Modifier.height(12.dp))
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(10.dp)) {
            Column(Modifier.padding(12.dp)) {
                Text(if (isEnglish) "Contract overview" else "合约数据概览", color = TextMain, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(5.dp))
                Text(if (isEnglish) "Public market data is read-only. Mark/index prices, funding, open interest and spread are context only and should not be used as standalone trading signals." else "只读公共行情数据。标记/指数价格、资金费率、持仓量和盘口价差仅作为辅助背景，不应单独作为交易信号。",
                    color = TextMuted, fontSize = 10.sp, lineHeight = 15.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.background(Panel, RoundedCornerShape(8.dp))
        .border(1.dp, Stroke, RoundedCornerShape(8.dp)).padding(9.dp)) {
        Text(label, color = TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = .5.sp)
        Spacer(Modifier.height(5.dp))
        Text(value, color = TextMain, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun CandleChart(candles: List<Candle>, modifier: Modifier = Modifier, isEnglish: Boolean = false) {
    var selectedIndex by remember(candles) { mutableIntStateOf((candles.size - 1).coerceAtLeast(0)) }
    val selected = candles.getOrNull(selectedIndex)
    Column(modifier.background(Bg)) {
        if (selected != null) {
            val time = java.text.SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                .format(java.util.Date(selected.openTime))
            Text(
                time + (if (isEnglish) "  O " else "  开 ") + formatPrice(selected.open) + (if (isEnglish) "  H " else "  高 ") + formatPrice(selected.high) + (if (isEnglish) "  L " else "  低 ") + formatPrice(selected.low) + (if (isEnglish) "  C " else "  收 ") + formatPrice(selected.close),
                color = TextMain, fontSize = 9.sp, maxLines = 2,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 5.dp)
            )
            Text((if (isEnglish) "Volume " else "成交量 ") + NumberFormat.getNumberInstance(Locale.US).format(selected.volume) + (if (isEnglish) " · Tap chart to select a candle" else " · 点击图表切换K线"),
                color = TextMuted, fontSize = 8.sp, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        }
        Canvas(Modifier.weight(1f).fillMaxWidth()
            .pointerInput(candles.size) {
                detectTapGestures { point ->
                    if (candles.isNotEmpty() && size.width > 0) {
                        selectedIndex = (point.x / size.width * candles.size).toInt()
                            .coerceIn(0, candles.lastIndex)
                    }
                }
            }.background(Bg)) {
            if (candles.isEmpty()) return@Canvas
            val low = candles.minOf { it.low }
            val high = candles.maxOf { it.high }
            val range = max(high - low, high * 0.0001)
            val priceHeight = size.height * .77f
            val volumeTop = size.height * .83f
            val maxVolume = max(candles.maxOf { it.volume }, 1e-12)
            val slot = size.width / candles.size
            val bodyWidth = max(1.5f, slot * .58f)
            repeat(4) { i ->
                val y = priceHeight * i / 3f
                drawLine(Stroke, Offset(0f, y), Offset(size.width, y), 1f)
            }
            candles.forEachIndexed { index, candle ->
                val x = slot * (index + .5f)
                fun y(price: Double) = priceHeight - ((price - low) / range * priceHeight).toFloat()
                val color = if (candle.close >= candle.open) Up else Down
                if (index == selectedIndex) drawLine(Gold, Offset(x, 0f), Offset(x, size.height), 1f)
                drawLine(color, Offset(x, y(candle.high)), Offset(x, y(candle.low)), 1.2f, StrokeCap.Round)
                val top = min(y(candle.open), y(candle.close))
                val bottom = max(y(candle.open), y(candle.close))
                drawRect(color, Offset(x - bodyWidth / 2f, top),
                    androidx.compose.ui.geometry.Size(bodyWidth, max(1.5f, bottom - top)))
                val volumeHeight = (candle.volume / maxVolume * (size.height - volumeTop)).toFloat()
                drawRect(color.copy(alpha = .45f), Offset(x - bodyWidth / 2f, size.height - volumeHeight),
                    androidx.compose.ui.geometry.Size(bodyWidth, volumeHeight))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewsPage(
    items: List<NewsHeadline>,
    isLoading: Boolean,
    message: String?,
    onRefresh: () -> Unit,
    isEnglish: Boolean = false,
    modifier: Modifier = Modifier
) {
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val translator = remember {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.CHINESE)
                .build()
        )
    }
    DisposableEffect(translator) { onDispose { translator.close() } }
    val translatedNews = remember { mutableStateMapOf<String, String>() }
    var translatingNewsId by remember { mutableStateOf<String?>(null) }
    var translationError by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("ALL") }
    var linkMessage by remember { mutableStateOf<String?>(null) }
    val visible = items.filter { item ->
        filter == "ALL" || item.assets.split(",").any { it.trim() == filter }
    }
    Column(modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (isEnglish) "News & market sentiment" else "新闻与市场情绪", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text(if (isEnglish) "Crypto market headlines" else "加密市场快讯", color = TextMain, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Button(onClick = onRefresh, enabled = !isLoading,
                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Bg)) {
                if (isLoading) CircularProgressIndicator(Modifier.size(14.dp), color = Bg, strokeWidth = 2.dp)
                else Icon(Icons.Default.Refresh, null, Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text(if (isEnglish) "Refresh" else "更新", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(if (isEnglish) "Public RSS feeds · sentiment uses explainable keyword rules, not an AI financial conclusion." else "公开 RSS 新闻源 · 使用可解释的关键词规则进行情绪评分，并非 AI 金融分析结论。",
            color = TextMuted, fontSize = 10.sp, lineHeight = 15.sp)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            listOf("ALL", "BTC", "ETH").forEach { option ->
                Surface(onClick = { filter = option }, color = if (filter == option) Gold else Panel,
                    shape = RoundedCornerShape(6.dp)) {
                    Text(option, Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                        color = if (filter == option) Bg else TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (message != null) {
            Spacer(Modifier.height(8.dp))
            Text(message, color = TextMuted, fontSize = 10.sp)
        }
        if (linkMessage != null) {
            Spacer(Modifier.height(6.dp))
            Text(linkMessage!!, color = Down, fontSize = 10.sp)
        }
        if (translationError != null) {
            Spacer(Modifier.height(6.dp))
            Text(translationError!!, color = Down, fontSize = 10.sp)
        }
        Spacer(Modifier.height(10.dp))
        if (visible.isEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Text(if (isEnglish) "No local news yet. Tap refresh to fetch public RSS headlines." else "本地还没有新闻记录。点击更新以获取公开 RSS 新闻。",
                    Modifier.padding(16.dp), color = TextMuted, fontSize = 12.sp)
            }
        } else {
            visible.forEach { item ->
                val sentimentColor = when {
                    item.sentimentScore > 0 -> Up
                    item.sentimentScore < 0 -> Down
                    else -> TextMuted
                }
                Card(
                    onClick = {
                        if (isSafeNewsUrl(item.url)) {
                            runCatching { uriHandler.openUri(item.url) }
                                .onSuccess { linkMessage = null }
                                .onFailure {
                                    linkMessage = (if (isEnglish) "Could not open article: " else "无法打开新闻链接：") +
                                        (it.message ?: if (isEnglish) "unknown error" else "未知错误")
                                }
                        }
                    },
                    enabled = isSafeNewsUrl(item.url),
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(item.assets.ifBlank { "MARKET" }, color = Gold, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Text(if (isEnglish) { if (item.sentimentScore > 0) "POSITIVE" else if (item.sentimentScore < 0) "NEGATIVE" else "NEUTRAL" } else { if (item.sentimentScore > 0) "偏积极" else if (item.sentimentScore < 0) "偏消极" else "中性" },
                                color = sentimentColor, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(item.title, color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp)
                        if (item.description.isNotBlank()) {
                            Spacer(Modifier.height(5.dp))
                            Text(item.description, color = TextMuted, fontSize = 10.sp, lineHeight = 14.sp, maxLines = 4)
                        }
                        val translated = translatedNews[item.id]
                        if (translated != null) {
                            Spacer(Modifier.height(7.dp))
                            Text(translated, color = TextMain, fontSize = 11.sp, lineHeight = 16.sp)
                        }
                        Spacer(Modifier.height(7.dp))
                        OutlinedButton(
                            onClick = {
                                translationError = null
                                translatingNewsId = item.id
                                val sourceText = (item.title + if (item.description.isBlank()) "" else "\n" + item.description).take(2_500)
                                translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
                                    .addOnSuccessListener {
                                        translator.translate(sourceText)
                                            .addOnSuccessListener { result ->
                                                translatedNews[item.id] = result
                                                translatingNewsId = null
                                            }
                                            .addOnFailureListener { error ->
                                                translationError = "翻译失败：" + (error.message ?: "未知错误")
                                                translatingNewsId = null
                                            }
                                    }
                                    .addOnFailureListener { error ->
                                        translationError = "中文翻译模型下载失败，请联网后重试：" + (error.message ?: "未知错误")
                                        translatingNewsId = null
                                    }
                            },
                            enabled = translatingNewsId == null,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(if (translatingNewsId == item.id) "正在下载模型/翻译…" else if (translated != null) "重新翻译" else "翻译成中文", fontSize = 10.sp)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            (if (item.publishedAt > 0) java.text.SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(java.util.Date(item.publishedAt)) else "Date unavailable") +
                                " · " + item.sourceFeed.substringAfter("://").substringBefore("/"),
                            color = TextMuted, fontSize = 9.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ForecastPage(
    symbol: String,
    interval: String,
    horizon: Int,
    forecast: MobileForecast?,
    isTraining: Boolean,
    isRecordingForecast: Boolean = false,
    trainingMessage: String?,
    modelSaved: Boolean = false,
    onInterval: (String) -> Unit,
    onHorizon: (Int) -> Unit,
    onRecord: () -> Unit,
    onTrain: () -> Unit,
    isEnglish: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val store = remember { LocalMarketStore(context.applicationContext) }
    var candleCount by remember { mutableIntStateOf(0) }
    var pairedCandleCount by remember { mutableIntStateOf(0) }
    val otherSymbol = if (symbol.startsWith("BTC")) "ETHUSDT" else "BTCUSDT"
    // Keep enough contiguous history for at least 100 non-overlapping outcome windows
    // in each calibration, validation and holdout slice.
    val minimumTrainingCandles = maxOf(1_300 + horizon, 1_101 * horizon + 150)
    val intervalMillis = when (interval) {
        "5m" -> 300_000L
        "15m" -> 900_000L
        "1h" -> 3_600_000L
        "4h" -> 14_400_000L
        "1d" -> 86_400_000L
        else -> 3_600_000L
    }
    val requiredHistoryDays = (
        (minimumTrainingCandles.toLong() * intervalMillis + 86_400_000L - 1L) /
            86_400_000L
        ).toInt() + 2
    var showTechnicalDetails by remember(symbol, interval, horizon) { mutableStateOf(false) }
    var showModelNotes by remember(symbol, interval, horizon) { mutableStateOf(false) }
    val intervalReadable = readableInterval(interval, isEnglish)
    val selectedForecastDuration = readableDuration(intervalMillis * horizon, isEnglish)
    LaunchedEffect(symbol, interval, isTraining) {
        candleCount = runCatching { store.loadAllCandles(symbol, interval).size }.getOrDefault(0)
        pairedCandleCount = runCatching { store.loadAllCandles(otherSymbol, interval).size }.getOrDefault(0)
    }

    Column(modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(if (isEnglish) "On-device model" else "手机本地模型", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Spacer(Modifier.height(8.dp))
        Text(if (isEnglish) "Price forecast" else "走势预测", color = TextMain, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(5.dp))
        Text(symbol + " · " + interval + (if (isEnglish) " · local training on this phone" else " · 在本机训练模型"), color = TextMuted, fontSize = 10.sp)
        Spacer(Modifier.height(10.dp))
        Text(if (isEnglish) "Candle interval" else "K线周期", color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("5m", "15m", "1h", "4h", "1d").forEach { value ->
                Surface(onClick = { onInterval(value) }, color = if (interval == value) Gold else Panel,
                    shape = RoundedCornerShape(7.dp)) {
                    Text(value, Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                        color = if (interval == value) Bg else TextMain, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(if (isEnglish) "How far ahead should the model look?" else "预测要看多远？", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Text(
            if (isEnglish) "Each candle = $intervalReadable. Choose how many candles ahead to estimate."
            else "当前每根K线代表：$intervalReadable。下面选择预测往后看几根K线。",
            color = TextMuted, fontSize = 10.sp, lineHeight = 15.sp
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1, 4, 12, 24, 48).forEach { value ->
                Surface(onClick = { onHorizon(value) }, color = if (horizon == value) Gold else Panel,
                    shape = RoundedCornerShape(7.dp)) {
                    Column(
                        Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(if (isEnglish) "$value bars" else "$value 根", 
                            color = if (horizon == value) Bg else TextMain, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(readableDuration(intervalMillis * value, isEnglish),
                            color = if (horizon == value) Bg else TextMuted, fontSize = 9.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            if (isEnglish) "Selected: $horizon candles × $intervalReadable = about $selectedForecastDuration ahead."
            else "当前选择：$horizon 根 × $intervalReadable = 约 $selectedForecastDuration 后。",
            color = Gold, fontSize = 11.sp, fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(12.dp))
        Text(
            if (isEnglish) "First run prepares the required history automatically. Later forecasts use the saved local model."
            else "首次使用会自动准备历史数据；之后可直接使用本机模型生成新预测。",
            color = TextMuted, fontSize = 10.sp, lineHeight = 14.sp
        )
        Spacer(Modifier.height(10.dp))
        Button(onClick = onTrain, enabled = !isTraining,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Bg, disabledContainerColor = PanelAlt)) {
            if (isTraining) CircularProgressIndicator(Modifier.size(16.dp), color = Bg, strokeWidth = 2.dp)
            else Icon(Icons.Default.Insights, null, Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (isEnglish) { if (isTraining) "PREPARING / TRAINING..." else "PREPARE DATA + TRAIN" } else { if (isTraining) "正在准备数据并训练..." else "一键准备数据并训练" },
                fontWeight = FontWeight.Bold, fontSize = 11.sp)
        }
        if (trainingMessage != null) {
            Spacer(Modifier.height(8.dp))
            Text(trainingMessage, color = TextMuted, fontSize = 10.sp, lineHeight = 15.sp)
        }
        Spacer(Modifier.height(14.dp))
        if (forecast != null) {
            Text(if (isEnglish) "LATEST MODEL ESTIMATE" else "最新模型估计", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(10.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        when (forecast.signal) {
                            "BULLISH_BIAS" -> if (isEnglish) "Upward bias" else "偏向上涨"
                            "BEARISH_BIAS" -> if (isEnglish) "Downward bias" else "偏向下跌"
                            else -> if (isEnglish) "No reliable edge · wait" else "暂时没有可靠优势 · 观望"
                        },
                        color = when (forecast.signal) {
                            "BULLISH_BIAS" -> Up
                            "BEARISH_BIAS" -> Down
                            else -> Gold
                        }, fontSize = 17.sp, fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(5.dp))
                    val timelineFormat = java.text.SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                    val sourceCloseTime = forecast.sourceOpenTime + intervalMillis - 1L
                    val evaluationTime = sourceCloseTime + intervalMillis * horizon
                    val sourceTime = timelineFormat.format(java.util.Date(sourceCloseTime))
                    val targetTime = timelineFormat.format(java.util.Date(evaluationTime))
                    Text(
                        if (isEnglish) "Starts after candle close $sourceTime · target close $targetTime ($horizon × $intervalReadable = $selectedForecastDuration)."
                        else "预测起点：$sourceTime 收盘后 · 预计评估：$targetTime（$horizon 根 × $intervalReadable = $selectedForecastDuration）。",
                        color = TextMuted, fontSize = 10.sp, lineHeight = 15.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricCard(if (isEnglish) "UP PROBABILITY" else "上涨概率", String.format(Locale.US, "%.1f%%", forecast.probabilityUp * 100), Modifier.weight(1f))
                        MetricCard(if (isEnglish) "DOWN PROBABILITY" else "下跌概率", String.format(Locale.US, "%.1f%%", (1.0 - forecast.probabilityUp) * 100), Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricCard(if (isEnglish) "REFERENCE PRICE" else "当前参考价", "$" + formatPrice(forecast.sourcePrice), Modifier.weight(1f))
                        MetricCard(if (isEnglish) "TARGET PRICE" else "预测目标价", "$" + formatPrice(forecast.expectedPrice), Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricCard(if (isEnglish) "TARGET RANGE" else "目标价格区间", "$" + formatPrice(forecast.lowerPrice) + " – $" + formatPrice(forecast.upperPrice), Modifier.weight(1f))
                        MetricCard(if (isEnglish) "SUPPORT" else "支撑位", forecast.supportPrice?.let { "$" + formatPrice(it) } ?: if (isEnglish) "Unavailable" else "暂不可用", Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricCard(if (isEnglish) "RESISTANCE" else "压力位", forecast.resistancePrice?.let { "$" + formatPrice(it) } ?: if (isEnglish) "Unavailable" else "暂不可用", Modifier.weight(1f))
                        MetricCard(if (isEnglish) "HORIZON" else "预测跨度", "$horizon × $intervalReadable", Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(6.dp))
                    Text((if (isEnglish) "Historical holdout accuracy: " else "历史样本外准确率：") +
                        String.format(Locale.US, "%.1f%%", forecast.holdoutAccuracy * 100),
                        color = TextMuted, fontSize = 10.sp)
                    TextButton(onClick = { showTechnicalDetails = !showTechnicalDetails }) {
                        Text(
                            if (showTechnicalDetails) {
                                if (isEnglish) "Hide technical details" else "收起技术细节"
                            } else {
                                if (isEnglish) "Show technical details" else "展开技术细节（指标、模型检验）"
                            },
                            color = Gold, fontSize = 10.sp
                        )
                    }
                    if (showTechnicalDetails) {
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MetricCard(if (isEnglish) "ATR 14 RANGE" else "ATR 14 波幅", String.format(Locale.US, "%.3f%%", forecast.atrPercent), Modifier.weight(1f))
                            MetricCard(if (isEnglish) "REALIZED VOL 20" else "20期已实现波动率", String.format(Locale.US, "%.3f%%", forecast.realizedVolatilityPercent), Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MetricCard(if (isEnglish) "MARKET REGIME" else "市场状态", regimeLabel(forecast.marketRegime, isEnglish), Modifier.weight(1f))
                            MetricCard(if (isEnglish) "RISK LEVEL" else "风险等级", forecast.riskLevel, Modifier.weight(1f))
                        }
                        Text((if (isEnglish) "ATR percentile " else "ATR 历史分位数 ") + String.format(Locale.US, "%.1f%%", forecast.atrPercentile) +
                            (if (isEnglish) " · prior support " else " · 前期支撑 ") + (forecast.supportPrice?.let { "$" + formatPrice(it) } ?: "—") +
                            (if (isEnglish) " · resistance " else " · 前期阻力 ") + (forecast.resistancePrice?.let { "$" + formatPrice(it) } ?: "—"),
                            color = TextMuted, fontSize = 9.sp, lineHeight = 14.sp)
                        if (forecast.contextGateReasons.isNotEmpty()) {
                            Text((if (isEnglish) "Signal suppressed: " else "信号已被风险过滤器抑制：") + forecast.contextGateReasons.joinToString(", "),
                                color = Gold, fontSize = 9.sp, lineHeight = 14.sp)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(if (isEnglish) "ATR and realized volatility describe recent price movement; they are risk context, not a forecast of maximum loss." else "ATR 和已实现波动率描述近期价格波动，只用于风险背景参考，并不代表最大可能亏损。",
                            color = TextMuted, fontSize = 9.sp, lineHeight = 14.sp)
                        Spacer(Modifier.height(6.dp))
                        Text((if (isEnglish) "Empirical residual range: $" else "历史残差区间：$") + formatPrice(forecast.lowerPrice) + " – $" +
                            formatPrice(forecast.upperPrice), color = TextMuted, fontSize = 10.sp)
                        Text((if (isEnglish) "Up-label rate train/cal/val/test " else "上涨样本占比 训练/校准/验证/样本外 ") +
                            listOf(forecast.trainingUpRate, forecast.calibrationUpRate, forecast.validationUpRate, forecast.holdoutUpRate)
                                .joinToString("/") { String.format(Locale.US, "%.1f%%", it * 100) },
                            color = TextMuted, fontSize = 9.sp, lineHeight = 14.sp)
                        Text((if (isEnglish) "Holdout minus train up-rate: " else "样本外相对训练集上涨占比变化：") +
                            String.format(Locale.US, "%+.1f pp",
                                (forecast.holdoutUpRate - forecast.trainingUpRate) * 100.0),
                            color = TextMuted, fontSize = 9.sp)
                        Text((if (isEnglish) "Validation " else "验证集准确率 ") + String.format(Locale.US, "%.1f%%", forecast.validationAccuracy * 100) +
                            (if (isEnglish) " vs baseline " else " · 基线 ") + String.format(Locale.US, "%.1f%%", forecast.validationBaseline * 100) +
                            (if (isEnglish) " · Holdout acc " else " · 样本外准确率 ") + String.format(Locale.US, "%.1f%%", forecast.holdoutAccuracy * 100) +
                            " · Brier " + String.format(Locale.US, "%.4f", forecast.brierScore) +
                            (if (isEnglish) " · ECE val/holdout " else " · ECE验证/样本外 ") +
                            String.format(Locale.US, "%.3f/%.3f", forecast.validationCalibrationError, forecast.holdoutCalibrationError) +
                            (if (isEnglish) " · Return MAE val/holdout " else " · 收益MAE 验证/样本外 ") +
                            String.format(Locale.US, "%.3f%%/%.3f%%", forecast.validationReturnMae * 100, forecast.returnMae * 100) +
                            (if (isEnglish) " · zero baseline " else " · 零收益基线 ") +
                            String.format(Locale.US, "%.3f%%/%.3f%%", forecast.validationReturnBaseline * 100, forecast.holdoutReturnBaseline * 100) +
                            (if (isEnglish) " · return gate " else " · 收益模型门槛 ") +
                            (if (forecast.returnForecastApproved) (if (isEnglish) "PASSED" else "通过") else (if (isEnglish) "FAILED" else "未通过")) +
                            (if (isEnglish) " · independent n=" else " · 独立样本数 ") +
                            forecast.validationIndependentSamples + "/" + forecast.holdoutIndependentSamples,
                            color = TextMuted, fontSize = 9.sp)
                    }
                }
            }
            if (forecast != null &&
                (trainingMessage?.contains("未能写入准确率历史") == true ||
                    trainingMessage?.contains("预测保存失败") == true ||
                    trainingMessage?.contains("could not be saved", ignoreCase = true) == true ||
                    trainingMessage?.contains("could not save", ignoreCase = true) == true)
            ) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onRecord, enabled = !isRecordingForecast, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Gold)) {
                    Text(if (isRecordingForecast) { if (isEnglish) "SAVING..." else "正在保存..." } else { if (isEnglish) "RETRY SAVE" else "重试保存" }, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                }
            }
        } else {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(10.dp)) {
                Text(
                    if (modelSaved) {
                        if (isEnglish) "The model is saved on this phone. A new forecast will appear after a newer completed candle passes the model's time-isolation and market-data checks. If this remains for a long time, refresh the market and check the data warnings above."
                        else "模型已经保存在本机。由于模型采用严格的时间隔离，需要等到更新的已收盘K线通过行情检查后，才会显示新预测。如果长时间没有出现，请刷新行情并检查上方的数据提示。"
                    } else {
                        if (isEnglish) "No local model is available yet. Tap PREPARE DATA + TRAIN. The app will check both BTC and ETH histories and prepare at least " + minimumTrainingCandles + " continuous candles; funding and hourly open interest are optional training features."
                        else "尚无本地模型。点击「一键准备数据并训练」，程序会检查并准备 BTC/ETH 两组至少 " + minimumTrainingCandles + " 根连续K线；资金费率和小时级持仓量是增强数据，不是训练前置条件。"
                    },
                    Modifier.padding(14.dp), color = TextMuted, fontSize = 11.sp, lineHeight = 17.sp
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            if (isEnglish) "Probabilities are model estimates, not profit probabilities. If evidence is insufficient, the result stays NO EDGE."
            else "概率是模型估计，不是盈利概率；证据不足时会显示「观望」，不会强行预测。",
            color = TextMuted, fontSize = 10.sp, lineHeight = 15.sp
        )
        TextButton(onClick = { showModelNotes = !showModelNotes }) {
            Text(if (showModelNotes) {
                if (isEnglish) "Hide model notes" else "收起模型说明"
            } else {
                if (isEnglish) "How to read this forecast" else "如何理解这张预测卡"
            }, color = Gold, fontSize = 10.sp)
        }
        if (showModelNotes) {
            Text(
                if (isEnglish) "The model is trained locally from historical market data. Direction probabilities are calibrated estimates. Support and resistance are shown only when valid market structure is available. The target range is a model estimate and may not be reached."
                else "模型使用本机历史行情训练。上涨和下跌概率是经过校准的估计值；只有市场结构数据有效时才显示支撑位和压力位。目标区间是模型估计，不代表价格一定会到达。",
                color = TextMuted, fontSize = 10.sp, lineHeight = 15.sp
            )
        }
    }
}

private fun hasContiguousTrainingHistory(
    candles: List<Candle>,
    intervalMillis: Long
): Boolean {
    if (intervalMillis <= 0L || candles.size < 2) return false
    val ordered = candles.sortedBy { it.openTime }
    return ordered.zipWithNext().all { (first, second) ->
        second.openTime - first.openTime == intervalMillis
    }
}

private fun trainingHistoryNeedsRefresh(
    candles: List<Candle>,
    minimumCandles: Int,
    intervalMillis: Long,
    now: Long
): Boolean {
    if (candles.size < minimumCandles ||
        !hasContiguousTrainingHistory(candles, intervalMillis)
    ) return true
    val latestClose = candles.maxOfOrNull { it.closeTime } ?: return true
    return now - latestClose > intervalMillis * 2L
}

private fun readableInterval(interval: String, isEnglish: Boolean): String = when (interval) {
    "5m" -> if (isEnglish) "5 minutes" else "5分钟"
    "15m" -> if (isEnglish) "15 minutes" else "15分钟"
    "1h" -> if (isEnglish) "1 hour" else "1小时"
    "4h" -> if (isEnglish) "4 hours" else "4小时"
    "1d" -> if (isEnglish) "1 day" else "1天"
    else -> interval
}

private fun readableDuration(durationMillis: Long, isEnglish: Boolean): String {
    val minutes = durationMillis / 60_000L
    return when {
        minutes < 60L -> if (isEnglish) "$minutes min" else "${minutes}分钟"
        minutes % 1_440L == 0L -> {
            val days = minutes / 1_440L
            if (isEnglish) "$days day" + if (days == 1L) "" else "s" else "${days}天"
        }
        minutes % 60L == 0L -> {
            val hours = minutes / 60L
            if (isEnglish) "$hours hour" + if (hours == 1L) "" else "s" else "${hours}小时"
        }
        else -> if (isEnglish) "$minutes min" else "${minutes}分钟"
    }
}

private fun regimeLabel(regime: String, isEnglish: Boolean): String = when (regime) {
    "TREND_UP" -> if (isEnglish) "Uptrend" else "上涨趋势"
    "TREND_DOWN" -> if (isEnglish) "Downtrend" else "下跌趋势"
    "RANGE" -> if (isEnglish) "Range-bound" else "震荡区间"
    "HIGH_VOLATILITY" -> if (isEnglish) "High volatility" else "高波动"
    else -> if (isEnglish) "Legacy / unknown" else "旧记录/未知"
}

private fun wilsonInterval(successes: Int, total: Int): Pair<Double, Double>? {
    if (total <= 0 || successes !in 0..total) return null
    val z = 1.959963984540054
    val n = total.toDouble()
    val p = successes.toDouble() / n
    val z2 = z * z
    val denominator = 1.0 + z2 / n
    val center = (p + z2 / (2.0 * n)) / denominator
    val margin = z * kotlin.math.sqrt((p * (1.0 - p) / n) + z2 / (4.0 * n * n)) / denominator
    return (center - margin).coerceIn(0.0, 1.0) to (center + margin).coerceIn(0.0, 1.0)
}

private data class RegimeForecastStats(
    val regime: String,
    val count: Int,
    val upRate: Double?,
    val accuracy: Double?,
    val balancedAccuracy: Double?,
    val brier: Double?
)

private data class ReturnForecastDiagnostics(
    val count: Int,
    val meanBias: Double?,
    val intervalCoverage: Double?,
    val meanIntervalWidth: Double?
)

private data class TemporalForecastStats(
    val period: String,
    val count: Int,
    val accuracy: Double?,
    val brier: Double?,
    val returnMae: Double?
)

private data class ConfidenceForecastStats(
    val lower: Double,
    val upper: Double,
    val count: Int,
    val meanConfidence: Double?,
    val accuracy: Double?,
    val majorityBaseline: Double?,
    val balancedAccuracy: Double?,
    val accuracyInterval: Pair<Double, Double>?
)

private data class ForecastGroupSummary(
    val symbol: String,
    val interval: String,
    val horizon: Int,
    val independentCount: Int,
    val directionAccuracy: Double?,
    val rangeCount: Int,
    val rangeHitRate: Double?
)

@Composable
private fun HistoryPage(
    records: List<ForecastRecord>,
    paperTrades: List<PaperTrade>,
    selectedHorizon: Int,
    totalRecords: Int,
    hasMoreRecords: Boolean,
    isLoadingMore: Boolean,
    onLoadMore: () -> Unit,
    backtest: MobileBacktestResult?,
    isBacktesting: Boolean,
    backtestMessage: String?,
    onRunBacktest: () -> Unit,
    isEnglish: Boolean = false,
    modifier: Modifier = Modifier
) {
    var assetFilter by remember { mutableStateOf("ALL") }
    var intervalFilter by remember { mutableStateOf("ALL") }
    var statusFilter by remember { mutableStateOf("ALL") }
    var horizonFilter by remember { mutableIntStateOf(0) }
    val intervalRecords = records.filter { intervalFilter == "ALL" || it.interval == intervalFilter }
    val horizonRecords = intervalRecords.filter { horizonFilter == 0 || it.horizon == horizonFilter }
    val metricRecords = horizonRecords.filter { assetFilter == "ALL" || it.symbol.startsWith(assetFilter) }
    val visibleRecords = horizonRecords.filter { record ->
        (assetFilter == "ALL" || record.symbol.startsWith(assetFilter)) &&
            (statusFilter == "ALL" ||
                (statusFilter == "PENDING" && record.evaluatedAt == null) ||
                (statusFilter == "EVALUATED" && record.evaluatedAt != null))
    }
    // Aggregate metrics are only shown for one exact interval × horizon selection.
    // The all-period view below reports each symbol/interval/horizon group separately.
    val evaluatedCandidates = if (intervalFilter != "ALL" && horizonFilter > 0) {
        metricRecords.filter { it.actualReturn != null && it.actualDirection != null && it.actualDirection in 0..1 }
    } else emptyList()
    val intervalMillisForStats = when (intervalFilter) {
        "5m" -> 300_000L
        "15m" -> 900_000L
        "1h" -> 3_600_000L
        "4h" -> 14_400_000L
        "1d" -> 86_400_000L
        else -> 0L
    }
    // Non-overlapping windows are calculated independently for each asset.
    val independentSpacingMillis = (intervalMillisForStats * horizonFilter).coerceAtLeast(1L)
    val evaluated = evaluatedCandidates.groupBy { it.symbol }.toSortedMap().values.flatMap { assetRecords ->
        buildList {
            var nextAllowedSourceTime = Long.MIN_VALUE
            assetRecords.sortedBy { it.sourceOpenTime }.forEach { record ->
                if (record.sourceOpenTime >= nextAllowedSourceTime) {
                    add(record)
                    nextAllowedSourceTime = record.sourceOpenTime + independentSpacingMillis
                }
            }
        }
    }
    val groupedPerformance = metricRecords.groupBy { Triple(it.symbol, it.interval, it.horizon) }
        .entries.sortedWith(compareBy({ it.key.first }, { it.key.second }, { it.key.third }))
        .map { (key, groupRecords) ->
            val groupIntervalMillis = when (key.second) {
                "5m" -> 300_000L
                "15m" -> 900_000L
                "1h" -> 3_600_000L
                "4h" -> 14_400_000L
                "1d" -> 86_400_000L
                else -> 0L
            }
            val independentGroup = buildList {
                var nextAllowed = Long.MIN_VALUE
                groupRecords.filter { it.actualReturn != null && it.actualDirection != null && it.actualDirection in 0..1 }
                    .sortedBy { it.sourceOpenTime }.forEach { record ->
                        if (record.sourceOpenTime >= nextAllowed) {
                            add(record)
                            nextAllowed = record.sourceOpenTime + (groupIntervalMillis * key.third).coerceAtLeast(1L)
                        }
                    }
            }
            val accuracy = if (independentGroup.isEmpty()) null else independentGroup.count {
                (it.probabilityUp >= .5) == (it.actualDirection == 1)
            }.toDouble() / independentGroup.size
            val rangeRows = groupRecords.filter {
                it.actualReturn != null && it.sourcePrice > 0.0 && it.lowerPrice > 0.0 && it.upperPrice >= it.lowerPrice
            }
            val rangeHit = if (rangeRows.isEmpty()) null else rangeRows.count {
                val actualPrice = it.sourcePrice * (1.0 + it.actualReturn!!)
                actualPrice.isFinite() && actualPrice in it.lowerPrice..it.upperPrice
            }.toDouble() / rangeRows.size
            ForecastGroupSummary(key.first, key.second, key.third, independentGroup.size, accuracy, rangeRows.size, rangeHit)
        }
    val accuracy = if (evaluated.isEmpty()) null else evaluated.count {
        (it.probabilityUp >= .5) == (it.actualDirection == 1)
    }.toDouble() / evaluated.size
    val actionable = evaluated.filter { it.signal == "BULLISH_BIAS" || it.signal == "BEARISH_BIAS" }
    val actionableAccuracy = if (actionable.isEmpty()) null else actionable.count {
        (it.signal == "BULLISH_BIAS") == (it.actualDirection == 1)
    }.toDouble() / actionable.size
    val regimeStats = listOf("TREND_UP", "TREND_DOWN", "RANGE", "HIGH_VOLATILITY", "UNKNOWN").map { regime ->
        val bucket = evaluated.filter { it.marketRegime == regime }
        val positives = bucket.count { it.actualDirection == 1 }
        val negatives = bucket.size - positives
        val correct = bucket.count { (it.probabilityUp >= .5) == (it.actualDirection == 1) }
        val truePositive = bucket.count { it.probabilityUp >= .5 && it.actualDirection == 1 }
        val trueNegative = bucket.count { it.probabilityUp < .5 && it.actualDirection == 0 }
        RegimeForecastStats(
            regime = regime,
            count = bucket.size,
            upRate = if (bucket.isEmpty()) null else positives.toDouble() / bucket.size,
            accuracy = if (bucket.isEmpty()) null else correct.toDouble() / bucket.size,
            balancedAccuracy = if (positives == 0 || negatives == 0) null else
                (truePositive.toDouble() / positives + trueNegative.toDouble() / negatives) / 2.0,
            brier = if (bucket.isEmpty()) null else bucket.map {
                val actual = it.actualDirection!!.toDouble()
                (it.probabilityUp - actual) * (it.probabilityUp - actual)
            }.average()
        )
    }
    val riskStats = listOf("NORMAL", "HIGH", "UNKNOWN").map { risk ->
        val bucket = evaluated.filter { it.riskLevel == risk }
        val hitRate = if (bucket.isEmpty()) null else bucket.count {
            (it.probabilityUp >= .5) == (it.actualDirection == 1)
        }.toDouble() / bucket.size
        Triple(risk, bucket.size, hitRate)
    }
    val confidenceBands = listOf(0.50 to 0.55, 0.55 to 0.60, 0.60 to 0.70, 0.70 to 1.01).map { (lower, upper) ->
        val bucket = evaluated.filter {
            val confidence = maxOf(it.probabilityUp, 1.0 - it.probabilityUp)
            confidence >= lower && confidence < upper
        }
        val positives = bucket.count { it.actualDirection == 1 }
        val negatives = bucket.size - positives
        val correct = bucket.count { (it.probabilityUp >= .5) == (it.actualDirection == 1) }
        val truePositive = bucket.count { it.probabilityUp >= .5 && it.actualDirection == 1 }
        val trueNegative = bucket.count { it.probabilityUp < .5 && it.actualDirection == 0 }
        ConfidenceForecastStats(
            lower = lower,
            upper = upper,
            count = bucket.size,
            meanConfidence = if (bucket.isEmpty()) null else bucket.map {
                maxOf(it.probabilityUp, 1.0 - it.probabilityUp)
            }.average(),
            accuracy = if (bucket.isEmpty()) null else correct.toDouble() / bucket.size,
            majorityBaseline = if (bucket.isEmpty()) null else maxOf(positives, negatives).toDouble() / bucket.size,
            balancedAccuracy = if (positives == 0 || negatives == 0) null else
                (truePositive.toDouble() / positives + trueNegative.toDouble() / negatives) / 2.0,
            accuracyInterval = wilsonInterval(correct, bucket.size)
        )
    }
    // Reliability bins compare the probability the model actually published with
    // the observed up-frequency. These are deliberately based on P(up), not max(P, 1-P).
    val probabilityBands = listOf(0.0 to 0.40, 0.40 to 0.50, 0.50 to 0.60, 0.60 to 0.70, 0.70 to 1.000001).map { (lower, upper) ->
        val bucket = evaluated.filter { it.probabilityUp >= lower && it.probabilityUp < upper }
        val successes = bucket.count { it.actualDirection == 1 }
        Triple(Triple(lower to upper, bucket.size, if (bucket.isEmpty()) null else bucket.map { it.probabilityUp }.average()),
            if (bucket.isEmpty()) null else successes.toDouble() / bucket.size,
            wilsonInterval(successes, bucket.size))
    }
    val probabilityCalibrationError = probabilityBands.sumOf { (band, observedUp, _) ->
        if (band.second == 0 || observedUp == null || band.third == null) 0.0
        else band.second.toDouble() / evaluated.size * kotlin.math.abs(band.third!! - observedUp)
    }.takeIf { evaluated.isNotEmpty() }
    val regimeCalibration = listOf("TREND_UP", "TREND_DOWN", "RANGE", "HIGH_VOLATILITY", "UNKNOWN").map { regime ->
        val bucket = evaluated.filter { it.marketRegime == regime }
        val successes = bucket.count { it.actualDirection == 1 }
        Triple(regime, bucket.size, if (bucket.isEmpty()) null else bucket.map { it.probabilityUp }.average()) to
            (if (bucket.isEmpty()) null else successes.toDouble() / bucket.size) to
            wilsonInterval(successes, bucket.size)
    }
    val brier = if (evaluated.isEmpty()) null else evaluated.map {
        val actual = it.actualDirection!!.toDouble()
        (it.probabilityUp - actual) * (it.probabilityUp - actual)
    }.average()
    val returnMae = if (evaluated.isEmpty()) null else evaluated.map { kotlin.math.abs(it.expectedReturn - it.actualReturn!!) }.average()
    // Evaluate prediction intervals against subsequently realized closing prices.
    // Invalid or inverted bounds are excluded rather than silently counted as misses.
    val intervalRecords = evaluated.filter { record ->
        record.sourcePrice.isFinite() && record.sourcePrice > 0.0 &&
            record.lowerPrice.isFinite() && record.upperPrice.isFinite() &&
            record.lowerPrice > 0.0 && record.upperPrice >= record.lowerPrice &&
            record.actualReturn?.isFinite() == true
    }
    val returnDiagnostics = ReturnForecastDiagnostics(
        count = intervalRecords.size,
        meanBias = if (intervalRecords.isEmpty()) null else intervalRecords.map {
            it.expectedReturn - it.actualReturn!!
        }.average(),
        intervalCoverage = if (intervalRecords.isEmpty()) null else intervalRecords.count { record ->
            val actualPrice = record.sourcePrice * (1.0 + record.actualReturn!!)
            actualPrice.isFinite() && actualPrice in record.lowerPrice..record.upperPrice
        }.toDouble() / intervalRecords.size,
        meanIntervalWidth = if (intervalRecords.isEmpty()) null else intervalRecords.map {
            (it.upperPrice - it.lowerPrice) / it.sourcePrice
        }.average()
    )
    // Chronological thirds expose drift that a lifetime aggregate can hide.
    // These are descriptive slices, not independent validation or approval gates.
    val orderedEvaluated = evaluated.sortedBy { it.sourceOpenTime }
    val temporalStats = (0 until 3).mapNotNull { index ->
        val start = index * orderedEvaluated.size / 3
        val end = (index + 1) * orderedEvaluated.size / 3
        val bucket = orderedEvaluated.subList(start, end)
        if (bucket.isEmpty()) null else TemporalForecastStats(
            period = listOf("EARLY", "MID", "RECENT")[index],
            count = bucket.size,
            accuracy = bucket.count {
                (it.probabilityUp >= .5) == (it.actualDirection == 1)
            }.toDouble() / bucket.size,
            brier = bucket.map {
                val actual = it.actualDirection!!.toDouble()
                (it.probabilityUp - actual) * (it.probabilityUp - actual)
            }.average(),
            returnMae = bucket.map {
                kotlin.math.abs(it.expectedReturn - it.actualReturn!!)
            }.average()
        )
    }
    Column(modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(if (isEnglish) "Performance" else "表现统计", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Spacer(Modifier.height(8.dp))
        Text(if (isEnglish) "Forecast history" else "预测历史", color = TextMain, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text(if (isEnglish) "Evaluate each horizon separately" else "按预测跨度分别统计，避免不同周期混算",
            color = TextMuted, fontSize = 10.sp)
        Spacer(Modifier.height(6.dp))
        Text(if (isEnglish) "Candle interval" else "K线周期", color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(5.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ALL", "5m", "15m", "1h", "4h", "1d").forEach { value ->
                Surface(onClick = { intervalFilter = value }, color = if (intervalFilter == value) Gold else Panel,
                    shape = RoundedCornerShape(6.dp)) {
                    Text(if (value == "ALL") { if (isEnglish) "All" else "全部" } else value,
                        Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                        color = if (intervalFilter == value) Bg else TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(if (isEnglish) "Forecast horizon" else "预测跨度", color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(5.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0, 1, 4, 12, 24, 48).forEach { value ->
                Surface(
                    onClick = { horizonFilter = value },
                    color = if (horizonFilter == value) Gold else Panel,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(if (value == 0) { if (isEnglish) "All" else "全部" } else value.toString() + (if (isEnglish) " bars" else "根"),
                        Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        color = if (horizonFilter == value) Bg else TextMuted,
                        fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Text((if (isEnglish) "Showing " else "当前显示 ") + visibleRecords.size +
            (if (isEnglish) " of " else " 条筛选结果 / 共 ") + totalRecords +
            (if (isEnglish) " total · loaded " else " 条总记录 · 已加载 ") + records.size,
            color = TextMuted, fontSize = 9.sp, modifier = Modifier.padding(top = 5.dp, bottom = 8.dp))
        Text(if (isEnglish) "Statistics use the currently loaded history; load more to expand the sample." else "统计基于当前已加载记录；继续加载可扩大样本范围。",
            color = TextMuted, fontSize = 8.sp, modifier = Modifier.padding(bottom = 6.dp))
        if (groupedPerformance.isNotEmpty()) {
            Text(if (isEnglish) "Accuracy by independent group" else "分周期独立统计", color = Gold,
                fontSize = 10.sp, fontWeight = FontWeight.Bold)
            groupedPerformance.forEach { summary ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                    Column(Modifier.padding(10.dp)) {
                        Text(summary.symbol + " · " + summary.interval + " × " + summary.horizon +
                            (if (isEnglish) " bars" else " 根"), color = TextMain, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text((if (isEnglish) "Independent directional N=" else "独立方向样本 N=") + summary.independentCount +
                            " · " + (if (isEnglish) "accuracy " else "方向准确率 ") +
                            (summary.directionAccuracy?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—"),
                            color = TextMuted, fontSize = 9.sp)
                        Text((if (isEnglish) "Target-range hit " else "目标区间命中率 ") +
                            (summary.rangeHitRate?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—") +
                            " · " + (if (isEnglish) "N=" else "样本 ") + summary.rangeCount,
                            color = TextMuted, fontSize = 9.sp)
                    }
                }
            }
        }
        if (intervalFilter != "ALL" && horizonFilter > 0) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricCard(if (isEnglish) "RECORDED" else "已记录", metricRecords.size.toString(), Modifier.weight(1f))
            MetricCard(if (isEnglish) "INDEPENDENT N" else "独立样本", evaluated.size.toString(), Modifier.weight(1f))
            MetricCard(if (isEnglish) "DIRECTION ACC." else "方向准确率", accuracy?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—", Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricCard(if (isEnglish) "ACTION HIT RATE" else "有效方向信号命中率",
                actionableAccuracy?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—",
                Modifier.weight(1f))
            MetricCard(if (isEnglish) "BRIER SCORE" else "Brier 概率误差",
                brier?.let { String.format(Locale.US, "%.4f", it) } ?: "—",
                Modifier.weight(1f))
            MetricCard(if (isEnglish) "CALIBRATION GAP" else "概率校准偏差",
                probabilityCalibrationError?.let { String.format(Locale.US, "%.1f pp", it * 100) } ?: "—",
                Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Text(if (isEnglish) "Return forecast diagnostics · realized outcomes" else "收益预测诊断 · 对照后续实际结果",
            color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        Text(
            (if (isEnglish) "Mean bias (predicted − actual) " else "平均预测偏差（预测 − 实际）") +
                (returnDiagnostics.meanBias?.let { String.format(Locale.US, "%+.3f%%", it * 100) } ?: "—") +
                "  ·  " + (if (isEnglish) "interval coverage " else "区间覆盖率 ") +
                (returnDiagnostics.intervalCoverage?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—") +
                "  ·  " + (if (isEnglish) "mean width " else "平均区间宽度 ") +
                (returnDiagnostics.meanIntervalWidth?.let { String.format(Locale.US, "%.3f%%", it * 100) } ?: "—"),
            color = TextMain, fontSize = 9.sp, lineHeight = 14.sp)
        Text(
            (if (isEnglish) "Valid interval samples N=" else "有效区间样本 N=") + returnDiagnostics.count +
                (if (returnDiagnostics.count in 1..29) (if (isEnglish) " · small sample" else " · 样本偏少") else ""),
            color = if (returnDiagnostics.count in 1..29) Gold else TextMuted, fontSize = 8.sp)
        Text(if (isEnglish) "Coverage is the share of later closes inside the model's empirical residual range; it is not a guaranteed confidence interval or a maximum-loss bound." else
            "覆盖率表示后续实际收盘价落入模型历史残差区间的比例；该区间不是有保证的统计置信区间，也不是最大亏损边界。",
            color = TextMuted, fontSize = 8.sp, lineHeight = 12.sp)
        Text(if (isEnglish) "Chronological stability · early / middle / recent" else "时间稳定性 · 早期 / 中期 / 近期",
            color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        temporalStats.forEach { stats ->
            Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        when (stats.period) {
                            "EARLY" -> if (isEnglish) "Early" else "早期"
                            "MID" -> if (isEnglish) "Middle" else "中期"
                            else -> if (isEnglish) "Recent" else "近期"
                        },
                        color = TextMain, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    Text((if (isEnglish) "N=" else "样本 ") + stats.count +
                        if (stats.count in 1..29) (if (isEnglish) " · small sample" else " · 样本偏少") else "",
                        color = if (stats.count in 1..29) Gold else TextMuted, fontSize = 9.sp)
                }
                Text(
                    (if (isEnglish) "Accuracy " else "方向准确率 ") +
                        (stats.accuracy?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—") +
                        "  ·  Brier " + (stats.brier?.let { String.format(Locale.US, "%.4f", it) } ?: "—") +
                        "  ·  " + (if (isEnglish) "return MAE " else "收益误差 ") +
                        (stats.returnMae?.let { String.format(Locale.US, "%.3f%%", it * 100) } ?: "—"),
                    color = TextMuted, fontSize = 9.sp, lineHeight = 14.sp)
            }
        }
        Text(if (isEnglish) "Slices are chronological diagnostics, not separate model approvals; small samples are unstable and do not establish future performance." else
            "时间分段仅用于观察模型是否随时间退化，不代表独立模型审批；小样本结果不稳定，也不能保证未来表现。",
            color = TextMuted, fontSize = 8.sp, lineHeight = 12.sp)
        Text(if (isEnglish) "Probability reliability · predicted P(up) vs observed up-rate" else "概率可靠性 · 预测上涨概率 vs 实际上涨比例",
            color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        probabilityBands.forEach { (band, observedUp, confidenceInterval) ->
            val (range, count, meanProbability) = band
            Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(String.format(Locale.US, "%.0f–%s", range.first * 100,
                        if (range.second > 1.0) "100%" else String.format(Locale.US, "%.0f%%", range.second * 100)),
                        color = TextMuted, fontSize = 10.sp)
                    Text(if (count == 0 || meanProbability == null || observedUp == null) "—  ·  0" else
                        if (isEnglish) String.format(Locale.US, "P %.1f%% / actual %.1f%%  ·  %d",
                            meanProbability * 100, observedUp * 100, count)
                        else String.format(Locale.US, "P %.1f%% / 实际 %.1f%%  ·  %d",
                            meanProbability * 100, observedUp * 100, count),
                        color = TextMain, fontSize = 10.sp)
                }
                if (confidenceInterval != null) {
                    Text((if (isEnglish) "95% Wilson CI: " else "95% Wilson 置信区间：") +
                        String.format(Locale.US, "%.1f–%.1f%%", confidenceInterval.first * 100, confidenceInterval.second * 100),
                        color = TextMuted, fontSize = 8.sp)
                }
            }
        }
        Text(if (isEnglish) "Calibration by market regime (mean P(up) / observed up-rate)" else "不同市场状态的概率校准（平均预测上涨概率 / 实际上涨比例）",
            color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 6.dp))
        regimeCalibration.filter { it.first.first.second > 0 }.forEach { (calibration, confidenceInterval) ->
            val (group, observedUp) = calibration
            val (regime, count, meanProbability) = group
            Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(regimeLabel(regime, isEnglish), color = TextMuted, fontSize = 10.sp)
                    Text(if (meanProbability == null || observedUp == null) "—" else
                        if (isEnglish) String.format(Locale.US, "%.1f%% / %.1f%%  ·  %d",
                            meanProbability * 100, observedUp * 100, count)
                        else String.format(Locale.US, "%.1f%% / %.1f%%  ·  %d",
                            meanProbability * 100, observedUp * 100, count),
                        color = TextMain, fontSize = 10.sp)
                }
                if (confidenceInterval != null) {
                    Text((if (isEnglish) "95% Wilson CI: " else "95% Wilson 置信区间：") +
                        String.format(Locale.US, "%.1f–%.1f%%", confidenceInterval.first * 100, confidenceInterval.second * 100),
                        color = TextMuted, fontSize = 8.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(if (isEnglish) "Market-regime diagnostics at forecast time" else "预测发出时的市场状态诊断",
            color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        regimeStats.filter { it.count > 0 }.forEach { stats ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(regimeLabel(stats.regime, isEnglish), color = TextMain, fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text((if (isEnglish) "N=" else "样本 ") + stats.count +
                        if (stats.count < 30) (if (isEnglish) " · small sample" else " · 样本偏少") else "",
                        color = if (stats.count < 30) Gold else TextMuted, fontSize = 9.sp)
                }
                Text(
                    (if (isEnglish) "Up outcomes " else "实际上涨占比 ") +
                        (stats.upRate?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—") +
                        "  ·  " + (if (isEnglish) "accuracy " else "准确率 ") +
                        (stats.accuracy?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—") +
                        "  ·  " + (if (isEnglish) "balanced " else "平衡准确率 ") +
                        (stats.balancedAccuracy?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—"),
                    color = TextMuted, fontSize = 9.sp, lineHeight = 14.sp)
                Text((if (isEnglish) "Brier " else "Brier 概率误差 ") +
                    (stats.brier?.let { String.format(Locale.US, "%.4f", it) } ?: "—"),
                    color = TextMuted, fontSize = 9.sp)
                if (stats.balancedAccuracy == null) {
                    Text(if (isEnglish) "Balanced accuracy unavailable: only one outcome class is present." else
                        "该状态下只有单一方向结果，无法计算平衡准确率。",
                        color = TextMuted, fontSize = 8.sp)
                }
            }
        }
        Text(if (isEnglish) "Accuracy by volatility risk at forecast time" else "按预测时波动风险统计",
            color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 6.dp))
        riskStats.filter { it.second > 0 }.forEach { (risk, count, hitRate) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(if (risk == "HIGH") { if (isEnglish) "High volatility" else "高波动" } else if (risk == "NORMAL") {
                    if (isEnglish) "Normal volatility" else "正常波动"
                } else { if (isEnglish) "Legacy / unknown" else "旧记录/未知" },
                    color = TextMuted, fontSize = 10.sp)
                Text((hitRate?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—") +
                    "  ·  " + count + (if (isEnglish) " samples" else " 条"),
                    color = TextMain, fontSize = 10.sp)
            }
        }
        Text(if (isEnglish) "Confidence bands · accuracy vs majority-class baseline" else "置信度分组 · 准确率与多数类基线对比",
            color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        confidenceBands.forEach { stats ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(String.format(Locale.US, "%.0f–%s", stats.lower * 100,
                        if (stats.upper > 1.0) "100%" else String.format(Locale.US, "%.0f%%", stats.upper * 100)),
                        color = TextMain, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    Text((if (isEnglish) "N=" else "样本 ") + stats.count +
                        if (stats.count in 1..29) (if (isEnglish) " · small sample" else " · 样本偏少") else "",
                        color = if (stats.count in 1..29) Gold else TextMuted, fontSize = 9.sp)
                }
                Text(
                    (if (isEnglish) "Accuracy " else "方向准确率 ") +
                        (stats.accuracy?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—") +
                        "  ·  " + (if (isEnglish) "majority baseline " else "多数类基线 ") +
                        (stats.majorityBaseline?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—") +
                        "  ·  " + (if (isEnglish) "lift " else "提升 ") +
                        (if (stats.accuracy != null && stats.majorityBaseline != null)
                            String.format(Locale.US, "%+.1f pp", (stats.accuracy - stats.majorityBaseline) * 100.0)
                        else "—"),
                    color = TextMuted, fontSize = 9.sp, lineHeight = 14.sp)
                Text(
                    (if (isEnglish) "Mean confidence / actual hit rate " else "平均预测置信度 / 实际命中率 ") +
                        (stats.meanConfidence?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—") +
                        " / " + (stats.accuracy?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—") +
                        "  ·  " + (if (isEnglish) "gap " else "偏差 ") +
                        (if (stats.meanConfidence != null && stats.accuracy != null)
                            String.format(Locale.US, "%+.1f pp", (stats.accuracy - stats.meanConfidence) * 100.0)
                        else "—"),
                    color = TextMuted, fontSize = 9.sp)
                Text(
                    (if (isEnglish) "Balanced accuracy " else "平衡准确率 ") +
                        (stats.balancedAccuracy?.let { String.format(Locale.US, "%.1f%%", it * 100) } ?: "—"),
                    color = TextMuted, fontSize = 9.sp)
                stats.accuracyInterval?.let { interval ->
                    Text((if (isEnglish) "95% Wilson CI " else "95% Wilson 区间 ") +
                        String.format(Locale.US, "%.1f–%.1f%%", interval.first * 100, interval.second * 100),
                        color = TextMuted, fontSize = 8.sp)
                }
                if (stats.balancedAccuracy == null && stats.count > 0) {
                    Text(if (isEnglish) "Balanced accuracy unavailable: only one outcome class is present." else
                        "该分组只有单一方向结果，无法计算平衡准确率。",
                        color = TextMuted, fontSize = 8.sp)
                }
            }
        }
        Text(if (isEnglish) "All live metrics use fully closed target candles and non-overlapping outcome windows. Regime groups are diagnostics, not separate model approvals; groups under 30 samples are especially unstable. Balanced accuracy is unavailable when a group contains only one outcome class. Reliability compares mean predicted P(up) with observed up frequency. The 95% Wilson interval describes uncertainty in the observed rate, not future performance. Non-overlapping windows reduce overlap but cannot remove market serial dependence. Calibration gap is the sample-weighted absolute gap across probability bins." else "所有实时指标只统计目标K线已收盘且结果窗口互不重叠的样本。市场状态分组仅作诊断，不代表该状态下模型单独获批；少于30条样本的分组尤其不稳定。若某组只有单一方向结果，则无法计算平衡准确率。概率可靠性比较平均预测上涨概率与实际上涨比例。95% Wilson 区间描述实际比例的不确定性，不代表未来表现保证。非重叠窗口只能减少重叠，无法消除市场序列相关性。校准偏差为各概率区间绝对偏差的样本加权平均.",
            color = TextMuted, fontSize = 9.sp, lineHeight = 14.sp)
        }
        Spacer(Modifier.height(14.dp))
        Text(if (isEnglish) "Out-of-sample backtest" else "模型样本外回测", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(7.dp))
        Button(onClick = onRunBacktest, enabled = !isBacktesting,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Bg)) {
            if (isBacktesting) CircularProgressIndicator(Modifier.size(15.dp), color = Bg, strokeWidth = 2.dp)
            else Icon(Icons.Default.BarChart, null, Modifier.size(16.dp))
            Spacer(Modifier.width(7.dp))
            Text(if (isEnglish) "RUN CHRONOLOGICAL HOLDOUT BACKTEST" else "运行按时间顺序的样本外回测", fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        if (backtestMessage != null) {
            Spacer(Modifier.height(7.dp))
            Text(backtestMessage, color = TextMuted, fontSize = 10.sp)
        }
        if (backtest != null) {
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCard(if (isEnglish) "TRADES" else "交易次数", backtest.trades.toString(), Modifier.weight(1f))
                MetricCard(if (isEnglish) "TOTAL RETURN" else "总收益率", String.format(Locale.US, "%+.2f%%", backtest.totalReturn * 100), Modifier.weight(1f))
                MetricCard(if (isEnglish) "MAX DRAWDOWN" else "最大回撤", String.format(Locale.US, "%.2f%%", backtest.maxDrawdown * 100), Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCard(if (isEnglish) "WIN RATE" else "胜率", String.format(Locale.US, "%.1f%%", backtest.winRate * 100), Modifier.weight(1f))
                MetricCard(if (isEnglish) "PROFIT FACTOR" else "盈亏比", String.format(Locale.US, "%.2f", backtest.profitFactor), Modifier.weight(1f))
                MetricCard(if (isEnglish) "TRADE SHARPE" else "交易夏普比率", String.format(Locale.US, "%.2f", backtest.sharpe), Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCard(if (isEnglish) "STOP LOSSES" else "止损次数", backtest.stopLosses.toString(), Modifier.weight(1f))
                MetricCard(if (isEnglish) "LIQUIDATIONS" else "强平次数", backtest.liquidations.toString(), Modifier.weight(1f))
                MetricCard(if (isEnglish) "FEES / INITIAL" else "手续费/初始权益", String.format(Locale.US, "%.2f%%", backtest.feesPaidPctOfInitialEquity), Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCard(if (isEnglish) "NET FUNDING / INITIAL" else "净资金费/初始权益", String.format(Locale.US, "%+.2f%%", backtest.fundingNetCostPctOfInitialEquity), Modifier.weight(1f))
                Spacer(Modifier.weight(2f))
            }
            Text(if (isEnglish) { if (backtest.edgeApproved) "Model passed independent direction and return-forecast approval gates." else "Model did not pass both independent approval gates; no directional positions were simulated." } else { if (backtest.edgeApproved) "模型通过方向预测与收益预测的独立审批门槛。" else "模型未同时通过方向与收益预测审批，因此没有模拟方向性仓位。" },
                color = if (backtest.edgeApproved) Up else Gold, fontSize = 10.sp, modifier = Modifier.padding(top = 7.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(if (isEnglish) "Forecast records" else "历史预测记录", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(7.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ALL", "BTC", "ETH").forEach { option ->
                Surface(
                    onClick = { assetFilter = option },
                    color = if (assetFilter == option) Gold else Panel,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(option, Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        color = if (assetFilter == option) Bg else TextMuted, fontSize = 9.sp,
                        fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ALL", "PENDING", "EVALUATED").forEach { option ->
                val label = when (option) {
                    "PENDING" -> if (isEnglish) "Pending" else "待评估"
                    "EVALUATED" -> if (isEnglish) "Evaluated" else "已评估"
                    else -> if (isEnglish) "All statuses" else "全部状态"
                }
                Surface(
                    onClick = { statusFilter = option },
                    color = if (statusFilter == option) Gold else Panel,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(label, Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        color = if (statusFilter == option) Bg else TextMuted, fontSize = 9.sp,
                        fontWeight = FontWeight.Bold)
                }
            }
        }
        Text(
            (if (isEnglish) "Showing " else "当前显示 ") + visibleRecords.size +
                (if (isEnglish) " of " else " / 共 ") + records.size,
            color = TextMuted, fontSize = 9.sp, modifier = Modifier.padding(vertical = 6.dp)
        )
        if (records.isEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Text(if (isEnglish) "No forecasts recorded yet. Open the forecast page; each fresh completed-candle prediction is saved automatically and evaluated after its target candle closes." else "尚无预测记录。进入走势预测页面后，每次新收盘K线产生的预测都会自动保存，并在目标K线收盘后评估准确率。",
                    Modifier.padding(16.dp), color = TextMuted, fontSize = 12.sp, lineHeight = 18.sp)
            }
        } else if (visibleRecords.isEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Text(if (isEnglish) "No records match these filters." else "没有符合当前筛选条件的记录。",
                    Modifier.padding(16.dp), color = TextMuted, fontSize = 12.sp)
            }
        } else {
            visibleRecords.forEach { record ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 7.dp)) {
                    Column(Modifier.padding(11.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(record.signal.replace("_", " "), color = when (record.signal) {
                                "BULLISH_BIAS" -> Up
                                "BEARISH_BIAS" -> Down
                                else -> Gold
                            }, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Text(if (isEnglish) { if (record.evaluatedAt == null) "PENDING" else "EVALUATED" } else { if (record.evaluatedAt == null) "待评估" else "已评估" },
                                color = if (record.evaluatedAt == null) TextMuted else if (record.actualDirection == 2) Gold else Up, fontSize = 8.sp)
                        }
                        Spacer(Modifier.height(5.dp))
                        val recordIntervalMillis = when (record.interval) {
                            "5m" -> 300_000L
                            "15m" -> 900_000L
                            "1h" -> 3_600_000L
                            "4h" -> 14_400_000L
                            "1d" -> 86_400_000L
                            else -> 0L
                        }
                        val recordStart = record.sourceOpenTime + recordIntervalMillis - 1L
                        val recordExpiry = recordStart + recordIntervalMillis * record.horizon
                        val timelineFormat = java.text.SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                        Text((if (isEnglish) "Start " else "起点 ") + timelineFormat.format(java.util.Date(recordStart)) +
                            (if (isEnglish) " · target " else " · 预计评估 ") +
                            if (recordIntervalMillis > 0L) timelineFormat.format(java.util.Date(recordExpiry)) else "—",
                            color = TextMuted, fontSize = 9.sp)
                        Text((if (isEnglish) "Up " else "上涨 ") + String.format(Locale.US, "%.1f%%", record.probabilityUp * 100) +
                            (if (isEnglish) " · Down " else " · 下跌 ") + String.format(Locale.US, "%.1f%%", (1.0 - record.probabilityUp) * 100) +
                            (if (isEnglish) " · target " else " · 目标价 ") + "$" + formatPrice(record.expectedPrice) +
                            (record.actualReturn?.let { (if (isEnglish) " · actual " else " · 实际 ") + String.format(Locale.US, "%+.2f%%", it * 100) } ?: ""),
                            color = TextMain, fontSize = 10.sp)
                        Text((if (isEnglish) "Support " else "支撑 ") +
                            (record.supportPrice?.let { "$" + formatPrice(it) } ?: "—") +
                            (if (isEnglish) " · Resistance " else " · 压力 ") +
                            (record.resistancePrice?.let { "$" + formatPrice(it) } ?: "—") +
                            (if (isEnglish) " · target range " else " · 目标区间 ") +
                            "$" + formatPrice(record.lowerPrice) + " – $" + formatPrice(record.upperPrice),
                            color = TextMuted, fontSize = 9.sp)
                    }
                }
            }
        }
        if (hasMoreRecords || isLoadingMore) {
            OutlinedButton(onClick = onLoadMore, enabled = !isLoadingMore,
                modifier = Modifier.fillMaxWidth()) {
                if (isLoadingMore) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                else Text(if (isEnglish) "LOAD MORE HISTORY" else "加载更多历史记录", fontSize = 10.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(if (isEnglish) "Backtest assumptions: next-bar close entry; exit at the horizon close or earlier mark-price stop/liquidation event; configured position fraction and leverage; current entry/exit fee settings; a 4 bps assumed round-trip spread; and archived funding events settled in candle-event order. Isolated-margin loss caps, intrabar risk exits and optional maintenance tiers are modeled. Fee and net-funding totals are shown as percentages of starting equity. This remains a historical approximation, not an exact exchange or live-ledger replay: historical bid/ask spread and full market impact are unavailable." else "回测假设：下一根K线收盘入场；到达预测跨度或更早触发标记价格止损/强平时退出；使用当前仓位比例、杠杆、开平仓手续费设置、假设双边总价差4 bps及已存档资金费事件，并按K线事件顺序结算。已模拟逐仓亏损上限、盘中风险退出及可选维持保证金档位。手续费与净资金费按初始权益百分比展示。这仍是历史数据近似模拟，不等同于交易所撮合或实时账本逐事件回放；历史买卖价差不可得，4 bps是固定假设而非实测价差，完整市场冲击也未模拟。",
            color = TextMuted, fontSize = 10.sp, lineHeight = 15.sp)
        Text(if (isEnglish) "Only forecasts with an exact future candle match are evaluated. Missing candle intervals remain pending rather than being assigned a fabricated outcome." else "只有找到精确匹配的未来K线时才会评估预测。缺失K线区间会保持待评估，不会伪造结果。",
            color = TextMuted, fontSize = 10.sp, lineHeight = 15.sp, modifier = Modifier.padding(top = 7.dp))
        Spacer(Modifier.height(18.dp))
        Text(if (isEnglish) "Paper-trading fill history" else "模拟交易成交历史",
            color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Text(
            if (isEnglish) "Latest " + paperTrades.size + " fills loaded from the local ledger. Per-fill PnL is after that fill's fee; position-cycle funding is shown separately in the paper account summary."
            else "以下为本地账本最近 " + paperTrades.size + " 笔成交。逐笔盈亏已扣该笔手续费；资金费按完整持仓周期归集，并在模拟账户总览中单独显示。",
            color = TextMuted, fontSize = 9.sp, lineHeight = 14.sp
        )
        if (paperTrades.isEmpty()) {
            Text(if (isEnglish) "No paper fills recorded yet." else "暂无模拟成交记录。",
                color = TextMuted, fontSize = 10.sp, modifier = Modifier.padding(vertical = 8.dp))
        } else {
            paperTrades.forEach { trade ->
                Column(
                    Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(trade.symbol + " · " + trade.side,
                            color = if (trade.side == "BUY") Up else Down,
                            fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.weight(1f))
                        Text(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                            .format(java.util.Date(trade.createdAt)),
                            color = TextMuted, fontSize = 8.sp)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatPrice(trade.price) + " × " +
                            String.format(Locale.US, "%.6f", trade.quantity),
                            color = TextMuted, fontSize = 9.sp)
                        Text((if (isEnglish) "After-fee PnL " else "扣手续费后盈亏 ") +
                            String.format(Locale.US, "%+.3f", trade.realizedPnl - trade.fee),
                            color = TextMain, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Text((if (isEnglish) "Fee " else "手续费 ") +
                        String.format(Locale.US, "%.4f", trade.fee) +
                        (if (trade.signal.isBlank()) "" else " · " + trade.signal),
                        color = TextMuted, fontSize = 8.sp)
                }
                Spacer(Modifier.height(5.dp))
            }
        }
    }
}

@Composable
private fun SettingsPage(
    modifier: Modifier = Modifier,
    isEnglish: Boolean,
    onLanguageChange: (Boolean) -> Unit,
    symbol: String,
    interval: String,
    historyDays: Int,
    onHistoryDays: (Int) -> Unit,
    syncMessage: String?,
    derivativesMessage: String?,
    isDerivativesSyncing: Boolean,
    isHistorySyncing: Boolean,
    onSyncDerivatives: () -> Unit,
    onSyncHistory: () -> Unit
) {
    Column(modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(if (isEnglish) "SETTINGS" else "设置", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Spacer(Modifier.height(8.dp))
        Text(if (isEnglish) "App settings" else "应用设置", color = TextMain, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(14.dp))
        SettingRow(if (isEnglish) "Target device" else "目标设备", "ROG Phone 7 · Snapdragon 8 Gen 2")
        SettingRow(if (isEnglish) "Architecture" else "应用架构", "Native Android · Kotlin · Jetpack Compose")
        SettingRow(if (isEnglish) "Market source" else "行情来源", "Binance USDⓈ-M public REST API")
        SettingRow(if (isEnglish) "Storage" else "数据存储", "SQLiteOpenHelper · On-device")
        SettingRow(if (isEnglish) "Background refresh" else "后台刷新", if (isEnglish) "Network constrained · every 15 minutes" else "网络可用时 · 每 15 分钟")
        SettingRow(if (isEnglish) "Permissions" else "权限", if (isEnglish) "Internet only · no exchange API key" else "仅网络访问 · 不需要交易所 API 密钥")
        SettingRow(if (isEnglish) "Trading" else "交易权限", if (isEnglish) "Paper trading only · no real orders" else "仅虚拟模拟交易 · 不发送真实订单")
        Spacer(Modifier.height(16.dp))
        Text(if (isEnglish) "LANGUAGE" else "语言", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false to "简体中文", true to "English").forEach { (english, label) ->
                OutlinedButton(
                    onClick = { onLanguageChange(english) },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = if (isEnglish == english) Gold else TextMuted
                    ),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp, if (isEnglish == english) Gold else Stroke
                    )
                ) { Text(label) }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(if (isEnglish) "Historical market data" else "历史行情数据", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(if (isEnglish) "Download the selected history range for " + symbol + " · " + interval + ". Daily models need more history than intraday models." else "下载 " + symbol + " · " + interval + " 的指定历史行情。日线模型需要比日内模型更长的历史数据。",
            color = TextMuted, fontSize = 11.sp, lineHeight = 16.sp)
        Spacer(Modifier.height(8.dp))
        val historyOptions = if (interval == "1d") listOf(365, 730, 1095) else if (interval == "4h") listOf(180, 365, 730) else listOf(30, 90, 180, 365)
        LaunchedEffect(interval, historyDays) {
            if (historyDays !in historyOptions) onHistoryDays(historyOptions.first())
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            historyOptions.forEach { days ->
                Surface(onClick = { onHistoryDays(days) }, color = if (historyDays == days) Gold else Panel,
                    shape = RoundedCornerShape(6.dp)) {
                    Text(days.toString() + "d", Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        color = if (historyDays == days) Bg else TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = onSyncHistory, enabled = !isHistorySyncing, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Bg)) {
            if (isHistorySyncing) CircularProgressIndicator(Modifier.size(15.dp), color = Bg, strokeWidth = 2.dp)
            else Text(if (isEnglish) "SYNC " + historyDays + " DAYS" else "同步最近 " + historyDays + " 天行情", fontWeight = FontWeight.Bold)
        }
        if (syncMessage != null) {
            Spacer(Modifier.height(8.dp))
            Text(syncMessage, color = TextMuted, fontSize = 10.sp, lineHeight = 15.sp)
        }
        Spacer(Modifier.height(14.dp))
        Text(if (isEnglish) "Derivatives data" else "衍生品数据", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(if (isEnglish) "Download historical funding and 5-minute open-interest observations. Binance retention limits apply to open interest." else "下载历史资金费率和 5 分钟持仓量数据。持仓量历史数据受 Binance 保留期限限制。",
            color = TextMuted, fontSize = 11.sp, lineHeight = 16.sp)
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onSyncDerivatives, enabled = !isDerivativesSyncing, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Gold)) {
            if (isDerivativesSyncing) CircularProgressIndicator(Modifier.size(15.dp), color = Gold, strokeWidth = 2.dp)
            else Text(if (isEnglish) "SYNC FUNDING + OPEN INTEREST" else "同步资金费率与持仓量", fontWeight = FontWeight.Bold)
        }
        if (derivativesMessage != null) {
            Spacer(Modifier.height(8.dp))
            Text(derivativesMessage, color = TextMuted, fontSize = 10.sp, lineHeight = 15.sp)
        }
        Spacer(Modifier.height(12.dp))
        Text(if (isEnglish) "Market data and local models stay on this device. The app does not request trading credentials or place real orders." else "行情数据和本地模型保存在此设备上。应用不会索取交易凭证，也不会发送真实订单。",
            color = TextMuted, fontSize = 11.sp, lineHeight = 17.sp)
    }
}

@Composable
private fun SettingRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(label.uppercase(Locale.getDefault()), color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(value, color = TextMain, fontSize = 13.sp)
    }
    HorizontalDivider(color = Stroke)
}

private fun formatPrice(value: Double): String = NumberFormat.getNumberInstance(Locale.US).apply {
    maximumFractionDigits = if (value >= 1000) 2 else 4
    minimumFractionDigits = 2
}.format(value)

private fun compact(value: Double): String = when {
    value >= 1_000_000_000 -> String.format(Locale.US, "%.2fB", value / 1_000_000_000)
    value >= 1_000_000 -> String.format(Locale.US, "%.2fM", value / 1_000_000)
    value >= 1_000 -> String.format(Locale.US, "%.2fK", value / 1_000)
    else -> String.format(Locale.US, "%.2f", value)
}

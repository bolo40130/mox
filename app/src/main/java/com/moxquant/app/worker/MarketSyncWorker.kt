package com.moxquant.app.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.moxquant.app.data.LocalMarketStore
import com.moxquant.app.data.MarketApi
import com.moxquant.app.data.MarketRepository
import kotlinx.coroutines.CancellationException

class MarketSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            val repository = MarketRepository(MarketApi(), LocalMarketStore(applicationContext))
            for (symbol in listOf("BTCUSDT", "ETHUSDT")) {
                repository.refresh(symbol, "1h")
                // Funding is part of the virtual wallet ledger, so keep it current
                // independently of the user's one-time historical-data action.
                try {
                    repository.syncRecentFunding(symbol)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A funding endpoint outage must not discard the successful ticker refresh.
                    // The next periodic run will retry this incremental sync.
                }
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}

package io.theficos.ereader.queue

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.theficos.ereader.EReaderApp
import io.theficos.ereader.di.AppContainer
import io.theficos.ereader.notify.Notifier
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val RUN = "reading-queue"
private const val ALARM = "reading-queue-wakeup"

/** WorkManager receives no titles, credentials, account names or acquisition URLs. */
internal class ReadingQueues(private val container: AppContainer) {
    private val stores = mutableMapOf<String, QueueStore>()
    private val context = container.appContext
    private val work get() = WorkManager.getInstance(context)
    private val owner get() = container.highlightRepository.ownerScope
    private val lock = Mutex()
    private var lastPolicy: Pair<String, Boolean>? = null

    @Synchronized
    fun store(key: String): QueueStore = stores.getOrPut(key) {
        QueueStore(context, key, onChanged = {
            if (key == owner) refresh()
        }, onRemoved = { id ->
            container.appScope.launch {
                lock.withLock {
                    val name = queueTransferName(id)
                    container.bookDownloader.discardPartial(name)
                    File(container.booksDir, name).delete()
                }
            }
        })
    }

    fun start() {
        container.appScope.launch {
            container.highlightRepository.ownerScopes.distinctUntilChanged().collect {
                refresh(starting = true)
            }
        }
        // WorkManager wakes a queue held for Wi-Fi on an unmetered network only. A metered Wi-Fi
        // counts too, and can be noticed while the app is alive.
        container.appScope.launch {
            container.network.map { it?.second?.meteredWifi() == true }.distinctUntilChanged().filter { it }.collect {
                // Wait for a running drain: replacing its work would stop a download.
                lock.withLock { if (store(owner).state.value.wifiOnly) schedule(wifiReturned = true) }
            }
        }
    }

    // A recommendation can already be on this device even if it came without an identity.
    // Resolve locally before scheduling a network request, including when offline.
    private fun refresh(starting: Boolean = false) {
        container.appScope.launch {
            val store = store(owner)
            resolveLocal(store)
            schedule(starting = starting)
        }
    }

    private suspend fun resolveLocal(store: QueueStore) {
        val requests = store.state.value.items.filter {
            it.status == QueueStatus.PENDING && it.edition == null && !it.author.isNullOrBlank()
        }
        if (requests.isEmpty()) return
        val books = container.documentRepository.observeLibrary().first()
        for (request in requests) {
            val book = books.singleOrNull {
                it.identity.contentHash != null && request.matchesRecommendation(it.title, it.author, null) &&
                    File(it.localPath).isFile
            } ?: continue
            store.update(request, request.copy(hash = book.identity.contentHash, status = QueueStatus.READY))
        }
    }

    // One serial drain for immediate requests, one independent timer for the earliest retry.
    // Adding a book must never wait behind tomorrow's availability check.
    @Synchronized
    fun schedule(starting: Boolean = false, afterRun: Boolean = false, wifiReturned: Boolean = false) {
        val active = store(owner)
        val state = active.state.value
        val policy = active.owner to state.wifiOnly
        val changed = lastPolicy != null && lastPolicy != policy
        lastPolicy = policy
        val due = state.items.filter { it.automatic }.minOfOrNull { it.nextAttemptAt }
        if (state.paused || due == null) {
            if (!afterRun && !starting) work.cancelUniqueWork(RUN)
            if (!starting) work.cancelUniqueWork(ALARM)
            return
        }
        val delay = due - System.currentTimeMillis()
        if (delay > 0) {
            work.enqueueUniqueWork(ALARM, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<QueueWakeWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build())
        } else {
            val network = if (state.wifiOnly && !wifi()) NetworkType.UNMETERED else NetworkType.CONNECTED
            val request = OneTimeWorkRequestBuilder<ReadingQueueWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                .build()
            // Work held for Wi-Fi must not hold subsequent work after the policy changes.
            val mode = when {
                changed || wifiReturned -> ExistingWorkPolicy.REPLACE
                starting -> ExistingWorkPolicy.KEEP
                else -> ExistingWorkPolicy.APPEND_OR_REPLACE
            }
            work.enqueueUniqueWork(RUN, mode, request)
        }
    }

    private fun wifi(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            !manager.isActiveNetworkMetered
    }

    /** Works through what is due, then schedules the rest: the next retry, or the return of Wi-Fi. */
    suspend fun drain() = lock.withLock {
        val store = store(owner)
        resolveLocal(store)
        val account = container.credentialStore.getAccount()
        fun current() = owner == store.owner && container.credentialStore.getAccount() == account
        fun allowed() = current() && !store.state.value.paused && (!store.state.value.wifiOnly || wifi())
        val processor = QueueProcessor(store, ::allowed,
            search = { searchQueue(container, it) },
            download = { item, report ->
                downloadQueue(container, item, report) {
                    allowed() && store.state.value.items.any {
                        it.id == item.id && it.status == QueueStatus.DOWNLOADING && it.edition == item.edition
                    }
                }
            },
            notify = { Notifier.showQueueReady(context, it.id, it.title) },
        )
        while (current() && !store.state.value.paused) {
            val now = System.currentTimeMillis()
            val item = store.state.value.items.firstOrNull { it.automatic && it.nextAttemptAt <= now } ?: break
            if (!allowed()) break
            try {
                processor.process(item)
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
            }
        }
        schedule(afterRun = true)
    }
}

private fun NetworkCapabilities.meteredWifi() =
    hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)

class ReadingQueueWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        (applicationContext as EReaderApp).container.queues.drain()
        Result.success()
    }
}

class QueueWakeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as EReaderApp).container.queues.schedule()
        return Result.success()
    }
}

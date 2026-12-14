package com.sahl.messages

/** Snapshot of a conversation's rendered messages and metadata held in the in-memory LRU cache. */
data class CachedThread(
    val items: List<Any>,
    val hasMoreOlder: Boolean,
    val memberNames: Map<String, String> = emptyMap(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

/** Thread-safe LRU cache holding recently opened conversations for instant frame-1 rendering. */
class ThreadCache(private val maxThreads: Int = 15) {
    private val lock = Any()
    private val map = object : LinkedHashMap<Long, CachedThread>(maxThreads + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CachedThread>?): Boolean =
            size > maxThreads
    }

    fun contains(threadId: Long): Boolean {
        if (threadId <= 0L) return false
        synchronized(lock) { return map.containsKey(threadId) }
    }

    fun get(threadId: Long): CachedThread? {
        if (threadId <= 0L) return null
        synchronized(lock) { return map[threadId] }
    }

    fun put(threadId: Long, entry: CachedThread) {
        if (threadId <= 0L) return
        synchronized(lock) { map[threadId] = entry }
    }

    fun putIfAbsent(threadId: Long, entry: CachedThread): Boolean {
        if (threadId <= 0L) return false
        synchronized(lock) {
            if (map.containsKey(threadId)) return false
            map[threadId] = entry
            return true
        }
    }

    fun invalidate(threadId: Long) {
        if (threadId <= 0L) return
        synchronized(lock) { map.remove(threadId) }
    }

    fun clear() {
        synchronized(lock) { map.clear() }
    }

    fun size(): Int {
        synchronized(lock) { return map.size }
    }
}

/** Shared application-wide in-memory cache of the last 15 opened threads. */
object ThreadMemoryCache {
    private val cache = ThreadCache(36)

    fun contains(threadId: Long): Boolean = cache.contains(threadId)
    fun get(threadId: Long): CachedThread? = cache.get(threadId)
    fun put(threadId: Long, entry: CachedThread) = cache.put(threadId, entry)
    fun putIfAbsent(threadId: Long, entry: CachedThread): Boolean = cache.putIfAbsent(threadId, entry)
    fun invalidate(threadId: Long) = cache.invalidate(threadId)
    fun clear() = cache.clear()
    fun size(): Int = cache.size()
    internal fun cache(): ThreadCache = cache
}

/** Pre-warms the in-memory thread cache for top inbox conversations on a low-priority background thread. */
object ThreadPrewarmer {
    const val DEFAULT_MAX_THREADS = 10
    const val DEFAULT_MESSAGES_PER_THREAD = 40

    val executor: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "sahl-thread-prewarm").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    fun selectThreadsToWarm(
        threadIds: List<Long>,
        cache: ThreadCache,
        maxThreads: Int = DEFAULT_MAX_THREADS
    ): List<Long> {
        if (maxThreads <= 0 || threadIds.isEmpty()) return emptyList()
        val seen = HashSet<Long>(minOf(threadIds.size, maxThreads) * 2)
        val out = ArrayList<Long>(minOf(threadIds.size, maxThreads))
        for (tid in threadIds) {
            if (tid <= 0L || !seen.add(tid)) continue
            if (out.size >= maxThreads) break
            if (!cache.contains(tid)) out.add(tid)
        }
        return out
    }

    fun warmThreads(
        threadIds: List<Long>,
        cache: ThreadCache,
        isCancelled: () -> Boolean,
        maxThreads: Int = DEFAULT_MAX_THREADS,
        messagesPerThread: Int = DEFAULT_MESSAGES_PER_THREAD,
        loader: (threadId: Long, limit: Int) -> CachedThread?
    ): Int {
        if (isCancelled() || messagesPerThread <= 0) return 0
        val targets = selectThreadsToWarm(threadIds, cache, maxThreads)
        var warmed = 0
        for (tid in targets) {
            if (isCancelled()) break
            if (cache.contains(tid)) continue
            val entry = try {
                loader(tid, messagesPerThread)
            } catch (_: Throwable) {
                null
            }
            if (isCancelled()) break
            if (entry != null && cache.putIfAbsent(tid, entry)) {
                warmed++
            }
        }
        return warmed
    }
}

data class MergedPage(val items: List<Any>, val hasMoreOlder: Boolean)

data class MergedOlderResult(val merged: List<Any>, val addedCount: Int, val hasMoreOlder: Boolean)

/** Pure-Kotlin helpers for bounded SMS/MMS page merging, seamless refresh, and pagination boundaries. */
object ThreadPageMerger {
    const val INITIAL_PAGE_SIZE = 50
    const val OLDER_PAGE_SIZE = 50

    fun itemKey(item: Any): String = when (item) {
        is Msg -> "s:${item.id}"
        is MmsMsg -> "m:${item.id}"
        else -> "u:${System.identityHashCode(item)}"
    }

    fun itemDate(item: Any): Long = when (item) {
        is Msg -> item.date
        is MmsMsg -> item.date
        else -> 0L
    }

    private fun dedupeAndSortAsc(items: List<Any>): List<Any> {
        if (items.isEmpty()) return emptyList()
        val byKey = LinkedHashMap<String, Any>(items.size)
        for (item in items) {
            byKey[itemKey(item)] = item
        }
        return byKey.values.sortedWith(compareBy<Any> { itemDate(it) }.thenBy { itemKey(it) })
    }

    fun mergeInitialPage(
        sms: List<Msg>,
        smsHasMore: Boolean,
        mms: List<MmsMsg>,
        mmsHasMore: Boolean,
        pageSize: Int = INITIAL_PAGE_SIZE
    ): MergedPage {
        val sorted = dedupeAndSortAsc(sms + mms)
        if (sorted.size > pageSize) {
            return MergedPage(sorted.takeLast(pageSize), hasMoreOlder = true)
        }
        return MergedPage(sorted, hasMoreOlder = smsHasMore || mmsHasMore)
    }

    fun mergeOlderPage(
        existing: List<Any>,
        olderSms: List<Msg>,
        smsHasMore: Boolean,
        olderMms: List<MmsMsg>,
        mmsHasMore: Boolean,
        pageSize: Int = OLDER_PAGE_SIZE
    ): MergedOlderResult {
        val existingKeys = HashSet<String>(existing.size * 2)
        for (item in existing) existingKeys.add(itemKey(item))

        val candidates = ArrayList<Any>(olderSms.size + olderMms.size)
        for (m in olderSms) if ("s:${m.id}" !in existingKeys) candidates.add(m)
        for (m in olderMms) if ("m:${m.id}" !in existingKeys) candidates.add(m)

        val sorted = dedupeAndSortAsc(candidates)
        val page = if (sorted.size > pageSize) sorted.takeLast(pageSize) else sorted
        val hasMore = smsHasMore || mmsHasMore || (sorted.size > pageSize)
        return MergedOlderResult(
            merged = page + existing,
            addedCount = page.size,
            hasMoreOlder = hasMore
        )
    }

    fun mergeSmsFirstPass(
        existing: List<Any>,
        sms: List<Msg>,
        smsHasMore: Boolean,
        existingHasMore: Boolean,
        pageSize: Int = INITIAL_PAGE_SIZE
    ): MergedPage {
        if (existing.isEmpty()) {
            return mergeInitialPage(sms, smsHasMore, emptyList(), false, pageSize)
        }
        val existingMms = existing.filterIsInstance<MmsMsg>()
        val latest = mergeInitialPage(sms, smsHasMore, existingMms, false, pageSize)
        return mergeRefresh(existing, latest.items, existingHasMore, latest.hasMoreOlder)
    }

    fun mergeRefresh(
        existing: List<Any>,
        latestPage: List<Any>,
        existingHasMore: Boolean,
        latestHasMore: Boolean
    ): MergedPage {
        if (latestPage.isEmpty()) return MergedPage(emptyList(), false)
        if (existing.isEmpty()) return MergedPage(latestPage, latestHasMore)

        val oldestLatestDate = itemDate(latestPage.first())
        val latestKeys = HashSet<String>(latestPage.size * 2)
        for (item in latestPage) latestKeys.add(itemKey(item))

        val keptOlder = existing.filter { itemDate(it) < oldestLatestDate && itemKey(it) !in latestKeys }
        val combined = dedupeAndSortAsc(keptOlder + latestPage)
        val hasMore = if (keptOlder.isNotEmpty()) existingHasMore else latestHasMore
        return MergedPage(combined, hasMore)
    }

    fun hasContentChanged(oldList: List<Any>, newList: List<Any>): Boolean = oldList != newList

    fun oldestBoundaryForSms(items: List<Any>): Pair<Long?, Set<Long>> {
        var minDate: Long? = null
        for (item in items) {
            if (item is Msg) {
                if (minDate == null || item.date < minDate) minDate = item.date
            }
        }
        if (minDate == null) return null to emptySet()
        val ids = HashSet<Long>()
        for (item in items) {
            if (item is Msg && item.date == minDate) ids.add(item.id)
        }
        return minDate to ids
    }

    fun oldestBoundaryForMms(items: List<Any>): Pair<Long?, Set<Long>> {
        var minDate: Long? = null
        for (item in items) {
            if (item is MmsMsg) {
                if (minDate == null || item.date < minDate) minDate = item.date
            }
        }
        if (minDate == null) return null to emptySet()
        val minSec = minDate / 1000L
        val ids = HashSet<Long>()
        for (item in items) {
            if (item is MmsMsg && (item.date / 1000L) == minSec) ids.add(item.id)
        }
        return minDate to ids
    }
}

/**
 * Suppresses bulk ContentObserver callbacks triggered by our own deferred markAsRead() write,
 * while never ignoring specific row insert/update URIs (e.g., incoming SMS `content://sms/12345`).
 */
class SelfWriteObserverGuard(private val suppressWindowMs: Long = 800L) {
    private val lock = Any()
    private var inFlight = false
    private var suppressUntilMs = 0L

    fun beginSelfWrite(nowMs: Long) {
        synchronized(lock) {
            inFlight = true
            suppressUntilMs = maxOf(suppressUntilMs, nowMs + suppressWindowMs)
        }
    }

    fun finishSelfWrite(nowMs: Long, wroteChanges: Boolean) {
        synchronized(lock) {
            inFlight = false
            suppressUntilMs = if (wroteChanges) {
                maxOf(suppressUntilMs, nowMs + suppressWindowMs)
            } else {
                0L
            }
        }
    }

    fun shouldIgnoreObserverChange(nowMs: Long, uriString: String? = null): Boolean {
        if (uriString != null) {
            val tail = uriString.substringAfterLast('/')
            if (tail.isNotEmpty() && tail.all { it.isDigit() }) {
                return false
            }
        }
        synchronized(lock) {
            return inFlight || nowMs < suppressUntilMs
        }
    }

    fun reset() {
        synchronized(lock) {
            inFlight = false
            suppressUntilMs = 0L
        }
    }
}

/** Coordinates delayed loading spinner visibility so fast cold opens never flash and spinners always hide. */
class LoadingSpinnerController(private val delayMs: Long = SPINNER_DELAY_MS) {
    companion object {
        const val SPINNER_DELAY_MS = 350L
    }

    var isLoading: Boolean = false
        private set
    var isSpinnerVisible: Boolean = false
        private set

    fun onLoadStarted(hasVisibleMessages: Boolean): Long? {
        if (hasVisibleMessages) {
            isLoading = false
            isSpinnerVisible = false
            return null
        }
        isLoading = true
        return delayMs
    }

    fun onDelayElapsed(hasVisibleMessages: Boolean): Boolean {
        if (isLoading && !hasVisibleMessages) {
            isSpinnerVisible = true
            return true
        }
        isSpinnerVisible = false
        return false
    }

    fun onLoadFinished() {
        isLoading = false
        isSpinnerVisible = false
    }

    fun onLoadError() {
        onLoadFinished()
    }
}

/** Dedicated high-priority executor + tap-time prefetcher isolated from heavy inbox work on Sahl.io. */
object ThreadUrgentLoader {
    private data class InflightEntry(
        val future: java.util.concurrent.Future<Sms.SmsPage>,
        val startedAtMs: Long
    )

    val executor: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newFixedThreadPool(3) { r ->
        Thread(r, "sahl-thread-urgent").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY + 1
        }
    }

    private val inflight = java.util.concurrent.ConcurrentHashMap<Long, InflightEntry>()

    fun prefetchSms(
        context: android.content.Context,
        threadId: Long,
        limit: Int = ThreadPageMerger.INITIAL_PAGE_SIZE
    ) {
        if (threadId <= 0L || ThreadMemoryCache.contains(threadId)) return
        val now = System.currentTimeMillis()
        val existing = inflight[threadId]
        if (existing != null && !existing.future.isDone && now - existing.startedAtMs < 2000L) return
        val app = context.applicationContext
        val future = executor.submit<Sms.SmsPage> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE)
            } catch (_: Throwable) { }
            try {
                val page = Sms.messagesPage(app, threadId, limit)
                if (page.items.isNotEmpty()) {
                    ThreadMemoryCache.putIfAbsent(threadId, CachedThread(page.items, page.hasMore))
                }
                page
            } catch (_: Throwable) {
                Sms.SmsPage(emptyList(), false)
            }
        }
        inflight[threadId] = InflightEntry(future, now)
    }

    fun fetchSmsFirstPage(
        context: android.content.Context,
        threadId: Long,
        limit: Int = ThreadPageMerger.INITIAL_PAGE_SIZE
    ): Sms.SmsPage {
        val entry = inflight.remove(threadId)
        if (entry != null && System.currentTimeMillis() - entry.startedAtMs < 2000L) {
            try {
                return entry.future.get(1500L, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (_: Throwable) { }
        }
        return try {
            Sms.messagesPage(context.applicationContext, threadId, limit)
        } catch (_: Throwable) {
            Sms.SmsPage(emptyList(), false)
        }
    }
}

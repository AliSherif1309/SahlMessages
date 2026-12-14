package com.sahl.messages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadLoaderTest {

    private fun sms(id: Long, date: Long, body: String = "msg $id", read: Boolean = true): Msg =
        Msg(id = id, body = body, date = date, type = 1, read = read, subId = -1, status = -1)

    private fun mms(id: Long, dateMs: Long, text: String = "mms $id"): MmsMsg =
        MmsMsg(
            id = id,
            threadId = 42L,
            date = dateMs,
            box = 1,
            read = true,
            text = text,
            images = emptyList(),
            from = "92965",
            addresses = listOf("92965"),
            subId = -1
        )

    @Test
    fun mergeInitialPage_boundsToLatest50_andMergesSmsAndMmsChronologically() {
        val smsList = (1L..60L).map { i -> sms(i, i * 1000L) }
        val mmsList = listOf(mms(101L, 55_500L), mms(102L, 60_500L))

        val page = ThreadPageMerger.mergeInitialPage(
            sms = smsList,
            smsHasMore = true,
            mms = mmsList,
            mmsHasMore = false,
            pageSize = ThreadPageMerger.INITIAL_PAGE_SIZE
        )

        assertEquals(50, page.items.size)
        assertTrue(page.hasMoreOlder)
        assertEquals("s:13", ThreadPageMerger.itemKey(page.items.first()))
        assertEquals("m:102", ThreadPageMerger.itemKey(page.items.last()))
        for (i in 1 until page.items.size) {
            assertTrue(
                ThreadPageMerger.itemDate(page.items[i - 1]) <= ThreadPageMerger.itemDate(page.items[i])
            )
        }
    }

    @Test
    fun mergeOlderPage_prependsWithoutDuplicates_andUpdatesHasMore() {
        val existing = listOf<Any>(sms(5L, 5000L), mms(6L, 6000L), sms(7L, 7000L))
        val olderSms = listOf(sms(1L, 1000L), sms(2L, 2000L), sms(5L, 5000L))
        val olderMms = listOf(mms(3L, 3000L), mms(6L, 6000L))

        val res = ThreadPageMerger.mergeOlderPage(
            existing = existing,
            olderSms = olderSms,
            smsHasMore = false,
            olderMms = olderMms,
            mmsHasMore = false,
            pageSize = 50
        )

        assertEquals(3, res.addedCount)
        assertFalse(res.hasMoreOlder)
        assertEquals(
            listOf("s:1", "s:2", "m:3", "s:5", "m:6", "s:7"),
            res.merged.map { ThreadPageMerger.itemKey(it) }
        )
    }

    @Test
    fun mergeRefresh_preservesOlderPaginatedItems_whileUpdatingLatestWindow() {
        val existing = (1L..80L).map { i -> sms(i, i * 1000L) }
        val latestWindow = (31L..80L).map { i -> sms(i, i * 1000L) } + sms(81L, 81_000L)

        val refreshed = ThreadPageMerger.mergeRefresh(
            existing = existing,
            latestPage = latestWindow,
            existingHasMore = true,
            latestHasMore = true
        )

        assertEquals(81, refreshed.items.size)
        assertTrue(refreshed.hasMoreOlder)
        assertEquals("s:1", ThreadPageMerger.itemKey(refreshed.items.first()))
        assertEquals("s:81", ThreadPageMerger.itemKey(refreshed.items.last()))
        assertTrue(ThreadPageMerger.hasContentChanged(existing, refreshed.items))
        assertFalse(ThreadPageMerger.hasContentChanged(existing, existing.toList()))
    }

    @Test
    fun oldestBoundaryHelpers_captureTiedTimestampIds() {
        val items = listOf<Any>(
            sms(10L, 1000L),
            sms(11L, 1000L),
            sms(12L, 2000L),
            mms(20L, 1500L),
            mms(21L, 1900L),
            mms(22L, 3000L)
        )

        val (smsDate, smsIds) = ThreadPageMerger.oldestBoundaryForSms(items)
        assertEquals(1000L, smsDate)
        assertEquals(setOf(10L, 11L), smsIds)

        val (mmsDate, mmsIds) = ThreadPageMerger.oldestBoundaryForMms(items)
        assertEquals(1500L, mmsDate)
        assertEquals(setOf(20L, 21L), mmsIds)
    }

    @Test
    fun threadCache_hitsAndEvictsLeastRecentlyUsedBeyond15() {
        val cache = ThreadCache(15)
        assertNull(cache.get(0L))
        assertNull(cache.get(999L))

        for (tid in 1L..15L) {
            cache.put(tid, CachedThread(listOf(sms(tid, tid * 1000L)), hasMoreOlder = true))
        }
        assertEquals(15, cache.size())

        // Touch thread 1 so thread 2 becomes the least recently used.
        assertNotNull(cache.get(1L))
        cache.put(16L, CachedThread(listOf(sms(16L, 16_000L)), hasMoreOlder = false))

        assertEquals(15, cache.size())
        assertNotNull(cache.get(1L))
        assertNull(cache.get(2L))

        cache.invalidate(1L)
        assertNull(cache.get(1L))
        assertEquals(14, cache.size())
    }

    @Test
    fun observerGuard_suppressesSelfTriggeredBulkReload_butAllowsSpecificIncomingRow() {
        val guard = SelfWriteObserverGuard(suppressWindowMs = 800L)

        assertFalse(guard.shouldIgnoreObserverChange(1000L, "content://sms"))

        guard.beginSelfWrite(1000L)
        assertTrue(guard.shouldIgnoreObserverChange(1050L, "content://sms"))
        assertTrue(guard.shouldIgnoreObserverChange(1050L, null))
        assertFalse(guard.shouldIgnoreObserverChange(1050L, "content://sms/555"))

        guard.finishSelfWrite(1100L, wroteChanges = true)
        assertTrue(guard.shouldIgnoreObserverChange(1500L, "content://sms"))
        assertFalse(guard.shouldIgnoreObserverChange(1500L, "content://sms/556"))
        assertFalse(guard.shouldIgnoreObserverChange(1901L, "content://sms"))

        // When no rows were updated, suppression clears immediately.
        guard.beginSelfWrite(2000L)
        guard.finishSelfWrite(2050L, wroteChanges = false)
        assertFalse(guard.shouldIgnoreObserverChange(2051L, "content://sms"))
    }

    @Test
    fun threadPrewarmer_warmsTop10UncachedThreadsWith40Messages_andSkipsAlreadyCached() {
        val cache = ThreadCache(15)
        val existingEntry = CachedThread(listOf(sms(999L, 999_000L)), hasMoreOlder = false)
        cache.put(2L, existingEntry)

        val loadedCalls = ArrayList<Pair<Long, Int>>()
        val topThreads = (1L..10L).toList()

        val warmed = ThreadPrewarmer.warmThreads(
            threadIds = topThreads,
            cache = cache,
            isCancelled = { false }
        ) { tid, limit ->
            loadedCalls.add(tid to limit)
            CachedThread(listOf(sms(tid, tid * 1000L)), hasMoreOlder = true)
        }

        // Top 10 selected; thread 2 skipped because already cached -> 9 warmed.
        assertEquals(9, warmed)
        assertEquals(9, loadedCalls.size)
        assertTrue(loadedCalls.all { it.second == ThreadPrewarmer.DEFAULT_MESSAGES_PER_THREAD })
        assertFalse(loadedCalls.any { it.first == 2L })
        assertEquals(existingEntry, cache.get(2L))
        assertNotNull(cache.get(1L))
        assertNotNull(cache.get(10L))

        // Additional threads beyond top 10 cap are bounded by maxThreads = 10.
        val extraWarmed = ThreadPrewarmer.warmThreads(
            threadIds = (1L..14L).toList(),
            cache = cache,
            isCancelled = { false }
        ) { tid, _ ->
            CachedThread(listOf(sms(tid, tid * 1000L)), hasMoreOlder = true)
        }
        assertEquals(4, extraWarmed)
        assertNotNull(cache.get(14L))
    }

    @Test
    fun threadPrewarmer_respectsCancellation_andDoesNotOverwriteExistingCacheEntry() {
        val cache = ThreadCache(15)
        var cancelled = false
        val loadedIds = ArrayList<Long>()

        val warmed = ThreadPrewarmer.warmThreads(
            threadIds = listOf(10L, 20L, 30L),
            cache = cache,
            isCancelled = { cancelled },
            maxThreads = 10,
            messagesPerThread = 40
        ) { tid, _ ->
            loadedIds.add(tid)
            if (tid == 10L) {
                // Simulate concurrent user open putting a fuller entry before prewarmer finishes.
                cache.put(10L, CachedThread(listOf(sms(100L, 100_000L)), hasMoreOlder = false))
            }
            if (tid == 20L) {
                cancelled = true
            }
            CachedThread(listOf(sms(tid, tid * 1000L)), hasMoreOlder = true)
        }

        // Thread 10 was already populated concurrently; thread 20 was cancelled before put; thread 30 never ran.
        assertEquals(0, warmed)
        assertEquals(listOf(10L, 20L), loadedIds)
        assertEquals("s:100", ThreadPageMerger.itemKey(cache.get(10L)!!.items.single()))
        assertNull(cache.get(20L))
        assertNull(cache.get(30L))
    }

    @Test
    fun mergeSmsFirstPass_emitsSmsImmediatelyOnColdOpen_thenMergesAsyncMmsWithoutChurn() {
        val smsOnly = listOf(sms(1L, 1000L), sms(2L, 3000L))
        val firstPass = ThreadPageMerger.mergeSmsFirstPass(
            existing = emptyList(),
            sms = smsOnly,
            smsHasMore = true,
            existingHasMore = false
        )

        assertEquals(listOf("s:1", "s:2"), firstPass.items.map { ThreadPageMerger.itemKey(it) })
        assertTrue(firstPass.hasMoreOlder)

        // When MMS pass finds no MMS, merged page equals first pass (no UI churn).
        val noMmsFinal = ThreadPageMerger.mergeInitialPage(smsOnly, true, emptyList(), false)
        assertFalse(ThreadPageMerger.hasContentChanged(firstPass.items, noMmsFinal.items))

        // When MMS pass finds an MMS, it merges chronologically.
        val withMmsFinal = ThreadPageMerger.mergeInitialPage(
            smsOnly,
            true,
            listOf(mms(50L, 2000L)),
            false
        )
        assertTrue(ThreadPageMerger.hasContentChanged(firstPass.items, withMmsFinal.items))
        assertEquals(
            listOf("s:1", "m:50", "s:2"),
            withMmsFinal.items.map { ThreadPageMerger.itemKey(it) }
        )
    }

    @Test
    fun loadingSpinnerController_uses350msThreshold_suppressesWhenCached_andAlwaysHidesOnFinishOrError() {
        val controller = LoadingSpinnerController()
        assertEquals(350L, LoadingSpinnerController.SPINNER_DELAY_MS)

        // Cached messages visible: never schedule or show spinner.
        assertNull(controller.onLoadStarted(hasVisibleMessages = true))
        assertFalse(controller.isLoading)
        assertFalse(controller.isSpinnerVisible)
        assertFalse(controller.onDelayElapsed(hasVisibleMessages = true))

        // Cold open (no visible messages): schedule 350ms delay.
        assertEquals(350L, controller.onLoadStarted(hasVisibleMessages = false))
        assertTrue(controller.isLoading)
        assertFalse(controller.isSpinnerVisible)

        // If data arrives before 350ms, delayed callback must not show spinner.
        controller.onLoadFinished()
        assertFalse(controller.isLoading)
        assertFalse(controller.onDelayElapsed(hasVisibleMessages = false))
        assertFalse(controller.isSpinnerVisible)

        // Slow cold open (>350ms): spinner becomes visible, then guaranteed hidden on error.
        assertEquals(350L, controller.onLoadStarted(hasVisibleMessages = false))
        assertTrue(controller.onDelayElapsed(hasVisibleMessages = false))
        assertTrue(controller.isSpinnerVisible)
        controller.onLoadError()
        assertFalse(controller.isLoading)
        assertFalse(controller.isSpinnerVisible)
    }
}

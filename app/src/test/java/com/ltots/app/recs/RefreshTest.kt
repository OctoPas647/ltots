package com.ltots.app.recs

import com.ltots.app.data.attempt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** When Home asks for new rows: not in passing, not twice, not over and over while offline, and never half. */
class RefreshTest {
    private var now = 0L
    private val runs = AtomicInteger()
    private fun refresh(settle: Long = 0L) = Refresh("test", settleMs = settle, backoffMs = 1_000L, clock = { now })

    @Test fun aPageOnlyPassedThroughAsksForNothing() = runBlocking {
        val r = refresh(settle = 60_000)
        val page = launch(Dispatchers.Default) { r.run(force = false) { runs.incrementAndGet(); true } }
        delay(100)
        page.cancelAndJoin()
        assertEquals(0, runs.get())
        // Asked for by hand there's nothing to wait for.
        withTimeout(5_000) { r.run(force = true) { runs.incrementAndGet(); true } }
        assertEquals(1, runs.get())
    }

    @Test fun onceBegunItIsFinishedThoughThePageGoes() = runBlocking {
        val r = refresh()
        val begun = CompletableDeferred<Unit>(); val answer = CompletableDeferred<Unit>(); val saved = CompletableDeferred<Unit>()
        val page = launch(Dispatchers.Default) { r.run(force = false) { begun.complete(Unit); answer.await(); saved.complete(Unit); true } }
        withTimeout(5_000) { begun.await() }
        withTimeout(5_000) { page.cancelAndJoin() }
        assertFalse(saved.isCompleted)
        answer.complete(Unit)
        withTimeout(5_000) { saved.await() }
    }

    @Test fun everyoneAtOnceIsOne() = runBlocking {
        val r = refresh()
        val go = CompletableDeferred<Unit>()
        val all = List(6) { async(Dispatchers.Default) { r.run(force = it % 2 == 0) { runs.incrementAndGet(); go.await(); true } } }
        withTimeout(5_000) { while (runs.get() == 0) delay(5) }
        delay(100)
        go.complete(Unit)
        val mine = withTimeout(5_000) { all.awaitAll() }
        assertEquals(1, runs.get())
        assertEquals("one began it, the others waited for it", 1, mine.count { it })
    }

    @Test fun nothingToBeHadIsNotAskedForAgainForAWhile() = runBlocking {
        val r = refresh()
        r.run(force = false) { runs.incrementAndGet(); false }
        repeat(5) { r.run(force = false) { runs.incrementAndGet(); false } }
        assertEquals("each visit while offline", 1, runs.get())
        r.run(force = true) { runs.incrementAndGet(); false }
        assertEquals("by hand it's tried", 2, runs.get())
        now = 1_001
        r.run(force = false) { runs.incrementAndGet(); true }
        assertEquals("later on too", 3, runs.get())
        r.run(force = false) { runs.incrementAndGet(); true }
        assertEquals("and success holds nothing up", 4, runs.get())
        r.run(force = false) { runs.incrementAndGet(); false }
        r.forgetFailure() // another country, another account
        r.run(force = false) { runs.incrementAndGet(); true }
        assertEquals(6, runs.get())
    }

    @Test fun beingCancelledIsNotAFailureToCarryOnAfter() {
        assertThrows(CancellationException::class.java) { attempt { throw CancellationException("gone") } }
        assertTrue(attempt { error("offline") }.isFailure)
        assertEquals(3, attempt { 3 }.getOrNull())
        // None of the requests behind Home's rows is wrapped in something that swallows it.
        val root = listOf("src/main/java/com/ltots/app/recs", "app/src/main/java/com/ltots/app/recs").map { java.io.File(it) }.first { it.isDirectory }
        for (name in listOf("Recommender.kt", "Discover.kt")) {
            val build = java.io.File(root, name).readText().substringAfter("private suspend fun build(").substringBefore("// ---- ")
            assertTrue(name, "attempt {" in build)
            assertFalse("$name: runCatching around something that can be cancelled", "runCatching" in build)
        }
    }
}

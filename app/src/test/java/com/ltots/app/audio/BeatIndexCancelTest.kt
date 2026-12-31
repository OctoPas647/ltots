package com.ltots.app.audio

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Beats are worked out for the song whose cover is on screen, and for no other. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class BeatIndexCancelTest {
    @Test fun skippingOrLeavingDropsThem() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        BeatIndex.init(ctx)
        // Someone else's turn first, so that nothing asked for here can be over before it's looked at.
        val lock = BeatIndex::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(BeatIndex) as kotlinx.coroutines.sync.Mutex
        assertTrue(lock.tryLock())
        try {
            val a = Uri.parse("file:///a.ogg"); val b = Uri.parse("file:///b.ogg")
            BeatIndex.request(ctx, a)
            assertTrue(BeatIndex.isWorkingOn(a))
            BeatIndex.request(ctx, b) // the next song
            assertFalse(BeatIndex.isWorkingOn(a))
            assertTrue(BeatIndex.isWorkingOn(b))
            BeatIndex.cancel(a)
            assertTrue("the last song's page says goodbye late", BeatIndex.isWorkingOn(b))
            BeatIndex.cancel(b)
            assertFalse(BeatIndex.isWorkingOn(b))
            BeatIndex.request(ctx, b)
            assertTrue("and it can be asked for again", BeatIndex.isWorkingOn(b))
            BeatIndex.cancel(b)
        } finally {
            lock.unlock()
        }
    }
}

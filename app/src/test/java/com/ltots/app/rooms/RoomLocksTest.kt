package com.ltots.app.rooms

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

/** The phone is only kept awake for a room while music goes through it, never for waiting. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class RoomLocksTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @After fun tearDown() = RoomService.stop(ctx)

    private fun awake(role: Rooms.Role, sending: Boolean = false, receiving: Boolean = false, rendering: Boolean = false, calibrating: Boolean = false) =
        Rooms.needsAwake(role, sending, receiving, rendering, calibrating)

    @Test fun onlyWithMusic() {
        assertFalse("waiting for a room", awake(Rooms.Role.NODE))
        assertFalse("its room is paused", awake(Rooms.Role.MAIN))
        assertTrue(awake(Rooms.Role.MAIN, sending = true))
        assertTrue(awake(Rooms.Role.NODE, receiving = true))
        assertTrue("what's left still plays", awake(Rooms.Role.NODE, rendering = true))
        assertTrue(awake(Rooms.Role.NODE, calibrating = true))
        assertFalse(awake(Rooms.Role.OFF, sending = true, receiving = true, rendering = true, calibrating = true))
    }

    @Test fun locksFollowTheMusic() {
        RoomService.setActivePlayback(ctx, true)
        assertFalse("not without a room", RoomService.holdsLocks)

        RoomService.start(ctx)
        val c = Robolectric.buildService(RoomService::class.java).create().startCommand(0, 1)
        assertFalse("available, nothing playing", RoomService.holdsLocks)

        RoomService.setActivePlayback(ctx, true)
        assertTrue(RoomService.holdsLocks)
        val lock = ShadowPowerManager.getLatestWakeLock()
        assertTrue(lock.isHeld)
        RoomService.setActivePlayback(ctx, true)
        assertTrue("asked again: the same one", ShadowPowerManager.getLatestWakeLock() === lock)

        RoomService.setActivePlayback(ctx, false)
        assertFalse(RoomService.holdsLocks)
        assertFalse(lock.isHeld)

        // Android's time limit: everything is let go and it stops.
        RoomService.setActivePlayback(ctx, true)
        val second = ShadowPowerManager.getLatestWakeLock()
        c.get().onTimeout(1, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        assertFalse(second.isHeld)
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        c.destroy()
    }
}

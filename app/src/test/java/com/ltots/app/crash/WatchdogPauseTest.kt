package com.ltots.app.crash

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Android pausing the whole app in the background (cached-app freezer) is not a freeze: the
 * watchdog thread oversleeps too, and that time is left out (the Nov 2026 false reports, e.g.
 * "froze 8263932 ms" with the main thread idle).
 */
class WatchdogPauseTest {
    @Test fun normalTicksCountNothingAsPaused() {
        assertEquals(0L, Watchdog.pausedPart(1_000))
        assertEquals(0L, Watchdog.pausedPart(1_400))
        assertEquals(0L, Watchdog.pausedPart(Watchdog.PAUSED_GAP_MS))
    }

    @Test fun anOversleptTickIsPausedTimeMinusOneTick() {
        assertEquals(24_806L, Watchdog.pausedPart(25_806))
        assertEquals(8_262_932L, Watchdog.pausedPart(8_263_932))
    }
}

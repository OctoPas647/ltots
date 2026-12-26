package com.ltots.app

import android.app.Application
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.data.AppVisibility
import com.ltots.app.playback.ScreenState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The real activity says when LToTS can be seen. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class ActivityVisibilityTest {
    @Test fun followsTheActivityAndTheScreen() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, com.ltots.app.playback.PlaybackService::class.java))
        ScreenState.setScreenOnForTest(true)
        assertFalse(AppVisibility.foreground.value)
        val activity = Robolectric.buildActivity(MainActivity::class.java).create()
        assertFalse(AppVisibility.foreground.value)
        activity.start()
        assertTrue(AppVisibility.foreground.value)
        ScreenState.setScreenOnForTest(false)
        assertFalse("locked with LToTS on top", AppVisibility.foreground.value)
        ScreenState.setScreenOnForTest(true)
        assertTrue(AppVisibility.foreground.value)
        activity.stop()
        assertFalse(AppVisibility.foreground.value)
        activity.destroy()
    }
}

package com.ltots.app.identify

import android.content.Context
import android.webkit.CookieManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.data.Store
import com.ltots.app.ytm.YtmAccount
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Signing in is noticed by itself, wherever in LToTS it happened, and signing out stays. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SignInRecogniseTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val cm get() = CookieManager.getInstance()

    private fun clean() {
        Platform.entries.forEach { Platforms.signOut(ctx, it); Platforms.setLeftByHand(ctx, it.name, false) }
        YtmAccount.signOut(); YtmAccount.signingIn(ctx)
        cm.removeAllCookies(null)
    }

    @Before fun setUp() { Store.init(ctx); clean() }
    @After fun tearDown() = clean()

    @Test fun anyRealSignInIsTakenUp() {
        assertEquals(emptyList<Platform>(), Platforms.recognise(ctx))
        // A visit leaves cookies too: that's no sign-in.
        cm.setCookie("https://www.instagram.com", "csrftoken=abc")
        assertEquals(emptyList<Platform>(), Platforms.recognise(ctx))

        val before = Platforms.changes.value
        cm.setCookie("https://www.instagram.com", "sessionid=1")
        assertTrue(Platform.INSTAGRAM in Platforms.recognise(ctx))
        assertTrue(Platforms.isSignedIn(ctx, Platform.INSTAGRAM))
        assertTrue("whoever shows it hears of it", Platforms.changes.value > before)
        assertFalse("only news", Platform.INSTAGRAM in Platforms.recognise(ctx))
    }

    @Test fun signedOutByHandStaysSignedOut() {
        cm.setCookie("https://www.instagram.com", "sessionid=1")
        Platforms.recognise(ctx)
        Platforms.signOut(ctx, Platform.INSTAGRAM)
        cm.setCookie("https://www.instagram.com", "sessionid=1") // the browser remembers it all the same
        assertFalse(Platform.INSTAGRAM in Platforms.recognise(ctx))
        // ...until it's signed in to again on purpose.
        assertTrue(Platforms.saveSignIn(ctx, Platform.INSTAGRAM))
        assertTrue(Platforms.isSignedIn(ctx, Platform.INSTAGRAM))
    }

    @Test fun youTubeMusicForHome() {
        assertFalse(YtmAccount.recognise(ctx))
        cm.setCookie("https://accounts.google.com", "SAPISID=g")
        assertTrue("Google, not YouTube yet", YtmAccount.googleOnly())
        cm.setCookie("https://music.youtube.com", "SAPISID=abc")
        assertFalse(YtmAccount.googleOnly())
        assertTrue(YtmAccount.recognise(ctx))
        assertTrue(YtmAccount.signedIn)
        YtmAccount.signOutByHand(ctx)
        cm.setCookie("https://music.youtube.com", "SAPISID=abc")
        assertFalse(YtmAccount.recognise(ctx))
    }
}

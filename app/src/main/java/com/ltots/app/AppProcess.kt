package com.ltots.app

import android.app.Application
import android.os.Build

/**
 * Which of LToTS's processes this is.
 *
 *  - **The main one** draws the screen and does everything heavy (Compose, downloads, the AI
 *    models). It plays nothing itself: [remoteAudio].
 *  - **`:playback`** ([isPlayback]) owns the player, its sound, Rooms and the sleep timer, and
 *    never loads anything of the screen. Android can end the main process while it plays on.
 *  - `:crash` shows a crash report.
 *
 * The desktop tests run everything in one process: there the main one plays as well.
 */
object AppProcess {
    const val PLAYBACK_SUFFIX = ":playback"

    /** For tests: pretend to be this process. */
    @Volatile internal var nameForTest: String? = null

    val name: String
        get() = nameForTest ?: runCatching { Application.getProcessName() }.getOrNull().orEmpty()

    /** This is the process that plays, with no screen. */
    val isPlayback: Boolean get() = name.endsWith(PLAYBACK_SUFFIX)

    /** The screen can live here, with what only it needs (looks, waveforms, beats, previews). */
    val hasUi: Boolean get() = !isPlayback

    /** The music plays in the other process; this one shows it and passes on what's asked. */
    val remoteAudio: Boolean get() = hasUi && (remoteForTest || Build.FINGERPRINT != "robolectric")

    /** For tests: two processes, as on a phone. */
    @Volatile internal var remoteForTest = false
}

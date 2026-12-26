package com.ltots.app.data

import com.ltots.app.playback.ScreenState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Whether LToTS's UI can be seen right now: its activity is started *and* the screen is on.
 *
 * Audio playback must continue in the background, but work that only feeds what's on screen
 * (the playing song's waveform) stops the moment this turns false. That's from
 * [com.ltots.app.MainActivity]'s onStart / onStop, and straight from the screen-off broadcast:
 * a phone that's locked with LToTS on top may only stop the activity a while later.
 *
 * It starts out false: a process started for a background job has no UI at all.
 */
object AppVisibility {
    private var started = false
    private val _foreground = MutableStateFlow(false)
    val foreground: StateFlow<Boolean> = _foreground

    init {
        ScreenState.addListener { _, _ -> update() }
    }

    /** The activity came to the front (true) or left it. */
    fun set(value: Boolean) {
        synchronized(this) { started = value }
        update()
    }

    private fun update() = synchronized(this) { _foreground.value = started && ScreenState.screenOn.value }
}

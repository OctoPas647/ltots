package com.ltots.app.data

import com.ltots.app.audio.EqState

/** Everything LToTS remembers about one song. Null fields fall back to the global defaults. */
data class SongProfile(
    val eq: EqState? = null,
    /** Pitch shift in cents (100 cents = 1 semitone). */
    val pitchCents: Int? = null,
    val speed: Float? = null,
    /** Speed and pitch linked like a record player. */
    val tape: Boolean? = null,
) {
    val isEmpty get() = eq == null && pitchCents == null && speed == null && tape == null
}

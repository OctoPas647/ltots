package com.ltots.app.platform

/**
 * The phone's monotonic clock in nanoseconds: the one its audio timestamps use (`System.nanoTime`
 * on Android, mach time on iOS), so the two can be compared.
 */
expect fun monotonicNanos(): Long

/** A lock for [withLock]. The thread holding it may take it again. */
internal expect class Lock()

/** Runs [block] with the lock held. */
internal expect inline fun <T> Lock.withLock(block: () -> T): T

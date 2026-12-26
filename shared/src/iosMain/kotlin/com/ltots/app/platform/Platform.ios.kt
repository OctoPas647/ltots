package com.ltots.app.platform

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSRecursiveLock
import platform.posix.CLOCK_UPTIME_RAW
import platform.posix.clock_gettime_nsec_np

// The same clock as mach_absolute_time, which AVAudioTime.hostTime counts in, in nanoseconds.
@OptIn(ExperimentalForeignApi::class)
actual fun monotonicNanos(): Long = clock_gettime_nsec_np(CLOCK_UPTIME_RAW.toUInt()).toLong()

internal actual class Lock {
    val lock = NSRecursiveLock()
}

internal actual inline fun <T> Lock.withLock(block: () -> T): T {
    lock.lock()
    try {
        return block()
    } finally {
        lock.unlock()
    }
}

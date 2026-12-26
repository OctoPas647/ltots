package com.ltots.app.platform

actual fun monotonicNanos(): Long = System.nanoTime()

internal actual class Lock

internal actual inline fun <T> Lock.withLock(block: () -> T): T = synchronized(this, block)

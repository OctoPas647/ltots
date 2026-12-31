package com.ltots.app.data

import kotlinx.coroutines.CancellationException

/**
 * [runCatching] for suspending code: being cancelled isn't a failure to carry on after, so it goes on up.
 * (Swallowed, a page that's gone keeps its dozens of requests going, and then takes "nothing" for the answer.)
 */
inline fun <T> attempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}

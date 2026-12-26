package com.wludy.rolithax.launcher.data.remote

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Response

internal suspend fun <T> Call.readCancellable(read: (Response) -> T): T = coroutineScope {
    val watcher = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!this@coroutineScope.isActive) this@readCancellable.cancel()
        }
    }
    try {
        ensureActive()
        execute().use(read)
    } finally {
        watcher.cancel()
        ensureActive()
    }
}

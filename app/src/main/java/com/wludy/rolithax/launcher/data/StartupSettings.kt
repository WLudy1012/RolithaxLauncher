package com.wludy.rolithax.launcher.data

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn

internal class StartupSettings(
    scope: CoroutineScope,
    source: Flow<AppSettings>,
    onReadError: (IOException) -> Unit,
) {
    private val waiting = MutableStateFlow(false)
    val readFailed = waiting.asStateFlow()
    val current = source.retryWhen { error, _ ->
        if (error !is IOException) return@retryWhen false
        onReadError(error)
        waiting.value = true
        waiting.first { !it }
        true
    }.stateIn(scope, SharingStarted.Eagerly, null)

    fun retry() {
        waiting.value = false
    }
}

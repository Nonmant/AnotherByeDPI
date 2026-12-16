package com.asterlike.zapret2ui.proxy

import kotlinx.coroutines.flow.MutableStateFlow

object TgProxyRuntime {
    @Volatile var ownerToken: Any? = null
    enum class State { STOPPED, STARTING, LISTENING, STOPPING }
    val state = MutableStateFlow(State.STOPPED)
    val stats = MutableStateFlow(TgProxyCore.Stats())
    val error = MutableStateFlow<String?>(null)
}

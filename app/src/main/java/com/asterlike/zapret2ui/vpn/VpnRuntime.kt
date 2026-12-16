package com.asterlike.zapret2ui.vpn

import kotlinx.coroutines.flow.MutableStateFlow

object VpnRuntime {
    enum class State { STOPPED, STARTING, RUNNING, STOPPING }
    val state = MutableStateFlow(State.STOPPED)
    val error = MutableStateFlow<String?>(null)
}

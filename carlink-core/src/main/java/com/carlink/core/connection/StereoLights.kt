package com.carlink.core.connection

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Fork: the stereo's headlights as night (true) or day, for CarLink's own windows (the floating
 * button and its panel): the same signal Android Auto and CarPlay follow ([HeadUnitSignals]). Null
 * when the stereo has no light signal. Main process.
 */
object StereoLights {
    private val state = MutableStateFlow<Boolean?>(null)
    val night: StateFlow<Boolean?> get() = state

    internal fun set(night: Boolean?) {
        state.value = night
    }
}

package com.aurawave.shared.playback.automix

actual object Automix {
    actual val isSupported = false
}

internal actual fun mixingLivePreview(onFocusLost: () -> Unit): MixingLivePreview = error("Mix is not available on iOS")

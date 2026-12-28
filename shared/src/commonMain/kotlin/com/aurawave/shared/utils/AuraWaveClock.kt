package com.aurawave.shared.utils

import kotlin.time.Clock

object AuraWaveClock {
    fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()
}

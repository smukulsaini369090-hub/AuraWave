package com.aurawave.android.playback

import com.aurawave.shared.equalizer.EqualizerConfiguration

internal data class AudioOffloadEligibility(
    val equalizer: EqualizerConfiguration,
    val normalizationGain: Float,
    val skipSilence: Boolean,
    val speed: Float,
    val pitch: Float,
    val crossfade: Boolean,
    val meterActive: Boolean,
    val audioResourceAvailable: Boolean,
    val outputFailed: Boolean = false,
    val pureDirectMode: Boolean = false,
    val studioDspEnabled: Boolean = false,
    val concertHallActive: Boolean = false,
    val crystalClarityActive: Boolean = false,
    val bs2bActive: Boolean = false,
    val soundBrainBridgeActive: Boolean = false,
    val embeddedMasteringActive: Boolean = false,
) {
    val canOffload: Boolean
        get() =
            audioResourceAvailable && !outputFailed &&
                !pureDirectMode && !studioDspEnabled && !concertHallActive && !crystalClarityActive && !bs2bActive &&
                !soundBrainBridgeActive && !embeddedMasteringActive &&
                equalizer.isIdentity &&
                normalizationGain <= 1f &&
                !skipSilence &&
                speed == 1f && pitch == 1f &&
                !crossfade && !meterActive
}

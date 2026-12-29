/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.playback

import com.aurawave.shared.audio.ActiveAudioRoute
import com.aurawave.shared.audio.AdvisorDeviceProfile
import com.aurawave.shared.audio.AudioModeSelection
import com.aurawave.shared.audio.AudioRouteCategory
import com.aurawave.shared.audio.DeviceSubType
import com.aurawave.shared.audio.ListeningTaste
import com.aurawave.shared.audio.SmartAudioAdvisor
import com.aurawave.shared.audio.SongAcousticProfile
import com.aurawave.shared.audio.audioModeSelectionFromDspModeId
import com.aurawave.shared.audio.toDspModeId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SmartAudioAdvisorTest {
    @Before
    fun resetAdvisor() {
        SmartAudioAdvisor.clearSessionStateForTest()
    }

    @Test
    fun classifiesAllSixDeviceProfiles() {
        assertEquals(
            AdvisorDeviceProfile.BLUETOOTH_SOUNDBAR,
            SmartAudioAdvisor.classifyDeviceProfile(
                ActiveAudioRoute(AudioRouteCategory.BLUETOOTH, "Aavante Bar 1800v2", subType = DeviceSubType.BT_SOUNDBAR_HIGH_CONF),
            ),
        )
        assertEquals(
            AdvisorDeviceProfile.TWS_EARBUDS,
            SmartAudioAdvisor.classifyDeviceProfile(
                ActiveAudioRoute(AudioRouteCategory.BLUETOOTH, "AirPods Pro", subType = DeviceSubType.BT_HEADPHONES),
            ),
        )
        assertEquals(
            AdvisorDeviceProfile.OVER_EAR_HEADPHONES,
            SmartAudioAdvisor.classifyDeviceProfile(
                ActiveAudioRoute(AudioRouteCategory.BLUETOOTH, "Sony WH-1000XM5", subType = DeviceSubType.BT_HEADPHONES),
            ),
        )
        assertEquals(
            AdvisorDeviceProfile.WIRED_OR_USB_DAC,
            SmartAudioAdvisor.classifyDeviceProfile(
                ActiveAudioRoute(AudioRouteCategory.USB_DAC, "USB DAC", subType = DeviceSubType.USB_DAC),
            ),
        )
        assertEquals(
            AdvisorDeviceProfile.CAR_AUDIO,
            SmartAudioAdvisor.classifyDeviceProfile(
                ActiveAudioRoute(AudioRouteCategory.CAR_AUTO, "Android Auto", subType = DeviceSubType.CAR_ANDROID_AUTO),
            ),
        )
        assertEquals(
            AdvisorDeviceProfile.PHONE_SPEAKER,
            SmartAudioAdvisor.classifyDeviceProfile(
                ActiveAudioRoute(AudioRouteCategory.SPEAKER, "Phone Speakers", subType = DeviceSubType.SPEAKER_STEREO),
            ),
        )
    }

    @Test
    fun triggersAfterObservationWindowAndRespectsDismissalCooldown() {
        val bar = ActiveAudioRoute(AudioRouteCategory.BLUETOOTH, "Aavante Bar 1800v2", subType = DeviceSubType.BT_SOUNDBAR_HIGH_CONF)
        var savedJson = ""

        assertNull(
            SmartAudioAdvisor.recordPlaybackObservation(
                route = bar,
                songId = "song1",
                songProfile = SongAcousticProfile.BASS_HEAVY,
                volumeFraction = 0.7f,
                deltaMs = 8_000L,
                storedJson = savedJson,
            ),
        )
        val suggestion =
            SmartAudioAdvisor.recordPlaybackObservation(
                route = bar,
                songId = "song1",
                songProfile = SongAcousticProfile.BASS_HEAVY,
                volumeFraction = 0.7f,
                deltaMs = 8_000L,
                storedJson = savedJson,
            )
        assertNotNull(suggestion)
        assertEquals(ListeningTaste.BASS_DRIVEN, suggestion!!.taste)
        assertEquals(AudioModeSelection.BASS, suggestion.recommendedMode)

        // First dismissal cools down current session and stores count=1.
        SmartAudioAdvisor.dismissSuggestion(bar.deviceKey, storedJson = savedJson, onPersistJson = { savedJson = it })
        assertNull(
            SmartAudioAdvisor.recordPlaybackObservation(
                route = bar,
                songId = "song2",
                songProfile = SongAcousticProfile.BASS_HEAVY,
                volumeFraction = 0.7f,
                deltaMs = 20_000L,
                storedJson = savedJson,
            ),
        )
        assertEquals(1, SmartAudioAdvisor.loadPrefs(savedJson)[bar.deviceKey]?.dismissals)

        // Simulate next session -> second dismissal unlocks "Don't ask for this device".
        SmartAudioAdvisor.clearSessionStateForTest()
        val second =
            SmartAudioAdvisor.recordPlaybackObservation(
                route = bar,
                songId = "song3",
                songProfile = SongAcousticProfile.STUDIO_BALANCED,
                volumeFraction = 0.6f,
                deltaMs = 16_000L,
                storedJson = savedJson,
            )
        assertNotNull(second)
        assertEquals(1, second!!.dismissalCount)
        SmartAudioAdvisor.dismissSuggestion(bar.deviceKey, neverAskAgain = true, storedJson = savedJson, onPersistJson = { savedJson = it })
        assertTrue(SmartAudioAdvisor.loadPrefs(savedJson)[bar.deviceKey]?.muted == true)

        SmartAudioAdvisor.clearSessionStateForTest()
        assertNull(
            SmartAudioAdvisor.recordPlaybackObservation(
                route = bar,
                songId = "song4",
                songProfile = SongAcousticProfile.STUDIO_BALANCED,
                volumeFraction = 0.6f,
                deltaMs = 30_000L,
                storedJson = savedJson,
            ),
        )
    }

    @Test
    fun approvesAndAutoAppliesOnReconnectPlusModeIdRoundTrip() {
        val bar = ActiveAudioRoute(AudioRouteCategory.BLUETOOTH, "Aavante Bar 1800v2", subType = DeviceSubType.BT_SOUNDBAR_HIGH_CONF)
        var savedJson = ""
        var engineEnabled = false
        var appliedMode: AudioModeSelection? = null

        val suggestion =
            SmartAudioAdvisor.recordPlaybackObservation(
                route = bar,
                songId = "t1",
                songProfile = SongAcousticProfile.STUDIO_BALANCED,
                volumeFraction = 0.65f,
                deltaMs = 16_000L,
                storedJson = savedJson,
            )!!
        assertEquals(AudioModeSelection.CRYSTAL, suggestion.recommendedMode)
        SmartAudioAdvisor.approveSuggestion(
            suggestion = suggestion,
            storedJson = savedJson,
            onPersistJson = { savedJson = it },
            onEnableEnhancedEngine = { engineEnabled = true },
            onApplyMode = { appliedMode = it },
        )
        assertTrue(engineEnabled)
        assertEquals(AudioModeSelection.CRYSTAL, appliedMode)

        // Simulate app restart & reconnect to same soundbar.
        SmartAudioAdvisor.clearSessionStateForTest()
        var autoApplied: AudioModeSelection? = null
        SmartAudioAdvisor.onRouteChanged(bar, storedJson = savedJson, onAutoApplyMode = { autoApplied = it })
        assertEquals(AudioModeSelection.CRYSTAL, autoApplied)
        assertEquals(AudioModeSelection.CRYSTAL, SmartAudioAdvisor.uiState.value.activeNotice?.mode)

        // Unified 0..6 modeId round-trip.
        AudioModeSelection.entries.forEach { mode ->
            assertEquals(mode, audioModeSelectionFromDspModeId(mode.toDspModeId()))
        }
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6), AudioModeSelection.entries.map { it.toDspModeId() })
    }
}

/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.playback

import com.aurawave.shared.audio.ActiveAudioRoute
import com.aurawave.shared.audio.AudioModeSelection
import com.aurawave.shared.audio.AudioRouteCategory
import com.aurawave.shared.audio.DEVICE_CLASS_BT_GENERIC
import com.aurawave.shared.audio.DEVICE_CLASS_CAR
import com.aurawave.shared.audio.DEVICE_CLASS_EARBUDS
import com.aurawave.shared.audio.DEVICE_CLASS_OVER_EAR
import com.aurawave.shared.audio.DEVICE_CLASS_PHONE_SPEAKER
import com.aurawave.shared.audio.DEVICE_CLASS_SOUNDBAR
import com.aurawave.shared.audio.DEVICE_CLASS_WIRED_DAC
import com.aurawave.shared.audio.DeviceSubType
import com.aurawave.shared.audio.audioModeSelectionFromDspModeId
import com.aurawave.shared.audio.classifyDeviceSubType
import com.aurawave.shared.audio.toDspModeId
import com.aurawave.shared.audio.toSoundBrainDeviceClassId
import org.junit.Assert.assertEquals
import org.junit.Test

class UniversalDeviceContextTest {
    @Test
    fun mapsAllSevenDeviceClassesUniversally() {
        assertEquals(
            DEVICE_CLASS_SOUNDBAR,
            ActiveAudioRoute(
                category = AudioRouteCategory.BLUETOOTH,
                label = "XYZ Bar 1800",
                subType = classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "XYZ Bar 1800"),
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_SOUNDBAR,
            ActiveAudioRoute(
                category = AudioRouteCategory.HOME_AUDIO,
                label = "Living Room ARC",
                subType = DeviceSubType.HOME_AUDIO_ARC,
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_EARBUDS,
            ActiveAudioRoute(
                category = AudioRouteCategory.BLUETOOTH,
                label = "OnePlus Buds 3",
                subType = classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "OnePlus Buds 3"),
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_EARBUDS,
            ActiveAudioRoute(
                category = AudioRouteCategory.BLUETOOTH,
                label = "JBL TWS Headphones",
                subType = classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "JBL TWS Headphones"),
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_OVER_EAR,
            ActiveAudioRoute(
                category = AudioRouteCategory.BLUETOOTH,
                label = "Sony WH-1000XM5",
                subType = classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "Sony WH-1000XM5"),
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_OVER_EAR,
            ActiveAudioRoute(
                category = AudioRouteCategory.BLUETOOTH,
                label = "Bose QC45",
                subType = classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "Bose QC45"),
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_OVER_EAR,
            ActiveAudioRoute(
                category = AudioRouteCategory.BLUETOOTH,
                label = "AirPods Max",
                subType = classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "AirPods Max"),
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_CAR,
            ActiveAudioRoute(
                category = AudioRouteCategory.CAR_AUTO,
                label = "Android Auto",
                subType = DeviceSubType.CAR_ANDROID_AUTO,
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_CAR,
            ActiveAudioRoute(
                category = AudioRouteCategory.BLUETOOTH,
                label = "Hyundai Car Audio",
                subType = classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "Hyundai Car Audio"),
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_WIRED_DAC,
            ActiveAudioRoute(
                category = AudioRouteCategory.USB_DAC,
                label = "USB-C DAC",
                subType = DeviceSubType.USB_DAC,
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_WIRED_DAC,
            ActiveAudioRoute(
                category = AudioRouteCategory.WIRED,
                label = "Wired Headphones",
                subType = DeviceSubType.WIRED_HEADPHONES,
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_PHONE_SPEAKER,
            ActiveAudioRoute(
                category = AudioRouteCategory.SPEAKER,
                label = "Speaker",
                subType = DeviceSubType.SPEAKER_STEREO,
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_PHONE_SPEAKER,
            ActiveAudioRoute(
                category = AudioRouteCategory.SPEAKER,
                label = "Mono Speaker",
                subType = DeviceSubType.SPEAKER_MONO,
            ).toSoundBrainDeviceClassId(),
        )
        assertEquals(
            DEVICE_CLASS_BT_GENERIC,
            ActiveAudioRoute(
                category = AudioRouteCategory.BLUETOOTH,
                label = "BT-Audio",
                subType = classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "BT-Audio"),
            ).toSoundBrainDeviceClassId(),
        )
    }

    @Test
    fun genericSoundbarMatchesAndUnknownBluetoothFallsBack() {
        assertEquals(
            DeviceSubType.BT_SOUNDBAR_HIGH_CONF,
            classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "XYZ Bar 1800"),
        )
        assertEquals(
            DeviceSubType.BT_SOUNDBAR_HIGH_CONF,
            classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "Generic Bar 600"),
        )
        assertEquals(
            DeviceSubType.BT_GENERIC,
            classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "BT-Audio"),
        )
        assertEquals(
            DeviceSubType.BT_GENERIC,
            classifyDeviceSubType(AudioRouteCategory.BLUETOOTH, "My Device"),
        )
        assertEquals(
            DEVICE_CLASS_BT_GENERIC,
            toSoundBrainDeviceClassId(DeviceSubType.BT_GENERIC, "My Device"),
        )
    }

    @Test
    fun dspModeIdRoundTripsZeroThroughSix() {
        val expectedOrder =
            listOf(
                AudioModeSelection.AUTO to 0,
                AudioModeSelection.CRYSTAL to 1,
                AudioModeSelection.PURE_DIRECT to 2,
                AudioModeSelection.CONCERT_HALL to 3,
                AudioModeSelection.VOCAL to 4,
                AudioModeSelection.BASS to 5,
                AudioModeSelection.FLAT to 6,
            )
        for ((mode, expectedId) in expectedOrder) {
            assertEquals(expectedId, mode.toDspModeId())
            assertEquals(mode, audioModeSelectionFromDspModeId(expectedId))
        }
        assertEquals(AudioModeSelection.AUTO, audioModeSelectionFromDspModeId(-1))
        assertEquals(AudioModeSelection.AUTO, audioModeSelectionFromDspModeId(99))
    }
}

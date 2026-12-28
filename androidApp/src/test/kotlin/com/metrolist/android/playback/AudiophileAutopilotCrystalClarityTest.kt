/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.playback

import com.metrolist.shared.audio.ActiveAudioRoute
import com.metrolist.shared.audio.AudioRouteCategory
import com.metrolist.shared.audio.AudiophileAutopilot
import com.metrolist.shared.audio.AudiophileAutopilotState
import com.metrolist.shared.audio.AutopilotDecision
import com.metrolist.shared.audio.ConcertHallParams
import com.metrolist.shared.audio.CrystalClarityParams
import com.metrolist.shared.audio.CrystalIntensity
import com.metrolist.shared.audio.DeviceAudioChoice
import com.metrolist.shared.audio.DeviceAudioMemoryStore
import com.metrolist.shared.audio.DeviceSubType
import com.metrolist.shared.audio.SongAcousticProfile
import com.metrolist.shared.settings.StudioDspPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiophileAutopilotCrystalClarityTest {
    private fun route(category: AudioRouteCategory): ActiveAudioRoute =
        ActiveAudioRoute(category = category, label = category.name, deviceKey = category.name)

    @Test
    fun carAndHomeAudioGiveTopMostAutoPriorityToCrystalClarity() {
        val car = AudiophileAutopilot.computeDecision(route(AudioRouteCategory.CAR_AUTO), SongAcousticProfile.STUDIO_BALANCED)
        assertTrue(car.crystalClarityParams.enabled)
        assertEquals(40f, car.crystalClarityParams.subSonicCutHz, 1e-4f)
        assertEquals(-2.7f, car.crystalClarityParams.mudCutDb, 1e-4f)
        assertEquals(3.06f, car.crystalClarityParams.midPresenceDb, 1e-4f)
        assertEquals(2.4f, car.crystalClarityParams.makeupDriveDb, 1e-4f)
        assertEquals(CrystalIntensity.STUDIO, car.crystalClarityParams.intensity)
        assertEquals(ConcertHallParams.DISABLED, car.concertHallParams)
        assertFalse(car.dspEnabled)
        assertFalse(car.pureDirect)

        val home = AudiophileAutopilot.computeDecision(route(AudioRouteCategory.HOME_AUDIO), SongAcousticProfile.STUDIO_BALANCED)
        assertTrue(home.crystalClarityParams.enabled)
        assertEquals(38f, home.crystalClarityParams.subSonicCutHz, 1e-4f)
        assertEquals(2.72f, home.crystalClarityParams.midPresenceDb, 1e-4f)
        assertEquals(2.34f, home.crystalClarityParams.airShelfDb, 1e-4f)
        assertEquals(2.2f, home.crystalClarityParams.makeupDriveDb, 1e-4f)
        assertEquals(CrystalClarityParams.WIRED_CEILING_DBTP, home.crystalClarityParams.truePeakCeilingDbtp, 1e-4f)
        assertEquals(ConcertHallParams.DISABLED, home.concertHallParams)
        assertFalse(home.dspEnabled)
        assertFalse(home.pureDirect)

        val btSoundbar =
            ActiveAudioRoute(
                category = AudioRouteCategory.BLUETOOTH,
                label = "Aavante Bar 1800v2",
                subType = DeviceSubType.BT_SOUNDBAR_HIGH_CONF,
            )
        val btParams = AudiophileAutopilot.resolveCrystalClarityParams(btSoundbar, SongAcousticProfile.STUDIO_BALANCED, AudiophileAutopilot.CRYSTAL_OVERRIDE_AUTO, isAutoMode = true, intensity = CrystalIntensity.EXTREME)
        assertTrue(btParams.enabled)
        assertEquals(CrystalClarityParams.BT_CEILING_DBTP, btParams.truePeakCeilingDbtp, 1e-4f)
        assertEquals(CrystalIntensity.EXTREME, btParams.intensity)

        val speakerParams = AudiophileAutopilot.resolveCrystalClarityParams(route(AudioRouteCategory.SPEAKER), SongAcousticProfile.STUDIO_BALANCED, AudiophileAutopilot.CRYSTAL_OVERRIDE_ON, isAutoMode = true, intensity = CrystalIntensity.STUDIO)
        assertEquals(70f, speakerParams.subSonicCutHz, 1e-4f)
        assertTrue(speakerParams.speakerExcursionGuard)

        var json = ""
        json = DeviceAudioMemoryStore.upsert(json, "BLUETOOTH:aavante bar 1800v2", DeviceAudioChoice.CRYSTAL_ON, CrystalIntensity.EXTREME)
        assertEquals(DeviceAudioChoice.CRYSTAL_ON, DeviceAudioMemoryStore.lookup(json, "BLUETOOTH:aavante bar 1800v2"))
        assertEquals(CrystalIntensity.EXTREME, DeviceAudioMemoryStore.lookupCrystalIntensity(json, "BLUETOOTH:aavante bar 1800v2"))
    }

    @Test
    fun explicitCrystalOnOverridesEveryRouteAndDisablesHallAndBitPerfect() {
        for (category in AudioRouteCategory.entries) {
            val decision =
                AudiophileAutopilot.computeDecision(
                    route = route(category),
                    songProfile = SongAcousticProfile.STUDIO_BALANCED,
                    crystalOverride = AudiophileAutopilot.CRYSTAL_OVERRIDE_ON,
                )
            assertTrue("Crystal ON must enable on $category", decision.crystalClarityParams.enabled)
            assertEquals("Hall must be disabled on $category", ConcertHallParams.DISABLED, decision.concertHallParams)
            assertFalse("Hardware DSP must be bypassed on $category", decision.dspEnabled)
            assertFalse("Pure Direct must yield on $category", decision.pureDirect)

            val state =
                AudiophileAutopilotState(
                    activeRoute = route(category),
                    decision = decision,
                    crystalClarityParams = decision.crystalClarityParams,
                )
            assertFalse("Bit-Perfect must be false while Crystal Clarity runs", state.isBitPerfectEligible)
        }
    }

    @Test
    fun explicitCrystalOffDisablesCarAndHomeAudioWithoutEnablingHall() {
        val carOff =
            AudiophileAutopilot.computeDecision(
                route = route(AudioRouteCategory.CAR_AUTO),
                songProfile = SongAcousticProfile.STUDIO_BALANCED,
                crystalOverride = AudiophileAutopilot.CRYSTAL_OVERRIDE_OFF,
            )
        assertFalse(carOff.crystalClarityParams.enabled)
        assertEquals(ConcertHallParams.DISABLED, carOff.concertHallParams)
        assertEquals(StudioDspPreset.CAR_CABIN, carOff.preset)
        assertTrue(carOff.dspEnabled)

        val homeOff =
            AudiophileAutopilot.computeDecision(
                route = route(AudioRouteCategory.HOME_AUDIO),
                songProfile = SongAcousticProfile.STUDIO_BALANCED,
                crystalOverride = AudiophileAutopilot.CRYSTAL_OVERRIDE_OFF,
            )
        assertFalse(homeOff.crystalClarityParams.enabled)
        assertEquals(ConcertHallParams.DISABLED, homeOff.concertHallParams)
        assertTrue(homeOff.pureDirect)
    }

    @Test
    fun podcastUsesGentleDriveAndManualConcertHallRemainsSelectable() {
        val podcastCar =
            AudiophileAutopilot.resolveCrystalClarityParams(
                route = route(AudioRouteCategory.CAR_AUTO),
                songProfile = SongAcousticProfile.PODCAST_SPEECH,
                crystalOverride = AudiophileAutopilot.CRYSTAL_OVERRIDE_AUTO,
                isAutoMode = true,
            )
        assertTrue(podcastCar.enabled)
        assertEquals(1.8f, podcastCar.makeupDriveDb, 1e-4f)

        val manualHallOnCar =
            AudiophileAutopilot.resolveConcertHallParams(
                route = route(AudioRouteCategory.CAR_AUTO),
                songProfile = SongAcousticProfile.STUDIO_BALANCED,
                pureDirect = false,
                dspEnabled = true,
                preset = StudioDspPreset.CONCERT_HALL,
                isAutoMode = false,
            )
        assertTrue(manualHallOnCar.enabled)
        assertEquals(0.14f, manualHallOnCar.wetMix, 1e-4f)

        val crystalInManualMode =
            AudiophileAutopilot.resolveCrystalClarityParams(
                route = route(AudioRouteCategory.CAR_AUTO),
                songProfile = SongAcousticProfile.STUDIO_BALANCED,
                crystalOverride = AudiophileAutopilot.CRYSTAL_OVERRIDE_AUTO,
                isAutoMode = false,
            )
        assertEquals(CrystalClarityParams.DISABLED, crystalInManualMode)

        // Verify USB Bit-Perfect still works when Crystal Clarity is OFF.
        val usbState =
            AudiophileAutopilotState(
                activeRoute = route(AudioRouteCategory.USB_DAC),
                decision = AutopilotDecision(pureDirect = true),
                crystalClarityParams = CrystalClarityParams.DISABLED,
            )
        assertTrue(usbState.isBitPerfectEligible)
    }
}

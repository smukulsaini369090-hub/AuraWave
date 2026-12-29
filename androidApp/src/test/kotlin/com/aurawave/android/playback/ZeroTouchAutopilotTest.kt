/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.aurawave.shared.audio.ActiveAudioRoute
import com.aurawave.shared.audio.AudioModeSelection
import com.aurawave.shared.audio.AudioRouteCategory
import com.aurawave.shared.audio.AudiophileAutopilot
import com.aurawave.shared.audio.Bs2bParams
import com.aurawave.shared.audio.ConcertHallParams
import com.aurawave.shared.audio.CrystalClarityParams
import com.aurawave.shared.audio.CrystalIntensity
import com.aurawave.shared.audio.DeviceAudioChoice
import com.aurawave.shared.audio.DeviceAudioMemoryStore
import com.aurawave.shared.audio.DeviceCalibrationStore
import com.aurawave.shared.audio.DeviceSubType
import com.aurawave.shared.audio.SavedDeviceEqBand
import com.aurawave.shared.audio.SavedDeviceEqProfile
import com.aurawave.shared.audio.SongAcousticProfile
import com.aurawave.shared.equalizer.AutoEqEntry
import com.aurawave.shared.equalizer.AutoEqModel
import com.aurawave.shared.equalizer.FilterType
import com.aurawave.shared.equalizer.matchExactAutoEqEntry
import com.aurawave.shared.model.ArtistTiny
import com.aurawave.shared.model.SongItem
import com.aurawave.shared.settings.Settings
import com.aurawave.shared.youtube.playback.PlaybackResource
import com.russhwolf.settings.MapSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/**
 * Deterministic verification suite for AuraWave v1.3.0 Zero-Touch Autopilot:
 *  - Default Auto startup state & clean 6-route switching matrix
 *  - Continuous BS.1770-4 LUFS adaptation across quiet / balanced / hot tracks & silence gate
 *  - Strict exact-match AutoEQ headphone lookup & rejection of generic/soundbar names
 *  - Backward compatibility with v1.2.x LRU-32 DataStore JSON payloads
 */
class ZeroTouchAutopilotTest {
    @Test
    fun freshDefaultBootsIntoAutoModeWithZeroManualSetup() {
        val state = AudiophileAutopilot.state.value
        assertTrue("Fresh default must enable Zero-Touch Autopilot", state.autopilotEnabled)
        assertFalse("Fresh default must not lock Pure Direct bypass", state.decision.pureDirect)
    }

    @Test
    fun sixDeviceClassesResolveExactCeilingsHpfsBs2bHallAndSavedRoomProfiles() {
        val roomEq =
            SavedDeviceEqProfile(
                name = "Room EQ",
                preampDb = -3.0,
                bands = listOf(SavedDeviceEqBand(frequencyHz = 110.0, gainDb = -4.5, q = 2.0, filterType = FilterType.PK)),
                source = "RoomCal",
            )
        val soundbarKey = "BLUETOOTH:aavante bar 1800v2"
        val memoryJson = DeviceAudioMemoryStore.upsertRoomEq("", soundbarKey, roomEq, enabled = true)

        // Verify saved LRU-32 Room EQ attaches automatically on soundbar reconnect.
        DeviceCalibrationStore.syncForDevice(soundbarKey, "Aavante Bar 1800v2", memoryJson)
        assertTrue(DeviceCalibrationStore.state.value.hasActiveCorrection)
        assertEquals(roomEq, DeviceCalibrationStore.state.value.roomEqProfile)
        assertNotNull(DeviceCalibrationStore.activeCompositeProfile())

        val phoneSpeaker = ActiveAudioRoute(AudioRouteCategory.SPEAKER, "Speaker", subType = DeviceSubType.SPEAKER_STEREO)
        val btSoundbar = ActiveAudioRoute(AudioRouteCategory.BLUETOOTH, "Aavante Bar 1800v2", soundbarKey, subType = DeviceSubType.BT_SOUNDBAR_HIGH_CONF)
        val btHeadphones = ActiveAudioRoute(AudioRouteCategory.BLUETOOTH, "Sony WH-1000XM5", subType = DeviceSubType.BT_HEADPHONES)
        val wiredHeadphones = ActiveAudioRoute(AudioRouteCategory.WIRED, "Wired", subType = DeviceSubType.WIRED_HEADPHONES)
        val usbDac = ActiveAudioRoute(AudioRouteCategory.USB_DAC, "USB DAC", subType = DeviceSubType.USB_DAC)
        val carAudio = ActiveAudioRoute(AudioRouteCategory.CAR_AUTO, "Android Auto", subType = DeviceSubType.CAR_ANDROID_AUTO)

        val dSpeaker = AudiophileAutopilot.computeDecision(phoneSpeaker, SongAcousticProfile.STUDIO_BALANCED)
        assertEquals(Bs2bParams.DISABLED, dSpeaker.bs2bParams)
        assertTrue(dSpeaker.concertHallParams.enabled)
        val speakerCrystal =
            AudiophileAutopilot.resolveCrystalClarityParams(
                phoneSpeaker,
                SongAcousticProfile.STUDIO_BALANCED,
                AudiophileAutopilot.CRYSTAL_OVERRIDE_ON,
                isAutoMode = true,
            )
        assertEquals(70f, speakerCrystal.subSonicCutHz, 1e-4f)
        assertTrue(speakerCrystal.speakerExcursionGuard)
        assertEquals(CrystalClarityParams.WIRED_CEILING_DBTP, speakerCrystal.truePeakCeilingDbtp, 1e-4f)

        val dBar = AudiophileAutopilot.computeDecision(btSoundbar, SongAcousticProfile.STUDIO_BALANCED)
        assertTrue(dBar.crystalClarityParams.enabled)
        assertEquals(CrystalClarityParams.BT_CEILING_DBTP, dBar.crystalClarityParams.truePeakCeilingDbtp, 1e-4f)
        assertEquals(ConcertHallParams.DISABLED, dBar.concertHallParams)
        assertEquals(Bs2bParams.DISABLED, dBar.bs2bParams)

        val dBtHp = AudiophileAutopilot.computeDecision(btHeadphones, SongAcousticProfile.STUDIO_BALANCED)
        assertFalse(dBtHp.crystalClarityParams.enabled)
        assertEquals(Bs2bParams.DISABLED, dBtHp.bs2bParams) // Hall is active in Auto -> BS2B hard-bypassed
        assertEquals(
            Bs2bParams.HEADPHONE_SUBTLE,
            AudiophileAutopilot.resolveBs2bParams(DeviceSubType.BT_HEADPHONES, pureDirect = false, concertHallActive = false, SongAcousticProfile.STUDIO_BALANCED),
        )

        val dWired = AudiophileAutopilot.computeDecision(wiredHeadphones, SongAcousticProfile.STUDIO_BALANCED)
        assertFalse(dWired.pureDirect)
        assertTrue(dWired.concertHallParams.enabled)
        assertEquals(
            Bs2bParams.HEADPHONE_SUBTLE,
            AudiophileAutopilot.resolveBs2bParams(DeviceSubType.WIRED_HEADPHONES, pureDirect = false, concertHallActive = false, SongAcousticProfile.STUDIO_BALANCED),
        )

        val dUsb = AudiophileAutopilot.computeDecision(usbDac, SongAcousticProfile.STUDIO_BALANCED)
        assertTrue(dUsb.pureDirect)
        assertEquals(ConcertHallParams.DISABLED, dUsb.concertHallParams)
        assertEquals(Bs2bParams.DISABLED, dUsb.bs2bParams)

        val dCar = AudiophileAutopilot.computeDecision(carAudio, SongAcousticProfile.STUDIO_BALANCED)
        assertTrue(dCar.crystalClarityParams.enabled)
        assertEquals(40f, dCar.crystalClarityParams.subSonicCutHz, 1e-4f)
        assertEquals(CrystalClarityParams.WIRED_CEILING_DBTP, dCar.crystalClarityParams.truePeakCeilingDbtp, 1e-4f)
        assertEquals(ConcertHallParams.DISABLED, dCar.concertHallParams)
        assertEquals(Bs2bParams.DISABLED, dCar.bs2bParams)
    }

    @Test
    fun continuousAdaptiveLufsHandlesQuietBalancedHotAndSilenceFreeze() {
        val rate = 48_000
        val frames = rate * 4
        val btParams =
            AudiophileAutopilot.resolveCrystalClarityParams(
                route = ActiveAudioRoute(AudioRouteCategory.BLUETOOTH, "Aavante Bar 1800v2", subType = DeviceSubType.BT_SOUNDBAR_HIGH_CONF),
                songProfile = SongAcousticProfile.STUDIO_BALANCED,
                crystalOverride = AudiophileAutopilot.CRYSTAL_OVERRIDE_ON,
                isAutoMode = true,
                intensity = CrystalIntensity.STUDIO,
            )

        // Quiet (-19 dBFS sine ~ -19 LUFS), balanced (-13 dBFS), hot (-7 dBFS)
        val quiet = runCrystal(btParams, rate, frames, amp = dbToLin(-19.0), expectedCeiling = CrystalClarityParams.BT_CEILING_LINEAR)
        val balanced = runCrystal(btParams, rate, frames, amp = dbToLin(-13.0), expectedCeiling = CrystalClarityParams.BT_CEILING_LINEAR)
        val hot = runCrystal(btParams, rate, frames, amp = dbToLin(-7.0), expectedCeiling = CrystalClarityParams.BT_CEILING_LINEAR)

        assertTrue("Quiet track must boost upward (${quiet.first} dB)", quiet.first > 0.5f)
        assertTrue("Hot track must pull drive down (${hot.first} dB)", hot.first < -1.0f)
        assertTrue("Adaptive trim must be monotonic quiet > balanced > hot", quiet.first > balanced.first && balanced.first > hot.first)
        assertTrue("Wired ceiling must enforce <= -0.3 dBTP", runCrystal(btParams.copy(truePeakCeilingDbtp = CrystalClarityParams.WIRED_CEILING_DBTP, ceilingLinear = CrystalClarityParams.MAX_CEILING_LINEAR), rate, rate * 2, amp = 1.2f, expectedCeiling = CrystalClarityParams.MAX_CEILING_LINEAR).second)

        // Silence below -55 LUFS freezes adaptation cleanly at 0 dB trim.
        val silenceTrim = runCrystal(btParams, rate, rate * 2, amp = dbToLin(-65.0), expectedCeiling = CrystalClarityParams.BT_CEILING_LINEAR).first
        assertEquals(0f, silenceTrim, 1e-4f)
    }

    @Test
    fun exactMatchAutoEqAcceptsVerifiedHeadphonesAndRejectsGenericOrSoundbars() {
        val models =
            listOf(
                AutoEqModel(
                    name = "Sony WH-1000XM5",
                    entries =
                        listOf(
                            AutoEqEntry("Sony WH-1000XM5", "rtings", "HMS II.3", "over-ear", "rtings/over-ear/Sony%20WH-1000XM5"),
                            AutoEqEntry("Sony WH-1000XM5", "oratory1990", "GRAS 45BC-10", "over-ear", "oratory1990/over-ear/Sony%20WH-1000XM5"),
                        ),
                ),
                AutoEqModel(
                    name = "Bose QuietComfort 45",
                    entries =
                        listOf(
                            AutoEqEntry("Bose QuietComfort 45", "crinacle", "GRAS 43AG-7", "over-ear", "crinacle/over-ear/Bose%20QuietComfort%2045"),
                        ),
                ),
            )

        // Exact matches (ignoring transport noise suffix like Hands-Free) pick preferred source.
        val xm5 = matchExactAutoEqEntry(DeviceSubType.BT_HEADPHONES, "Sony WH-1000XM5 Hands-Free", models)
        assertNotNull(xm5)
        assertEquals("oratory1990", xm5!!.source)

        val qc45 = matchExactAutoEqEntry(DeviceSubType.BT_HEADPHONES, "Bose QuietComfort 45 Stereo", models)
        assertNotNull(qc45)
        assertEquals("crinacle", qc45!!.source)

        // Strict rejections: non-headphone classes, soundbars, car units, generics, near-misses, short tokens.
        assertNull(matchExactAutoEqEntry(DeviceSubType.BT_SOUNDBAR_HIGH_CONF, "Aavante Bar 1800v2", models))
        assertNull(matchExactAutoEqEntry(DeviceSubType.BT_HEADPHONES, "Aavante Bar 1800v2", models))
        assertNull(matchExactAutoEqEntry(DeviceSubType.BT_CAR_HIGH_CONF, "Car Multimedia", models))
        assertNull(matchExactAutoEqEntry(DeviceSubType.BT_GENERIC, "BT Audio", models))
        assertNull(matchExactAutoEqEntry(DeviceSubType.BT_HEADPHONES, "Wireless Headphones", models))
        assertNull(matchExactAutoEqEntry(DeviceSubType.BT_HEADPHONES, "AirPods", models))
        assertNull(matchExactAutoEqEntry(DeviceSubType.BT_HEADPHONES, "XM5", models))
        assertNull(matchExactAutoEqEntry(DeviceSubType.BT_HEADPHONES, "Sony WH-1000XM4", models))
        assertNull(matchExactAutoEqEntry(DeviceSubType.WIRED_HEADPHONES, "Sony WH-1000XM5", models))
    }

    @Test
    fun legacyV12xDeviceMemoryJsonDeserializesCleanly() {
        val legacyJson =
            """[{"key":"BLUETOOTH:aavante bar 1800v2","choice":"CRYSTAL_ON","crystalIntensity":"EXTREME"},{"key":"BLUETOOTH:sony wh-1000xm5","choice":"AUTO"}]"""
        val entries = DeviceAudioMemoryStore.decode(legacyJson)
        assertEquals(2, entries.size)
        assertEquals(DeviceAudioChoice.CRYSTAL_ON, DeviceAudioMemoryStore.lookup(legacyJson, "BLUETOOTH:aavante bar 1800v2"))
        assertEquals(CrystalIntensity.EXTREME, DeviceAudioMemoryStore.lookupCrystalIntensity(legacyJson, "BLUETOOTH:aavante bar 1800v2"))
        assertEquals(DeviceAudioChoice.AUTO, DeviceAudioMemoryStore.lookup(legacyJson, "BLUETOOTH:sony wh-1000xm5"))
        assertTrue(DeviceAudioMemoryStore.lookupEntry(legacyJson, "BLUETOOTH:sony wh-1000xm5")!!.autoEqEnabled)
    }

    @Test
    fun classifySongSelectsSongSyncedVoicingProfilesAcrossGlobalAndIndianTracks() {
        fun song(
            title: String,
            artist: String = "Artist",
        ) = SongItem(
            id = title,
            title = title,
            thumbnail = null,
            artists = listOf(ArtistTiny(null, artist)),
            album = null,
        )

        val opusResource =
            PlaybackResource(
                videoId = "id",
                url = "https://example.invalid/audio",
                headers = emptyMap(),
                loudnessDb = null,
                expiresAt = null,
                mimeType = "audio/webm",
                sampleRate = 48_000,
            )
        val flacResource =
            opusResource.copy(
                mimeType = "audio/flac",
                codecs = "flac",
                sampleRate = 96_000,
                bitDepth = 24,
            )

        assertEquals(SongAcousticProfile.PODCAST_SPEECH, AudiophileAutopilot.classifySong(song("Morning News Podcast Ep 12"), opusResource))
        assertEquals(SongAcousticProfile.LIVE_ACOUSTIC, AudiophileAutopilot.classifySong(song("90s Lo-Fi Flute Meditation"), opusResource))
        assertEquals(SongAcousticProfile.LIVE_ACOUSTIC, AudiophileAutopilot.classifySong(song("Evening Aarti & Bhajan"), opusResource))
        assertEquals(SongAcousticProfile.LIVE_ACOUSTIC, AudiophileAutopilot.classifySong(song("Sitar & Tabla Unplugged"), opusResource))
        assertEquals(SongAcousticProfile.BASS_HEAVY, AudiophileAutopilot.classifySong(song("Dhol Bass Boosted Party Mix"), opusResource))
        assertEquals(SongAcousticProfile.BASS_HEAVY, AudiophileAutopilot.classifySong(song("Synthwave Club Remix"), opusResource))
        assertEquals(SongAcousticProfile.BASS_HEAVY, AudiophileAutopilot.classifySong(song("Afrobeat Boom Bap"), opusResource))
        assertEquals(SongAcousticProfile.LOSSLESS_MASTER, AudiophileAutopilot.classifySong(song("Midnight Drive"), flacResource))
        assertEquals(SongAcousticProfile.STUDIO_BALANCED, AudiophileAutopilot.classifySong(song("Midnight Drive"), opusResource))
    }

    @Test
    fun selectAudioModeSwitchesCleanlyAcrossAllSevenModesAndRestoresAuto() {
        val previousSettings = Settings.sharedOverrideForTest()
        Settings.replaceSharedForTest(Settings(MapSettings()))
        try {
            AudiophileAutopilot.updateRoute(
                ActiveAudioRoute(AudioRouteCategory.SPEAKER, "Speaker", subType = DeviceSubType.SPEAKER_STEREO),
            )
            AudiophileAutopilot.selectAudioMode(AudioModeSelection.AUTO)
            assertEquals(AudioModeSelection.AUTO, AudiophileAutopilot.currentAudioMode())

            AudiophileAutopilot.selectAudioMode(AudioModeSelection.PURE_DIRECT)
            assertEquals(AudioModeSelection.PURE_DIRECT, AudiophileAutopilot.currentAudioMode())
            assertTrue(AudiophileAutopilot.effectivePureDirect())

            AudiophileAutopilot.selectAudioMode(AudioModeSelection.CRYSTAL)
            assertEquals(AudioModeSelection.CRYSTAL, AudiophileAutopilot.currentAudioMode())
            assertTrue(AudiophileAutopilot.effectiveCrystalClarityParams().enabled)
            assertFalse(AudiophileAutopilot.effectiveConcertHallParams().enabled)

            AudiophileAutopilot.selectAudioMode(AudioModeSelection.CONCERT_HALL)
            assertEquals(AudioModeSelection.CONCERT_HALL, AudiophileAutopilot.currentAudioMode())
            assertTrue(AudiophileAutopilot.effectiveConcertHallParams().enabled)
            assertFalse(AudiophileAutopilot.effectiveCrystalClarityParams().enabled)

            AudiophileAutopilot.selectAudioMode(AudioModeSelection.VOCAL)
            assertEquals(AudioModeSelection.VOCAL, AudiophileAutopilot.currentAudioMode())

            AudiophileAutopilot.selectAudioMode(AudioModeSelection.BASS)
            assertEquals(AudioModeSelection.BASS, AudiophileAutopilot.currentAudioMode())

            AudiophileAutopilot.selectAudioMode(AudioModeSelection.FLAT)
            assertEquals(AudioModeSelection.FLAT, AudiophileAutopilot.currentAudioMode())
            assertFalse(AudiophileAutopilot.effectiveDspEnabled())
        } finally {
            AudiophileAutopilot.selectAudioMode(AudioModeSelection.AUTO)
            Settings.replaceSharedForTest(previousSettings)
        }
    }

    private fun runCrystal(
        params: CrystalClarityParams,
        rate: Int,
        frames: Int,
        amp: Float,
        expectedCeiling: Float,
    ): Pair<Float, Boolean> {
        val proc = CrystalClarityAudioProcessor()
        proc.updateParams(params)
        proc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        proc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val input = ByteBuffer.allocateDirect(frames * 8).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val s = (amp * sin(2.0 * PI * 1_000.0 * i / rate)).toFloat()
            input.putFloat(s)
            input.putFloat(s)
        }
        input.flip()
        proc.queueInput(input)
        var ceilingOk = true
        while (true) {
            val out = proc.output
            if (!out.hasRemaining()) break
            val fb = out.order(ByteOrder.nativeOrder()).asFloatBuffer()
            while (fb.hasRemaining()) {
                if (abs(fb.get()) > expectedCeiling + 1e-4f) ceilingOk = false
            }
            out.position(out.limit())
        }
        proc.queueEndOfStream()
        val snap = proc.lastTelemetry
        val trim = proc.adaptiveDriveTrimDb
        assertEquals(params.intensity, snap.intensity)
        proc.reset()
        return trim to ceilingOk
    }

    private fun dbToLin(db: Double): Float = 10.0.pow(db / 20.0).toFloat()
}

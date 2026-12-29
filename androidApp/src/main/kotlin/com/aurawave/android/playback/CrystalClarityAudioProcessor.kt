/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.playback

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.aurawave.android.BuildConfig
import com.aurawave.shared.audio.CrystalClarityParams
import com.aurawave.shared.audio.CrystalDspTelemetry
import com.aurawave.shared.audio.LufsLoudnessMeter
import com.aurawave.shared.audio.TruePeakFirEstimator
import com.aurawave.shared.audio.CrystalIntensity
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

private const val TAG = "CrystalDsp"
private const val MIN_SAMPLE_RATE = 8_000
private const val MAX_SAMPLE_RATE = 192_000
private const val BYPASS_EPSILON = 1e-6f
private const val DENORMAL_THRESHOLD = 1e-18f
private const val RAMP_DURATION_SECONDS = 0.025f
private const val INV_SQRT_2 = 0.7071067811865476
private const val AIR_SHELF_SLOPE = 0.85
private const val SIDE_AIR_SCALE = 0.65f

// Stage 2: Mono-track guard envelope (~150 ms) prevents differential M/S blow-up on mono tracks.
private const val MONO_GUARD_TAU_SECONDS = 0.15
private const val MONO_RATIO_LOW = 0.05f
private const val MONO_RATIO_SPAN = 0.15f
private const val MONO_VOCAL_LIFT_FLOOR = 0.35f

// Stage 3: Dual-stage upward vocal maximizer (strict -55 dBFS noise-floor gate).
private const val VOCAL_RMS_TAU_SECONDS = 0.08
private const val UPWARD_ATTACK_SECONDS = 0.020
private const val UPWARD_RELEASE_SECONDS = 0.220
private const val UPWARD_TARGET_DB = -10.0f
private const val UPWARD_RATIO_LIGHT = 0.20f
private const val UPWARD_RATIO_STUDIO = 0.30f
private const val UPWARD_RATIO_EXTREME = 0.52f
private const val UPWARD_BROADBAND_SHARE = 0.25f
private const val NOISE_GATE_FLOOR_DB = -55.0f
private const val NOISE_GATE_FULL_DB = -48.0f
private const val SILENCE_FREEZE_POWER = 3.1622777e-6f // 10^(-55 / 10)

// Slow 1.2s / BS.1770-4 Short-Term LUFS song-adaptive tracker + low-mid mud ratio tilt (frozen below -55 LUFS).
private const val ADAPTIVE_RMS_TAU_SECONDS = 1.2
private const val EXCURSION_TAU_SECONDS = 0.8
private const val ADAPTIVE_REF_RMS_DB = -13.0f
private const val ADAPTIVE_REF_LUFS = -10.5f // Matches -13 dBFS per-channel RMS (+3 dB stereo sum, K-weighted).
private const val ADAPTIVE_DRIVE_SLOPE = 0.50f
private const val ADAPTIVE_DRIVE_MIN_DB = -4.5f
private const val ADAPTIVE_DRIVE_MAX_DB = 2.0f
private const val ADAPTIVE_MUD_MIN_DB = -1.0f
private const val ADAPTIVE_MUD_MAX_DB = 0.5f
private const val ADAPTIVE_LOW_MID_HZ = 300.0
private const val EXCURSION_LOW_CENTER_HZ = 70.0
private const val EXCURSION_SPEAKER_CENTER_HZ = 95.0
private const val EXCURSION_Q = 1.2
private const val EXCURSION_THRESHOLD_DB = -16.0f
private const val EXCURSION_MAX_CUT_DB = 1.2f

// Stage 4: Dynamic harshness (3.4 kHz) & sibilance (6.8 kHz) split-band suppressors.
private const val HARSHNESS_CENTER_HZ = 3_400.0
private const val HARSHNESS_Q = 1.6
private const val HARSHNESS_THRESHOLD = 0.18f // ~ -14.9 dBFS band trigger
private const val HARSHNESS_ATTACK_SECONDS = 0.004
private const val HARSHNESS_RELEASE_SECONDS = 0.060
private const val HARSHNESS_RATIO_SLOPE = 0.55f

private const val DE_ESSER_CENTER_HZ = 6_800.0
private const val DE_ESSER_Q = 2.0
private const val DE_ESSER_THRESHOLD = 0.14f // ~ -17.1 dBFS band trigger
private const val DE_ESSER_ATTACK_SECONDS = 0.002
private const val DE_ESSER_RELEASE_SECONDS = 0.045
private const val DE_ESSER_RATIO_SLOPE = 0.65f

// Stage 6: True-peak lookahead brickwall limiter (Catmull-Rom cubic Hermite + monotonic deque).
private const val LIMITER_FAST_RELEASE_SECONDS = 0.015
private const val LIMITER_SLOW_RELEASE_SECONDS = 0.065
private const val LIMITER_SLOW_THRESHOLD_DB = 4.5f
private const val SOFT_CLIP_KNEE_RATIO = 0.94f
private const val PCM16_INV = 1f / 32768f
private const val PCM16_SCALE = 32767f

/**
 * Studio-grade 32-bit float Crystal Clarity v2 DSP (`BaseAudioProcessor`).
 *
 * 6-stage zero-reverb vocal-maximization & zero-clip loudness mastering topology:
 *  1. Device-aware sub-sonic Butterworth HPF (`25–90 Hz`) + low-mid mud scrubber (`160–300 Hz`).
 *  2. Phase-coherent 3-band Linkwitz-Riley (LR4 + matched AP2) crossover with Mid/Side vocal-core
 *     isolation (`220 Hz–4.5 kHz`) and continuous mono-track guard.
 *  3. Dual-stage upward vocal maximizer (strict `-55 dBFS` noise-floor gate) + slow 1.5s RMS
 *     song-adaptive trim + speaker excursion guard (`70/95 Hz`).
 *  4. Dynamic split-band harshness (`3.4 kHz`) & sibilance (`6.8 kHz`) suppressors.
 *  5. Bounded alias-safe presence (`3.1 kHz`) & air shelf (`10.5 kHz`).
 *  6. True-peak lookahead brickwall limiter (`3.0 ms` lazily allocated circular buffer,
 *     4-point Catmull-Rom inter-sample true-peak estimator, O(1) monotonic-deque gain window,
 *     `-1.0 dBTP` BT-safe / `-0.3 dBTP` wired ceiling).
 *
 * Zero heap allocations occur inside [queueInput] once lazily initialized.
 */
@OptIn(UnstableApi::class)
internal class CrystalClarityAudioProcessor : BaseAudioProcessor() {
    @Volatile
    private var targetParams: CrystalClarityParams = CrystalClarityParams.DISABLED

    @Volatile
    var processedFrames: Long = 0L
        private set

    @Volatile
    var bypassedFrames: Long = 0L
        private set

    @Volatile
    var bypassedForBridge: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            bridgeResetPending = true
        }

    @Volatile private var bridgeResetPending = false
    private var lastBypassState = false

    @Volatile
    var adaptiveDriveTrimDb: Float = 0f
        private set

    @Volatile
    var adaptiveMudTiltDb: Float = 0f
        private set

    @Volatile
    var speakerExcursionCutDb: Float = 0f
        private set

    @Volatile private var snapEnabled: Boolean = false
    @Volatile private var snapIntensity: CrystalIntensity = CrystalIntensity.STUDIO
    @Volatile private var snapVocalLiftDb: Float = 0f
    @Volatile private var snapDeEssDb: Float = 0f
    @Volatile private var snapHarshDb: Float = 0f
    @Volatile private var snapLimiterGrDb: Float = 0f
    @Volatile private var snapInRmsDbfs: Float = -96f
    @Volatile private var snapOutRmsDbfs: Float = -96f
    @Volatile private var snapCeilingDbtp: Float = CrystalClarityParams.WIRED_CEILING_DBTP
    @Volatile private var snapMonoGuard: Float = 0f
    @Volatile private var snapMomentaryLufs: Float = -96f
    @Volatile private var snapShortTermLufs: Float = -96f
    @Volatile private var snapTruePeakDbtp: Float = -96f

    /**
     * On-demand snapshot assembled strictly when queried (e.g. unit tests / debug diagnostics).
     * Zero heap allocations and zero StateFlow publishing occur on the production audio thread.
     */
    val lastTelemetry: CrystalDspTelemetry
        get() =
            CrystalDspTelemetry(
                enabled = snapEnabled,
                intensity = snapIntensity,
                processedFrames = processedFrames,
                vocalLiftDb = snapVocalLiftDb,
                dynamicDeEssDb = snapDeEssDb,
                harshnessCutDb = snapHarshDb,
                limiterGainReductionDb = snapLimiterGrDb,
                inputRmsDbfs = snapInRmsDbfs,
                outputRmsDbfs = snapOutRmsDbfs,
                peakCeilingDbtp = snapCeilingDbtp,
                monoGuardAmount = snapMonoGuard,
                momentaryLufs = snapMomentaryLufs,
                shortTermLufs = snapShortTermLufs,
                truePeakDbtp = snapTruePeakDbtp,
            )

    private var sampleRate = 0
    private var isFloatEncoding = false
    private var stateInitialized = false
    private var lastAppliedParams: CrystalClarityParams? = null
    private var lastPublishedEnabled = false
    private var lastPublishedIntensity: CrystalIntensity = CrystalIntensity.STUDIO

    private var mixRampStep = 0f
    private var smoothedMix = 0f
    private var monoGuardAlpha = 0f
    private var vocalRmsAlpha = 0f
    private var upwardAttackCoeff = 0f
    private var upwardReleaseCoeff = 0f
    private var harshAttackCoeff = 0f
    private var harshReleaseCoeff = 0f
    private var deEsserAttackCoeff = 0f
    private var deEsserReleaseCoeff = 0f
    private var limiterFastReleaseCoeff = 0f
    private var limiterSlowReleaseCoeff = 0f
    private var adaptiveAlpha = 0f
    private var excursionAlpha = 0f
    private var lowMidLpAlpha = 0f
    private var meterAlpha = 0f

    private var harshnessMaxCutDb = 0f
    private var deEsserMaxCutDb = 0f
    private var upwardCompMaxDb = 0f
    private var upwardRatio = UPWARD_RATIO_STUDIO
    private var midVocalLiftDb = 0f
    private var sideVocalDuckDb = 0f
    private var makeupLinear = 1f
    private var currentAdaptiveMakeupLinear = 1f
    private var ceilingLinear = CrystalClarityParams.MAX_CEILING_LINEAR
    private var ceilingDbtp = CrystalClarityParams.WIRED_CEILING_DBTP
    private var softClipKnee = CrystalClarityParams.MAX_CEILING_LINEAR * SOFT_CLIP_KNEE_RATIO
    private var adaptiveDynamicsEnabled = true
    private var speakerExcursionGuard = false

    // Stage 1: Sub-sonic Butterworth HPF + Mud scrubber peaking EQ (L/R).
    private var subB0 = 1f; private var subB1 = 0f; private var subB2 = 0f; private var subA1 = 0f; private var subA2 = 0f
    private var subZ1L = 0f; private var subZ2L = 0f; private var subZ1R = 0f; private var subZ2R = 0f

    private var mudB0 = 1f; private var mudB1 = 0f; private var mudB2 = 0f; private var mudA1 = 0f; private var mudA2 = 0f
    private var mudZ1L = 0f; private var mudZ2L = 0f; private var mudZ1R = 0f; private var mudZ2R = 0f

    // Stage 2: Phase-coherent 3-band LR4 crossover (f1 low/mid, f2 mid/high, matched AP2 on low band).
    private var lp1B0 = 1f; private var lp1B1 = 0f; private var lp1B2 = 0f; private var lp1A1 = 0f; private var lp1A2 = 0f
    private var hp1B0 = 1f; private var hp1B1 = 0f; private var hp1B2 = 0f; private var hp1A1 = 0f; private var hp1A2 = 0f
    private var lp2B0 = 1f; private var lp2B1 = 0f; private var lp2B2 = 0f; private var lp2A1 = 0f; private var lp2A2 = 0f
    private var hp2B0 = 1f; private var hp2B1 = 0f; private var hp2B2 = 0f; private var hp2A1 = 0f; private var hp2A2 = 0f
    private var ap2B0 = 1f; private var ap2B1 = 0f; private var ap2B2 = 0f; private var ap2A1 = 0f; private var ap2A2 = 0f

    // LR4 cascaded biquad states (L/R).
    private var lp1aZ1L = 0f; private var lp1aZ2L = 0f; private var lp1bZ1L = 0f; private var lp1bZ2L = 0f
    private var lp1aZ1R = 0f; private var lp1aZ2R = 0f; private var lp1bZ1R = 0f; private var lp1bZ2R = 0f
    private var hp1aZ1L = 0f; private var hp1aZ2L = 0f; private var hp1bZ1L = 0f; private var hp1bZ2L = 0f
    private var hp1aZ1R = 0f; private var hp1aZ2R = 0f; private var hp1bZ1R = 0f; private var hp1bZ2R = 0f
    private var lp2aZ1L = 0f; private var lp2aZ2L = 0f; private var lp2bZ1L = 0f; private var lp2bZ2L = 0f
    private var lp2aZ1R = 0f; private var lp2aZ2R = 0f; private var lp2bZ1R = 0f; private var lp2bZ2R = 0f
    private var hp2aZ1L = 0f; private var hp2aZ2L = 0f; private var hp2bZ1L = 0f; private var hp2bZ2L = 0f
    private var hp2aZ1R = 0f; private var hp2aZ2R = 0f; private var hp2bZ1R = 0f; private var hp2bZ2R = 0f
    private var ap2Z1L = 0f; private var ap2Z2L = 0f; private var ap2Z1R = 0f; private var ap2Z2R = 0f

    // Stage 2 mono-track guard + Stage 3 upward vocal maximizer state.
    private var guardMidPower = 0f
    private var guardSidePower = 0f
    private var currentMonoGuard = 0f
    private var vocalMidPower = 0f
    private var currentVocalUpDb = 0f
    private var currentVocalMidGainLinear = 1f
    private var currentVocalSideGainLinear = 1f
    private var currentBroadbandUpLinear = 1f

    // Stage 4: Harshness (3.4 kHz) & Sibilance (6.8 kHz) split-band suppressors.
    private var harshB0 = 0f; private var harshB1 = 0f; private var harshB2 = 0f; private var harshA1 = 0f; private var harshA2 = 0f
    private var harshZ1L = 0f; private var harshZ2L = 0f; private var harshZ1R = 0f; private var harshZ2R = 0f
    private var harshEnv = 0f
    private var currentHarshCutDb = 0f

    private var deB0 = 0f; private var deB1 = 0f; private var deB2 = 0f; private var deA1 = 0f; private var deA2 = 0f
    private var deZ1L = 0f; private var deZ2L = 0f; private var deZ1R = 0f; private var deZ2R = 0f
    private var deEnv = 0f
    private var currentDeEssCutDb = 0f

    // Stage 5: Mid/Side presence peaking EQ & air shelf.
    private var midPresB0 = 1f; private var midPresB1 = 0f; private var midPresB2 = 0f; private var midPresA1 = 0f; private var midPresA2 = 0f
    private var midPresZ1 = 0f; private var midPresZ2 = 0f
    private var midAirB0 = 1f; private var midAirB1 = 0f; private var midAirB2 = 0f; private var midAirA1 = 0f; private var midAirA2 = 0f
    private var midAirZ1 = 0f; private var midAirZ2 = 0f
    private var sidePresB0 = 1f; private var sidePresB1 = 0f; private var sidePresB2 = 0f; private var sidePresA1 = 0f; private var sidePresA2 = 0f
    private var sidePresZ1 = 0f; private var sidePresZ2 = 0f
    private var sideAirB0 = 1f; private var sideAirB1 = 0f; private var sideAirB2 = 0f; private var sideAirA1 = 0f; private var sideAirA2 = 0f
    private var sideAirZ1 = 0f; private var sideAirZ2 = 0f

    // Slow 1.5s RMS adaptive tracker & speaker excursion guard.
    private var slowRmsPower = 0f
    private var slowLowMidPower = 0f
    private var lowMidLpL = 0f
    private var lowMidLpR = 0f
    private var adaptivePowerInitialized = false
    private var currentDriveTrimDb = 0f
    private var currentMudTiltDb = 0f
    private var currentExcursionCutDb = 0f
    private var adaptiveUpdateCounter = 0
    private var currentMudTiltSubScale = 0f
    private var currentExcursionSubScale = 0f
    private var excB0 = 0f; private var excB1 = 0f; private var excB2 = 0f; private var excA1 = 0f; private var excA2 = 0f
    private var excZ1L = 0f; private var excZ2L = 0f; private var excZ1R = 0f; private var excZ2R = 0f
    private var excursionPower = 0f

    // Stage 6: Lazily allocated lookahead ring buffer + BS.1770-4 48-tap 4x FIR true-peak + O(1) monotonic deque.
    private val lufsMeter = LufsLoudnessMeter()
    private val truePeakEstimator = TruePeakFirEstimator()
    private var peakOutputTruePeakLinear = 0f
    private var lookaheadFrames = 0
    private var ringCapacity = 0
    private var wetRingL = FloatArray(0)
    private var wetRingR = FloatArray(0)
    private var dryRingL = FloatArray(0)
    private var dryRingR = FloatArray(0)
    private var reqGainRing = FloatArray(0)
    private var ringWriteIdx = 0
    private var ringReadIdx = 0
    private var ringFilled = 0
    private var dryPrimedMidStream = false
    private var dqGain = FloatArray(0)
    private var dqSeq = LongArray(0)
    private var dqHead = 0
    private var dqTail = 0
    private var seqCounter = 0L
    private var limiterGain = 1f
    private var peakLimiterGrDb = 0f

    // Stage 7: Throttled live telemetry meters (zero audio-thread allocations).
    private var meterInPower = 0f
    private var meterOutPower = 0f
    private var meterSampleCounter = 0
    private var meterPublishIntervalFrames = 4_800
    private var logSampleCounter = 0
    private var logIntervalFrames = 96_000
    private var ditherState = 0x51F15E3D

    fun updateParams(params: CrystalClarityParams) {
        val next = params.sanitized()
        val prev = targetParams
        targetParams = next
        if (prev.enabled != next.enabled || prev.intensity != next.intensity || prev.truePeakCeilingDbtp != next.truePeakCeilingDbtp) {
            logInfo(
                "updateParams enabled=${next.enabled} intensity=${next.intensity} ceil=${formatOneDec(next.truePeakCeilingDbtp)}dBTP sub=${next.subSonicCutHz.toInt()}Hz id=${System.identityHashCode(this)}",
            )
        }
    }

    fun diagnosticDetails(): Map<String, String> {
        val t = lastTelemetry
        val p = targetParams
        return mapOf(
            "crystalEnabled" to p.enabled.toString(),
            "crystalIntensity" to p.intensity.name,
            "crystalVocalLiftDb" to formatOneDec(t.vocalLiftDb),
            "crystalDeEssDb" to formatOneDec(t.dynamicDeEssDb),
            "crystalHarshDb" to formatOneDec(t.harshnessCutDb),
            "crystalLimiterGrDb" to formatOneDec(t.limiterGainReductionDb),
            "crystalCeilingDbtp" to formatOneDec(p.truePeakCeilingDbtp),
            "crystalInRmsDbfs" to formatOneDec(t.inputRmsDbfs),
            "crystalOutRmsDbfs" to formatOneDec(t.outputRmsDbfs),
            "crystalMomentaryLufs" to formatOneDec(t.momentaryLufs),
            "crystalShortTermLufs" to formatOneDec(t.shortTermLufs),
            "crystalTruePeakDbtp" to formatOneDec(t.truePeakDbtp),
            "crystalMonoGuard" to formatTwoDec(t.monoGuardAmount),
            "crystalDriveTrimDb" to formatOneDec(adaptiveDriveTrimDb),
            "crystalMudTiltDb" to formatOneDec(adaptiveMudTiltDb),
            "crystalExcursionCutDb" to formatOneDec(speakerExcursionCutDb),
            "crystalProcessedFrames" to processedFrames.toString(),
            "crystalBypassedFrames" to bypassedFrames.toString(),
            "crystalBridgeBypassed" to bypassedForBridge.toString(),
        )
    }

    fun currentEstimatedMemoryBytes(): Long {
        if (!stateInitialized) return 0L
        val arrayBytes =
            (
                wetRingL.size.toLong() +
                    wetRingR.size.toLong() +
                    dryRingL.size.toLong() +
                    dryRingR.size.toLong() +
                    reqGainRing.size.toLong() +
                    dqGain.size.toLong()
            ) * 4L + dqSeq.size.toLong() * 8L
        return BASE_SCALAR_STATE_BYTES + arrayBytes
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val validChannels = inputAudioFormat.channelCount == 2
        val validRate = inputAudioFormat.sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE
        val validEncoding =
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT ||
                inputAudioFormat.encoding == C.ENCODING_PCM_16BIT
        if (!validChannels || !validRate || !validEncoding) {
            logInfo(
                "onConfigure NOT_SET sr=${inputAudioFormat.sampleRate} ch=${inputAudioFormat.channelCount} enc=${inputAudioFormat.encoding} id=${System.identityHashCode(this)}",
            )
            return AudioProcessor.AudioFormat.NOT_SET
        }
        logInfo(
            "onConfigure OK sr=${inputAudioFormat.sampleRate} ch=${inputAudioFormat.channelCount} enc=${inputAudioFormat.encoding} enabled=${targetParams.enabled} id=${System.identityHashCode(this)}",
        )
        val newRate = inputAudioFormat.sampleRate
        val rateChanged = newRate != sampleRate
        sampleRate = newRate
        isFloatEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        mixRampStep = 1f / (RAMP_DURATION_SECONDS * sampleRate).coerceAtLeast(1f)
        monoGuardAlpha = exp(-1.0 / (MONO_GUARD_TAU_SECONDS * sampleRate)).toFloat()
        vocalRmsAlpha = exp(-1.0 / (VOCAL_RMS_TAU_SECONDS * sampleRate)).toFloat()
        upwardAttackCoeff = exp(-1.0 / (UPWARD_ATTACK_SECONDS * sampleRate)).toFloat()
        upwardReleaseCoeff = exp(-1.0 / (UPWARD_RELEASE_SECONDS * sampleRate)).toFloat()
        harshAttackCoeff = exp(-1.0 / (HARSHNESS_ATTACK_SECONDS * sampleRate)).toFloat()
        harshReleaseCoeff = exp(-1.0 / (HARSHNESS_RELEASE_SECONDS * sampleRate)).toFloat()
        deEsserAttackCoeff = exp(-1.0 / (DE_ESSER_ATTACK_SECONDS * sampleRate)).toFloat()
        deEsserReleaseCoeff = exp(-1.0 / (DE_ESSER_RELEASE_SECONDS * sampleRate)).toFloat()
        limiterFastReleaseCoeff = exp(-1.0 / (LIMITER_FAST_RELEASE_SECONDS * sampleRate)).toFloat()
        limiterSlowReleaseCoeff = exp(-1.0 / (LIMITER_SLOW_RELEASE_SECONDS * sampleRate)).toFloat()
        adaptiveAlpha = exp(-1.0 / (ADAPTIVE_RMS_TAU_SECONDS * sampleRate)).toFloat()
        excursionAlpha = exp(-1.0 / (EXCURSION_TAU_SECONDS * sampleRate)).toFloat()
        lowMidLpAlpha = exp(-2.0 * PI * ADAPTIVE_LOW_MID_HZ / sampleRate).toFloat().coerceIn(0f, 0.999f)
        meterAlpha = exp(-1.0 / (0.12 * sampleRate)).toFloat()
        meterPublishIntervalFrames = (sampleRate / 10).coerceAtLeast(512)
        logIntervalFrames = (sampleRate * 2).coerceAtLeast(48_000)

        if (rateChanged || !stateInitialized) {
            lufsMeter.configure(newRate)
        }
        if (rateChanged) {
            stateInitialized = false
            lastAppliedParams = null
            releaseLookaheadBuffers()
            zeroFilterAndEnvelopeStates()
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remainingBytes = inputBuffer.remaining()
        if (remainingBytes == 0) return

        val pendingReset = bridgeResetPending
        if (pendingReset) bridgeResetPending = false
        val bridged = bypassedForBridge
        if (pendingReset || bridged != lastBypassState) {
            lastBypassState = bridged
            zeroFilterAndEnvelopeStates()
            smoothedMix = 0f
            dryPrimedMidStream = false
            lastAppliedParams = null
        }

        val frameBytes = if (isFloatEncoding) 8 else 4
        val target = targetParams
        if (bridged) {
            bypassedFrames += remainingBytes / frameBytes
            if (lastPublishedEnabled) {
                lastPublishedEnabled = false
                lastPublishedIntensity = target.intensity
                snapEnabled = false
                snapIntensity = target.intensity
                snapVocalLiftDb = 0f
                snapDeEssDb = 0f
                snapHarshDb = 0f
                snapLimiterGrDb = 0f
                snapInRmsDbfs = -96f
                snapOutRmsDbfs = -96f
                snapCeilingDbtp = target.truePeakCeilingDbtp
                snapMonoGuard = 0f
                snapMomentaryLufs = -96f
                snapShortTermLufs = -96f
                snapTruePeakDbtp = -96f
            }
            val output = replaceOutputBuffer(remainingBytes)
            output.order(inputBuffer.order())
            output.put(inputBuffer)
            output.flip()
            return
        }

        val targetMix = if (target.enabled) 1f else 0f

        // Bit-exact hard bypass when disabled and crossfade ramp has settled to zero.
        if (targetMix <= BYPASS_EPSILON && smoothedMix <= BYPASS_EPSILON && ringFilled == 0) {
            smoothedMix = 0f
            dryPrimedMidStream = false
            bypassedFrames += remainingBytes / frameBytes
            if (lastPublishedEnabled) {
                lastPublishedEnabled = false
                lastPublishedIntensity = target.intensity
                snapEnabled = false
                snapIntensity = target.intensity
                snapVocalLiftDb = 0f
                snapDeEssDb = 0f
                snapHarshDb = 0f
                snapLimiterGrDb = 0f
                snapInRmsDbfs = -96f
                snapOutRmsDbfs = -96f
                snapCeilingDbtp = target.truePeakCeilingDbtp
                snapMonoGuard = 0f
                snapMomentaryLufs = -96f
                snapShortTermLufs = -96f
                snapTruePeakDbtp = -96f
                if (BuildConfig.DEBUG) {
                    logInfo("Crystal OFF (bypass) intensity=${target.intensity} processed=$processedFrames")
                }
            }
            val output = replaceOutputBuffer(remainingBytes)
            output.order(inputBuffer.order())
            output.put(inputBuffer)
            output.flip()
            return
        }

        if (!stateInitialized) {
            allocateLookaheadBuffers(sampleRate)
            syncCoefficients(target, sampleRate)
            zeroFilterAndEnvelopeStates()
            smoothedMix = 0f
            dryPrimedMidStream = bypassedFrames > 0L
            stateInitialized = true
        } else if (lastAppliedParams != target) {
            val wasDisabled = lastAppliedParams?.enabled != true
            if (wasDisabled && target.enabled && ringFilled == 0) {
                dryPrimedMidStream = true
            }
            syncCoefficients(target, sampleRate)
        }

        val frameCount = remainingBytes / frameBytes
        if (frameCount <= 0) return
        processedFrames += frameCount

        val output = replaceOutputBuffer(frameCount * frameBytes)
        output.order(inputBuffer.order())
        var writtenFrames = 0

        for (frame in 0 until frameCount) {
            val dryL: Float
            val dryR: Float
            if (isFloatEncoding) {
                dryL = sanitizeFinite(inputBuffer.float)
                dryR = sanitizeFinite(inputBuffer.float)
            } else {
                dryL = inputBuffer.short * PCM16_INV
                dryR = inputBuffer.short * PCM16_INV
            }

            val inPower = 0.5f * (dryL * dryL + dryR * dryR)
            meterInPower = flushDenormal(meterAlpha * meterInPower + (1f - meterAlpha) * inPower)
            val isAboveSilenceFloor = inPower > SILENCE_FREEZE_POWER

            smoothedMix = rampLinear(smoothedMix, targetMix, mixRampStep)

            // Stage 1: Device-aware sub-sonic HPF + low-mid mud scrubber.
            val s1L = subB0 * dryL + subZ1L
            subZ1L = flushDenormal(subB1 * dryL - subA1 * s1L + subZ2L)
            subZ2L = flushDenormal(subB2 * dryL - subA2 * s1L)
            val s1R = subB0 * dryR + subZ1R
            subZ1R = flushDenormal(subB1 * dryR - subA1 * s1R + subZ2R)
            subZ2R = flushDenormal(subB2 * dryR - subA2 * s1R)

            val s2L = mudB0 * s1L + mudZ1L
            mudZ1L = flushDenormal(mudB1 * s1L - mudA1 * s2L + mudZ2L)
            mudZ2L = flushDenormal(mudB2 * s1L - mudA2 * s2L)
            val s2R = mudB0 * s1R + mudZ1R
            mudZ1R = flushDenormal(mudB1 * s1R - mudA1 * s2R + mudZ2R)
            mudZ2R = flushDenormal(mudB2 * s1R - mudA2 * s2R)

            // Stage 2: Phase-coherent 3-band LR4 crossover + matched AP2 on low band.
            val lp1aL = lp1B0 * s2L + lp1aZ1L
            lp1aZ1L = flushDenormal(lp1B1 * s2L - lp1A1 * lp1aL + lp1aZ2L)
            lp1aZ2L = flushDenormal(lp1B2 * s2L - lp1A2 * lp1aL)
            val lowRawL = lp1B0 * lp1aL + lp1bZ1L
            lp1bZ1L = flushDenormal(lp1B1 * lp1aL - lp1A1 * lowRawL + lp1bZ2L)
            lp1bZ2L = flushDenormal(lp1B2 * lp1aL - lp1A2 * lowRawL)

            val lp1aR = lp1B0 * s2R + lp1aZ1R
            lp1aZ1R = flushDenormal(lp1B1 * s2R - lp1A1 * lp1aR + lp1aZ2R)
            lp1aZ2R = flushDenormal(lp1B2 * s2R - lp1A2 * lp1aR)
            val lowRawR = lp1B0 * lp1aR + lp1bZ1R
            lp1bZ1R = flushDenormal(lp1B1 * lp1aR - lp1A1 * lowRawR + lp1bZ2R)
            lp1bZ2R = flushDenormal(lp1B2 * lp1aR - lp1A2 * lowRawR)

            val hp1aL = hp1B0 * s2L + hp1aZ1L
            hp1aZ1L = flushDenormal(hp1B1 * s2L - hp1A1 * hp1aL + hp1aZ2L)
            hp1aZ2L = flushDenormal(hp1B2 * s2L - hp1A2 * hp1aL)
            val hi1L = hp1B0 * hp1aL + hp1bZ1L
            hp1bZ1L = flushDenormal(hp1B1 * hp1aL - hp1A1 * hi1L + hp1bZ2L)
            hp1bZ2L = flushDenormal(hp1B2 * hp1aL - hp1A2 * hi1L)

            val hp1aR = hp1B0 * s2R + hp1aZ1R
            hp1aZ1R = flushDenormal(hp1B1 * s2R - hp1A1 * hp1aR + hp1aZ2R)
            hp1aZ2R = flushDenormal(hp1B2 * s2R - hp1A2 * hp1aR)
            val hi1R = hp1B0 * hp1aR + hp1bZ1R
            hp1bZ1R = flushDenormal(hp1B1 * hp1aR - hp1A1 * hi1R + hp1bZ2R)
            hp1bZ2R = flushDenormal(hp1B2 * hp1aR - hp1A2 * hi1R)

            // Phase-align Low band to match LP4(f2) + HP4(f2) == AP2(f2).
            val lowL = ap2B0 * lowRawL + ap2Z1L
            ap2Z1L = flushDenormal(ap2B1 * lowRawL - ap2A1 * lowL + ap2Z2L)
            ap2Z2L = flushDenormal(ap2B2 * lowRawL - ap2A2 * lowL)
            val lowR = ap2B0 * lowRawR + ap2Z1R
            ap2Z1R = flushDenormal(ap2B1 * lowRawR - ap2A1 * lowR + ap2Z2R)
            ap2Z2R = flushDenormal(ap2B2 * lowRawR - ap2A2 * lowR)

            val lp2aL = lp2B0 * hi1L + lp2aZ1L
            lp2aZ1L = flushDenormal(lp2B1 * hi1L - lp2A1 * lp2aL + lp2aZ2L)
            lp2aZ2L = flushDenormal(lp2B2 * hi1L - lp2A2 * lp2aL)
            val vocalRawL = lp2B0 * lp2aL + lp2bZ1L
            lp2bZ1L = flushDenormal(lp2B1 * lp2aL - lp2A1 * vocalRawL + lp2bZ2L)
            lp2bZ2L = flushDenormal(lp2B2 * lp2aL - lp2A2 * vocalRawL)

            val lp2aR = lp2B0 * hi1R + lp2aZ1R
            lp2aZ1R = flushDenormal(lp2B1 * hi1R - lp2A1 * lp2aR + lp2aZ2R)
            lp2aZ2R = flushDenormal(lp2B2 * hi1R - lp2A2 * lp2aR)
            val vocalRawR = lp2B0 * lp2aR + lp2bZ1R
            lp2bZ1R = flushDenormal(lp2B1 * lp2aR - lp2A1 * vocalRawR + lp2bZ2R)
            lp2bZ2R = flushDenormal(lp2B2 * lp2aR - lp2A2 * vocalRawR)

            val hp2aL = hp2B0 * hi1L + hp2aZ1L
            hp2aZ1L = flushDenormal(hp2B1 * hi1L - hp2A1 * hp2aL + hp2aZ2L)
            hp2aZ2L = flushDenormal(hp2B2 * hi1L - hp2A2 * hp2aL)
            val airL = hp2B0 * hp2aL + hp2bZ1L
            hp2bZ1L = flushDenormal(hp2B1 * hp2aL - hp2A1 * airL + hp2bZ2L)
            hp2bZ2L = flushDenormal(hp2B2 * hp2aL - hp2A2 * airL)

            val hp2aR = hp2B0 * hi1R + hp2aZ1R
            hp2aZ1R = flushDenormal(hp2B1 * hi1R - hp2A1 * hp2aR + hp2aZ2R)
            hp2aZ2R = flushDenormal(hp2B2 * hi1R - hp2A2 * hp2aR)
            val airR = hp2B0 * hp2aR + hp2bZ1R
            hp2bZ1R = flushDenormal(hp2B1 * hp2aR - hp2A1 * airR + hp2bZ2R)
            hp2bZ2R = flushDenormal(hp2B2 * hp2aR - hp2A2 * airR)

            // Vocal-core M/S isolation + continuous mono-track guard.
            val vMid = 0.5f * (vocalRawL + vocalRawR)
            val vSide = 0.5f * (vocalRawL - vocalRawR)
            val vMidPwr = vMid * vMid
            val vSidePwr = vSide * vSide
            if (isAboveSilenceFloor) {
                guardMidPower = flushDenormal(monoGuardAlpha * guardMidPower + (1f - monoGuardAlpha) * vMidPwr)
                guardSidePower = flushDenormal(monoGuardAlpha * guardSidePower + (1f - monoGuardAlpha) * vSidePwr)
                vocalMidPower = flushDenormal(vocalRmsAlpha * vocalMidPower + (1f - vocalRmsAlpha) * vMidPwr)
            } else {
                vocalMidPower = flushDenormal(vocalRmsAlpha * vocalMidPower)
            }

            // Stage 3: Vocal-core M/S lift + noise-gated upward vocal maximizer.
            val vMidOut = vMid * currentVocalMidGainLinear
            val vSideOut = vSide * currentVocalSideGainLinear
            var procL = lowL + (vMidOut + vSideOut) + airL
            var procR = lowR + (vMidOut - vSideOut) + airR

            // Stage 5 (EQ contour): Mid/Side presence peaking & alias-safe air shelf.
            val eqMidIn = 0.5f * (procL + procR)
            val eqSideIn = 0.5f * (procL - procR)
            val midP = midPresB0 * eqMidIn + midPresZ1
            midPresZ1 = flushDenormal(midPresB1 * eqMidIn - midPresA1 * midP + midPresZ2)
            midPresZ2 = flushDenormal(midPresB2 * eqMidIn - midPresA2 * midP)
            val midOut = midAirB0 * midP + midAirZ1
            midAirZ1 = flushDenormal(midAirB1 * midP - midAirA1 * midOut + midAirZ2)
            midAirZ2 = flushDenormal(midAirB2 * midP - midAirA2 * midOut)

            val sideP = sidePresB0 * eqSideIn + sidePresZ1
            sidePresZ1 = flushDenormal(sidePresB1 * eqSideIn - sidePresA1 * sideP + sidePresZ2)
            sidePresZ2 = flushDenormal(sidePresB2 * eqSideIn - sidePresA2 * sideP)
            val sideOut = sideAirB0 * sideP + sideAirZ1
            sideAirZ1 = flushDenormal(sideAirB1 * sideP - sideAirA1 * sideOut + sideAirZ2)
            sideAirZ2 = flushDenormal(sideAirB2 * sideP - sideAirA2 * sideOut)

            procL = midOut + sideOut
            procR = midOut - sideOut

            // Stage 4a: Dynamic harshness suppressor (3.4 kHz).
            if (harshnessMaxCutDb > 0f) {
                val hL = harshB0 * procL + harshZ1L
                harshZ1L = flushDenormal(harshB1 * procL - harshA1 * hL + harshZ2L)
                harshZ2L = flushDenormal(harshB2 * procL - harshA2 * hL)
                val hR = harshB0 * procR + harshZ1R
                harshZ1R = flushDenormal(harshB1 * procR - harshA1 * hR + harshZ2R)
                harshZ2R = flushDenormal(harshB2 * procR - harshA2 * hR)
                val hPeak = max(abs(hL), abs(hR))
                val hCoeff = if (hPeak > harshEnv) harshAttackCoeff else harshReleaseCoeff
                harshEnv = flushDenormal(hCoeff * harshEnv + (1f - hCoeff) * hPeak)
                if (harshEnv > HARSHNESS_THRESHOLD) {
                    val overDb = 20f * log10((harshEnv / HARSHNESS_THRESHOLD).coerceAtLeast(1f))
                    val cutDb = (overDb * HARSHNESS_RATIO_SLOPE).coerceIn(0f, harshnessMaxCutDb)
                    currentHarshCutDb = max(currentHarshCutDb * 0.999f, cutDb)
                    val subtract = 1f - 10.0.pow((-cutDb / 20f).toDouble()).toFloat()
                    procL -= hL * subtract
                    procR -= hR * subtract
                } else {
                    currentHarshCutDb *= 0.999f
                }
            } else {
                currentHarshCutDb = 0f
            }

            // Stage 4b: Dynamic sibilance de-esser (6.8 kHz).
            if (deEsserMaxCutDb > 0f) {
                val sibL = deB0 * procL + deZ1L
                deZ1L = flushDenormal(deB1 * procL - deA1 * sibL + deZ2L)
                deZ2L = flushDenormal(deB2 * procL - deA2 * sibL)
                val sibR = deB0 * procR + deZ1R
                deZ1R = flushDenormal(deB1 * procR - deA1 * sibR + deZ2R)
                deZ2R = flushDenormal(deB2 * procR - deA2 * sibR)
                val sibPeak = max(abs(sibL), abs(sibR))
                val dCoeff = if (sibPeak > deEnv) deEsserAttackCoeff else deEsserReleaseCoeff
                deEnv = flushDenormal(dCoeff * deEnv + (1f - dCoeff) * sibPeak)
                if (deEnv > DE_ESSER_THRESHOLD) {
                    val overDb = 20f * log10((deEnv / DE_ESSER_THRESHOLD).coerceAtLeast(1f))
                    val cutDb = (overDb * DE_ESSER_RATIO_SLOPE).coerceIn(0f, deEsserMaxCutDb)
                    currentDeEssCutDb = max(currentDeEssCutDb * 0.999f, cutDb)
                    val subtract = 1f - 10.0.pow((-cutDb / 20f).toDouble()).toFloat()
                    procL -= sibL * subtract
                    procR -= sibR * subtract
                } else {
                    currentDeEssCutDb *= 0.999f
                }
            } else {
                currentDeEssCutDb = 0f
            }

            // Slow 1.2s RMS + ITU-R BS.1770-4 K-weighted LUFS song-adaptive tracker + low-mid mud tilt.
            val procPower = 0.5f * (procL * procL + procR * procR)
            val procAboveFloor = procPower > SILENCE_FREEZE_POWER
            lufsMeter.processFrame(procL, procR)
            val oneMinusLp = 1f - lowMidLpAlpha
            lowMidLpL = flushDenormal(oneMinusLp * procL + lowMidLpAlpha * lowMidLpL)
            lowMidLpR = flushDenormal(oneMinusLp * procR + lowMidLpAlpha * lowMidLpR)

            if (adaptiveDynamicsEnabled && procAboveFloor) {
                val lowMidInstPower = 0.5f * (lowMidLpL * lowMidLpL + lowMidLpR * lowMidLpR)
                if (!adaptivePowerInitialized) {
                    slowRmsPower = procPower
                    slowLowMidPower = lowMidInstPower
                    adaptivePowerInitialized = true
                } else {
                    slowRmsPower = flushDenormal(adaptiveAlpha * slowRmsPower + (1f - adaptiveAlpha) * procPower)
                    slowLowMidPower = flushDenormal(adaptiveAlpha * slowLowMidPower + (1f - adaptiveAlpha) * lowMidInstPower)
                }
            }

            if (speakerExcursionGuard) {
                val subL = excB0 * procL + excZ1L
                excZ1L = flushDenormal(excB1 * procL - excA1 * subL + excZ2L)
                excZ2L = flushDenormal(excB2 * procL - excA2 * subL)
                val subR = excB0 * procR + excZ1R
                excZ1R = flushDenormal(excB1 * procR - excA1 * subR + excZ2R)
                excZ2R = flushDenormal(excB2 * procR - excA2 * subR)
                if (procAboveFloor) {
                    val subPower = 0.5f * (subL * subL + subR * subR)
                    excursionPower = flushDenormal(excursionAlpha * excursionPower + (1f - excursionAlpha) * subPower)
                }
                if (currentExcursionSubScale != 0f) {
                    procL -= subL * currentExcursionSubScale
                    procR -= subR * currentExcursionSubScale
                }
            }

            if (adaptiveDynamicsEnabled && currentMudTiltSubScale != 0f) {
                procL -= lowMidLpL * currentMudTiltSubScale
                procR -= lowMidLpR * currentMudTiltSubScale
            }

            adaptiveUpdateCounter++
            if (adaptiveUpdateCounter >= ADAPTIVE_UPDATE_INTERVAL_FRAMES) {
                adaptiveUpdateCounter = 0
                refreshAdaptiveTargets(inPower)
            }

            // Stage 6: Apply loudness makeup + broadband upward lift -> true-peak lookahead brickwall limiter.
            val totalMakeup =
                (if (adaptiveDynamicsEnabled) currentAdaptiveMakeupLinear else makeupLinear) *
                    currentBroadbandUpLinear
            val drivenL = sanitizeFinite(procL * totalMakeup)
            val drivenR = sanitizeFinite(procR * totalMakeup)

            val truePeak = truePeakEstimator.estimatePeak(drivenL, drivenR)
            val reqGain = if (truePeak > ceilingLinear && truePeak > 1e-6f) ceilingLinear / truePeak else 1f
            val estOutTruePeak = min(truePeak * min(limiterGain, reqGain), ceilingLinear)
            if (estOutTruePeak > peakOutputTruePeakLinear) {
                peakOutputTruePeakLinear = estOutTruePeak
            } else {
                peakOutputTruePeakLinear *= 0.99985f
            }

            // Record into O(1) monotonic deque for sliding-window minimum gain across lookaheadFrames.
            val seq = seqCounter++
            while (dqTail > dqHead && dqGain[dqTail - 1] >= reqGain) {
                dqTail--
            }
            if (dqTail < dqGain.size) {
                dqGain[dqTail] = reqGain
                dqSeq[dqTail] = seq
                dqTail++
            } else {
                compactDeque()
                dqGain[dqTail] = reqGain
                dqSeq[dqTail] = seq
                dqTail++
            }
            val expireBefore = seq - lookaheadFrames.toLong()
            while (dqHead < dqTail && dqSeq[dqHead] < expireBefore) {
                dqHead++
            }
            val windowMinGain = if (dqHead < dqTail) dqGain[dqHead] else reqGain

            if (windowMinGain < limiterGain) {
                // Instantaneous downward safety lock guarantees zero peak escape across lookahead window.
                limiterGain = windowMinGain
            } else {
                val curGrDb = if (limiterGain < 0.9999f) -20f * log10(limiterGain.coerceAtLeast(1e-5f)) else 0f
                val relCoeff =
                    if (curGrDb > LIMITER_SLOW_THRESHOLD_DB) limiterSlowReleaseCoeff else limiterFastReleaseCoeff
                limiterGain = relCoeff * limiterGain + (1f - relCoeff) * windowMinGain
            }
            val instantGrDb = if (limiterGain < 0.9999f) -20f * log10(limiterGain.coerceAtLeast(1e-5f)) else 0f
            peakLimiterGrDb = max(peakLimiterGrDb * 0.9995f, instantGrDb)

            if (lookaheadFrames == 0) {
                val wetL = clampCeiling(softLimit(drivenL * limiterGain))
                val wetR = clampCeiling(softLimit(drivenR * limiterGain))
                val outL = clampCeiling(dryL + (wetL - dryL) * smoothedMix)
                val outR = clampCeiling(dryR + (wetR - dryR) * smoothedMix)
                writeFrame(output, outL, outR, isFloatEncoding)
                writtenFrames++
                updateOutputMeter(outL, outR)
            } else {
                wetRingL[ringWriteIdx] = drivenL
                wetRingR[ringWriteIdx] = drivenR
                dryRingL[ringWriteIdx] = dryL
                dryRingR[ringWriteIdx] = dryR
                reqGainRing[ringWriteIdx] = reqGain
                ringWriteIdx = if (ringWriteIdx + 1 >= ringCapacity) 0 else ringWriteIdx + 1
                ringFilled++

                if (ringFilled > lookaheadFrames) {
                    val dWetL = wetRingL[ringReadIdx]
                    val dWetR = wetRingR[ringReadIdx]
                    val dDryL = dryRingL[ringReadIdx]
                    val dDryR = dryRingR[ringReadIdx]
                    val delayedReqGain = reqGainRing[ringReadIdx]
                    ringReadIdx = if (ringReadIdx + 1 >= ringCapacity) 0 else ringReadIdx + 1
                    ringFilled--

                    val safeGain = min(limiterGain, delayedReqGain)
                    val wetL = softLimit(dWetL * safeGain)
                    val wetR = softLimit(dWetR * safeGain)
                    val mixDryL = if (dryPrimedMidStream) dryL else dDryL
                    val mixDryR = if (dryPrimedMidStream) dryR else dDryR
                    // Protect hot (> ceiling) dry audio during the 25 ms enable/disable ramp so it never hard-clips.
                    val dryScale = if (max(abs(mixDryL), abs(mixDryR)) > ceilingLinear) safeGain else 1f
                    val safeDryL = mixDryL * dryScale
                    val safeDryR = mixDryR * dryScale
                    val outL = clampCeiling(safeDryL + (wetL - safeDryL) * smoothedMix)
                    val outR = clampCeiling(safeDryR + (wetR - safeDryR) * smoothedMix)
                    writeFrame(output, outL, outR, isFloatEncoding)
                    writtenFrames++
                    updateOutputMeter(outL, outR)
                    if (dryPrimedMidStream && targetMix <= BYPASS_EPSILON && smoothedMix <= BYPASS_EPSILON) {
                        resetRingState()
                    }
                } else if (dryPrimedMidStream) {
                    // Emit click-free dry frames while priming lookahead after a mid-stream toggle ON.
                    writeFrame(output, clampCeiling(dryL), clampCeiling(dryR), isFloatEncoding)
                    writtenFrames++
                    updateOutputMeter(dryL, dryR)
                }
            }

            meterSampleCounter++
            if (meterSampleCounter >= meterPublishIntervalFrames) {
                meterSampleCounter = 0
                recordTelemetryPrimitives(target.enabled, target.intensity)
            }
            if (BuildConfig.DEBUG) {
                logSampleCounter++
                if (logSampleCounter >= logIntervalFrames) {
                    logSampleCounter = 0
                    if (isDebugTelemetryEnabled()) {
                        val t = lastTelemetry
                        logInfo(
                            "Crystal ${t.intensity.name} frames=${t.processedFrames} lift=+${formatOneDec(t.vocalLiftDb)}dB deEss=-${formatOneDec(t.dynamicDeEssDb)}dB harsh=-${formatOneDec(t.harshnessCutDb)}dB limGR=-${formatOneDec(t.limiterGainReductionDb)}dB ceil=${formatOneDec(t.peakCeilingDbtp)}dBTP rms=${formatOneDec(t.inputRmsDbfs)}->${formatOneDec(t.outputRmsDbfs)}dBFS lufs=${formatOneDec(t.momentaryLufs)}/${formatOneDec(t.shortTermLufs)}LUFS tp=${formatOneDec(t.truePeakDbtp)}dBTP mono=${formatTwoDec(t.monoGuardAmount)}",
                        )
                    }
                }
            }
        }

        if (writtenFrames == 0) {
            output.limit(0)
        } else {
            output.flip()
        }
        if (!lastPublishedEnabled || lastPublishedIntensity != target.intensity) {
            lastPublishedEnabled = target.enabled
            lastPublishedIntensity = target.intensity
            recordTelemetryPrimitives(target.enabled, target.intensity)
        }
    }

    override fun onQueueEndOfStream() {
        // Flush exact delayed lookahead tail so total output frames strictly match input frames.
        if (bypassedForBridge) {
            resetRingState()
            return
        }
        if (ringFilled <= 0 || dryPrimedMidStream) {
            ringFilled = 0
            return
        }
        val frameBytes = if (isFloatEncoding) 8 else 4
        val drainCount = ringFilled
        val output = replaceOutputBuffer(drainCount * frameBytes)
        output.order(java.nio.ByteOrder.nativeOrder())
        for (i in 0 until drainCount) {
            val dWetL = wetRingL[ringReadIdx]
            val dWetR = wetRingR[ringReadIdx]
            val dDryL = dryRingL[ringReadIdx]
            val dDryR = dryRingR[ringReadIdx]
            val delayedReqGain = reqGainRing[ringReadIdx]
            ringReadIdx = if (ringReadIdx + 1 >= ringCapacity) 0 else ringReadIdx + 1
            ringFilled--

            val safeGain = min(limiterGain, delayedReqGain)
            val wetL = clampCeiling(softLimit(dWetL * safeGain))
            val wetR = clampCeiling(softLimit(dWetR * safeGain))
            val outL = clampCeiling(dDryL + (wetL - dDryL) * smoothedMix)
            val outR = clampCeiling(dDryR + (wetR - dDryR) * smoothedMix)
            writeFrame(output, outL, outR, isFloatEncoding)
            updateOutputMeter(outL, outR)
        }
        output.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        zeroFilterAndEnvelopeStates()
        smoothedMix = 0f
        dryPrimedMidStream = false
        bridgeResetPending = false
        lastBypassState = bypassedForBridge
    }

    override fun onReset() {
        stateInitialized = false
        lastAppliedParams = null
        lastPublishedEnabled = false
        releaseLookaheadBuffers()
        zeroFilterAndEnvelopeStates()
        smoothedMix = 0f
        dryPrimedMidStream = false
        bridgeResetPending = false
        lastBypassState = bypassedForBridge
        sampleRate = 0
        isFloatEncoding = false
    }

    private fun allocateLookaheadBuffers(rate: Int) {
        val maxFrames = ((CrystalClarityParams.MAX_LOOKAHEAD_MS * 0.001f) * rate).roundToInt().coerceAtLeast(16)
        ringCapacity = maxFrames + 8
        wetRingL = FloatArray(ringCapacity)
        wetRingR = FloatArray(ringCapacity)
        dryRingL = FloatArray(ringCapacity)
        dryRingR = FloatArray(ringCapacity)
        reqGainRing = FloatArray(ringCapacity)
        dqGain = FloatArray(ringCapacity * 2 + 8)
        dqSeq = LongArray(ringCapacity * 2 + 8)
        resetRingState()
    }

    private fun releaseLookaheadBuffers() {
        ringCapacity = 0
        lookaheadFrames = 0
        wetRingL = FloatArray(0)
        wetRingR = FloatArray(0)
        dryRingL = FloatArray(0)
        dryRingR = FloatArray(0)
        reqGainRing = FloatArray(0)
        dqGain = FloatArray(0)
        dqSeq = LongArray(0)
        resetRingState()
    }

    private fun resetRingState() {
        if (wetRingL.isNotEmpty()) wetRingL.fill(0f)
        if (wetRingR.isNotEmpty()) wetRingR.fill(0f)
        if (dryRingL.isNotEmpty()) dryRingL.fill(0f)
        if (dryRingR.isNotEmpty()) dryRingR.fill(0f)
        if (reqGainRing.isNotEmpty()) reqGainRing.fill(1f)
        ringWriteIdx = 0
        ringReadIdx = 0
        ringFilled = 0
        dqHead = 0
        dqTail = 0
        seqCounter = 0L
        truePeakEstimator.reset()
        peakOutputTruePeakLinear = 0f
        limiterGain = 1f
        peakLimiterGrDb = 0f
    }

    private fun compactDeque() {
        val count = dqTail - dqHead
        if (count > 0 && dqHead > 0) {
            System.arraycopy(dqGain, dqHead, dqGain, 0, count)
            System.arraycopy(dqSeq, dqHead, dqSeq, 0, count)
            dqHead = 0
            dqTail = count
        } else if (count >= dqGain.size) {
            dqHead = 1
            System.arraycopy(dqGain, 1, dqGain, 0, count - 1)
            System.arraycopy(dqSeq, 1, dqSeq, 0, count - 1)
            dqHead = 0
            dqTail = count - 1
        }
    }

    private fun syncCoefficients(
        params: CrystalClarityParams,
        rate: Int,
    ) {
        lastAppliedParams = params
        harshnessMaxCutDb = params.harshnessMaxCutDb
        deEsserMaxCutDb = params.deEsserMaxCutDb
        upwardCompMaxDb = params.upwardCompMaxDb
        upwardRatio =
            when (params.intensity) {
                CrystalIntensity.LIGHT -> UPWARD_RATIO_LIGHT
                CrystalIntensity.STUDIO -> UPWARD_RATIO_STUDIO
                CrystalIntensity.EXTREME -> UPWARD_RATIO_EXTREME
            }
        midVocalLiftDb = params.midVocalLiftDb
        sideVocalDuckDb = params.sideVocalDuckDb
        adaptiveDynamicsEnabled = params.adaptiveDynamicsEnabled
        speakerExcursionGuard = params.speakerExcursionGuard
        makeupLinear = dbToLinear(params.makeupDriveDb)
        currentAdaptiveMakeupLinear = dbToLinear(params.makeupDriveDb + currentDriveTrimDb)
        ceilingDbtp = params.truePeakCeilingDbtp
        ceilingLinear = params.ceilingLinear.coerceIn(0.5f, CrystalClarityParams.MAX_CEILING_LINEAR)
        softClipKnee = ceilingLinear * SOFT_CLIP_KNEE_RATIO
        if (ringCapacity > 0) {
            lookaheadFrames =
                ((params.lookaheadMs * 0.001f) * rate)
                    .roundToInt()
                    .coerceIn(0, (ringCapacity - 8).coerceAtLeast(0))
        }

        setButterworthHpf(params.subSonicCutHz.toDouble(), rate)
        setMudPeaking(params.mudCutHz.toDouble(), params.mudCutDb.toDouble(), params.mudCutQ.toDouble(), rate)
        setCrossoverFilters(params.vocalCoreLowHz.toDouble(), params.vocalCoreHighHz.toDouble(), rate)
        setMidPresencePeaking(params.midPresenceHz.toDouble(), params.midPresenceDb.toDouble(), params.midPresenceQ.toDouble(), rate)
        setSidePresencePeaking(params.midPresenceHz.toDouble(), params.sidePresenceDb.toDouble(), params.midPresenceQ.toDouble(), rate)
        setMidAirShelf(params.airShelfHz.toDouble(), params.airShelfDb.toDouble(), rate)
        setSideAirShelf(params.airShelfHz.toDouble(), (params.airShelfDb * SIDE_AIR_SCALE).toDouble(), rate)
        setHarshnessBandpass(rate)
        setDeEsserBandpass(rate)
        val excHz = if (params.subSonicCutHz >= 60f) EXCURSION_SPEAKER_CENTER_HZ else EXCURSION_LOW_CENTER_HZ
        setExcursionBandpass(excHz, rate)
        refreshAdaptiveTargets(0f, forceZeroFloor = true)
    }

    private fun refreshAdaptiveTargets(
        currentInputPower: Float,
        forceZeroFloor: Boolean = false,
    ) {
        // Mono-track guard: smoothly reduce differential M/S boost & ducking when Side << Mid.
        val sideRatio =
            if (guardMidPower > 1e-10f) {
                sqrt((guardSidePower / guardMidPower).coerceAtLeast(0f))
            } else {
                0f
            }
        val stereoFactor = ((sideRatio - MONO_RATIO_LOW) / MONO_RATIO_SPAN).coerceIn(0f, 1f)
        currentMonoGuard = 1f - stereoFactor

        val effectiveMidLiftDb = midVocalLiftDb * (MONO_VOCAL_LIFT_FLOOR + (1f - MONO_VOCAL_LIFT_FLOOR) * stereoFactor)
        val effectiveSideDuckDb = sideVocalDuckDb * stereoFactor

        // Strict -55 dBFS noise-floor gate for upward vocal maximizer.
        val activePower = max(currentInputPower, vocalMidPower)
        val activeDb = if (activePower > 1e-10f) (10.0 * log10(activePower.toDouble())).toFloat() else -100f
        val gateFactor = ((activeDb - NOISE_GATE_FLOOR_DB) / (NOISE_GATE_FULL_DB - NOISE_GATE_FLOOR_DB)).coerceIn(0f, 1f)

        val targetUpDb =
            if (forceZeroFloor || gateFactor <= 0f || upwardCompMaxDb <= 0f || vocalMidPower <= SILENCE_FREEZE_POWER) {
                0f
            } else {
                val vocalDb = (10.0 * log10(vocalMidPower.toDouble())).toFloat()
                ((UPWARD_TARGET_DB - vocalDb) * upwardRatio).coerceIn(0f, upwardCompMaxDb) * gateFactor
            }
        val upStepAlpha =
            if (targetUpDb > currentVocalUpDb) {
                0.35f
            } else {
                0.10f
            }
        currentVocalUpDb += (targetUpDb - currentVocalUpDb) * upStepAlpha
        if (currentVocalUpDb < 0.01f && targetUpDb == 0f) currentVocalUpDb = 0f

        currentVocalMidGainLinear = dbToLinear(effectiveMidLiftDb + currentVocalUpDb)
        currentVocalSideGainLinear = dbToLinear(effectiveSideDuckDb)
        currentBroadbandUpLinear = dbToLinear(currentVocalUpDb * UPWARD_BROADBAND_SHARE)

        if (adaptiveDynamicsEnabled && (lufsMeter.hasShortTermEstimate || (adaptivePowerInitialized && slowRmsPower > SILENCE_FREEZE_POWER))) {
            val desiredDriveTrim =
                if (lufsMeter.hasShortTermEstimate) {
                    ((ADAPTIVE_REF_LUFS - lufsMeter.shortTermLufs) * ADAPTIVE_DRIVE_SLOPE)
                        .coerceIn(ADAPTIVE_DRIVE_MIN_DB, ADAPTIVE_DRIVE_MAX_DB)
                } else {
                    val rmsDb = (10.0 * log10(slowRmsPower.toDouble())).toFloat()
                    ((ADAPTIVE_REF_RMS_DB - rmsDb) * ADAPTIVE_DRIVE_SLOPE)
                        .coerceIn(ADAPTIVE_DRIVE_MIN_DB, ADAPTIVE_DRIVE_MAX_DB)
                }
            currentDriveTrimDb += (desiredDriveTrim - currentDriveTrimDb) * 0.15f
            adaptiveDriveTrimDb = currentDriveTrimDb
            val baseDriveDb = lastAppliedParams?.makeupDriveDb ?: 0f
            currentAdaptiveMakeupLinear = dbToLinear(baseDriveDb + currentDriveTrimDb)

            val ratioDb = (10.0 * log10((slowLowMidPower / slowRmsPower).coerceAtLeast(1e-6f).toDouble())).toFloat()
            val desiredMudTilt =
                when {
                    ratioDb > -3.0f -> (-(ratioDb + 3.0f) * 0.25f).coerceIn(ADAPTIVE_MUD_MIN_DB, 0f)
                    ratioDb < -10.0f -> ((-10.0f - ratioDb) * 0.10f).coerceIn(0f, ADAPTIVE_MUD_MAX_DB)
                    else -> 0f
                }
            currentMudTiltDb += (desiredMudTilt - currentMudTiltDb) * 0.15f
            adaptiveMudTiltDb = currentMudTiltDb
            currentMudTiltSubScale = 1f - dbToLinear(currentMudTiltDb)
        }

        if (speakerExcursionGuard && excursionPower > SILENCE_FREEZE_POWER) {
            val subDb = (10.0 * log10(excursionPower.toDouble())).toFloat()
            val desiredCut =
                if (subDb > EXCURSION_THRESHOLD_DB) {
                    ((subDb - EXCURSION_THRESHOLD_DB) * 0.20f).coerceIn(0f, EXCURSION_MAX_CUT_DB)
                } else {
                    0f
                }
            currentExcursionCutDb += (desiredCut - currentExcursionCutDb) * 0.20f
            speakerExcursionCutDb = currentExcursionCutDb
            currentExcursionSubScale = 1f - dbToLinear(-currentExcursionCutDb)
        } else {
            currentExcursionCutDb = 0f
            speakerExcursionCutDb = 0f
            currentExcursionSubScale = 0f
        }
    }

    private fun updateOutputMeter(
        outL: Float,
        outR: Float,
    ) {
        val outPwr = 0.5f * (outL * outL + outR * outR)
        meterOutPower = flushDenormal(meterAlpha * meterOutPower + (1f - meterAlpha) * outPwr)
    }

    private fun recordTelemetryPrimitives(
        enabled: Boolean,
        intensity: CrystalIntensity,
    ) {
        val effectiveLiftDb =
            midVocalLiftDb * (MONO_VOCAL_LIFT_FLOOR + (1f - MONO_VOCAL_LIFT_FLOOR) * (1f - currentMonoGuard)) +
                currentVocalUpDb
        val inDb = if (meterInPower > 1e-10f) (10.0 * log10(meterInPower.toDouble())).toFloat() else -96f
        val outDb = if (meterOutPower > 1e-10f) (10.0 * log10(meterOutPower.toDouble())).toFloat() else -96f
        val tpDb =
            if (peakOutputTruePeakLinear > 1e-5f) {
                (20.0 * log10(peakOutputTruePeakLinear.toDouble())).toFloat().coerceAtMost(ceilingDbtp)
            } else {
                -96f
            }
        snapEnabled = enabled
        snapIntensity = intensity
        snapVocalLiftDb = effectiveLiftDb
        snapDeEssDb = currentDeEssCutDb
        snapHarshDb = currentHarshCutDb
        snapLimiterGrDb = peakLimiterGrDb
        snapInRmsDbfs = inDb
        snapOutRmsDbfs = outDb
        snapCeilingDbtp = ceilingDbtp
        snapMonoGuard = currentMonoGuard
        snapMomentaryLufs = lufsMeter.momentaryLufs
        snapShortTermLufs = lufsMeter.shortTermLufs
        snapTruePeakDbtp = tpDb
    }

    private fun setCrossoverFilters(
        lowHz: Double,
        highHz: Double,
        rate: Int,
    ) {
        val f1 = lowHz.coerceIn(120.0, rate * 0.20)
        val f2 = highHz.coerceIn(max(f1 * 4.0, 2_000.0), rate * 0.42)

        // LP2 / HP2 @ f1 (cascaded twice = LR4).
        val w1 = 2.0 * PI * f1 / rate
        val cos1 = cos(w1)
        val alpha1 = sin(w1) / (2.0 * INV_SQRT_2)
        val a01 = 1.0 + alpha1
        lp1B0 = (((1.0 - cos1) * 0.5) / a01).toFloat()
        lp1B1 = ((1.0 - cos1) / a01).toFloat()
        lp1B2 = lp1B0
        lp1A1 = ((-2.0 * cos1) / a01).toFloat()
        lp1A2 = ((1.0 - alpha1) / a01).toFloat()

        hp1B0 = (((1.0 + cos1) * 0.5) / a01).toFloat()
        hp1B1 = (-(1.0 + cos1) / a01).toFloat()
        hp1B2 = hp1B0
        hp1A1 = lp1A1
        hp1A2 = lp1A2

        // LP2 / HP2 @ f2 (cascaded twice = LR4) + matched AP2 @ f2 so Low + Mid + High sums flat.
        val w2 = 2.0 * PI * f2 / rate
        val cos2 = cos(w2)
        val alpha2 = sin(w2) / (2.0 * INV_SQRT_2)
        val a02 = 1.0 + alpha2
        lp2B0 = (((1.0 - cos2) * 0.5) / a02).toFloat()
        lp2B1 = ((1.0 - cos2) / a02).toFloat()
        lp2B2 = lp2B0
        lp2A1 = ((-2.0 * cos2) / a02).toFloat()
        lp2A2 = ((1.0 - alpha2) / a02).toFloat()

        hp2B0 = (((1.0 + cos2) * 0.5) / a02).toFloat()
        hp2B1 = (-(1.0 + cos2) / a02).toFloat()
        hp2B2 = hp2B0
        hp2A1 = lp2A1
        hp2A2 = lp2A2

        ap2B0 = ((1.0 - alpha2) / a02).toFloat()
        ap2B1 = ((-2.0 * cos2) / a02).toFloat()
        ap2B2 = 1f
        ap2A1 = ap2B1
        ap2A2 = ap2B0
    }

    private fun setButterworthHpf(
        cutoffHz: Double,
        rate: Int,
    ) {
        val safeHz = cutoffHz.coerceIn(20.0, rate * 0.42)
        val w0 = 2.0 * PI * safeHz / rate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * INV_SQRT_2)
        val a0 = 1.0 + alpha
        subB0 = (((1.0 + cosW0) * 0.5) / a0).toFloat()
        subB1 = (-(1.0 + cosW0) / a0).toFloat()
        subB2 = subB0
        subA1 = ((-2.0 * cosW0) / a0).toFloat()
        subA2 = ((1.0 - alpha) / a0).toFloat()
    }

    private fun setMudPeaking(
        freqHz: Double,
        gainDb: Double,
        q: Double,
        rate: Int,
    ) {
        val safeHz = freqHz.coerceIn(60.0, rate * 0.42)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * safeHz / rate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha / a
        mudB0 = ((1.0 + alpha * a) / a0).toFloat()
        mudB1 = ((-2.0 * cosW0) / a0).toFloat()
        mudB2 = ((1.0 - alpha * a) / a0).toFloat()
        mudA1 = ((-2.0 * cosW0) / a0).toFloat()
        mudA2 = ((1.0 - alpha / a) / a0).toFloat()
    }

    private fun setMidPresencePeaking(
        freqHz: Double,
        gainDb: Double,
        q: Double,
        rate: Int,
    ) {
        val safeHz = freqHz.coerceIn(200.0, rate * 0.44)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * safeHz / rate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha / a
        midPresB0 = ((1.0 + alpha * a) / a0).toFloat()
        midPresB1 = ((-2.0 * cosW0) / a0).toFloat()
        midPresB2 = ((1.0 - alpha * a) / a0).toFloat()
        midPresA1 = ((-2.0 * cosW0) / a0).toFloat()
        midPresA2 = ((1.0 - alpha / a) / a0).toFloat()
    }

    private fun setSidePresencePeaking(
        freqHz: Double,
        gainDb: Double,
        q: Double,
        rate: Int,
    ) {
        val safeHz = freqHz.coerceIn(200.0, rate * 0.44)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * safeHz / rate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha / a
        sidePresB0 = ((1.0 + alpha * a) / a0).toFloat()
        sidePresB1 = ((-2.0 * cosW0) / a0).toFloat()
        sidePresB2 = ((1.0 - alpha * a) / a0).toFloat()
        sidePresA1 = ((-2.0 * cosW0) / a0).toFloat()
        sidePresA2 = ((1.0 - alpha / a) / a0).toFloat()
    }

    private fun setMidAirShelf(
        freqHz: Double,
        gainDb: Double,
        rate: Int,
    ) {
        val safeHz = freqHz.coerceIn(1000.0, rate * 0.44)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * safeHz / rate
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = (sinW0 * 0.5) * sqrt((a + 1.0 / a) * (1.0 / AIR_SHELF_SLOPE - 1.0) + 2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
        midAirB0 = ((a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0).toFloat()
        midAirB1 = ((-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)) / a0).toFloat()
        midAirB2 = ((a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0).toFloat()
        midAirA1 = ((2.0 * ((a - 1.0) - (a + 1.0) * cosW0)) / a0).toFloat()
        midAirA2 = (((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat()
    }

    private fun setSideAirShelf(
        freqHz: Double,
        gainDb: Double,
        rate: Int,
    ) {
        val safeHz = freqHz.coerceIn(1000.0, rate * 0.44)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * safeHz / rate
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = (sinW0 * 0.5) * sqrt((a + 1.0 / a) * (1.0 / AIR_SHELF_SLOPE - 1.0) + 2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
        sideAirB0 = ((a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0).toFloat()
        sideAirB1 = ((-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)) / a0).toFloat()
        sideAirB2 = ((a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0).toFloat()
        sideAirA1 = ((2.0 * ((a - 1.0) - (a + 1.0) * cosW0)) / a0).toFloat()
        sideAirA2 = (((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat()
    }

    private fun setHarshnessBandpass(rate: Int) {
        val safeHz = HARSHNESS_CENTER_HZ.coerceIn(1_500.0, rate * 0.42)
        val w0 = 2.0 * PI * safeHz / rate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * HARSHNESS_Q)
        val a0 = 1.0 + alpha
        harshB0 = (alpha / a0).toFloat()
        harshB1 = 0f
        harshB2 = (-alpha / a0).toFloat()
        harshA1 = ((-2.0 * cosW0) / a0).toFloat()
        harshA2 = ((1.0 - alpha) / a0).toFloat()
    }

    private fun setDeEsserBandpass(rate: Int) {
        val safeHz = DE_ESSER_CENTER_HZ.coerceIn(2_000.0, rate * 0.44)
        val w0 = 2.0 * PI * safeHz / rate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * DE_ESSER_Q)
        val a0 = 1.0 + alpha
        deB0 = (alpha / a0).toFloat()
        deB1 = 0f
        deB2 = (-alpha / a0).toFloat()
        deA1 = ((-2.0 * cosW0) / a0).toFloat()
        deA2 = ((1.0 - alpha) / a0).toFloat()
    }

    private fun setExcursionBandpass(
        centerHz: Double,
        rate: Int,
    ) {
        val safeHz = centerHz.coerceIn(45.0, rate * 0.4)
        val w0 = 2.0 * PI * safeHz / rate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * EXCURSION_Q)
        val a0 = 1.0 + alpha
        excB0 = (alpha / a0).toFloat()
        excB1 = 0f
        excB2 = (-alpha / a0).toFloat()
        excA1 = ((-2.0 * cosW0) / a0).toFloat()
        excA2 = ((1.0 - alpha) / a0).toFloat()
    }

    private fun zeroFilterAndEnvelopeStates() {
        subZ1L = 0f; subZ2L = 0f; subZ1R = 0f; subZ2R = 0f
        mudZ1L = 0f; mudZ2L = 0f; mudZ1R = 0f; mudZ2R = 0f
        lp1aZ1L = 0f; lp1aZ2L = 0f; lp1bZ1L = 0f; lp1bZ2L = 0f
        lp1aZ1R = 0f; lp1aZ2R = 0f; lp1bZ1R = 0f; lp1bZ2R = 0f
        hp1aZ1L = 0f; hp1aZ2L = 0f; hp1bZ1L = 0f; hp1bZ2L = 0f
        hp1aZ1R = 0f; hp1aZ2R = 0f; hp1bZ1R = 0f; hp1bZ2R = 0f
        lp2aZ1L = 0f; lp2aZ2L = 0f; lp2bZ1L = 0f; lp2bZ2L = 0f
        lp2aZ1R = 0f; lp2aZ2R = 0f; lp2bZ1R = 0f; lp2bZ2R = 0f
        hp2aZ1L = 0f; hp2aZ2L = 0f; hp2bZ1L = 0f; hp2bZ2L = 0f
        hp2aZ1R = 0f; hp2aZ2R = 0f; hp2bZ1R = 0f; hp2bZ2R = 0f
        ap2Z1L = 0f; ap2Z2L = 0f; ap2Z1R = 0f; ap2Z2R = 0f
        midPresZ1 = 0f; midPresZ2 = 0f; midAirZ1 = 0f; midAirZ2 = 0f
        sidePresZ1 = 0f; sidePresZ2 = 0f; sideAirZ1 = 0f; sideAirZ2 = 0f
        harshZ1L = 0f; harshZ2L = 0f; harshZ1R = 0f; harshZ2R = 0f; harshEnv = 0f; currentHarshCutDb = 0f
        deZ1L = 0f; deZ2L = 0f; deZ1R = 0f; deZ2R = 0f; deEnv = 0f; currentDeEssCutDb = 0f
        guardMidPower = 0f; guardSidePower = 0f; currentMonoGuard = 0f
        vocalMidPower = 0f; currentVocalUpDb = 0f
        currentVocalMidGainLinear = dbToLinear(midVocalLiftDb)
        currentVocalSideGainLinear = dbToLinear(sideVocalDuckDb)
        currentBroadbandUpLinear = 1f
        slowRmsPower = 0f; slowLowMidPower = 0f; lowMidLpL = 0f; lowMidLpR = 0f
        adaptivePowerInitialized = false
        currentDriveTrimDb = 0f; currentMudTiltDb = 0f; currentExcursionCutDb = 0f
        adaptiveDriveTrimDb = 0f; adaptiveMudTiltDb = 0f; speakerExcursionCutDb = 0f
        currentAdaptiveMakeupLinear = makeupLinear
        currentMudTiltSubScale = 0f; currentExcursionSubScale = 0f
        adaptiveUpdateCounter = 0
        excZ1L = 0f; excZ2L = 0f; excZ1R = 0f; excZ2R = 0f; excursionPower = 0f
        meterInPower = 0f; meterOutPower = 0f; meterSampleCounter = 0; logSampleCounter = 0
        lufsMeter.reset()
        truePeakEstimator.reset()
        peakOutputTruePeakLinear = 0f
        resetRingState()
    }

    private fun softLimit(sample: Float): Float {
        val x = sanitizeFinite(sample)
        val absX = abs(x)
        if (absX <= softClipKnee) return x
        val headroom = (ceilingLinear - softClipKnee).coerceAtLeast(1e-4f)
        val excess = (absX - softClipKnee) / headroom
        val shaped = softClipKnee + headroom * tanh(excess.toDouble()).toFloat()
        val clamped = shaped.coerceAtMost(ceilingLinear)
        return if (x < 0f) -clamped else clamped
    }

    private fun clampCeiling(sample: Float): Float = sanitizeFinite(sample).coerceIn(-ceilingLinear, ceilingLinear)

    private fun writeFrame(
        output: ByteBuffer,
        left: Float,
        right: Float,
        floatOut: Boolean,
    ) {
        if (floatOut) {
            output.putFloat(left)
            output.putFloat(right)
        } else {
            output.putShort(floatToPcm16Dithered(left))
            output.putShort(floatToPcm16Dithered(right))
        }
    }

    private fun floatToPcm16Dithered(sample: Float): Short {
        val r1 = nextUniformFloat()
        val r2 = nextUniformFloat()
        val scaled = sample * PCM16_SCALE + (r1 - r2)
        return scaled.roundToInt().coerceIn(-32768, 32767).toShort()
    }

    private fun nextUniformFloat(): Float {
        var x = ditherState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        ditherState = x
        return (x ushr 8) * (1f / 16_777_216f)
    }

    private fun rampLinear(
        current: Float,
        target: Float,
        step: Float,
    ): Float {
        val diff = target - current
        return when {
            abs(diff) <= step -> target
            diff > 0f -> current + step
            else -> current - step
        }
    }

    private fun dbToLinear(db: Float): Float = 10.0.pow(db.toDouble() / 20.0).toFloat()

    private fun flushDenormal(value: Float): Float = if (abs(value) < DENORMAL_THRESHOLD) 0f else value

    private fun sanitizeFinite(value: Float): Float = if (value.isFinite()) value else 0f

    private fun formatOneDec(value: Float): String {
        val tenths = (value * 10f).roundToInt()
        val sign = if (tenths < 0) "-" else ""
        val absT = abs(tenths)
        return "$sign${absT / 10}.${absT % 10}"
    }

    private fun formatTwoDec(value: Float): String {
        val hundredths = (value * 100f).roundToInt()
        val sign = if (hundredths < 0) "-" else ""
        val absH = abs(hundredths)
        val frac = (absH % 100).toString().padStart(2, '0')
        return "$sign${absH / 100}.$frac"
    }

    private fun isDebugTelemetryEnabled(): Boolean =
        if (!BuildConfig.DEBUG) {
            false
        } else {
            try {
                Log.isLoggable(TAG, Log.DEBUG)
            } catch (_: Throwable) {
                false
            }
        }

    private fun logInfo(message: String) {
        if (!BuildConfig.DEBUG) return
        if (!isDebugTelemetryEnabled()) return
        try {
            Log.i(TAG, message)
        } catch (_: Throwable) {
            // Unmocked android.util.Log during plain JVM unit tests.
        }
    }

    private companion object {
        const val BASE_SCALAR_STATE_BYTES = 896L
        const val ADAPTIVE_UPDATE_INTERVAL_FRAMES = 64
    }
}

/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.pow

/**
 * User-selectable intensity tiers for Crystal Mode v2 ("Studio Vocal Master & Zero-Clip Loudness Engine").
 */
enum class CrystalIntensity {
    LIGHT,
    STUDIO,
    EXTREME,
}

/**
 * Pure-KMP immutable configuration snapshot for the mastering-grade 32-bit float
 * Crystal Clarity v2 DSP engine (zero reverb, phase-coherent LR4 vocal focus,
 * noise-gated upward vocal maximizer, harshness/de-ess suppression, true-peak lookahead limiter).
 *
 * All ranges are clamped via [sanitized] so audio-thread code never consumes invalid values.
 */
data class CrystalClarityParams(
    val enabled: Boolean = false,
    val intensity: CrystalIntensity = CrystalIntensity.STUDIO,
    val subSonicCutHz: Float = 38f,
    val mudCutHz: Float = 220f,
    val mudCutDb: Float = -2.6f,
    val mudCutQ: Float = 1.1f,
    val vocalCoreLowHz: Float = 220f,
    val vocalCoreHighHz: Float = 4500f,
    val midVocalLiftDb: Float = 2.6f,
    val sideVocalDuckDb: Float = -1.8f,
    val upwardCompMaxDb: Float = 4.2f,
    val harshnessMaxCutDb: Float = 3.0f,
    val midPresenceHz: Float = 3100f,
    val midPresenceDb: Float = 3.2f,
    val midPresenceQ: Float = 0.95f,
    val sidePresenceDb: Float = 1.0f,
    val airShelfHz: Float = 10500f,
    val airShelfDb: Float = 2.2f,
    val deEsserMaxCutDb: Float = 3.5f,
    val makeupDriveDb: Float = 2.8f,
    val lookaheadMs: Float = DEFAULT_LOOKAHEAD_MS,
    val truePeakCeilingDbtp: Float = WIRED_CEILING_DBTP,
    val ceilingLinear: Float = MAX_CEILING_LINEAR,
    val adaptiveDynamicsEnabled: Boolean = true,
    val speakerExcursionGuard: Boolean = false,
) {
    fun sanitized(): CrystalClarityParams {
        val safeCeilingDbtp = truePeakCeilingDbtp.finiteOr(WIRED_CEILING_DBTP).coerceIn(MIN_CEILING_DBTP, WIRED_CEILING_DBTP)
        val ceilingFromDbtp = dbToLinear(safeCeilingDbtp)
        val safeCeilingLinear =
            minOf(
                ceilingLinear.finiteOr(ceilingFromDbtp).coerceIn(0.5f, MAX_CEILING_LINEAR),
                ceilingFromDbtp,
                MAX_CEILING_LINEAR,
            )
        return CrystalClarityParams(
            enabled = enabled,
            intensity = intensity,
            subSonicCutHz = subSonicCutHz.finiteOr(38f).coerceIn(MIN_SUB_SONIC_HZ, MAX_SUB_SONIC_HZ),
            mudCutHz = mudCutHz.finiteOr(220f).coerceIn(MIN_MUD_HZ, MAX_MUD_HZ),
            mudCutDb = mudCutDb.finiteOr(-2.6f).coerceIn(MIN_MUD_DB, MAX_MUD_DB),
            mudCutQ = mudCutQ.finiteOr(1.1f).coerceIn(0.5f, 4.0f),
            vocalCoreLowHz = vocalCoreLowHz.finiteOr(220f).coerceIn(MIN_VOCAL_LOW_HZ, MAX_VOCAL_LOW_HZ),
            vocalCoreHighHz = vocalCoreHighHz.finiteOr(4500f).coerceIn(MIN_VOCAL_HIGH_HZ, MAX_VOCAL_HIGH_HZ),
            midVocalLiftDb = midVocalLiftDb.finiteOr(2.6f).coerceIn(0f, MAX_MID_VOCAL_LIFT_DB),
            sideVocalDuckDb = sideVocalDuckDb.finiteOr(-1.8f).coerceIn(MIN_SIDE_VOCAL_DUCK_DB, 0f),
            upwardCompMaxDb = upwardCompMaxDb.finiteOr(4.2f).coerceIn(0f, MAX_UPWARD_COMP_DB),
            harshnessMaxCutDb = harshnessMaxCutDb.finiteOr(3.0f).coerceIn(0f, MAX_HARSHNESS_CUT_DB),
            midPresenceHz = midPresenceHz.finiteOr(3100f).coerceIn(MIN_PRESENCE_HZ, MAX_PRESENCE_HZ),
            midPresenceDb = midPresenceDb.finiteOr(3.2f).coerceIn(0f, MAX_MID_PRESENCE_DB),
            midPresenceQ = midPresenceQ.finiteOr(0.95f).coerceIn(0.5f, 3.0f),
            sidePresenceDb = sidePresenceDb.finiteOr(1.0f).coerceIn(0f, MAX_SIDE_PRESENCE_DB),
            airShelfHz = airShelfHz.finiteOr(10500f).coerceIn(MIN_AIR_HZ, MAX_AIR_HZ),
            airShelfDb = airShelfDb.finiteOr(2.2f).coerceIn(0f, MAX_AIR_DB),
            deEsserMaxCutDb = deEsserMaxCutDb.finiteOr(3.5f).coerceIn(0f, MAX_DE_ESSER_CUT_DB),
            makeupDriveDb = makeupDriveDb.finiteOr(2.8f).coerceIn(0f, MAX_MAKEUP_DRIVE_DB),
            lookaheadMs = lookaheadMs.finiteOr(DEFAULT_LOOKAHEAD_MS).coerceIn(0f, MAX_LOOKAHEAD_MS),
            truePeakCeilingDbtp = safeCeilingDbtp,
            ceilingLinear = safeCeilingLinear,
            adaptiveDynamicsEnabled = adaptiveDynamicsEnabled,
            speakerExcursionGuard = speakerExcursionGuard,
        )
    }

    private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback

    companion object {
        val DISABLED = CrystalClarityParams(enabled = false)

        const val MIN_SUB_SONIC_HZ = 25f
        const val MAX_SUB_SONIC_HZ = 90f
        const val MIN_MUD_HZ = 160f
        const val MAX_MUD_HZ = 300f
        const val MIN_MUD_DB = -5.5f
        const val MAX_MUD_DB = 0f
        const val MIN_VOCAL_LOW_HZ = 180f
        const val MAX_VOCAL_LOW_HZ = 350f
        const val MIN_VOCAL_HIGH_HZ = 3200f
        const val MAX_VOCAL_HIGH_HZ = 6000f
        const val MAX_MID_VOCAL_LIFT_DB = 5.0f
        const val MIN_SIDE_VOCAL_DUCK_DB = -5.0f
        const val MAX_UPWARD_COMP_DB = 8.0f
        const val MAX_HARSHNESS_CUT_DB = 5.5f
        const val MIN_PRESENCE_HZ = 2200f
        const val MAX_PRESENCE_HZ = 4500f
        const val MAX_MID_PRESENCE_DB = 5.5f
        const val MAX_SIDE_PRESENCE_DB = 2.5f
        const val MIN_AIR_HZ = 8000f
        const val MAX_AIR_HZ = 14000f
        const val MAX_AIR_DB = 4.0f
        const val MAX_DE_ESSER_CUT_DB = 6.0f
        const val MAX_MAKEUP_DRIVE_DB = 6.0f
        const val DEFAULT_LOOKAHEAD_MS = 3.0f
        const val MAX_LOOKAHEAD_MS = 4.0f
        const val MIN_CEILING_DBTP = -6.0f
        const val BT_CEILING_DBTP = -1.0f
        const val WIRED_CEILING_DBTP = -0.3f
        const val BT_CEILING_LINEAR = 0.89125094f // 10^(-1.0 / 20)
        const val MAX_CEILING_LINEAR = 0.96605086f // 10^(-0.3 / 20)

        fun dbToLinear(db: Float): Float = 10.0.pow(db.toDouble() / 20.0).toFloat()
    }
}

/**
 * Lock-free immutable snapshot of live Crystal Clarity v2 DSP measurements.
 */
data class CrystalDspTelemetry(
    val enabled: Boolean = false,
    val intensity: CrystalIntensity = CrystalIntensity.STUDIO,
    val processedFrames: Long = 0L,
    val vocalLiftDb: Float = 0f,
    val dynamicDeEssDb: Float = 0f,
    val harshnessCutDb: Float = 0f,
    val limiterGainReductionDb: Float = 0f,
    val inputRmsDbfs: Float = -96f,
    val outputRmsDbfs: Float = -96f,
    val peakCeilingDbtp: Float = CrystalClarityParams.WIRED_CEILING_DBTP,
    val monoGuardAmount: Float = 0f,
    val momentaryLufs: Float = -96f,
    val shortTermLufs: Float = -96f,
    val truePeakDbtp: Float = -96f,
)

/**
 * Lightweight KMP telemetry conduit updated at a throttled cadence (~10 Hz) when DSP is active.
 * Zero heap allocations when Crystal Clarity is bypassed.
 */
object CrystalClarityTelemetryStore {
    private val _telemetry = MutableStateFlow(CrystalDspTelemetry())
    val telemetry: StateFlow<CrystalDspTelemetry> = _telemetry.asStateFlow()

    fun publish(snapshot: CrystalDspTelemetry) {
        _telemetry.value = snapshot
    }

    fun reset(
        intensity: CrystalIntensity = CrystalIntensity.STUDIO,
        peakCeilingDbtp: Float = CrystalClarityParams.WIRED_CEILING_DBTP,
    ) {
        _telemetry.value =
            CrystalDspTelemetry(
                enabled = false,
                intensity = intensity,
                peakCeilingDbtp = peakCeilingDbtp,
            )
    }
}

/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.audio

import com.metrolist.shared.equalizer.FilterType
import com.metrolist.shared.equalizer.ParametricEqBand
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

const val MAX_AUTOEQ_FILE_BYTES = 64 * 1024
const val MAX_AUTOEQ_ACTIVE_BANDS = 10
const val MIN_AUTOEQ_PREAMP_DB = -18.0
const val MAX_AUTOEQ_PREAMP_DB = 6.0
const val MIN_AUTOEQ_GAIN_DB = -15.0
const val MAX_AUTOEQ_GAIN_DB = 15.0
const val MIN_AUTOEQ_Q = 0.2
const val MAX_AUTOEQ_Q = 12.0
const val MIN_AUTOEQ_FREQ_HZ = 20.0
const val MAX_AUTOEQ_NYQUIST_RATIO = 0.45

@Serializable
data class SavedDeviceEqBand(
    val frequencyHz: Double,
    val gainDb: Double,
    val q: Double = 1.41,
    val filterType: FilterType = FilterType.PK,
) {
    fun toParametricBand(): ParametricEqBand =
        ParametricEqBand(
            frequency = frequencyHz,
            gain = gainDb,
            q = q,
            filterType = filterType,
            enabled = true,
        )
}

@Serializable
data class SavedDeviceEqProfile(
    val name: String,
    val preampDb: Double = 0.0,
    val bands: List<SavedDeviceEqBand> = emptyList(),
    val source: String = "AutoEQ",
    val originalBandCount: Int = bands.size,
)

sealed interface AutoEqParseResult {
    data class Success(
        val profile: SavedDeviceEqProfile,
        val skippedLines: Int = 0,
        val trimmedBands: Int = 0,
        val autoPreampApplied: Boolean = false,
    ) : AutoEqParseResult

    data class Failure(
        val reason: AutoEqParseError,
        val detail: String = "",
    ) : AutoEqParseResult
}

enum class AutoEqParseError {
    EMPTY_INPUT,
    FILE_TOO_LARGE,
    INVALID_NUMBER,
    NO_VALID_FILTERS,
}

private val AUTOEQ_WHITESPACE_REGEX = Regex("""\s+""")

private val AUTOEQ_FILTER_TYPE_MAP =
    mapOf(
        "PK" to FilterType.PK,
        "PEQ" to FilterType.PK,
        "LS" to FilterType.LSC,
        "LSC" to FilterType.LSC,
        "HS" to FilterType.HSC,
        "HSC" to FilterType.HSC,
    )

/**
 * Pure-KMP hardened parser for AutoEQ / EqualizerAPO / Wavelet parametric `.txt` profiles.
 *
 * Security & DSP guarantees:
 *  - Rejects payloads larger than 64 KB.
 *  - Rejects `NaN` / `Infinity` / malformed numeric values explicitly.
 *  - Bounds `Fc` to `[20 Hz, 0.45 * sampleRate]`, `Gain` to `[-15, +15] dB`, `Q` to `[0.2, 12.0]`,
 *    and `Preamp` to `[-18, +6] dB`.
 *  - Prioritizes the 10 highest-magnitude `|gainDb|` filters if more than 10 active filters exist.
 *  - Computes an automatic negative preamp from the curve's peak positive magnitude when no
 *    explicit `Preamp:` line is present, preventing downstream digital clipping.
 */
object AutoEqParametricParser {
    fun parse(
        content: String,
        profileName: String = "AutoEQ Profile",
        referenceSampleRate: Int = 48_000,
    ): AutoEqParseResult {
        val clean = content.removePrefix("\uFEFF")
        if (clean.isBlank()) {
            return AutoEqParseResult.Failure(AutoEqParseError.EMPTY_INPUT, "Empty file or text")
        }
        val byteLen = clean.encodeToByteArray().size
        if (byteLen > MAX_AUTOEQ_FILE_BYTES) {
            return AutoEqParseResult.Failure(AutoEqParseError.FILE_TOO_LARGE, "${byteLen / 1024} KB > 64 KB")
        }

        val maxFreq = (referenceSampleRate.coerceAtLeast(8_000) * MAX_AUTOEQ_NYQUIST_RATIO)
        var explicitPreamp: Double? = null
        val parsedBands = mutableListOf<SavedDeviceEqBand>()
        var skippedLines = 0

        for (rawLine in clean.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";") || line.startsWith("//")) {
                continue
            }
            val tokens = line.split(AUTOEQ_WHITESPACE_REGEX)
            val head = tokens.firstOrNull().orEmpty()

            if (head.equals("Preamp:", ignoreCase = true) || head.equals("Preamp", ignoreCase = true)) {
                val valueToken = tokens.getOrNull(1)
                val parsed = valueToken?.toDoubleOrNull()
                if (parsed == null || !parsed.isFinite()) {
                    return AutoEqParseResult.Failure(AutoEqParseError.INVALID_NUMBER, "Invalid Preamp: $line")
                }
                explicitPreamp = parsed.coerceIn(MIN_AUTOEQ_PREAMP_DB, MAX_AUTOEQ_PREAMP_DB)
                continue
            }

            if (head.startsWith("Filter", ignoreCase = true)) {
                val offToken = tokens.any { it.equals("OFF", ignoreCase = true) }
                if (offToken) continue
                val hasOn = tokens.any { it.equals("ON", ignoreCase = true) }
                if (!hasOn) {
                    skippedLines++
                    continue
                }
                val typeToken = tokens.firstNotNullOfOrNull { AUTOEQ_FILTER_TYPE_MAP[it.uppercase()] }
                if (typeToken == null) {
                    skippedLines++
                    continue
                }

                val fc = tokenValueAfter(tokens, "Fc")
                val gain = tokenValueAfter(tokens, "Gain")
                val q = tokenValueAfter(tokens, "Q") ?: 0.707

                if (fc == null || gain == null) {
                    skippedLines++
                    continue
                }
                if (!fc.isFinite() || !gain.isFinite() || !q.isFinite()) {
                    return AutoEqParseResult.Failure(AutoEqParseError.INVALID_NUMBER, "Non-finite value in: $line")
                }

                val safeFc = fc.coerceIn(MIN_AUTOEQ_FREQ_HZ, maxFreq)
                val safeGain = gain.coerceIn(MIN_AUTOEQ_GAIN_DB, MAX_AUTOEQ_GAIN_DB)
                val safeQ = q.coerceIn(MIN_AUTOEQ_Q, MAX_AUTOEQ_Q)
                if (abs(safeGain) < 0.01) continue

                parsedBands +=
                    SavedDeviceEqBand(
                        frequencyHz = safeFc,
                        gainDb = safeGain,
                        q = safeQ,
                        filterType = typeToken,
                    )
                continue
            }

            // Ignore harmless metadata headers (e.g. "GraphicEQ:", "Notes:", etc.) cleanly as skipped.
            skippedLines++
        }

        if (parsedBands.isEmpty()) {
            return AutoEqParseResult.Failure(
                AutoEqParseError.NO_VALID_FILTERS,
                "No supported PK / LSC / HSC active filters found",
            )
        }

        val originalCount = parsedBands.size
        val selectedBands =
            if (parsedBands.size > MAX_AUTOEQ_ACTIVE_BANDS) {
                parsedBands
                    .sortedByDescending { abs(it.gainDb) }
                    .take(MAX_AUTOEQ_ACTIVE_BANDS)
                    .sortedBy { it.frequencyHz }
            } else {
                parsedBands.sortedBy { it.frequencyHz }
            }
        val trimmedCount = (originalCount - selectedBands.size).coerceAtLeast(0)

        val autoPreampApplied = explicitPreamp == null
        val finalPreamp =
            explicitPreamp
                ?: computeSafeNegativePreamp(selectedBands, referenceSampleRate)
                    .coerceIn(MIN_AUTOEQ_PREAMP_DB, 0.0)

        val safeName =
            profileName
                .substringBeforeLast('.')
                .removeSuffix(" ParametricEQ")
                .trim()
                .take(48)
                .ifBlank { "AutoEQ Profile" }

        return AutoEqParseResult.Success(
            profile =
                SavedDeviceEqProfile(
                    name = safeName,
                    preampDb = finalPreamp,
                    bands = selectedBands,
                    source = "AutoEQ",
                    originalBandCount = originalCount,
                ),
            skippedLines = skippedLines,
            trimmedBands = trimmedCount,
            autoPreampApplied = autoPreampApplied,
        )
    }

    /**
     * Evaluates the combined cascaded RBJ biquad magnitude curve across a log-spaced grid
     * (`20 Hz .. 20 kHz`) and returns `-maxPositivePeakDb` (or `0.0` when never positive).
     */
    fun computeSafeNegativePreamp(
        bands: List<SavedDeviceEqBand>,
        sampleRate: Int = 48_000,
    ): Double {
        if (bands.isEmpty()) return 0.0
        val fs = sampleRate.coerceAtLeast(8_000).toDouble()
        val steps = 96
        var maxPeakDb = 0.0
        val fMin = 20.0
        val fMax = (fs * 0.45).coerceAtLeast(fMin + 1.0)
        for (i in 0..steps) {
            val frac = i.toDouble() / steps
            val freq = fMin * (fMax / fMin).pow(frac)
            val db = evaluateCombinedMagnitudeDb(bands, freq, fs)
            if (db.isFinite() && db > maxPeakDb) {
                maxPeakDb = db
            }
        }
        return if (maxPeakDb > 0.0) (-maxPeakDb).coerceIn(MIN_AUTOEQ_PREAMP_DB, 0.0) else 0.0
    }

    fun evaluateCombinedMagnitudeDb(
        bands: List<SavedDeviceEqBand>,
        frequencyHz: Double,
        sampleRate: Double,
    ): Double {
        val w = 2.0 * PI * frequencyHz.coerceIn(1.0, sampleRate * 0.49) / sampleRate
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)
        var totalDb = 0.0

        for (band in bands) {
            val a = 10.0.pow(band.gainDb / 40.0)
            val wb = 2.0 * PI * band.frequencyHz.coerceIn(MIN_AUTOEQ_FREQ_HZ, sampleRate * 0.45) / sampleRate
            val cosWb = cos(wb)
            val alpha = sin(wb) / (2.0 * band.q.coerceIn(MIN_AUTOEQ_Q, MAX_AUTOEQ_Q))
            val shelf = 2.0 * sqrt(a) * alpha
            val (b0, b1, b2, a0, a1, a2) =
                when (band.filterType) {
                    FilterType.LSC ->
                        BiquadTuple(
                            a * ((a + 1) - (a - 1) * cosWb + shelf),
                            2 * a * ((a - 1) - (a + 1) * cosWb),
                            a * ((a + 1) - (a - 1) * cosWb - shelf),
                            (a + 1) + (a - 1) * cosWb + shelf,
                            -2 * ((a - 1) + (a + 1) * cosWb),
                            (a + 1) + (a - 1) * cosWb - shelf,
                        )

                    FilterType.HSC ->
                        BiquadTuple(
                            a * ((a + 1) + (a - 1) * cosWb + shelf),
                            -2 * a * ((a - 1) + (a + 1) * cosWb),
                            a * ((a + 1) + (a - 1) * cosWb - shelf),
                            (a + 1) - (a - 1) * cosWb + shelf,
                            2 * ((a - 1) - (a + 1) * cosWb),
                            (a + 1) - (a - 1) * cosWb - shelf,
                        )

                    else ->
                        BiquadTuple(
                            1 + alpha * a,
                            -2 * cosWb,
                            1 - alpha * a,
                            1 + alpha / a,
                            -2 * cosWb,
                            1 - alpha / a,
                        )
                }
            val nb0 = b0 / a0
            val nb1 = b1 / a0
            val nb2 = b2 / a0
            val na1 = a1 / a0
            val na2 = a2 / a0
            val nr = nb0 + nb1 * cosW + nb2 * cos2W
            val ni = nb1 * sinW + nb2 * sin2W
            val dr = 1.0 + na1 * cosW + na2 * cos2W
            val di = na1 * sinW + na2 * sin2W
            val denom = (dr * dr + di * di).coerceAtLeast(1e-24)
            totalDb += 10.0 * log10(((nr * nr + ni * ni) / denom).coerceAtLeast(1e-24))
        }
        return totalDb
    }

    private data class BiquadTuple(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a0: Double,
        val a1: Double,
        val a2: Double,
    )

    private fun tokenValueAfter(
        tokens: List<String>,
        key: String,
    ): Double? {
        val idx = tokens.indexOfFirst { it.equals(key, ignoreCase = true) }
        if (idx < 0) return null
        val raw = tokens.getOrNull(idx + 1) ?: return null
        return raw.toDoubleOrNull()
    }
}

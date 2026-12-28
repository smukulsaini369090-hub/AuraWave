/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.equalizer

import com.metrolist.shared.audio.DeviceSubType
import com.metrolist.shared.network.createHttpClient
import com.metrolist.shared.utils.WHITESPACE_REGEX
import com.metrolist.shared.utils.normalizeForSearch
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val bracketedVariantRegex = Regex("""\s*\([^)]*\)""")

data class AutoEqEntry(
    val name: String,
    val source: String,
    val rig: String?,
    val form: String,
    val path: String,
)

data class AutoEqModel(
    val name: String,
    val entries: List<AutoEqEntry>,
)

object AutoEqCatalog {
    private const val RESULTS_URL = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results"

    private val client by lazy { createHttpClient() }
    private val mutex = Mutex()
    private var models: List<AutoEqModel>? = null

    suspend fun models(): List<AutoEqModel> =
        mutex.withLock {
            models ?: groupAutoEqModels(parseAutoEqIndex(fetch("$RESULTS_URL/INDEX.md"))).also { models = it }
        }

    suspend fun load(entry: AutoEqEntry): EqualizerProfile {
        val fileName = entry.path.substringAfterLast('/') + "%20ParametricEQ.txt"
        val (preamp, bands) = parseParametricEq(fetch("$RESULTS_URL/${entry.path}/$fileName")) ?: throw InvalidEqualizerProfileException()
        return EqualizerProfile(
            id = "autoeq:${entry.path}",
            name = entry.name,
            bands = bands,
            preamp = preamp,
            source = entry.source,
            rig = entry.rig ?: "unknown",
        )
    }

    private suspend fun fetch(url: String): String {
        val response = client.get(url)
        check(response.status.isSuccess()) { "AutoEq request failed: ${response.status}" }
        return response.bodyAsText()
    }
}

private val indexLine = Regex("""^- \[(.+)]\(\./(.+)\) by (.+?)(?: on (.+))?$""")

fun parseAutoEqIndex(markdown: String): List<AutoEqEntry> =
    markdown
        .lineSequence()
        .mapNotNull { line ->
            val (name, path, source, rig) = indexLine.matchEntire(line.trim())?.destructured ?: return@mapNotNull null
            val formDirectory = path.split('/').getOrNull(1) ?: return@mapNotNull null
            AutoEqEntry(name, source, rig.ifEmpty { null }, formDirectory.substringAfterLast("%20"), path)
        }.toList()

fun groupAutoEqModels(entries: List<AutoEqEntry>): List<AutoEqModel> =
    entries
        .groupBy { it.name.replace(bracketedVariantRegex, "").trim() }
        .map { (name, entries) -> AutoEqModel(name, entries) }
        .sortedBy { it.name.lowercase() }

fun searchAutoEqModels(
    models: List<AutoEqModel>,
    query: String,
): List<AutoEqModel> {
    val needle = query.trim().normalizeForSearch()
    if (needle.isEmpty()) return models
    val words = needle.split(WHITESPACE_REGEX)
    return models
        .map { model -> model to model.name.normalizeForSearch() }
        .filter { (_, name) -> words.all(name::contains) }
        .sortedBy { (_, name) ->
            when {
                name == needle -> 0
                name.startsWith(needle) -> 1
                name.split(' ', '-').any { it.startsWith(words.first()) } -> 2
                else -> 3
            }
        }.map { (model, _) -> model }
}

private val AUTOEQ_NOISE_SUFFIX_REGEX =
    Regex("""\b(hands[- ]?free|avrcp|a2dp|stereo|audio|le[_ ]audio)\b""", RegexOption.IGNORE_CASE)
private val AUTOEQ_NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")

private val AUTOEQ_GENERIC_BLOCKLIST =
    setOf(
        "bt audio",
        "bluetooth",
        "bluetooth audio",
        "bluetooth headphones",
        "bluetooth headset",
        "wireless headphones",
        "wireless headset",
        "wireless earbuds",
        "headphones",
        "headphone",
        "headset",
        "earbuds",
        "earphones",
        "car audio",
        "car multimedia",
        "my car",
        "speaker",
        "soundbar",
        "tv speaker",
        "airpods",
        "galaxy buds",
        "tws",
    )

private val PREFERRED_AUTOEQ_SOURCES = listOf("oratory1990", "crinacle", "rtings")

/**
 * Normalizes a Bluetooth headphone product name or AutoEq catalog model name for strict
 * exact-equality matching (never substring or fuzzy guessing).
 */
fun normalizeAutoEqModelName(raw: String): String {
    val stripped =
        raw
            .replace(bracketedVariantRegex, " ")
            .replace(AUTOEQ_NOISE_SUFFIX_REGEX, " ")
            .lowercase()
            .replace(AUTOEQ_NON_ALNUM_REGEX, " ")
            .trim()
    return stripped.replace(WHITESPACE_REGEX, " ")
}

/**
 * Strict, high-confidence exact-match lookup for verified Bluetooth headphones ONLY.
 * Returns `null` immediately for soundbars, cars, generic BT names, speakers, USB DACs,
 * ambiguous matches, or short/single-token labels.
 */
fun matchExactAutoEqEntry(
    deviceSubType: DeviceSubType,
    rawDeviceName: String,
    models: List<AutoEqModel>,
): AutoEqEntry? {
    if (deviceSubType != DeviceSubType.BT_HEADPHONES) return null
    val normalizedDevice = normalizeAutoEqModelName(rawDeviceName)
    if (normalizedDevice.length < 6) return null
    if (normalizedDevice in AUTOEQ_GENERIC_BLOCKLIST) return null
    val tokens = normalizedDevice.split(' ').filter { it.isNotBlank() }
    if (tokens.size < 2) return null

    val matchedModel =
        models.firstOrNull { model ->
            normalizeAutoEqModelName(model.name) == normalizedDevice
        } ?: return null

    return matchedModel.entries.minByOrNull { entry ->
        val src = entry.source.lowercase()
        val idx = PREFERRED_AUTOEQ_SOURCES.indexOfFirst { src.contains(it) }
        if (idx >= 0) idx else PREFERRED_AUTOEQ_SOURCES.size
    }
}

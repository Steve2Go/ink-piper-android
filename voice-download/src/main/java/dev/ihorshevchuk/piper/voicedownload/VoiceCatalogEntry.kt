package dev.ihorshevchuk.piper.voicedownload

import dev.ihorshevchuk.piper.tts.SystemVoices
import dev.ihorshevchuk.piper.tts.VoiceLabels

/**
 * Training-data provenance of a catalog voice, from its MODEL_CARD.
 * Every field is nullable,
 * so a partially-filled `training_data` object can never break parsing.
 */
data class TrainingData(
    val url: String?,
    val license: String?,
    val licenseRaw: String?
)

/**
 * An alternative model build from the catalog's top-level `variants`
 * field (today only "int8"). [modelUrl] is absolute; [sizeBytes] is the
 * variant model size. Variants carry no MD5 digest in the catalog.
 */
data class VoiceVariant(
    val modelPath: String,
    val modelUrl: String,
    val sizeBytes: Long
)

/**
 * One part of a split model build from the catalog's top-level `split`
 * field. [modelUrl] is absolute; [sizeBytes] and [md5Digest] come from
 * the catalog (null digest when it omits one).
 */
data class VoiceSplitPart(
    val modelPath: String,
    val modelUrl: String,
    val sizeBytes: Long,
    val md5Digest: String?
)

/**
 * A split form of the standard model: an encoder and a decoder file
 * that the synthesis engine loads as a pair instead of the full model,
 * delivering audio in smaller chunks. Splitting changes only how the
 * model is stored and streamed, not the audio it produces.
 */
data class VoiceSplit(
    val encoder: VoiceSplitPart,
    val decoder: VoiceSplitPart
) {
    /** Combined size of both parts. */
    val totalSizeBytes: Long get() = encoder.sizeBytes + decoder.sizeBytes
}

/**
 * One downloadable voice from the catalog.
 *
 * [key] is the catalog key and the installed file stem: `<key>.onnx` /
 * `<key>.onnx.json` in the voices directory, matching [FileVoiceStore]'s
 * naming. URLs are absolute; sizes and MD5 digests come from the catalog
 * (null when the catalog omits them).
 *
 * The license / training-data / variant fields are catalog enrichment:
 * optional, and absent on entries written before
 * they were added - parsing and behaviour are unchanged for those.
 */
data class VoiceCatalogEntry(
    val key: String,
    val displayName: String,
    val languageCode: String,
    val languageEnglish: String,
    val languageNative: String,
    val countryEnglish: String,
    val quality: String,
    val numSpeakers: Int,
    val onnxUrl: String,
    val configUrl: String?,
    val onnxSizeBytes: Long,
    val onnxMd5: String?,
    val configSizeBytes: Long,
    val configMd5: String?,
    /** Headline license (most restrictive of model vs training data). */
    val license: String? = null,
    /** License of the model itself, when the catalog separates it. */
    val modelLicense: String? = null,
    val trainingData: TrainingData? = null,
    /** The INT8 ("Compact") build, when the catalog offers one. */
    val int8Variant: VoiceVariant? = null,
    /** The split (encoder/decoder) form of the standard model, when offered. */
    val split: VoiceSplit? = null,
    /**
     * The name shown in lists in place of name + quality (catalog field
     * `display_name`), e.g. a pack named as a pack. [displayName] stays
     * the voice's own catalog `name`.
     */
    val friendlyName: String? = null,
    /** Short pack name (catalog field `pack_name`), e.g. "Semaine". */
    val packName: String? = null,
    /**
     * The speakers inside the model (catalog field `speaker_id_map`),
     * speaker key -> id, in id order. More than one makes the voice a
     * pack: one download, one system voice per speaker.
     */
    val speakers: Map<String, Int> = emptyMap(),
    /** Readable name per speaker key (catalog field `speaker_names`). */
    val speakerNames: Map<String, String> = emptyMap(),
    /** Level correction in decibels (catalog field `gain_db`). */
    val gainDb: Double? = null,
    /** Level correction per speaker key (catalog field `speaker_gains`). */
    val speakerGains: Map<String, Double> = emptyMap(),
    /** Pace correction (catalog field `speed`): 1.1 is 10% faster than asked. */
    val speed: Double? = null,
    /** Pitch and timing variability against the model's own: 1.15 a little more, 0.85 a little less. */
    val intonation: Double? = null,
    val rhythm: Double? = null,
    /**
     * Further languages (BCP 47) a one-voice model is listed under,
     * beside its own (catalog field `also_languages`).
     */
    val alsoLanguages: List<String> = emptyList(),
    /** Extra description per speaker key (catalog field `speaker_details`). */
    val speakerDetails: Map<String, String> = emptyMap(),
    /** System language (BCP 47) per speaker key (catalog field `speaker_languages`). */
    val speakerLanguages: Map<String, String> = emptyMap(),
    /**
     * System language (BCP 47) of a one-voice model whose speaker's
     * accent is not the language it is filed under (catalog field
     * `system_language`).
     */
    val systemLanguage: String? = null,
    /**
     * Where the voice is listed in place of its own language (catalog
     * field `language_group`): a language code ("en_IE") or a literal
     * group name ("English, various"). See [VoiceGroups].
     */
    val languageGroup: String? = null,
    /** Catalog field `recommended`: said in the title, and listed first. */
    val recommended: Boolean = false,
    /**
     * Full address per catalog file path, for files hosted outside the
     * catalog's usual host (catalog field `file_urls`). Already applied
     * to the URLs above; kept for reference.
     */
    val fileUrls: Map<String, String> = emptyMap(),
    /** A sample to play when there is no sample.mp3 beside the model (`sample_url`). */
    val sampleUrlOverride: String? = null
) {
    /** File name under the voices dir, e.g. "en_US-lessac-medium.onnx". */
    val modelFileName: String get() = "$key.onnx"

    /** Config file name under the voices dir, e.g. "en_US-lessac-medium.onnx.json". */
    val configFileName: String get() = "$key.onnx.json"

    /** Encoder part file name under the voices dir, e.g. "en_US-lessac-medium.encoder.onnx". */
    val encoderFileName: String get() = "$key.encoder.onnx"

    /** Decoder part file name under the voices dir, e.g. "en_US-lessac-medium.decoder.onnx". */
    val decoderFileName: String get() = "$key.decoder.onnx"

    /** Combined FP16 download size (0 when the catalog reports no sizes). */
    val totalSizeBytes: Long get() = onnxSizeBytes + configSizeBytes

    /** Canonical catalog language code, e.g. "en_GB" for "en-gb-x-rp". */
    val canonicalLanguageCode: String get() = LanguageCodes.canonical(languageCode)

    /** True when [format] selects the INT8 build for this voice. */
    fun isCompactSelected(format: VoiceFormat): Boolean =
        format == VoiceFormat.COMPACT && int8Variant != null

    /** Model URL a download under [format] fetches. */
    fun effectiveOnnxUrl(format: VoiceFormat): String =
        if (isCompactSelected(format)) int8Variant!!.modelUrl else onnxUrl

    /** Model size a download under [format] fetches. */
    fun effectiveOnnxSizeBytes(format: VoiceFormat): Long =
        if (isCompactSelected(format)) int8Variant!!.sizeBytes else onnxSizeBytes

    /**
     * MD5 to verify the model download against, or null to skip the MD5
     * check: the catalog serves no digest for variants (size check only
     * for INT8).
     */
    fun effectiveOnnxMd5(format: VoiceFormat): String? =
        if (isCompactSelected(format)) null else onnxMd5

    /** Combined download size under [format] (config is shared by both). */
    fun effectiveTotalSizeBytes(format: VoiceFormat): Long =
        effectiveOnnxSizeBytes(format) + configSizeBytes

    /**
     * The split this voice downloads under [format], or null: the
     * catalog's split describes the standard model, so it applies to
     * Standard downloads only. Compact (INT8) voices have no split
     * build and always download and play as a single model file.
     */
    fun streamingSplit(format: VoiceFormat): VoiceSplit? =
        if (format == VoiceFormat.STANDARD) split else null

    /**
     * Combined download size under [format] when [streaming] is on:
     * a voice with a split downloads the encoder + decoder parts
     * instead of the full model, so the parts (plus the shared
     * config) are what counts.
     */
    fun effectiveTotalSizeBytes(format: VoiceFormat, streaming: Boolean): Long {
        val split = if (streaming) streamingSplit(format) else null
        return if (split != null) split.totalSizeBytes + configSizeBytes
        else effectiveTotalSizeBytes(format)
    }

    /**
     * Hosted sample audio for listening before installing: the
     * catalog's `sample_url` when it gives one, else `sample.mp3` in
     * the same catalog directory as the model file.
     */
    val sampleUrl: String
        get() = sampleUrlOverride ?: (onnxUrl.substringBeforeLast("/") + "/sample.mp3")

    // ------------------------------------------------------------------
    // Names
    // ------------------------------------------------------------------

    /**
     * The voice's name without the recommendation: the catalog's
     * `display_name`, else its own name made readable plus quality
     * ("northern_english_male" + "medium" -> "Northern English Male medium").
     */
    val baseTitle: String
        get() = friendlyName ?: (VoiceNames.tidy(displayName) + " " + quality)

    /** The name shown for this voice in lists. */
    val title: String
        get() = if (recommended) "$baseTitle (Recommended)" else baseTitle

    // ------------------------------------------------------------------
    // Packs
    // ------------------------------------------------------------------

    /** True for a model with several speakers, each its own system voice. */
    val isPack: Boolean get() = speakers.size > 1

    /** Number of voices inside a pack (0 for a one-voice model). */
    val speakerCount: Int get() = if (isPack) speakers.size else 0

    /** Speaker keys in speaker-id order (empty for a one-voice model). */
    val speakerKeys: List<String>
        get() = if (isPack) speakers.entries.sortedBy { it.value }.map { it.key } else emptyList()

    /** Display label of one speaker: its name, then " · detail" when it has one. */
    fun speakerLabel(speakerKey: String): String {
        val name = speakerNames[speakerKey] ?: VoiceNames.tidy(speakerKey)
        val detail = speakerDetails[speakerKey]
        return if (detail.isNullOrEmpty()) name else "$name · $detail"
    }

    /**
     * The pack's speakers labelled for display, in speaker-id order.
     * Inside a language list ([group] is that list's language code),
     * the speakers registered under that language come first.
     */
    fun speakerLabels(group: String? = null): List<String> {
        var keys = speakerKeys
        if (group != null) {
            val (matching, others) = keys.partition { key ->
                speakerLanguages[key]?.let(LanguageCodes::canonical) == group
            }
            keys = matching + others
        }
        return keys.map(::speakerLabel)
    }

    /**
     * The lines a pack's row shows under its title: at most
     * [maxListed] speakers, then "+ N more". Empty for a one-voice model.
     */
    fun speakerLines(group: String? = null, maxListed: Int = MAX_LISTED_SPEAKERS): List<String> {
        val labels = speakerLabels(group)
        if (labels.size <= maxListed) return labels
        return labels.take(maxListed) + "+ ${labels.size - maxListed} more"
    }

    // ------------------------------------------------------------------
    // System voices
    // ------------------------------------------------------------------

    /**
     * What the TTS service needs to know about this voice once
     * installed, stored beside the model (the service has no catalog).
     */
    fun systemLabels(): VoiceLabels =
        if (isPack) {
            VoiceLabels(
                speakerLanguages = speakerLanguages.filterKeys { it in speakers },
                speakerOrder = speakerKeys,
                gainDb = gainDb,
                speakerGains = speakerGains.filterKeys { it in speakers },
                speed = speed,
                intonation = intonation,
                rhythm = rhythm
            )
        } else {
            VoiceLabels(
                systemLanguage = systemLanguage, gainDb = gainDb, speed = speed,
                intonation = intonation, rhythm = rhythm
            )
        }

    /**
     * The name of the system voice this entry becomes
     * (`android.speech.tts.Voice.getName()`): the key itself, or for a
     * pack `<key>#<speaker>` of the first speaker registered under
     * [language] ("en-AU" or "en_AU"), else of its first speaker.
     */
    fun systemVoiceName(language: String? = null): String {
        val keys = speakerKeys
        if (keys.isEmpty()) return key
        val wanted = language?.trim()?.takeIf { it.isNotEmpty() }?.let(LanguageCodes::canonical)
        val match = keys.firstOrNull { speaker ->
            wanted != null && speakerLanguages[speaker]?.let(LanguageCodes::canonical) == wanted
        }
        return SystemVoices.voiceName(key, match ?: keys.first())
    }

    /**
     * Community sample (rhasspy piper-samples), used when the hosted
     * sample is missing.
     */
    val fallbackSampleUrl: String
        get() {
            val code = canonicalLanguageCode
            val family = code.substringBefore("_")
            return "https://rhasspy.github.io/piper-samples/samples/" +
                "$family/$code/$displayName/$quality/speaker_0.mp3"
        }

    companion object {
        /** Longest list of pack voices a row spells out before "+ N more". */
        const val MAX_LISTED_SPEAKERS = 8
    }
}

/** Readable names from catalog and config identifiers. */
object VoiceNames {
    /**
     * "northern_english_male" -> "Northern English Male": underscores
     * become spaces and each word is capitalised.
     */
    fun tidy(name: String): String =
        name.replace('_', ' ').split(' ').joinToString(" ") { word ->
            word.lowercase().replaceFirstChar { it.uppercaseChar() }
        }
}

package dev.ihorshevchuk.piper.tts

import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * A Piper voice available to the TTS service: `<name>.onnx` plus its
 * optional `<name>.onnx.json` config (null configPath means the native
 * layer uses modelPath + ".json").
 *
 * A split voice has NO `<name>.onnx`: [modelFile] is then the path the
 * model file would occupy, kept as the stem anchor - the native layer
 * derives `<name>.encoder.onnx` / `<name>.decoder.onnx` from it and
 * loads the pair instead. [splitOnly] marks that storage form.
 */
data class VoiceInfo(
    val name: String,
    val locale: Locale,
    val modelFile: File,
    val configFile: File?,
    val splitOnly: Boolean = false,
    /**
     * Set on a system voice that is one speaker of a pack (see
     * [SystemVoices]): the speaker's key and id in the model config.
     * Null on a model's own entry - synthesis then uses the model's
     * default speaker.
     */
    val speakerKey: String? = null,
    val speakerId: Int? = null,
    /**
     * The installed model this voice speaks with: [name] itself, or for
     * a pack speaker ("en_GB-vctk-medium#p264") the name before the
     * separator. Voices sharing a [modelName] share one loaded model.
     */
    val modelName: String = name,
    /**
     * Factor applied to this voice's samples so voices play at a similar
     * loudness, from the catalog's level for it (1 when it gives none).
     */
    val gain: Float = 1f,
    /** How much faster than asked this voice speaks (catalog `speed`). */
    val pace: Float = 1f,
    /** Pitch and timing variability against the model's own (catalog `intonation`, `rhythm`). */
    val intonation: Float = 1f,
    val rhythm: Float = 1f
)

/**
 * Source of installed voices.
 *
 * The download manager + voice catalog UI (a later step) fill the backing
 * directory; the service only reads through this interface, so the catalog
 * can later be swapped for a richer implementation without touching the
 * service.
 */
interface VoiceStore {
    /** All installed voices, sorted by name. Empty when none are installed. */
    fun listVoices(): List<VoiceInfo>

    /** Voice with exactly [name], or null. */
    fun findVoice(name: String): VoiceInfo?

    /**
     * The voices the system sees: like [listVoices], but with each pack
     * replaced by one voice per speaker, and every voice under the
     * locale the catalog registers it with (see [SystemVoices]).
     */
    fun listSystemVoices(): List<VoiceInfo> = listVoices()

    /** The system voice a client means by [name] (see [SystemVoices.find]). */
    fun findSystemVoice(name: String): VoiceInfo? =
        SystemVoices.find(listSystemVoices(), name)
}

/**
 * [VoiceStore] backed by a plain directory of `<name>.onnx` files
 * (e.g. `<files>/voices/`), each optionally accompanied by
 * `<name>.onnx.json`.
 *
 * Split voices are stored as an encoder/decoder pair
 * (`<name>.encoder.onnx` + `<name>.decoder.onnx`) with no model file;
 * the pair parts themselves are never voices. A voice is listed when
 * its model file is present, or when a complete pair is present
 * (an incomplete pair is a partial download, not a voice).
 *
 * Takes a [java.io.File] instead of a Context so it stays JVM-testable.
 */
class FileVoiceStore(private val voicesDir: File) : VoiceStore {

    override fun listVoices(): List<VoiceInfo> {
        if (!voicesDir.isDirectory) return emptyList()
        val files = voicesDir.listFiles { f -> f.isFile } ?: return emptyList()
        val names = sortedSetOf<String>()
        for (f in files) {
            when {
                f.name.endsWith(ENCODER_SUFFIX) ||
                    f.name.endsWith(DECODER_SUFFIX) -> {
                    // A pair part: the voice counts only when the pair
                    // is complete (checked below); never a voice itself.
                    val name = f.name.removeSuffix(ENCODER_SUFFIX)
                        .removeSuffix(DECODER_SUFFIX)
                    if (hasCompleteSplitPair(voicesDir, name)) names.add(name)
                }
                f.name.endsWith(".onnx") ->
                    names.add(f.name.removeSuffix(".onnx"))
            }
        }
        return names.mapNotNull { name ->
            val locale = parseLocale(name) ?: return@mapNotNull null
            val modelFile = File(voicesDir, "$name.onnx")
            val config = File(voicesDir, "$name.onnx.json").takeIf { it.isFile }
            VoiceInfo(
                name, locale, modelFile, config,
                splitOnly = !modelFile.isFile
            )
        }
    }

    override fun findVoice(name: String): VoiceInfo? =
        listVoices().find { it.name == name }

    override fun listSystemVoices(): List<VoiceInfo> =
        listVoices().flatMap { model ->
            val extras = extrasFor(model)
            SystemVoices.expand(model, extras.speakers, extras.labels)
        }

    /**
     * A model's speaker map and catalog sidecar. Both are small JSON
     * files read on every voice listing, so they are kept until the
     * file on disk changes.
     */
    private class Extras(
        val stamp: String,
        val speakers: Map<String, Int>,
        val labels: VoiceLabels?
    )

    private val extrasCache = ConcurrentHashMap<String, Extras>()

    private fun extrasFor(model: VoiceInfo): Extras {
        val labelsFile = File(voicesDir, VoiceLabels.fileName(model.name))
        val stamp = stampOf(model.configFile) + "|" + stampOf(labelsFile)
        extrasCache[model.name]?.let { if (it.stamp == stamp) return it }
        val speakers = try {
            model.configFile?.takeIf { it.isFile }
                ?.let { SystemVoices.speakersFromConfig(it.readText()) }
        } catch (_: Exception) {
            null
        } ?: emptyMap()
        val extras = Extras(stamp, speakers, VoiceLabels.read(voicesDir, model.name))
        extrasCache[model.name] = extras
        return extras
    }

    private fun stampOf(file: File?): String =
        if (file != null && file.isFile) "${file.lastModified()}:${file.length()}" else "-"

    companion object {
        /**
         * Name of the voices directory under the app's filesDir, shared by
         * the TTS service, the settings UI and the voice download manager.
         * Additive constant - existing call sites keep their literals.
         */
        const val VOICES_DIR_NAME = "voices"

        /** File suffix of a split voice's encoder part. */
        const val ENCODER_SUFFIX = ".encoder.onnx"

        /** File suffix of a split voice's decoder part. */
        const val DECODER_SUFFIX = ".decoder.onnx"

        /** Encoder file name for voice [name], e.g. "en_US-amy-medium.encoder.onnx". */
        fun encoderFileName(name: String): String = "$name$ENCODER_SUFFIX"

        /** Decoder file name for voice [name], e.g. "en_US-amy-medium.decoder.onnx". */
        fun decoderFileName(name: String): String = "$name$DECODER_SUFFIX"

        /** True when both split parts of voice [name] are present in [dir]. */
        fun hasCompleteSplitPair(dir: File, name: String): Boolean =
            File(dir, encoderFileName(name)).isFile &&
                File(dir, decoderFileName(name)).isFile

        /**
         * Parses the locale prefix of a Piper voice name:
         * "en_US-lessac-medium" -> Locale("en", "US").
         * Null when the name has no recognizable `ll_CC-` prefix.
         */
        fun parseLocale(voiceName: String): Locale? {
            val tag = voiceName.substringBefore('-')
            val parts = tag.split('_')
            if (parts.size < 2) return null
            val lang = LanguageNormalizer.normalizeLanguage(parts[0])
            if (lang.length != 2) return null
            val country = LanguageNormalizer.normalizeCountry(parts[1])
            return Locale(lang, country)
        }
    }
}

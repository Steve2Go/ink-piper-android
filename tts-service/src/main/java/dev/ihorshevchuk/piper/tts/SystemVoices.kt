package dev.ihorshevchuk.piper.tts

import org.json.JSONObject
import java.util.Locale

/**
 * Turns installed models into the voices the system sees.
 *
 * A one-voice model is one system voice, named after the model
 * ("en_GB-cori-medium"). A pack (a model whose config lists more than
 * one speaker) is one system voice PER SPEAKER, named
 * `<model>#<speaker key>` ("en_GB-vctk-medium#p264"); the bare model
 * name is not listed but still resolves, to the pack's first speaker.
 *
 * Each voice carries its own locale: the catalog can register a voice
 * under another language than the one in its file name (an Irish
 * speaker filed under en_GB), and a pack's speakers can each have
 * their own ([VoiceLabels]).
 *
 * Pure JVM - unit-testable.
 */
object SystemVoices {

    /** Between a pack's model name and a speaker key in a voice name. */
    const val SPEAKER_SEPARATOR = '#'

    fun voiceName(modelName: String, speakerKey: String): String =
        modelName + SPEAKER_SEPARATOR + speakerKey

    /** "en_GB-vctk-medium#p264" -> "en_GB-vctk-medium"; other names unchanged. */
    fun modelName(voiceName: String): String = voiceName.substringBefore(SPEAKER_SEPARATOR)

    /** "en_GB-vctk-medium#p264" -> "p264"; null for a name without a speaker. */
    fun speakerKey(voiceName: String): String? =
        if (voiceName.indexOf(SPEAKER_SEPARATOR) >= 0) voiceName.substringAfter(SPEAKER_SEPARATOR)
        else null

    /** "en-IE" / "en_IE" -> Locale("en", "IE"); null when not a language tag. */
    fun localeForTag(tag: String?): Locale? {
        if (tag.isNullOrBlank()) return null
        val parts = tag.trim().split('-', '_').filter { it.isNotEmpty() }
        val first = parts.firstOrNull() ?: return null
        val language = LanguageNormalizer.normalizeLanguage(first)
        if (language.length !in 2..3 || !language.all { it.isLetter() }) return null
        val country = parts.getOrNull(1)?.let(LanguageNormalizer::normalizeCountry) ?: ""
        return Locale(language, country)
    }

    /**
     * The `speaker_id_map` of a model config (`.onnx.json`), ordered by
     * speaker id. Empty when the config has none or is malformed.
     */
    fun speakersFromConfig(json: String): Map<String, Int> {
        val map = try {
            JSONObject(json).optJSONObject("speaker_id_map")
        } catch (_: Exception) {
            null
        } ?: return emptyMap()
        val speakers = ArrayList<Pair<String, Int>>()
        val keys = map.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val id = map.optInt(key, -1)
            if (key.isNotEmpty() && id >= 0) speakers.add(key to id)
        }
        speakers.sortBy { it.second }
        return speakers.toMap(LinkedHashMap())
    }

    /**
     * The system voices of one installed [model]. [speakers] is its
     * config's speaker map (key -> id); [labels] its catalog sidecar.
     */
    fun expand(
        model: VoiceInfo,
        speakers: Map<String, Int>,
        labels: VoiceLabels?
    ): List<VoiceInfo> {
        if (speakers.size <= 1) {
            val locale = localeForTag(labels?.systemLanguage) ?: model.locale
            return listOf(
                model.copy(
                    locale = locale,
                    gain = labels?.gainFactor(null) ?: 1f,
                    pace = labels?.paceFactor() ?: 1f,
                    intonation = labels?.intonationFactor() ?: 1f,
                    rhythm = labels?.rhythmFactor() ?: 1f
                )
            )
        }
        val byId = speakers.entries.sortedBy { it.value }.map { it.key }
        // The catalog's speakers, in its order, when it lists them: "first
        // speaker" then means the same here as in the catalog, and a
        // speaker the catalog leaves out of a pack is not a system voice.
        val listed = labels?.speakerOrder.orEmpty().filter { it in speakers }.distinct()
        val ordered = listed.ifEmpty { byId }
        return ordered.map { key ->
            model.copy(
                name = voiceName(model.name, key),
                locale = localeForTag(labels?.speakerLanguages?.get(key)) ?: model.locale,
                speakerKey = key,
                speakerId = speakers.getValue(key),
                modelName = model.name,
                gain = labels?.gainFactor(key) ?: 1f,
                pace = labels?.paceFactor() ?: 1f,
                intonation = labels?.intonationFactor() ?: 1f,
                rhythm = labels?.rhythmFactor() ?: 1f
            )
        }
    }

    /**
     * The voice a client means by [name]: that exact system voice, or
     * for the bare name of a pack its first speaker. Null when no such
     * voice is installed.
     */
    fun find(voices: List<VoiceInfo>, name: String): VoiceInfo? =
        voices.find { it.name == name } ?: voices.find { it.modelName == name }
}

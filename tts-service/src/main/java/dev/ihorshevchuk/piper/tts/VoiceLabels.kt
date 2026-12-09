package dev.ihorshevchuk.piper.tts

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What the voice catalog says about an installed voice that the TTS
 * service needs but the model config does not hold. The service has no
 * catalog, so the app stores this next to the model at download time
 * (`<key>.labels.json`) and refreshes it whenever the catalog loads.
 *
 * Every field is optional: a voice without a sidecar (an imported
 * model, or one installed before sidecars existed) is registered under
 * the language in its file name.
 */
data class VoiceLabels(
    /** System language (BCP 47, "en-IE") of a one-voice model. */
    val systemLanguage: String? = null,
    /** System language (BCP 47) per speaker key of a pack. */
    val speakerLanguages: Map<String, String> = emptyMap(),
    /** Speaker keys of a pack, in speaker-id order. */
    val speakerOrder: List<String> = emptyList(),
    /**
     * Level correction in decibels so voices play at a similar loudness
     * (catalog field `gain_db`); for a pack, the correction of a speaker
     * without one of its own.
     */
    val gainDb: Double? = null,
    /** Level correction per speaker key of a pack (`speaker_gains`). */
    val speakerGains: Map<String, Double> = emptyMap(),
    /**
     * Pace correction (catalog field `speed`): 1.1 speaks 10% faster
     * than asked, for a voice that is naturally slow.
     */
    val speed: Double? = null,
    /**
     * How lively the pitch (catalog field `intonation`) and how uneven
     * the timing (`rhythm`) are, against the model's own settings: 1.15
     * a little more, 0.85 a little less.
     */
    val intonation: Double? = null,
    val rhythm: Double? = null
) {
    val isEmpty: Boolean
        get() = systemLanguage == null && speakerLanguages.isEmpty() && speakerOrder.isEmpty() &&
            gainDb == null && speakerGains.isEmpty() && speed == null &&
            intonation == null && rhythm == null

    /** How much faster than asked the voice speaks; 1 for no correction. */
    /** [intonation] as a factor: 1 when there is none, within 0.5..1.5. */
    fun intonationFactor(): Float = variability(intonation)

    /** [rhythm] as a factor, in the same way. */
    fun rhythmFactor(): Float = variability(rhythm)

    private fun variability(value: Double?): Float {
        if (value == null || value.isNaN() || value <= 0.0) return 1f
        return value.coerceIn(0.5, 1.5).toFloat()
    }

    fun paceFactor(): Float {
        val value = speed ?: return 1f
        return if (value > 0) value.coerceIn(0.5, 2.0).toFloat() else 1f
    }

    /**
     * The factor to multiply a voice's samples by ([speakerKey] null for
     * a one-voice model). Kept within +/-20 dB whatever is stored.
     */
    fun gainFactor(speakerKey: String?): Float {
        val decibels = (speakerKey?.let { speakerGains[it] } ?: gainDb ?: 0.0).coerceIn(-20.0, 20.0)
        return Math.pow(10.0, decibels / 20.0).toFloat()
    }

    fun toJson(): String {
        val root = JSONObject()
        systemLanguage?.let { root.put(KEY_SYSTEM_LANGUAGE, it) }
        if (speakerLanguages.isNotEmpty()) {
            val languages = JSONObject()
            for ((key, language) in speakerLanguages.toSortedMap()) languages.put(key, language)
            root.put(KEY_SPEAKER_LANGUAGES, languages)
        }
        if (speakerOrder.isNotEmpty()) {
            root.put(KEY_SPEAKER_ORDER, JSONArray(speakerOrder))
        }
        gainDb?.let { root.put(KEY_GAIN_DB, it) }
        if (speakerGains.isNotEmpty()) {
            val gains = JSONObject()
            for ((key, gain) in speakerGains.toSortedMap()) gains.put(key, gain)
            root.put(KEY_SPEAKER_GAINS, gains)
        }
        speed?.let { root.put(KEY_SPEED, it) }
        intonation?.let { root.put(KEY_INTONATION, it) }
        rhythm?.let { root.put(KEY_RHYTHM, it) }
        return root.toString()
    }

    companion object {
        private const val KEY_SYSTEM_LANGUAGE = "system_language"
        private const val KEY_SPEAKER_LANGUAGES = "speaker_languages"
        private const val KEY_SPEAKER_ORDER = "speaker_order"
        private const val KEY_GAIN_DB = "gain_db"
        private const val KEY_SPEAKER_GAINS = "speaker_gains"
        private const val KEY_SPEED = "speed"
        private const val KEY_INTONATION = "intonation"
        private const val KEY_RHYTHM = "rhythm"

        /** File suffix of the sidecar, after the voice key. */
        const val FILE_SUFFIX = ".labels.json"

        fun fileName(voiceKey: String): String = voiceKey + FILE_SUFFIX

        /** Null for malformed JSON; unknown fields are ignored. */
        fun fromJson(json: String): VoiceLabels? {
            val root = try {
                JSONObject(json)
            } catch (_: Exception) {
                return null
            }
            val languages = LinkedHashMap<String, String>()
            root.optJSONObject(KEY_SPEAKER_LANGUAGES)?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = obj.optString(key, "")
                    if (value.isNotEmpty()) languages[key] = value
                }
            }
            val order = ArrayList<String>()
            root.optJSONArray(KEY_SPEAKER_ORDER)?.let { array ->
                for (i in 0 until array.length()) {
                    val key = array.optString(i, "")
                    if (key.isNotEmpty()) order.add(key)
                }
            }
            val gains = LinkedHashMap<String, Double>()
            root.optJSONObject(KEY_SPEAKER_GAINS)?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = obj.optDouble(key)
                    if (!value.isNaN()) gains[key] = value
                }
            }
            return VoiceLabels(
                systemLanguage = root.optString(KEY_SYSTEM_LANGUAGE, "").takeIf { it.isNotEmpty() },
                speakerLanguages = languages,
                speakerOrder = order,
                gainDb = root.optDouble(KEY_GAIN_DB).takeIf { !it.isNaN() },
                speakerGains = gains,
                speed = root.optDouble(KEY_SPEED).takeIf { !it.isNaN() },
                intonation = root.optDouble(KEY_INTONATION).takeIf { !it.isNaN() },
                rhythm = root.optDouble(KEY_RHYTHM).takeIf { !it.isNaN() }
            )
        }

        /** The sidecar of voice [voiceKey] in [voicesDir], or null. */
        fun read(voicesDir: File, voiceKey: String): VoiceLabels? {
            val file = File(voicesDir, fileName(voiceKey))
            if (!file.isFile) return null
            return try {
                fromJson(file.readText())
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Stores [labels] as the sidecar of [voiceKey]; empty or null
         * labels remove it. Returns true when the stored file changed.
         */
        fun write(voicesDir: File, voiceKey: String, labels: VoiceLabels?): Boolean {
            val file = File(voicesDir, fileName(voiceKey))
            if (labels == null || labels.isEmpty) {
                return file.isFile && file.delete()
            }
            val json = labels.toJson()
            try {
                if (file.isFile && file.readText() == json) return false
                voicesDir.mkdirs()
                val temp = File(voicesDir, file.name + ".tmp")
                temp.writeText(json)
                if (!temp.renameTo(file)) {
                    file.writeText(json)
                    temp.delete()
                }
                return true
            } catch (_: Exception) {
                return false
            }
        }
    }
}

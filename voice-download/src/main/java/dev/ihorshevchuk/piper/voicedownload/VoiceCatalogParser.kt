package dev.ihorshevchuk.piper.voicedownload

import org.json.JSONObject

/**
 * Parses a piper-voices `voices.json` document (this app's curated
 * list, or the upstream HuggingFace one) into [VoiceCatalogEntry]s.
 * Fields it does not know are ignored.
 *
 * Uses org.json (built into Android) rather than a serialization library so
 * the code survives R8/minification untouched. Malformed documents and
 * entries without an `.onnx` file yield an empty list / skipped entry,
 * never an exception.
 */
object VoiceCatalogParser {

    fun parse(json: String, source: VoiceCatalogSource): List<VoiceCatalogEntry> {
        val entries = mutableListOf<VoiceCatalogEntry>()
        val root = try {
            JSONObject(json)
        } catch (_: Exception) {
            return emptyList()
        }
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            try {
                parseEntry(key, root.getJSONObject(key), source)?.let { entries.add(it) }
            } catch (_: Exception) {
                // Skip the broken entry, keep the rest of the catalog.
            }
        }
        return entries.sortedWith(
            compareBy({ it.languageEnglish }, { it.displayName }, { it.quality })
        )
    }

    private fun parseEntry(
        key: String,
        obj: JSONObject,
        source: VoiceCatalogSource
    ): VoiceCatalogEntry? {
        val lang = obj.optJSONObject("language")
        val files = obj.optJSONObject("files") ?: return null

        var onnxPath: String? = null
        var onnxSize = 0L
        var onnxMd5: String? = null
        var configPath: String? = null
        var configSize = 0L
        var configMd5: String? = null

        val fileKeys = files.keys()
        while (fileKeys.hasNext()) {
            val path = fileKeys.next()
            val meta = files.optJSONObject(path) ?: continue
            val size = meta.optLong("size_bytes", 0)
            val md5 = meta.optString("md5_digest").takeIf { it.isNotEmpty() }
            when {
                path.endsWith(".onnx.json") -> {
                    configPath = path; configSize = size; configMd5 = md5
                }
                path.endsWith(".onnx") -> {
                    onnxPath = path; onnxSize = size; onnxMd5 = md5
                }
            }
        }
        // No model file (e.g. a MODEL_CARD-only entry): not downloadable.
        val model = onnxPath ?: return null

        // Files hosted outside the catalog's usual host name their full
        // address here; every other path resolves against the files base.
        val fileUrls = stringMap(obj, "file_urls")
        fun urlFor(path: String): String = fileUrls[path] ?: (source.filesBaseUrl + path)

        // Catalog enrichment (licenses + INT8 variant), all optional:
        // entries written before it was added parse exactly as before.
        val trainingData = obj.optJSONObject("training_data")?.let { td ->
            TrainingData(
                url = td.optString("url").takeIf { it.isNotEmpty() },
                license = td.optString("license").takeIf { it.isNotEmpty() },
                licenseRaw = td.optString("license_raw").takeIf { it.isNotEmpty() }
            )
        }
        val int8Variant = obj.optJSONObject("variants")
            ?.optJSONObject("int8")
            ?.let { variant ->
                val path = variant.optString("model").takeIf { it.isNotEmpty() }
                    ?: return@let null
                VoiceVariant(
                    modelPath = path,
                    modelUrl = urlFor(path),
                    sizeBytes = variant.optLong("size_bytes", 0)
                )
            }
        // Split (encoder/decoder) form of the standard model, from the
        // top-level `split` field. Optional like the other enrichment:
        // either part missing or malformed means no split, never a
        // broken entry.
        val split = obj.optJSONObject("split")?.let { splitObj ->
            fun part(name: String): VoiceSplitPart? {
                val partObj = splitObj.optJSONObject(name) ?: return null
                val path = partObj.optString("model").takeIf { it.isNotEmpty() }
                    ?: return null
                return VoiceSplitPart(
                    modelPath = path,
                    modelUrl = urlFor(path),
                    sizeBytes = partObj.optLong("size_bytes", 0),
                    md5Digest = partObj.optString("md5_digest")
                        .takeIf { it.isNotEmpty() }
                )
            }
            val encoder = part("encoder")
            val decoder = part("decoder")
            if (encoder != null && decoder != null) {
                VoiceSplit(encoder, decoder)
            } else {
                null
            }
        }

        return VoiceCatalogEntry(
            key = key,
            displayName = obj.optString("name", key).ifEmpty { key },
            languageCode = lang?.optString("code", "") ?: "",
            languageEnglish = lang?.optString("name_english", "") ?: "",
            languageNative = lang?.optString("name_native", "") ?: "",
            countryEnglish = lang?.optString("country_english", "") ?: "",
            quality = obj.optString("quality", "medium").ifEmpty { "medium" },
            numSpeakers = obj.optInt("num_speakers", 1).coerceAtLeast(1),
            onnxUrl = urlFor(model),
            configUrl = configPath?.let(::urlFor),
            onnxSizeBytes = onnxSize,
            onnxMd5 = onnxMd5,
            configSizeBytes = configSize,
            configMd5 = configMd5,
            license = obj.optString("license").takeIf { it.isNotEmpty() },
            modelLicense = obj.optString("model_license").takeIf { it.isNotEmpty() },
            trainingData = trainingData,
            int8Variant = int8Variant,
            split = split,
            // This app's additions to the catalog, all optional. A field
            // of the wrong shape reads as absent, never as a broken entry.
            friendlyName = string(obj, "display_name"),
            packName = string(obj, "pack_name"),
            speakers = speakerMap(obj),
            speakerNames = stringMap(obj, "speaker_names"),
            gainDb = (obj.opt("gain_db") as? Number)?.toDouble(),
            speakerGains = numberMap(obj, "speaker_gains"),
            speed = (obj.opt("speed") as? Number)?.toDouble(),
            intonation = (obj.opt("intonation") as? Number)?.toDouble(),
            rhythm = (obj.opt("rhythm") as? Number)?.toDouble(),
            alsoLanguages = stringList(obj, "also_languages"),
            speakerDetails = stringMap(obj, "speaker_details"),
            speakerLanguages = stringMap(obj, "speaker_languages"),
            systemLanguage = string(obj, "system_language"),
            languageGroup = string(obj, "language_group"),
            recommended = obj.optBoolean("recommended", false),
            fileUrls = fileUrls,
            sampleUrlOverride = string(obj, "sample_url")
        )
    }

    /** A non-empty string field, or null (also when it is not a string). */
    private fun string(obj: JSONObject, name: String): String? =
        (obj.opt(name) as? String)?.trim()?.takeIf { it.isNotEmpty() }

    /** An array field of non-empty strings; other values are skipped. */
    private fun stringList(obj: JSONObject, name: String): List<String> {
        val array = obj.optJSONArray(name) ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            (array.opt(index) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    /** An object field of string values; other values are skipped. */
    private fun stringMap(obj: JSONObject, name: String): Map<String, String> {
        val map = obj.optJSONObject(name) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = map.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = map.opt(key) as? String ?: continue
            if (key.isNotEmpty() && value.isNotEmpty()) out[key] = value
        }
        return out
    }

    private fun numberMap(obj: JSONObject, name: String): Map<String, Double> {
        val map = obj.optJSONObject(name) ?: return emptyMap()
        val out = LinkedHashMap<String, Double>()
        val keys = map.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = (map.opt(key) as? Number)?.toDouble() ?: continue
            if (key.isNotEmpty()) out[key] = value
        }
        return out
    }

    /** `speaker_id_map`: speaker key -> id, ordered by id. */
    private fun speakerMap(obj: JSONObject): Map<String, Int> {
        val map = obj.optJSONObject("speaker_id_map") ?: return emptyMap()
        val speakers = ArrayList<Pair<String, Int>>()
        val keys = map.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val id = (map.opt(key) as? Number)?.toInt() ?: continue
            if (key.isNotEmpty() && id >= 0) speakers.add(key to id)
        }
        speakers.sortBy { it.second }
        return speakers.toMap(LinkedHashMap())
    }
}

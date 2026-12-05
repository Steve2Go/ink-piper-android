package dev.ihorshevchuk.piper.voicedownload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/** The fields this app adds to the catalog: optional, and never fatal. */
class CatalogExtrasTest {

    private val source = VoiceCatalogSource(
        catalogUrl = "https://example.invalid/voices.json",
        filesBaseUrl = "https://example.invalid/resolve/main/"
    )

    private fun files(key: String) = """
        "files": {
          "en/$key.onnx": {"size_bytes": 10, "md5_digest": "aa"},
          "en/$key.onnx.json": {"size_bytes": 2, "md5_digest": "bb"}
        }
    """.trimIndent()

    private fun parseOne(key: String, body: String): VoiceCatalogEntry =
        VoiceCatalogParser.parse(
            """{"$key": {"name": "some_voice", "quality": "medium",
                "language": {"code": "en_GB", "name_english": "English"},
                ${files(key)} $body}}""",
            source
        ).single()

    @Test
    fun `an entry without extras has none`() {
        val entry = parseOne("en_GB-some_voice-medium", "")
        assertNull(entry.friendlyName)
        assertNull(entry.packName)
        assertNull(entry.systemLanguage)
        assertNull(entry.languageGroup)
        assertNull(entry.sampleUrlOverride)
        assertFalse(entry.recommended)
        assertFalse(entry.isPack)
        assertTrue(entry.speakers.isEmpty())
        assertTrue(entry.fileUrls.isEmpty())
        assertEquals("Some Voice medium", entry.title)
        assertEquals("https://example.invalid/resolve/main/en/sample.mp3", entry.sampleUrl)
    }

    @Test
    fun `extras are read and unknown fields ignored`() {
        val entry = parseOne(
            "en_GB-some_voice-medium",
            """, "display_name": "Some Pack", "pack_name": "Some", "recommended": true,
               "speaker_id_map": {"b_two": 1, "a_one": 0, "c": 2},
               "speaker_names": {"a_one": "Ada"},
               "speaker_details": {"a_one": "Kent", "c": ""},
               "speaker_languages": {"c": "en-AU"},
               "language_group": "English, various",
               "sample_url": "https://elsewhere.invalid/s.wav",
               "something_new": {"nested": [1, 2, 3]}, "another": 7"""
        )
        assertEquals("Some Pack (Recommended)", entry.title)
        assertEquals("Some Pack", entry.baseTitle)
        assertEquals("Some", entry.packName)
        assertTrue(entry.isPack)
        // Speaker-id order, whatever order the catalog writes them in.
        assertEquals(listOf("a_one", "b_two", "c"), entry.speakerKeys)
        assertEquals(listOf("Ada · Kent", "B Two", "C"), entry.speakerLabels())
        assertEquals(listOf("C", "Ada · Kent", "B Two"), entry.speakerLabels("en_AU"))
        assertEquals("English, various", VoiceGroups.primary(entry))
        assertEquals(setOf("English, various", "en_AU"), VoiceGroups.groupsOf(entry))
        assertEquals("https://elsewhere.invalid/s.wav", entry.sampleUrl)

        val labels = entry.systemLabels()
        assertNull(labels.systemLanguage)
        assertEquals(mapOf("c" to "en-AU"), labels.speakerLanguages)
        assertEquals(listOf("a_one", "b_two", "c"), labels.speakerOrder)
    }

    @Test
    fun `file_urls override the files base for the files they name`() {
        val key = "en_GB-some_voice-medium"
        val entry = parseOne(
            key,
            """, "file_urls": {"en/$key.onnx": "https://other.invalid/m.onnx"},
               "variants": {"int8": {"model": "en/$key.int8.onnx", "size_bytes": 5}}"""
        )
        assertEquals("https://other.invalid/m.onnx", entry.onnxUrl)
        assertEquals("https://example.invalid/resolve/main/en/$key.onnx.json", entry.configUrl)
        assertEquals(
            "https://example.invalid/resolve/main/en/$key.int8.onnx",
            entry.int8Variant?.modelUrl
        )
        // No sample_url: the sample sits beside the model, wherever that is.
        assertEquals("https://other.invalid/sample.mp3", entry.sampleUrl)
    }

    @Test
    fun `extras of the wrong shape read as absent`() {
        val entry = parseOne(
            "en_GB-some_voice-medium",
            """, "display_name": 12, "pack_name": {}, "recommended": "perhaps",
               "speaker_id_map": ["a", "b"], "speaker_names": "none",
               "speaker_details": [1], "speaker_languages": {"a": 3},
               "system_language": [], "language_group": false,
               "file_urls": "no", "sample_url": {}"""
        )
        assertEquals("Some Voice medium", entry.title)
        assertFalse(entry.recommended)
        assertFalse(entry.isPack)
        assertNull(entry.systemLanguage)
        assertEquals("en_GB", VoiceGroups.primary(entry))
        assertTrue(entry.onnxUrl.startsWith(source.filesBaseUrl))
        assertTrue(entry.systemLabels().isEmpty)
    }

    @Test
    fun `a malformed entry never breaks the list`() {
        val good = "en_GB-some_voice-medium"
        val entries = VoiceCatalogParser.parse(
            """{
              "broken-string": "not an object",
              "broken-number": 4,
              "broken-files": {"name": "x", "files": "nope"},
              "broken-null": null,
              "$good": {"name": "some_voice", "quality": "medium",
                "language": {"code": "en_GB"}, ${files(good)},
                "speaker_id_map": {"x": "zero", "y": 1, "z": 2}}
            }""",
            source
        )
        assertEquals(listOf(good), entries.map { it.key })
        // The speaker with an unusable id is left out; the rest stand.
        assertEquals(listOf("y", "z"), entries.single().speakerKeys)
    }

    @Test
    fun `system_language makes a one-voice label and language_group a code`() {
        val entry = parseOne(
            "en_GB-some_voice-medium",
            """, "system_language": "en-IE", "language_group": "en-ie",
               "speaker_id_map": {"only": 0}, "speaker_languages": {"only": "en-AU"}"""
        )
        assertFalse(entry.isPack)
        assertEquals("en_IE", VoiceGroups.primary(entry))
        // One speaker is not a pack: its speaker language adds no listing.
        assertEquals(setOf("en_IE"), VoiceGroups.groupsOf(entry))
        assertEquals("en-IE", entry.systemLabels().systemLanguage)
        assertTrue(entry.systemLabels().speakerOrder.isEmpty())
        assertEquals("en_GB-some_voice-medium", entry.systemVoiceName("en-AU"))
    }

    @Test
    fun `names are tidied word by word`() {
        assertEquals("Northern English Male", VoiceNames.tidy("northern_english_male"))
        assertEquals("Jenny Dioco", VoiceNames.tidy("jenny_dioco"))
        assertEquals("Lucy Burgoyne 1950 2014", VoiceNames.tidy("lucy_burgoyne_1950_2014"))
        assertEquals("P264", VoiceNames.tidy("p264"))
        assertEquals("Aru", VoiceNames.tidy("ARU"))
    }

    @Test
    fun `the list is kept for five minutes`() {
        assertEquals(5 * 60 * 1000L, VoiceCatalog.DEFAULT_MAX_AGE_MS)

        val key = "en_GB-some_voice-medium"
        val body = """{"$key": {"name": "v", "language": {"code": "en_GB"}, ${files(key)}}}"""
        var fetches = 0
        var now = 1_000_000L
        val cache = File.createTempFile("catalog", ".json").apply { delete() }
        try {
            val catalog = VoiceCatalog(
                source = source,
                cacheFile = cache,
                fetcher = object : UrlFetcher {
                    override fun fetchText(url: String): String {
                        fetches++
                        return body
                    }
                },
                clock = { now }
            )
            assertEquals(1, catalog.getCatalog().size)
            assertEquals(1, fetches)
            now = cache.lastModified() + 4 * 60 * 1000L
            catalog.getCatalog()
            assertEquals("still fresh after four minutes", 1, fetches)
            now = cache.lastModified() + 5 * 60 * 1000L + 1
            catalog.getCatalog()
            assertEquals("asked again after five", 2, fetches)
        } finally {
            cache.delete()
        }
    }

    @Test
    fun `a failed re-read serves the kept list`() {
        val key = "en_GB-some_voice-medium"
        val body = """{"$key": {"name": "v", "language": {"code": "en_GB"}, ${files(key)}}}"""
        var online = true
        val cache = File.createTempFile("catalog", ".json").apply { delete() }
        try {
            val catalog = VoiceCatalog(
                source = source,
                cacheFile = cache,
                fetcher = object : UrlFetcher {
                    override fun fetchText(url: String): String =
                        if (online) body else throw IOException("offline")
                },
                maxAgeMs = 0
            )
            assertEquals(1, catalog.getCatalog().size)
            online = false
            assertEquals(listOf(key), catalog.getCatalog().map { it.key })
        } finally {
            cache.delete()
        }
    }
}

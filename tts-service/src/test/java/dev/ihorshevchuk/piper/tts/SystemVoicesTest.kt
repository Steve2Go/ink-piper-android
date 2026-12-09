package dev.ihorshevchuk.piper.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

/** Installed models as the voices the system sees. */
class SystemVoicesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun model(name: String, lang: String = "en", country: String = "GB") =
        VoiceInfo(name, Locale(lang, country), File("/voices/$name.onnx"), null)

    private val speakers = linkedMapOf("p239" to 0, "p236" to 1, "p264" to 2)

    @Test
    fun `a one-voice model is one voice named after the model`() {
        val cori = model("en_GB-cori-medium")
        assertEquals(listOf(cori), SystemVoices.expand(cori, emptyMap(), null))
        // One listed speaker is still one voice.
        assertEquals(listOf(cori), SystemVoices.expand(cori, mapOf("only" to 0), null))
    }

    @Test
    fun `system language moves a one-voice model to another locale`() {
        val jenny = model("en_GB-jenny_dioco-medium")
        val voice = SystemVoices.expand(
            jenny, emptyMap(), VoiceLabels(systemLanguage = "en-IE")
        ).single()
        assertEquals("en_GB-jenny_dioco-medium", voice.name)
        assertEquals(Locale("en", "IE"), voice.locale)
        assertEquals(jenny.modelFile, voice.modelFile)
        assertNull(voice.speakerId)
        // A value that is no language tag is ignored.
        assertEquals(
            Locale("en", "GB"),
            SystemVoices.expand(jenny, emptyMap(), VoiceLabels(systemLanguage = "??")).single().locale
        )
    }

    @Test
    fun `each speaker of a pack is its own voice with its own locale`() {
        val pack = model("en_GB-vctk-medium")
        val labels = VoiceLabels(speakerLanguages = mapOf("p236" to "en-AU", "p264" to "en_us"))
        val voices = SystemVoices.expand(pack, speakers, labels)

        assertEquals(
            listOf("en_GB-vctk-medium#p239", "en_GB-vctk-medium#p236", "en_GB-vctk-medium#p264"),
            voices.map { it.name }
        )
        assertEquals(listOf(0, 1, 2), voices.map { it.speakerId })
        assertEquals(listOf("p239", "p236", "p264"), voices.map { it.speakerKey })
        assertEquals(
            listOf(Locale("en", "GB"), Locale("en", "AU"), Locale("en", "US")),
            voices.map { it.locale }
        )
        assertTrue(voices.all { it.modelName == "en_GB-vctk-medium" })
        assertTrue(voices.all { it.modelFile == pack.modelFile })
        assertFalse("the bare pack name is not listed", voices.any { it.name == pack.name })
    }

    @Test
    fun `speakers follow id order, or the catalog's when it gives one`() {
        val pack = model("en_GB-x-medium")
        val unordered = mapOf("c" to 2, "a" to 0, "b" to 1)
        assertEquals(
            listOf("a", "b", "c"),
            SystemVoices.expand(pack, unordered, null).map { it.speakerKey }
        )
        val labels = VoiceLabels(speakerOrder = listOf("b", "gone", "a"))
        val voices = SystemVoices.expand(pack, unordered, labels)
        // A speaker the catalog leaves out ("c") is not a system voice.
        assertEquals(listOf("b", "a"), voices.map { it.speakerKey })
        // The id always comes from the model config.
        assertEquals(listOf(1, 0), voices.map { it.speakerId })
    }

    @Test
    fun `names with a speaker split at the first separator`() {
        val name = SystemVoices.voiceName("en_AU-librivox-medium", "lucy_burgoyne_1950_2014")
        assertEquals("en_AU-librivox-medium#lucy_burgoyne_1950_2014", name)
        assertEquals("en_AU-librivox-medium", SystemVoices.modelName(name))
        assertEquals("lucy_burgoyne_1950_2014", SystemVoices.speakerKey(name))
        assertEquals("en_GB-cori-medium", SystemVoices.modelName("en_GB-cori-medium"))
        assertNull(SystemVoices.speakerKey("en_GB-cori-medium"))
        assertEquals("a#b", SystemVoices.speakerKey("model#a#b"))
    }

    @Test
    fun `find takes exact names and the bare name of a pack`() {
        val cori = model("en_GB-cori-medium")
        val voices = SystemVoices.expand(model("en_GB-vctk-medium"), speakers, null) + cori
        assertEquals("p264", SystemVoices.find(voices, "en_GB-vctk-medium#p264")?.speakerKey)
        assertEquals("p239", SystemVoices.find(voices, "en_GB-vctk-medium")?.speakerKey)
        assertEquals(cori, SystemVoices.find(voices, "en_GB-cori-medium"))
        assertNull(SystemVoices.find(voices, "en_GB-vctk-medium#nobody"))
        assertNull(SystemVoices.find(voices, "en-GB"))
        assertNull(SystemVoices.find(voices, ""))
    }

    @Test
    fun `language tags become locales`() {
        assertEquals(Locale("en", "IE"), SystemVoices.localeForTag("en-IE"))
        assertEquals(Locale("en", "IE"), SystemVoices.localeForTag("en_ie"))
        assertEquals(Locale("de", ""), SystemVoices.localeForTag("de"))
        assertNull(SystemVoices.localeForTag(null))
        assertNull(SystemVoices.localeForTag(""))
        assertNull(SystemVoices.localeForTag("English, various"))
    }

    @Test
    fun `speaker map is read from a model config in id order`() {
        val config = """{"audio": {"sample_rate": 22050}, "num_speakers": 3,
            "speaker_id_map": {"jenno": 1, "son_of_the_exiles": 0, "lucy_burgoyne_1950_2014": 2}}"""
        assertEquals(
            listOf("son_of_the_exiles" to 0, "jenno" to 1, "lucy_burgoyne_1950_2014" to 2),
            SystemVoices.speakersFromConfig(config).toList()
        )
        assertTrue(SystemVoices.speakersFromConfig("""{"speaker_id_map": {}}""").isEmpty())
        assertTrue(SystemVoices.speakersFromConfig("""{"num_speakers": 1}""").isEmpty())
        assertTrue(SystemVoices.speakersFromConfig("not json").isEmpty())
    }

    @Test
    fun `resolver picks pack voices by name, bare name and locale`() {
        val cori = model("en_GB-cori-medium")
        val labels = VoiceLabels(speakerLanguages = mapOf("p236" to "en-AU"))
        val voices = listOf(cori) + SystemVoices.expand(model("en_GB-vctk-medium"), speakers, labels)

        fun resolve(name: String?, lang: String, country: String, preferred: String? = null) =
            VoiceResolver.resolve(voices, name, lang, country, preferred)?.name

        assertEquals("en_GB-vctk-medium#p264", resolve("en_GB-vctk-medium#p264", "en", "US"))
        assertEquals("en_GB-vctk-medium#p239", resolve("en_GB-vctk-medium", "de", "DE"))
        // By language alone: the speaker registered under it.
        assertEquals("en_GB-vctk-medium#p236", resolve(null, "en", "AU"))
        assertEquals("en_GB-cori-medium", resolve(null, "en", "GB"))
        // An unknown speaker falls back to the language.
        assertEquals("en_GB-vctk-medium#p236", resolve("en_GB-vctk-medium#nobody", "en", "AU"))
        // The app's active voice is a model: a pack means its first voice.
        assertEquals("en_GB-vctk-medium#p239", resolve(null, "en", "GB", "en_GB-vctk-medium"))
        assertEquals("en_GB-vctk-medium#p264", resolve(null, "en", "GB", "en_GB-vctk-medium#p264"))
    }

    // ------------------------------------------------------------------
    // On disk: model + config + sidecar
    // ------------------------------------------------------------------

    private fun install(dir: File, name: String, config: String? = null) {
        File(dir, "$name.onnx").writeText("model")
        config?.let { File(dir, "$name.onnx.json").writeText(it) }
    }

    @Test
    fun `store lists system voices from config and sidecar`() {
        val dir = tmp.newFolder("voices")
        install(dir, "en_GB-cori-medium", """{"speaker_id_map": {}}""")
        install(dir, "en_GB-jenny_dioco-medium")
        install(
            dir, "en_AU-librivox-medium",
            """{"speaker_id_map": {"jenno": 1, "son_of_the_exiles": 0}}"""
        )
        VoiceLabels.write(dir, "en_GB-jenny_dioco-medium", VoiceLabels(systemLanguage = "en-IE"))
        val store = FileVoiceStore(dir)

        // Models stay one entry each for the app's own screens.
        assertEquals(
            listOf("en_AU-librivox-medium", "en_GB-cori-medium", "en_GB-jenny_dioco-medium"),
            store.listVoices().map { it.name }
        )
        val voices = store.listSystemVoices()
        assertEquals(
            listOf(
                "en_AU-librivox-medium#son_of_the_exiles", "en_AU-librivox-medium#jenno",
                "en_GB-cori-medium", "en_GB-jenny_dioco-medium"
            ),
            voices.map { it.name }
        )
        assertEquals(Locale("en", "IE"), voices.last().locale)
        assertEquals(Locale("en", "AU"), voices.first().locale)
        assertEquals(1, store.findSystemVoice("en_AU-librivox-medium#jenno")?.speakerId)
        assertEquals(0, store.findSystemVoice("en_AU-librivox-medium")?.speakerId)
        assertNull(store.findSystemVoice("en_AU-librivox-medium#nobody"))
    }

    @Test
    fun `a relabelled voice is listed under its new language`() {
        val dir = tmp.newFolder("voices")
        install(dir, "en_GB-x-medium", """{"speaker_id_map": {"a": 0, "b": 1}}""")
        val store = FileVoiceStore(dir)
        assertEquals(listOf("GB", "GB"), store.listSystemVoices().map { it.locale.country })

        assertTrue(
            VoiceLabels.write(dir, "en_GB-x-medium", VoiceLabels(speakerLanguages = mapOf("b" to "en-NZ")))
        )
        assertEquals(listOf("GB", "NZ"), store.listSystemVoices().map { it.locale.country })

        // Removing the sidecar puts the voice back under the model's language.
        assertTrue(VoiceLabels.write(dir, "en_GB-x-medium", null))
        assertEquals(listOf("GB", "GB"), store.listSystemVoices().map { it.locale.country })
    }

    @Test
    fun `sidecar round-trips and reports whether it changed`() {
        val dir = tmp.newFolder("voices")
        val labels = VoiceLabels(
            systemLanguage = null,
            speakerLanguages = mapOf("p264" to "en-GB", "p374" to "en-AU"),
            speakerOrder = listOf("p239", "p264", "p374")
        )
        assertNull(VoiceLabels.read(dir, "k"))
        assertTrue(VoiceLabels.write(dir, "k", labels))
        assertTrue(File(dir, "k.labels.json").isFile)
        assertEquals(labels, VoiceLabels.read(dir, "k"))
        assertFalse("unchanged labels are not rewritten", VoiceLabels.write(dir, "k", labels))
        assertTrue(VoiceLabels.write(dir, "k", labels.copy(systemLanguage = "en-IE")))
        // Empty labels need no file.
        assertTrue(VoiceLabels.write(dir, "k", VoiceLabels()))
        assertFalse(File(dir, "k.labels.json").exists())
        assertFalse(VoiceLabels.write(dir, "k", VoiceLabels()))
        // The sidecar is never mistaken for a voice.
        VoiceLabels.write(dir, "en_GB-k-medium", labels)
        assertTrue(FileVoiceStore(dir).listVoices().isEmpty())
    }

    @Test
    fun `sidecar ignores unknown fields and survives nonsense`() {
        assertEquals(
            VoiceLabels(systemLanguage = "en-IE"),
            VoiceLabels.fromJson("""{"system_language": "en-IE", "future": [1, 2]}""")
        )
        assertEquals(VoiceLabels(), VoiceLabels.fromJson("{}"))
        assertNull(VoiceLabels.fromJson("nonsense"))
    }
}

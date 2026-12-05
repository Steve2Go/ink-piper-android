package dev.ihorshevchuk.piper.voicedownload

import dev.ihorshevchuk.piper.tts.FileVoiceStore
import dev.ihorshevchuk.piper.tts.SystemVoices
import dev.ihorshevchuk.piper.tts.VoiceInfo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * The published voice list (a copy of the Apple twin's `voices.json`,
 * in test resources) must parse here: every entry, with the fields
 * this app adds to the catalog.
 */
class CuratedCatalogTest {

    private val json: String =
        checkNotNull(javaClass.getResource("/voices.json")) { "voices.json fixture missing" }
            .readText()
    private val entries = VoiceCatalogParser.parse(json, VoiceCatalogSource.DEFAULT)
    private fun entry(key: String) = entries.first { it.key == key }

    /** The system voices [key] becomes once installed, as the service lists them. */
    private fun systemVoices(key: String): List<VoiceInfo> {
        val entry = entry(key)
        val model = VoiceInfo(
            key, FileVoiceStore.parseLocale(key)!!, File("/voices/$key.onnx"), null
        )
        return SystemVoices.expand(model, entry.speakers, entry.systemLabels())
    }

    @Test
    fun `every published entry parses`() {
        val root = JSONObject(json)
        assertTrue(root.length() > 100)
        assertEquals(root.length(), entries.size)
        assertEquals(root.keys().asSequence().toSet(), entries.map { it.key }.toSet())
        for (entry in entries) {
            assertTrue("${entry.key} has no model address", entry.onnxUrl.startsWith("https://"))
            assertNotNull("${entry.key} has no config", entry.configUrl)
            assertTrue("${entry.key} has no title", entry.title.isNotBlank())
            assertTrue("${entry.key} has no group", VoiceGroups.primary(entry).isNotBlank())
        }
    }

    @Test
    fun `plain entry keeps the usual host and has no extras`() {
        val cori = entry("en_GB-cori-medium")
        assertTrue(cori.onnxUrl.startsWith(VoiceCatalogSource.DEFAULT.filesBaseUrl))
        assertNull(cori.friendlyName)
        assertFalse(cori.recommended)
        assertFalse(cori.isPack)
        assertEquals("Cori medium", cori.title)
        assertEquals("en_GB", VoiceGroups.primary(cori))
        assertEquals("en_GB-cori-medium", cori.systemVoiceName("en-GB"))
        assertTrue(cori.systemLabels().isEmpty)
    }

    @Test
    fun `jenny is filed under en_GB but listed and registered as Irish`() {
        val jenny = entry("en_GB-jenny_dioco-medium")
        assertEquals("en_GB", jenny.canonicalLanguageCode)
        assertEquals("en-IE", jenny.systemLanguage)
        assertEquals("en_IE", VoiceGroups.primary(jenny))
        assertEquals(setOf("en_IE"), VoiceGroups.groupsOf(jenny))
        assertEquals("Jenny Dioco medium", jenny.title)

        val voices = systemVoices("en_GB-jenny_dioco-medium")
        assertEquals(listOf("en_GB-jenny_dioco-medium"), voices.map { it.name })
        assertEquals(Locale("en", "IE"), voices.single().locale)
        assertNull(voices.single().speakerId)
    }

    @Test
    fun `vctk is a recommended pack in a named group and under each accent`() {
        val vctk = entry("en_GB-vctk-medium")
        assertTrue(vctk.isPack)
        assertEquals(109, vctk.speakerCount)
        assertEquals("English International Voice Pack (VCTK Project) (Recommended)", vctk.title)
        assertEquals("English International Voice Pack (VCTK Project)", vctk.baseTitle)
        assertEquals("English, various", VoiceGroups.primary(vctk))
        assertEquals(
            setOf("English, various", "en_GB", "en_US", "en_IE", "en_CA", "en_ZA", "en_IN",
                "en_AU", "en_NZ"),
            VoiceGroups.groupsOf(vctk)
        )
        assertEquals("p239", vctk.speakerKeys.first())
        assertEquals("Kirsty (p264) · Scottish, West Lothian", vctk.speakerLabel("p264"))
    }

    @Test
    fun `each vctk speaker is a system voice under its own language`() {
        val voices = systemVoices("en_GB-vctk-medium")
        assertEquals(109, voices.size)
        assertEquals("en_GB-vctk-medium#p239", voices.first().name)
        assertTrue(voices.all { it.modelName == "en_GB-vctk-medium" })

        val kirsty = voices.first { it.name == "en_GB-vctk-medium#p264" }
        assertEquals(Locale("en", "GB"), kirsty.locale)
        assertEquals(2, kirsty.speakerId)
        assertEquals("p264", kirsty.speakerKey)

        assertEquals(Locale("en", "AU"), voices.first { it.speakerKey == "p374" }.locale)
        // Speakers the corpus gives no accent for stay under the model's language.
        assertEquals(Locale("en", "GB"), voices.first { it.speakerKey == "p280" }.locale)
        assertEquals(
            setOf("GB", "US", "IE", "CA", "ZA", "IN", "AU", "NZ"),
            voices.map { it.locale.country }.toSet()
        )
    }

    @Test
    fun `a callback reports the first pack voice of the link language`() {
        val vctk = entry("en_GB-vctk-medium")
        // p374 (id 25) comes before p326 (id 71).
        assertEquals("en_GB-vctk-medium#p374", vctk.systemVoiceName("en-AU"))
        assertEquals("en_GB-vctk-medium#p374", vctk.systemVoiceName("en_au"))
        assertEquals("en_GB-vctk-medium#p239", vctk.systemVoiceName(null))
        assertEquals("en_GB-vctk-medium#p239", vctk.systemVoiceName("de-DE"))
        assertEquals("en_GB-vctk-medium#p239", vctk.systemVoiceName("UK"))
        assertEquals("en_GB-semaine-medium#prudence",
            entry("en_GB-semaine-medium").systemVoiceName("en-GB"))
    }

    @Test
    fun `semaine pack carries its pack name`() {
        val semaine = entry("en_GB-semaine-medium")
        assertEquals("Semaine", semaine.packName)
        assertEquals(listOf("prudence", "spike", "obadiah", "poppy"), semaine.speakerKeys)
        assertEquals(listOf("Prudence", "Spike", "Obadiah", "Poppy"), semaine.speakerLines("en_GB"))
        assertEquals(
            listOf("en_GB-semaine-medium#prudence", "en_GB-semaine-medium#spike",
                "en_GB-semaine-medium#obadiah", "en_GB-semaine-medium#poppy"),
            systemVoices("en_GB-semaine-medium").map { it.name }
        )
    }

    @Test
    fun `australian pack downloads from its own host and plays its own sample`() {
        val au = entry("en_AU-librivox-medium")
        assertEquals(
            "https://huggingface.co/DataCraftsmanAustralia/piper-en_AU-librivox-medium/resolve/" +
                "7f35faf19fe1789ece4b14233448f7c04e35a84f/en_AU-librivox-medium.onnx",
            au.onnxUrl
        )
        assertEquals(
            "https://raw.githubusercontent.com/Steve2Go/ink-piper/main/voices/" +
                "en_AU-librivox-medium.onnx.json",
            au.configUrl
        )
        assertEquals(au.onnxUrl, au.effectiveOnnxUrl(VoiceFormat.COMPACT))
        assertNull(au.streamingSplit(VoiceFormat.STANDARD))
        assertTrue(au.sampleUrl.endsWith("/samples/banjo.wav"))
        assertEquals(77072486L, au.onnxSizeBytes)
        assertEquals("4a2b7e9c28de44374a739cba816efe34", au.onnxMd5)
        assertEquals("Australian English Voice Pack", au.title)
        assertEquals("Clancy · LibriVox reader son_of_the_exiles", au.speakerLabels().first())
    }

    @Test
    fun `librivox reader names round-trip as system voice names`() {
        val au = entry("en_AU-librivox-medium")
        val voices = systemVoices("en_AU-librivox-medium")
        assertEquals(10, voices.size)
        assertEquals("en_AU-librivox-medium#son_of_the_exiles", voices.first().name)
        assertTrue(voices.any { it.name == "en_AU-librivox-medium#lucy_burgoyne_1950_2014" })
        for (voice in voices) {
            assertEquals("en_AU-librivox-medium", SystemVoices.modelName(voice.name))
            assertEquals(voice.speakerKey, SystemVoices.speakerKey(voice.name))
            assertEquals(au.speakers[voice.speakerKey], voice.speakerId)
            assertEquals(Locale("en", "AU"), voice.locale)
            assertEquals(voice, SystemVoices.find(voices, voice.name))
        }
        // The bare key still speaks: with the first reader.
        assertEquals(voices.first(), SystemVoices.find(voices, "en_AU-librivox-medium"))
        assertEquals("en_AU-librivox-medium#son_of_the_exiles", au.systemVoiceName("en-AU"))
    }

    @Test
    fun `recommended voices lead their language and packs are listed where they have voices`() {
        val british = VoiceGroups.voicesIn(entries, "en_GB").map { it.key }
        assertEquals(
            listOf("en_GB-miro-high", "en_GB-semaine-medium", "en_GB-vctk-medium"),
            british.take(3)
        )
        assertEquals(british.drop(3), british.drop(3).sortedBy { entry(it).displayName })
        assertFalse("Jenny is listed as Irish", "en_GB-jenny_dioco-medium" in british)

        assertEquals(
            listOf("en_GB-vctk-medium", "en_GB-jenny_dioco-medium"),
            VoiceGroups.voicesIn(entries, "en_IE").map { it.key }
        )
        assertEquals(
            listOf("en_GB-vctk-medium", "en_AU-librivox-medium"),
            VoiceGroups.voicesIn(entries, "en_AU").map { it.key }
        )
        assertEquals(
            listOf("en_GB-vctk-medium"),
            VoiceGroups.voicesIn(entries, "English, various").map { it.key }
        )
    }

    @Test
    fun `groups include the named one and the accent-only languages`() {
        val groups = VoiceGroups.browsable(entries, Locale.ENGLISH)
        assertTrue(groups.containsAll(listOf("English, various", "en_IE", "en_NZ", "en_GB", "de_DE")))
        assertEquals(groups.size, groups.toSet().size)
        // The named group follows the English variants.
        val english = groups.filter { it.startsWith("en_") || it.startsWith("English") }
        assertEquals("English, various", english.last())
        assertEquals("English (Australia)", VoiceGroups.displayName("en_AU", entries, Locale.ENGLISH))
        assertEquals("English (Ireland)", VoiceGroups.displayName("en_IE", entries, Locale.ENGLISH))
        assertEquals("English, various", VoiceGroups.displayName("English, various", entries))
    }

    @Test
    fun `a pack row lists this language's voices first and stops at eight`() {
        val vctk = entry("en_GB-vctk-medium")
        val lines = vctk.speakerLines("en_AU")
        assertEquals(9, lines.size)
        assertTrue(lines[0].contains("(p374)"))
        assertTrue(lines[1].contains("(p326)"))
        assertTrue(lines[2].contains("(p239)"))
        assertEquals("+ 101 more", lines.last())
        // Outside a language: plain id order.
        assertTrue(vctk.speakerLines()[0].contains("(p239)"))
    }

    @Test
    fun `search shows a pack listed under several languages once`() {
        val results = VoiceListFilter.search(entries, "vctk")
        assertEquals(listOf("en_GB-vctk-medium"), results.map { it.key })
        // Found by the name of a voice inside it, too.
        assertTrue("en_GB-vctk-medium" in VoiceListFilter.search(entries, "kirsty").map { it.key })
        val english = VoiceListFilter.search(entries, "english").map { it.key }
        assertEquals(english.size, english.toSet().size)
    }

    @Test
    fun `links resolve against the published groups`() {
        val groups = VoiceGroups.allGroups(entries)
        assertEquals("en_GB", VoiceLinks.languageGroup("UK", groups))
        assertEquals("en_AU", VoiceLinks.languageGroup("AU", groups))
        assertEquals("en_IE", VoiceLinks.languageGroup("en-IE", groups))
        assertEquals("de_DE", VoiceLinks.languageGroup("de", groups))

        val vctk = entry("en_GB-vctk-medium")
        assertEquals("en_AU", VoiceLinks.groupForVoice(vctk, "en-AU", entries))
        assertEquals("English, various", VoiceLinks.groupForVoice(vctk, null, entries))
        assertEquals("English, various", VoiceLinks.groupForVoice(vctk, "de-DE", entries))
        val cori = entry("en_GB-cori-medium")
        assertEquals("en_GB", VoiceLinks.groupForVoice(cori, "en-AU", entries))
    }
}

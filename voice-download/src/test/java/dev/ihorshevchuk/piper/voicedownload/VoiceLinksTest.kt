package dev.ihorshevchuk.piper.voicedownload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `inkvoices://open` link scheme: the same rules as the Apple app. */
class VoiceLinksTest {

    private val groups = setOf(
        "en_GB", "en_US", "en_AU", "de_DE", "pt_BR", "pt_PT", "English, various"
    )

    private fun group(value: String?) = VoiceLinks.languageGroup(value, groups)

    @Test
    fun `language tags and aliases`() {
        assertEquals("en_GB", group("UK"))
        assertEquals("en_GB", group("uk"))
        assertEquals("en_GB", group("en-GB"))
        assertEquals("en_GB", group("en_GB"))
        assertEquals("en_US", group("en_us"))
        assertEquals("en_AU", group("AU"))
        assertEquals("en_AU", group("au"))
        assertEquals("de_DE", group("de"))
        assertEquals("de_DE", group("de-AT"))
        assertEquals("pt_BR", group("pt"))
        assertEquals("en_GB", group(" en-GB "))
    }

    @Test
    fun `a tag with no exact match falls back to the first variant`() {
        assertEquals("en_AU", group("en-NZ"))
        assertEquals("en_AU", group("en"))
        assertEquals("en_AU", VoiceLinks.languageGroup("UK", groups - "en_GB"))
    }

    @Test
    fun `unknown or empty value opens nothing`() {
        assertNull(group(""))
        assertNull(group("  "))
        assertNull(group(null))
        assertNull(group("ja-JP"))
        assertNull(group("xx"))
        // A named group is not a language.
        assertNull(group("English"))
    }

    @Test
    fun `parses the link's parts whatever their case or order`() {
        assertEquals(VoiceLink(), VoiceLinks.parse("inkvoices://open"))
        assertTrue(VoiceLinks.parse("inkvoices://open")!!.isEmpty)
        assertEquals(VoiceLink(language = "en-GB"), VoiceLinks.parse("inkvoices://open?L=en-GB"))
        assertEquals(VoiceLink(language = "UK"), VoiceLinks.parse("inkvoices://open?l=UK"))
        assertEquals(
            VoiceLink("en-GB", "en_GB-cori-medium", "myapp://voice-installed"),
            VoiceLinks.parse(
                "inkvoices://open?voice=en_GB-cori-medium&L=en-GB" +
                    "&callback=myapp%3A%2F%2Fvoice-installed"
            )
        )
        assertEquals(
            VoiceLink(voice = "en_GB-cori-medium", callback = "myapp://done?x=1&y=2"),
            VoiceLinks.parse(
                "INKVOICES://open?Callback=myapp%3A%2F%2Fdone%3Fx%3D1%26y%3D2" +
                    "&VOICE=en_GB-cori-medium&unknown=1&&empty="
            )
        )
    }

    @Test
    fun `other links are not ours`() {
        assertNull(VoiceLinks.parse(null))
        assertNull(VoiceLinks.parse(""))
        assertNull(VoiceLinks.parse("https://example.com/?L=en-GB"))
        assertNull(VoiceLinks.parse("open?L=en-GB"))
    }

    @Test
    fun `a callback must be another app's link`() {
        assertEquals("myapp://voice-installed", VoiceLinks.safeCallback("myapp://voice-installed"))
        assertEquals("inkreader://tts/voice", VoiceLinks.safeCallback(" inkreader://tts/voice "))
        assertEquals("my.app+x-1:done", VoiceLinks.safeCallback("my.app+x-1:done"))
        for (scheme in listOf(
            "http", "https", "file", "content", "intent", "tel", "sms", "mailto", "market",
            "inkvoices"
        )) {
            assertNull(scheme, VoiceLinks.safeCallback("$scheme://example/path"))
            assertNull(scheme, VoiceLinks.safeCallback("${scheme.uppercase()}:example"))
        }
        assertNull(VoiceLinks.safeCallback("HtTpS://example.com"))
        assertNull(VoiceLinks.safeCallback("intent:#Intent;action=android.intent.action.CALL;end"))
        assertNull(VoiceLinks.safeCallback(null))
        assertNull(VoiceLinks.safeCallback(""))
        assertNull(VoiceLinks.safeCallback("no-scheme"))
        assertNull(VoiceLinks.safeCallback("://nothing"))
        assertNull(VoiceLinks.safeCallback("1app://x"))
        assertNull(VoiceLinks.safeCallback("my app://x"))
    }

    @Test
    fun `the callback is opened with the voice and its system name added`() {
        assertEquals(
            "myapp://voice-installed?voice=en_GB-cori-medium&id=en_GB-cori-medium",
            VoiceLinks.callbackUrl("myapp://voice-installed", "en_GB-cori-medium", "en_GB-cori-medium")
        )
        // "#" in a pack voice's name must not start a fragment.
        assertEquals(
            "myapp://done?x=1&voice=en_GB-vctk-medium&id=en_GB-vctk-medium%23p264",
            VoiceLinks.callbackUrl("myapp://done?x=1", "en_GB-vctk-medium", "en_GB-vctk-medium#p264")
        )
        assertEquals(
            "myapp://done?voice=k&id=k%23lucy_burgoyne_1950_2014#frag",
            VoiceLinks.callbackUrl("myapp://done#frag", "k", "k#lucy_burgoyne_1950_2014")
        )
        assertEquals(
            "myapp://done?voice=k&id=k",
            VoiceLinks.callbackUrl("myapp://done?", "k", "k")
        )
    }
}

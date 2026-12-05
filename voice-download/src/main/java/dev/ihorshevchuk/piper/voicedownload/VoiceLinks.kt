package dev.ihorshevchuk.piper.voicedownload

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * A request another app made by opening `inkvoices://open?...`.
 * Every part is optional; a link with none just opens the app.
 */
data class VoiceLink(
    /** The `L` value: a language to show ("en-GB", "UK", "AU", "de"). */
    val language: String? = null,
    /** The `voice` value: a catalog key to show and download. */
    val voice: String? = null,
    /** The `callback` value: a link to open once that voice is installed. */
    val callback: String? = null
) {
    val isEmpty: Boolean get() = language == null && voice == null
}

/**
 * The `inkvoices://open` link scheme other apps send their users here
 * with (see INTEGRATION.md in the Apple twin's repository, which
 * describes both apps).
 *
 * Pure JVM - unit-testable.
 */
object VoiceLinks {

    const val SCHEME = "inkvoices"
    const val HOST = "open"

    /** Parameters added to a callback link when it is opened. */
    const val CALLBACK_VOICE = "voice"
    const val CALLBACK_ID = "id"

    /**
     * Callback schemes that are never opened: a callback may return to
     * another app, never open a web page, a file or a system action
     * such as a phone call, nor loop back into this app.
     */
    val REFUSED_CALLBACK_SCHEMES: Set<String> = setOf(
        "http", "https", "file", "content", "intent", "tel", "sms", "mailto", "market",
        "android-app", "javascript", "data", "about", SCHEME
    )

    /**
     * Reads the parts of an `inkvoices:` link. Null when [uri] is not
     * one. Parameter names are matched without regard to case; unknown
     * parameters are ignored.
     */
    fun parse(uri: String?): VoiceLink? {
        if (uri == null || schemeOf(uri) != SCHEME) return null
        val query = uri.substringBefore('#').substringAfter('?', "")
        var language: String? = null
        var voice: String? = null
        var callback: String? = null
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val name = decode(pair.substringBefore('=')).lowercase()
            val value = decode(pair.substringAfter('=', "")).trim()
            if (value.isEmpty()) continue
            when (name) {
                "l" -> if (language == null) language = value
                "voice" -> if (voice == null) voice = value
                "callback" -> if (callback == null) callback = value
            }
        }
        return VoiceLink(language, voice, callback)
    }

    /**
     * The group a link's `L` value points at, or null when the catalog
     * has none for it. Accepts a language tag ("en-GB", "en_gb"), "UK",
     * a bare region of English ("AU" -> en_AU) or a bare language
     * ("de" -> its first variant). A tag with no exact match falls back
     * to the first variant of the same language.
     */
    fun languageGroup(value: String?, groups: Set<String>): String? {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        var family = trimmed.lowercase()
        if (trimmed.uppercase() == "UK") {
            family = "en"
            if ("en_GB" in groups) return "en_GB"
        } else if (trimmed.contains('-') || trimmed.contains('_')) {
            val canonical = LanguageCodes.canonical(trimmed)
            if (canonical in groups) return canonical
            family = canonical.substringBefore('_')
        } else if ("en_${trimmed.uppercase()}" in groups) {
            return "en_${trimmed.uppercase()}"
        }
        return groups.filter { it == family || it.startsWith(family + "_") }.minOrNull()
    }

    /**
     * The list to show for a requested voice: the one the link's `L`
     * names when the voice is listed there, else the voice's own.
     */
    fun groupForVoice(
        entry: VoiceCatalogEntry,
        linkLanguage: String?,
        entries: List<VoiceCatalogEntry>
    ): String {
        val linked = languageGroup(linkLanguage, VoiceGroups.allGroups(entries))
        return if (linked != null && linked in VoiceGroups.groupsOf(entry)) linked
        else VoiceGroups.primary(entry)
    }

    /**
     * [callback] when it may be opened, else null. It must be a link
     * with a scheme (another app's), and not one of
     * [REFUSED_CALLBACK_SCHEMES].
     */
    fun safeCallback(callback: String?): String? {
        val trimmed = callback?.trim().orEmpty()
        val scheme = schemeOf(trimmed) ?: return null
        return if (scheme in REFUSED_CALLBACK_SCHEMES) null else trimmed
    }

    /**
     * The link to open for a callback: [callback] with
     * `voice=<catalog key>` and `id=<system voice name>` added to its
     * query, before any fragment.
     */
    fun callbackUrl(callback: String, voiceKey: String, systemVoiceName: String): String {
        val fragmentAt = callback.indexOf('#')
        val base = if (fragmentAt >= 0) callback.substring(0, fragmentAt) else callback
        val fragment = if (fragmentAt >= 0) callback.substring(fragmentAt) else ""
        val separator = when {
            !base.contains('?') -> "?"
            base.endsWith("?") || base.endsWith("&") -> ""
            else -> "&"
        }
        return base + separator +
            CALLBACK_VOICE + "=" + encode(voiceKey) + "&" +
            CALLBACK_ID + "=" + encode(systemVoiceName) + fragment
    }

    /** The lowercased scheme of a link, or null when it has none. */
    private fun schemeOf(uri: String): String? {
        val colon = uri.indexOf(':')
        if (colon <= 0) return null
        val scheme = uri.substring(0, colon)
        if (!scheme[0].isLetter()) return null
        if (!scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return null
        return scheme.lowercase()
    }

    private fun decode(text: String): String =
        try {
            URLDecoder.decode(text, "UTF-8")
        } catch (_: Exception) {
            text
        }

    /** Percent-encoding for a query value ("#" in a pack voice's name included). */
    private fun encode(text: String): String =
        URLEncoder.encode(text, "UTF-8").replace("+", "%20")
}

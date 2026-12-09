package dev.ihorshevchuk.piper.voicedownload

import java.util.Locale

/**
 * The lists voices are browsed in. A group is either a canonical
 * language code ("en_GB") or a literal name the catalog gives
 * ("English, various").
 *
 * - A voice is listed under its catalog `language_group` when it has
 *   one, else under its own language.
 * - A pack is also listed under every language its speakers are
 *   registered under, so a pack of mixed accents is found from each.
 * - Within a group, recommended voices come first, then by name and
 *   quality.
 *
 * Pure JVM - unit-testable.
 */
object VoiceGroups {

    /** A group value with a space or comma is a name, not a language code. */
    fun isLiteral(group: String): Boolean = group.contains(' ') || group.contains(',')

    /** A group value in the form groups are keyed by. */
    fun normalize(group: String): String {
        val trimmed = group.trim()
        return if (isLiteral(trimmed)) trimmed else LanguageCodes.canonical(trimmed)
    }

    /** The group a voice is listed under first. */
    fun primary(entry: VoiceCatalogEntry): String =
        entry.languageGroup?.takeIf { it.isNotBlank() }?.let(::normalize)
            ?: entry.canonicalLanguageCode

    /** Every group a voice is listed under; the primary one first. */
    fun groupsOf(entry: VoiceCatalogEntry): Set<String> {
        val groups = linkedSetOf(primary(entry))
        if (entry.isPack) {
            for (key in entry.speakerKeys) {
                entry.speakerLanguages[key]?.takeIf { it.isNotBlank() }
                    ?.let { groups.add(LanguageCodes.canonical(it)) }
            }
        } else {
            for (language in entry.alsoLanguages) groups.add(LanguageCodes.canonical(language))
        }
        return groups
    }

    /** Every group of the catalog, hidden languages included. */
    fun allGroups(entries: List<VoiceCatalogEntry>): Set<String> =
        entries.flatMapTo(LinkedHashSet()) { groupsOf(it) }

    /** Japanese is hidden from catalog browsing, as upstream. */
    private fun isHidden(group: String): Boolean =
        !isLiteral(group) && LanguageCodes.isJapanese(group)

    /** The groups to browse, sorted by the name they are shown with. */
    fun browsable(
        entries: List<VoiceCatalogEntry>,
        locale: Locale = Locale.getDefault()
    ): List<String> =
        allGroups(entries)
            .filterNot(::isHidden)
            .sortedWith(compareBy({ displayName(it, entries, locale).lowercase() }, { it }))

    /** Recommended first, then by name and quality. */
    val listOrder: Comparator<VoiceCatalogEntry> =
        compareBy<VoiceCatalogEntry> { !it.recommended }
            .thenBy { it.displayName }
            .thenBy { it.quality }

    /** The voices listed under [group], in list order. */
    fun voicesIn(entries: List<VoiceCatalogEntry>, group: String): List<VoiceCatalogEntry> {
        val wanted = normalize(group)
        return entries.filter { wanted in groupsOf(it) }.sortedWith(listOrder)
    }

    /**
     * The name a group is shown with: a literal name as it is; a
     * language code as "English (Australia)", from the catalog when a
     * voice of exactly that language has the names, else from the
     * platform's locale data.
     */
    fun displayName(
        group: String,
        entries: List<VoiceCatalogEntry> = emptyList(),
        locale: Locale = Locale.getDefault()
    ): String {
        if (isLiteral(group)) return group
        val representative = entries.firstOrNull {
            it.canonicalLanguageCode == group && it.languageEnglish.isNotEmpty()
        }
        if (representative != null) {
            val country = representative.countryEnglish
            return if (country.isNotEmpty()) "${representative.languageEnglish} ($country)"
            else representative.languageEnglish
        }
        val family = LanguageCodes.family(group)
        val region = group.substringAfter('_', "")
        val platform = if (region.isNotEmpty()) Locale(family, region) else Locale(family)
        return platform.getDisplayName(locale).ifEmpty { group }
    }
}

package com.infdesk.hanziwriting.utils

/**
 * Fuses the CC-CEDICT entries of one word into one reading per pronunciation.
 * Pure Kotlin so it can be unit tested.
 */
object DictionaryReadings {

    /** One CC-CEDICT line: CEDICT pinyin with tone numbers, "/"-separated senses. */
    data class Entry(val pinyin: String, val definition: String)

    /** A pronunciation (with tone marks) and its senses, in dictionary order. */
    data class Reading(val pinyin: String, val senses: List<String>)

    /**
     * Groups [entries] (in file order) by pronunciation, ignoring case: the
     * surname entry 还 [Huan2] joins 还 [huan2]. Ordinary (lower-case) readings
     * come first in file order, then readings that exist only as proper nouns.
     * Within a reading, ordinary senses come before proper-noun senses, and
     * duplicates are dropped.
     *
     * [extraPinyin] are readings from another source (MakeMeAHanzi, already in
     * tone marks); those CC-CEDICT lacks are appended with [extraDefinition].
     */
    fun fuse(
        entries: List<Entry>,
        extraPinyin: List<String> = emptyList(),
        extraDefinition: String = ""
    ): List<Reading> {
        class Group(var display: String, val firstIndex: Int) {
            // Position of the first ordinary (lower-case) entry, if any.
            var firstCommonIndex = Int.MAX_VALUE
            val common = mutableListOf<String>()
            val proper = mutableListOf<String>()
        }
        val groups = LinkedHashMap<String, Group>()
        entries.forEachIndexed { index, entry ->
            val raw = normalizeSpacing(entry.pinyin)
            if (raw.isEmpty()) return@forEachIndexed
            val key = raw.lowercase()
            val isProper = raw.any { it.isUpperCase() }
            val group = groups[key]
                ?: Group(raw, index).also { groups[key] = it }
            if (!isProper && group.display.any { it.isUpperCase() }) group.display = raw
            if (!isProper && group.firstCommonIndex == Int.MAX_VALUE) group.firstCommonIndex = index
            val senses = entry.definition.split('/').map { it.trim() }.filter { it.isNotEmpty() }
            (if (isProper) group.proper else group.common).addAll(senses)
        }
        // A group started by a proper noun (还 [Huan2]) is still ordinary once an
        // ordinary entry joins it, and is placed by that entry, not the surname.
        val ordered = groups.values.sortedWith(
            compareBy<Group> { g -> if (g.firstCommonIndex == Int.MAX_VALUE) 1 else 0 }
                .thenBy { g -> if (g.firstCommonIndex == Int.MAX_VALUE) g.firstIndex else g.firstCommonIndex }
        )
        val readings = ordered.map { g ->
            Reading(
                pinyin = toToneMarks(g.display.lowercase().takeIf { g.common.isNotEmpty() } ?: g.display),
                senses = (g.common + g.proper).distinct()
            )
        }.toMutableList()

        val known = readings.map { it.pinyin.lowercase() }.toSet()
        val extras = extraPinyin.map { it.trim() }
            .filter { it.isNotEmpty() && it.lowercase() !in known }
            .distinct()
        val extraSenses = listOf(extraDefinition.trim()).filter { it.isNotEmpty() }
        if (extras.isEmpty()) return readings
        // Without CC-CEDICT entries the extra readings share one definition, so
        // they form a single reading instead of repeating the same text.
        if (readings.isEmpty()) return listOf(Reading(extras.joinToString(", "), extraSenses))
        extras.forEach { readings += Reading(it, extraSenses) }
        return readings
    }

    /** "u:" is CC-CEDICT's spelling of ü. */
    fun toToneMarks(cedictPinyin: String): String =
        PinyinUtils.convertToToneMarks(cedictPinyin.replace("u:", "ü").replace("U:", "Ü"))

    private fun normalizeSpacing(pinyin: String): String =
        pinyin.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
}

package com.infdesk.hanziwriting.utils

/**
 * One difficulty scale for HSK 3.0 and TOCFL, used to order search results:
 * HSK 1 = TOCFL Novice 1 (0) ... HSK 7-9 = TOCFL 5 (6). Words in neither
 * curriculum rank after every level. Keep in step with the SQL in
 * HanziDao.searchVocabularyForSearch.
 */
object VocabularyRank {
    const val UNLISTED = Int.MAX_VALUE

    private val HSK = listOf("1", "2", "3", "4", "5", "6", "7-9")
    private val TOCFL = listOf("N1", "N2", "1", "2", "3", "4", "5")

    fun of(source: String, level: String): Int {
        val index = (if (source == "HSK") HSK else TOCFL).indexOf(level)
        return if (index < 0) UNLISTED else index
    }

    /** Moves [first] to the front, then orders the rest by rank, keeping the
     * incoming order within a rank. */
    fun <T> order(items: List<T>, rankOf: (T) -> Int, first: (T) -> Boolean): List<T> =
        items.sortedWith(compareBy<T>({ !first(it) }, rankOf))
}

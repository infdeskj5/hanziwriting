package com.infdesk.hanziwriting.ui

import com.infdesk.hanziwriting.utils.VocabularyRank
import org.junit.Assert.assertEquals
import org.junit.Test

class VocabularyRankTest {
    @Test
    fun bothCurriculaShareOneScale() {
        assertEquals(0, VocabularyRank.of("HSK", "1"))
        assertEquals(0, VocabularyRank.of("TOCFL", "N1"))
        assertEquals(2, VocabularyRank.of("TOCFL", "1"))
        assertEquals(6, VocabularyRank.of("HSK", "7-9"))
        assertEquals(6, VocabularyRank.of("TOCFL", "5"))
        assertEquals(VocabularyRank.UNLISTED, VocabularyRank.of("HSK", "x"))
    }

    @Test
    fun queryFirstThenLevelsThenUnlistedInOriginalOrder() {
        val ranks = mapOf("中国" to 0, "国" to 0, "中" to 0, "囗" to VocabularyRank.UNLISTED, "玉" to 3)
        val ordered = VocabularyRank.order(
            listOf("囗", "中国", "玉", "中", "国"),
            rankOf = { ranks.getValue(it) },
            first = { it == "中国" }
        )
        assertEquals(listOf("中国", "中", "国", "玉", "囗"), ordered)
    }
}

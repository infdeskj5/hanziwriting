package com.infdesk.hanziwriting.ui

import com.infdesk.hanziwriting.utils.DictionaryReadings
import com.infdesk.hanziwriting.utils.DictionaryReadings.Entry
import org.junit.Assert.assertEquals
import org.junit.Test

class DictionaryReadingsTest {

    @Test
    fun huanSurnameMergesIntoHuanAndHaiComesFirst() {
        // Real cedict_ts.u8 order for 還/还.
        val readings = DictionaryReadings.fuse(
            listOf(
                Entry("Huan2", "surname Huan"),
                Entry("hai2", "still/still in progress/yet"),
                Entry("huan2", "to pay back/to return")
            )
        )
        assertEquals(listOf("hái", "huán"), readings.map { it.pinyin })
        assertEquals(listOf("still", "still in progress", "yet"), readings[0].senses)
        assertEquals(listOf("to pay back", "to return", "surname Huan"), readings[1].senses)
    }

    @Test
    fun keepsEveryPronunciationInOrder() {
        val readings = DictionaryReadings.fuse(
            listOf(Entry("hui4", "can; to know how to/meeting"), Entry("kuai4", "(bound form) to reckon accounts"))
        )
        assertEquals(listOf("huì", "kuài"), readings.map { it.pinyin })
        assertEquals(listOf("can; to know how to", "meeting"), readings[0].senses)
    }

    @Test
    fun differentTraditionalFormsWithSamePinyinMerge() {
        // 干: 乾 gan1 "dry" and 干 gan1 "to concern" share a reading.
        val readings = DictionaryReadings.fuse(
            listOf(Entry("gan1", "dry"), Entry("gan4", "to do"), Entry("gan1", "to concern/dry"))
        )
        assertEquals(listOf("gān", "gàn"), readings.map { it.pinyin })
        assertEquals(listOf("dry", "to concern"), readings[0].senses)
    }

    @Test
    fun properNounOnlyReadingComesLast() {
        val readings = DictionaryReadings.fuse(
            listOf(Entry("Shan4", "surname Shan"), Entry("dan1", "bill; list"))
        )
        assertEquals(listOf("dān", "Shàn"), readings.map { it.pinyin })
    }

    @Test
    fun umlautAndExtraReadings() {
        val readings = DictionaryReadings.fuse(
            entries = listOf(Entry("lu:4", "green")),
            extraPinyin = listOf("lǜ", "lù"),
            extraDefinition = "green; chlorine"
        )
        assertEquals(listOf("lǜ", "lù"), readings.map { it.pinyin })
        assertEquals(listOf("green; chlorine"), readings[1].senses)
    }

    @Test
    fun noEntriesAtAll() {
        assertEquals(emptyList<DictionaryReadings.Reading>(), DictionaryReadings.fuse(emptyList()))
    }

    @Test
    fun makeMeAHanziOnlyReadingsShareOneDefinition() {
        val readings = DictionaryReadings.fuse(emptyList(), listOf("hái", "huán"), "also; to return")
        assertEquals(listOf(DictionaryReadings.Reading("hái, huán", listOf("also; to return"))), readings)
    }
}

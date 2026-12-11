package com.infdesk.hanziwriting.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** Search results shown at most; the list stays smooth at this size. */
const val SEARCH_RESULT_LIMIT = 300

@Dao
interface HanziDao {
    @Query("SELECT * FROM hanzi_characters WHERE character = :query OR pinyin LIKE :query OR definition LIKE :query LIMIT 50")
    suspend fun searchHanzi(query: String): List<HanziCharacter>

    @Query("SELECT * FROM hanzi_characters WHERE character = :query OR pinyin LIKE :query OR definition LIKE :query LIMIT 50")
    suspend fun searchHanziExact(query: String): List<HanziCharacter>

    /** Robust substring search used by SearchScreen. This does not depend on the
     * optional script-conversion tables, so a missing vocabulary metadata import
     * can never suppress ordinary Hanzi/pinyin/English results. Tone digits and
     * spaces are ignored for pinyin matching, so ni3, ni, "zhi xu" and "zhixu"
     * all match. Curriculum words come first from [searchVocabularyForSearch];
     * SearchScreen merges the two. */
    @Query("""
        SELECT * FROM hanzi_characters
        WHERE character LIKE '%' || :query || '%'
           OR REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(LOWER(pinyin), '1', ''), '2', ''), '3', ''), '4', ''), '5', ''), ' ', '')
              LIKE '%' || REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(LOWER(:query), '1', ''), '2', ''), '3', ''), '4', ''), '5', ''), ' ', '') || '%'
           OR LOWER(definition) LIKE '%' || LOWER(:query) || '%'
        ORDER BY CASE WHEN character = :query THEN 0 ELSE 1 END,
                 CASE WHEN REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(LOWER(pinyin), '1', ''), '2', ''), '3', ''), '4', ''), '5', ''), ' ', '') = REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(LOWER(:query), '1', ''), '2', ''), '3', ''), '4', ''), '5', ''), ' ', '') THEN 0 ELSE 1 END,
                 LENGTH(character),
                 character
        LIMIT $SEARCH_RESULT_LIMIT
    """)
    suspend fun searchHanziForSearch(query: String): List<HanziCharacter>

    /** The same match as [searchHanziForSearch], limited to HSK/TOCFL words and
     * ordered by their lowest level on one scale (HSK 1 = TOCFL Novice 1 ... HSK
     * 7-9 = TOCFL 5). It scans only the curriculum table (~20k rows), which is
     * much cheaper than ranking every dictionary match. */
    @Query("""
        SELECT h.* FROM vocabulary_entries v
        JOIN hanzi_characters h ON h.character IN (v.simplified, v.traditional)
        WHERE h.character LIKE '%' || :query || '%'
           OR REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(LOWER(h.pinyin), '1', ''), '2', ''), '3', ''), '4', ''), '5', ''), ' ', '')
              LIKE '%' || REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(LOWER(:query), '1', ''), '2', ''), '3', ''), '4', ''), '5', ''), ' ', '') || '%'
           OR LOWER(h.definition) LIKE '%' || LOWER(:query) || '%'
        GROUP BY h.character
        ORDER BY CASE WHEN h.character = :query THEN 0 ELSE 1 END,
                 MIN(CASE WHEN v.source = 'HSK'
                          THEN CASE v.level WHEN '7-9' THEN 6 ELSE CAST(v.level AS INTEGER) - 1 END
                          ELSE CASE v.level WHEN 'N1' THEN 0 WHEN 'N2' THEN 1 ELSE CAST(v.level AS INTEGER) + 1 END END),
                 CASE WHEN REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(LOWER(h.pinyin), '1', ''), '2', ''), '3', ''), '4', ''), '5', ''), ' ', '') = REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(LOWER(:query), '1', ''), '2', ''), '3', ''), '4', ''), '5', ''), ' ', '') THEN 0 ELSE 1 END,
                 LENGTH(h.character),
                 h.character
        LIMIT $SEARCH_RESULT_LIMIT
    """)
    suspend fun searchVocabularyForSearch(query: String): List<HanziCharacter>

    /** HSK/TOCFL words that contain [text] (Chinese input), lowest level first. */
    @Query("""
        SELECT h.* FROM vocabulary_entries v
        JOIN hanzi_characters h ON h.character IN (v.simplified, v.traditional)
        WHERE h.character LIKE '%' || :text || '%'
        GROUP BY h.character
        ORDER BY MIN(CASE WHEN v.source = 'HSK'
                          THEN CASE v.level WHEN '7-9' THEN 6 ELSE CAST(v.level AS INTEGER) - 1 END
                          ELSE CASE v.level WHEN 'N1' THEN 0 WHEN 'N2' THEN 1 ELSE CAST(v.level AS INTEGER) + 1 END END),
                 LENGTH(h.character),
                 h.character
        LIMIT $SEARCH_RESULT_LIMIT
    """)
    suspend fun searchVocabularyContaining(text: String): List<HanziCharacter>

    /** Any dictionary word that contains [text], shortest first. */
    @Query("""
        SELECT * FROM hanzi_characters
        WHERE character LIKE '%' || :text || '%'
        ORDER BY LENGTH(character), character
        LIMIT $SEARCH_RESULT_LIMIT
    """)
    suspend fun searchContaining(text: String): List<HanziCharacter>

    /** Example sentences containing [word]: those where it is a whole word
     * first, then sentences of at least six characters, shortest first. */
    @Query("""
        SELECT * FROM example_sentences
        WHERE chinese LIKE '%' || :word || '%'
        ORDER BY CASE WHEN ('|' || tokens || '|') LIKE '%|' || :word || '|%' THEN 0 ELSE 1 END,
                 CASE WHEN LENGTH(chinese) < 6 THEN 1 ELSE 0 END,
                 LENGTH(chinese),
                 id
        LIMIT :limit
    """)
    suspend fun getExampleSentences(word: String, limit: Int): List<ExampleSentence>

    /** Single characters built from [component] (MakeMeAHanzi decomposition or
     * radical), lowest HSK/TOCFL level first. */
    @Query("""
        SELECT h.* FROM hanzi_characters h
        WHERE LENGTH(h.character) = 1 AND h.character != :component
          AND (h.decomposition LIKE '%' || :component || '%' OR h.radical = :component)
        ORDER BY IFNULL((SELECT MIN(CASE WHEN v.source = 'HSK'
                          THEN CASE v.level WHEN '7-9' THEN 6 ELSE CAST(v.level AS INTEGER) - 1 END
                          ELSE CASE v.level WHEN 'N1' THEN 0 WHEN 'N2' THEN 1 ELSE CAST(v.level AS INTEGER) + 1 END END)
                         FROM vocabulary_entries v
                         WHERE v.simplified = h.character OR v.traditional = h.character), 99),
                 h.character
        LIMIT $SEARCH_RESULT_LIMIT
    """)
    suspend fun getCharactersWithComponent(component: String): List<HanziCharacter>

    /** Every HSK/TOCFL level of [words], for ordering Hanzi search results. */
    @Query("SELECT simplified, traditional, source, level FROM vocabulary_entries WHERE simplified IN (:words) OR traditional IN (:words)")
    suspend fun getVocabularyLevelsForWords(words: List<String>): List<VocabularyLevelTag>

    @Query("SELECT * FROM hanzi_characters WHERE character = :character LIMIT 1")
    suspend fun getCharacterExact(character: String): HanziCharacter?

    /** Every CC-CEDICT entry written as [word] in either script, in file order. */
    @Query("SELECT * FROM dictionary_entries WHERE simplified = :word OR traditional = :word ORDER BY id")
    suspend fun getDictionaryEntries(word: String): List<DictionaryEntry>

    /** Batched planning lookup for PracticeViewModel. Callers must chunk the
     * input (<= ~300 items) to stay inside SQLite's bind-variable limit. */
    @Query("SELECT * FROM hanzi_characters WHERE character IN (:characters)")
    suspend fun getCharactersBatch(characters: List<String>): List<HanziCharacter>

    @Query("SELECT * FROM hanzi_graphics WHERE character = :character LIMIT 1")
    suspend fun getGraphics(character: String): HanziGraphics?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCharacter(character: HanziCharacter)

    @Query("UPDATE hanzi_characters SET radical = :radical, decomposition = :decomposition, matchesJson = :matchesJson, mmaDefinition = :mmaDefinition WHERE character = :character")
    suspend fun updateRadicalAndDecomp(
        character: String,
        radical: String,
        decomposition: String,
        matchesJson: String,
        mmaDefinition: String
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCharacters(characters: List<HanziCharacter>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGraphics(graphics: List<HanziGraphics>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertList(list: PracticeList): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addCharacterToList(item: ListItem)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addCharactersToList(items: List<ListItem>)

    @Query("SELECT * FROM practice_lists ORDER BY createdAt, listId")
    suspend fun getAllLists(): List<PracticeList>

    @Query("SELECT * FROM practice_lists WHERE name = :name LIMIT 1")
    suspend fun getListByName(name: String): PracticeList?

    @Query("SELECT character FROM list_items WHERE listId = :listId")
    suspend fun getCharactersInList(listId: Int): List<String>

    // rowid preserves the order in which curriculum/list entries were inserted.
    @Query("SELECT character FROM list_items WHERE listId = :listId ORDER BY rowid ASC")
    suspend fun getCharactersInListInInsertionOrder(listId: Int): List<String>

    @Query("SELECT COUNT(*) FROM list_items WHERE listId = :listId")
    suspend fun getListItemCount(listId: Int): Int

    @Query("SELECT character FROM list_items WHERE listId = :listId ORDER BY character LIMIT :limit OFFSET :offset")
    suspend fun getCharactersInListPage(listId: Int, limit: Int, offset: Int): List<String>

    // Used by AddToListDialog to show which practice lists already contain an item.
    @Query("SELECT listId FROM list_items WHERE character = :character ORDER BY listId")
    suspend fun getListIdsContainingCharacter(character: String): List<Int>

    @Query("DELETE FROM list_items WHERE listId = :listId")
    suspend fun deleteListItems(listId: Int)

    @Query("DELETE FROM list_items WHERE listId = :listId AND character IN (:characters)")
    suspend fun deleteSelectedListItems(listId: Int, characters: List<String>)

    @Query("DELETE FROM practice_lists WHERE listId = :listId")
    suspend fun deletePracticeList(listId: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWordForms(forms: List<HanziWordForm>)

    @Query("SELECT * FROM hanzi_word_forms WHERE simplified = :word OR traditional = :word ORDER BY simplified, traditional")
    suspend fun getWordForms(word: String): List<HanziWordForm>

    @Query("SELECT DISTINCT simplified FROM hanzi_word_forms WHERE traditional = :traditional ORDER BY simplified")
    suspend fun getSimplifiedForms(traditional: String): List<String>

    @Query("SELECT DISTINCT traditional FROM hanzi_word_forms WHERE simplified = :simplified ORDER BY traditional")
    suspend fun getTraditionalForms(simplified: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertVocabularyEntries(entries: List<VocabularyEntry>)

    @Query("SELECT DISTINCT simplified, traditional, level FROM vocabulary_entries WHERE source = 'HSK' AND (simplified IN (:words) OR traditional IN (:words)) ORDER BY simplified, level")
    suspend fun getHskLevelsForWords(words: List<String>): List<WordLevelTag>

    @Query("SELECT DISTINCT level FROM vocabulary_entries WHERE source = 'HSK' AND (simplified = :word OR traditional = :word) ORDER BY level")
    suspend fun getHskLevelsForWord(word: String): List<String>

    @Query("SELECT preferredForm FROM vocabulary_entries WHERE source = :source AND level = :level ORDER BY sortOrder, entryId")
    suspend fun getVocabularyWords(source: String, level: String): List<String>

    @Query("SELECT * FROM study_list_bindings")
    suspend fun getStudyListBindings(): List<StudyListBinding>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStudyListBinding(binding: StudyListBinding)

    @Query("DELETE FROM study_list_bindings WHERE source = :source AND level = :level")
    suspend fun deleteStudyListBinding(source: String, level: String)

    @Query("DELETE FROM hanzi_characters")
    suspend fun clearCharacters()

    @Query("DELETE FROM hanzi_graphics")
    suspend fun clearGraphics()
}

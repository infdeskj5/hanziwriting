package com.infdesk.hanziwriting.ui

import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.infdesk.hanziwriting.data.AppDatabase
import com.infdesk.hanziwriting.data.ExampleSentence
import com.infdesk.hanziwriting.data.HanziCharacter
import com.infdesk.hanziwriting.data.HanziDao
import com.infdesk.hanziwriting.data.SEARCH_RESULT_LIMIT
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import com.infdesk.hanziwriting.utils.DebugLog
import com.infdesk.hanziwriting.utils.DictionaryReadings
import com.infdesk.hanziwriting.utils.PinyinUtils

private data class StrokeAnimationData(
    val medians: List<List<List<Double>>>,
    val strokes: List<String>
)

private fun parseStrokeAnimationData(rawJson: String): StrokeAnimationData? = runCatching {
    val root = JsonParser.parseString(rawJson).asJsonObject
    val gson = Gson()
    val mediansType = object : TypeToken<List<List<List<Double>>>>() {}.type
    val strokesType = object : TypeToken<List<String>>() {}.type
    val medians: List<List<List<Double>>> = gson.fromJson(root.get("medians"), mediansType)
        ?: emptyList()
    val strokes: List<String> = gson.fromJson(root.get("strokes"), strokesType)
        ?: emptyList()
    StrokeAnimationData(medians, strokes).takeIf { it.medians.isNotEmpty() }
}.getOrNull()

/** What one Word Details page in the back stack remembers while another page
 * is opened on top of it: scroll position and which sections are expanded. */
class WordPageState {
    val listState = LazyListState()
    var sentencesExpanded by mutableStateOf(false)
    var wordsExpanded by mutableStateOf(false)
    var charactersExpanded by mutableStateOf(false)
}

/** Sentences shown before "Show more", and loaded at most. */
private const val SENTENCES_COLLAPSED = 4
private const val SENTENCES_MAX = 20

/** Example sentences, words containing a character and characters built from
 * it, loaded alongside the dictionary data. */
private class RelatedData(
    val sentences: List<ExampleSentence> = emptyList(),
    val words: List<String> = emptyList(),
    val characters: List<String> = emptyList()
)

private suspend fun loadRelated(dao: HanziDao, word: String, forms: List<String>): RelatedData {
    val sentences = LinkedHashMap<Int, ExampleSentence>()
    for (form in forms) {
        dao.getExampleSentences(form, SENTENCES_MAX).forEach { sentences.putIfAbsent(it.id, it) }
    }
    val isCharacter = word.codePointCount(0, word.length) == 1
    if (!isCharacter) return RelatedData(sentences.values.take(SENTENCES_MAX))
    // Curriculum words first (lowest level first), then the rest, shortest first.
    val words = LinkedHashSet<String>()
    for (form in forms) dao.searchVocabularyContaining(form).forEach { words += it.character }
    for (form in forms) dao.searchContaining(form).forEach { words += it.character }
    return RelatedData(
        sentences = sentences.values.take(SENTENCES_MAX),
        words = words.filter { it.length > 1 }.take(SEARCH_RESULT_LIMIT),
        characters = dao.getCharactersWithComponent(word).map { it.character }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WordPage(
    word: String,
    pageState: WordPageState,
    onBackClick: () -> Unit,
    onComponentClick: (String) -> Unit,
    onPracticeClick: (String) -> Unit
) {
    BackHandler(enabled = true) { onBackClick() }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val dao = remember { AppDatabase.getDatabase(context).hanziDao() }
    var charData by remember { mutableStateOf<HanziCharacter?>(null) }
    var components by remember { mutableStateOf<List<String>>(emptyList()) }
    var alternateForms by remember { mutableStateOf<List<String>>(emptyList()) }
    var alternateSectionTitle by remember { mutableStateOf("Traditional Chinese") }
    var hskLevels by remember { mutableStateOf<List<String>>(emptyList()) }
    // Every pronunciation with its own senses (还: hái, huán).
    var readings by remember { mutableStateOf<List<DictionaryReadings.Reading>>(emptyList()) }
    var related by remember { mutableStateOf(RelatedData()) }
    var isLoading by remember { mutableStateOf(true) }
    var showAddToListDialog by remember { mutableStateOf(false) }

    fun copyValue(label: String, value: String) {
        clipboard.setText(AnnotatedString(value))
        Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(word) {
        isLoading = true
        charData = null
        components = emptyList()
        alternateForms = emptyList()
        hskLevels = emptyList()
        readings = emptyList()
        val forms = dao.getWordForms(word)
        val isTraditionalInput =
            forms.none { it.simplified == word } && forms.any { it.traditional == word && it.simplified != word }
        val canonicalWord = if (isTraditionalInput) {
            forms.firstOrNull { it.traditional == word && it.simplified != word }?.simplified ?: word
        } else {
            word
        }
        alternateForms = if (isTraditionalInput) {
            forms.filter { it.traditional == word }
                .map { it.simplified }
                .distinct()
                .filter { it != word }
        } else {
            forms.filter { it.simplified == word }
                .map { it.traditional }
                .distinct()
                .filter { it != word }
        }
        alternateSectionTitle = if (isTraditionalInput) "Simplified Chinese" else "Traditional Chinese"
        // Runs next to the dictionary queries below. It is part of the first
        // layout (not added later), so a restored scroll position is exact.
        val relatedJob = async {
            try {
                loadRelated(dao, word, (listOf(word) + alternateForms).distinct())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DebugLog.e("WordPage", "Related data failed for $word", error)
                RelatedData()
            }
        }
        // CC-CEDICT is keyed by Simplified form. Traditional input is resolved via
        // the prebuilt form-pair table, but the form the user opened remains visible.
        // MakeMeAHanzi has its own rows for traditional glyphs (這 is ⿺辶言, while
        // 这 is ⿺辶文). Structure therefore always comes from the exact form that
        // was opened. Pinyin/definition prefer the CC-CEDICT simplified row and
        // fall back to the exact row's own data.
        val exactRow = dao.getCharacterExact(word)
        val canonicalRow = if (canonicalWord != word) dao.getCharacterExact(canonicalWord) else null
        val loadedCharacter = when {
            exactRow == null -> canonicalRow?.copy(
                // Never show the simplified form's structure for a traditional glyph.
                radical = "", decomposition = "", matchesJson = ""
            )
            canonicalRow == null -> exactRow
            else -> exactRow.copy(
                pinyin = canonicalRow.pinyin.ifBlank { exactRow.pinyin },
                definition = canonicalRow.definition.ifBlank { exactRow.definition }
            )
        }?.let { row ->
            // MakeMeAHanzi-only rows have no CC-CEDICT definition.
            if (row.definition.isBlank()) row.copy(definition = row.mmaDefinition) else row
        }
        // Fuse every CC-CEDICT entry written as this word in either script, plus
        // MakeMeAHanzi readings CC-CEDICT lacks. MakeMeAHanzi rows store their
        // pinyin array space-separated; only single characters come from it.
        val mmaRow = exactRow ?: canonicalRow
        val mmaPinyin = if (word.length == 1 && mmaRow != null && mmaRow.mmaDefinition.isNotBlank()) {
            mmaRow.pinyin.split(' ').filter { it.isNotBlank() && it.none(Char::isDigit) }
        } else emptyList()
        readings = DictionaryReadings.fuse(
            entries = dao.getDictionaryEntries(word).map { DictionaryReadings.Entry(it.pinyin, it.definition) },
            extraPinyin = mmaPinyin,
            extraDefinition = mmaRow?.mmaDefinition.orEmpty()
        )
        charData = loadedCharacter
        // Ideographic Description Characters U+2FF0..U+2FFB, written as escapes so
        // copy/paste pipelines can never turn them into empty character literals.
        val idsSymbols = setOf(
            '⿰', '⿱', '⿲', '⿳', '⿴', '⿵',
            '⿶', '⿷', '⿸', '⿹', '⿺', '⿻',
            '？', ' '
        )
        components = loadedCharacter?.decomposition
            ?.filter { it !in idsSymbols }
            ?.map { it.toString() }
            ?.distinct()
            ?: emptyList()
        hskLevels = dao.getHskLevelsForWord(canonicalWord).ifEmpty {
            dao.getHskLevelsForWord(word)
        }
        related = relatedJob.await()
        isLoading = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBackClick) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back")
            }
            Text("Word Details", style = MaterialTheme.typography.titleLarge)
        }
        Spacer(modifier = Modifier.height(16.dp))
        when {
            isLoading -> Spacer(modifier = Modifier.weight(1f))
            charData == null -> {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "No dictionary entry was found for $word.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
            else -> {
                val data = charData!!
                // Fall back to the single stored row when CC-CEDICT has no entry.
                val pinyinLine = if (readings.isNotEmpty()) readings.joinToString(", ") { it.pinyin }
                else PinyinUtils.convertToToneMarks(data.pinyin)
                val definitionText = when {
                    readings.size > 1 -> readings.joinToString("\n\n") { r ->
                        r.pinyin + "\n" + r.senses.joinToString("; ")
                    }
                    readings.size == 1 && readings[0].senses.isNotEmpty() -> readings[0].senses.joinToString("; ")
                    else -> data.definition
                }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    state = pageState.listState,
                    contentPadding = PaddingValues(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp)
                ) {
                    item(key = "word-summary") {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.extraLarge,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            tonalElevation = 1.dp
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        word,
                                        style = MaterialTheme.typography.displayLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.weight(1f),
                                        textAlign = TextAlign.Center
                                    )
                                    IconButton(onClick = { copyValue("Word", word) }) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy word")
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        pinyinLine,
                                        style = MaterialTheme.typography.headlineSmall,
                                        modifier = Modifier.weight(1f),
                                        textAlign = TextAlign.Center
                                    )
                                    IconButton(
                                        onClick = { copyValue("Pinyin", pinyinLine) },
                                        enabled = pinyinLine.isNotBlank()
                                    ) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy pinyin")
                                    }
                                }
                                if (hskLevels.isNotEmpty()) {
                                    // Same layout as the word and pinyin rows above: a
                                    // centred area plus a 48dp slot for their copy
                                    // button, so all three share one centre line.
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier.weight(1f),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            HskLevelChips(hskLevels)
                                        }
                                        Spacer(modifier = Modifier.width(48.dp))
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (readings.size > 1) {
                                        // One section per pronunciation.
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(14.dp)
                                        ) {
                                            readings.forEach { reading ->
                                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                    Text(
                                                        reading.pinyin,
                                                        style = MaterialTheme.typography.titleMedium,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        textAlign = TextAlign.Center
                                                    )
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(
                                                        reading.senses.joinToString("; "),
                                                        style = MaterialTheme.typography.bodyLarge,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        textAlign = TextAlign.Center
                                                    )
                                                }
                                            }
                                        }
                                    } else {
                                        Text(
                                            definitionText,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    IconButton(
                                        onClick = { copyValue("Definition", definitionText) },
                                        enabled = definitionText.isNotBlank()
                                    ) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy definition")
                                    }
                                }
                            }
                        }
                    }
                    if (components.isNotEmpty()) {
                        item(key = "word-components") {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text("Components", style = MaterialTheme.typography.titleMedium)
                                Spacer(modifier = Modifier.height(8.dp))
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                                ) {
                                    components.forEach { component ->
                                        AssistChip(
                                            onClick = { onComponentClick(component) },
                                            label = { Text(component, style = MaterialTheme.typography.titleLarge) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item(key = "simplified-stroke-order") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("Stroke Order", style = MaterialTheme.typography.titleMedium)
                            Spacer(modifier = Modifier.height(8.dp))
                            StrokeAnimationStrip(
                                text = word,
                                context = context,
                                onCharacterClick = onComponentClick
                            )
                        }
                    }
                    if (alternateForms.isNotEmpty()) {
                        item(key = "alternate-script-heading") {
                            Text(
                                alternateSectionTitle,
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        itemsIndexed(
                            alternateForms,
                            key = { index, alternateWord -> "alternate-$index-$alternateWord" }
                        ) { _, alternateWord ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                // A multi-character word (or one of several forms)
                                // is shown whole above its tiles; tapping it opens
                                // that form's own page. A single character's tile
                                // already does that.
                                if (alternateWord.codePointCount(0, alternateWord.length) > 1 ||
                                    alternateForms.size > 1
                                ) {
                                    Surface(
                                        onClick = { onComponentClick(alternateWord) },
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(alternateWord, style = MaterialTheme.typography.headlineSmall)
                                            Icon(
                                                Icons.Default.ChevronRight,
                                                contentDescription = "Open $alternateWord",
                                                modifier = Modifier.padding(start = 2.dp)
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(10.dp))
                                }
                                // Match the regular Stroke Order strip: separate glyph
                                // tiles, composed only when this section is near the viewport.
                                StrokeAnimationStrip(
                                    text = alternateWord,
                                    context = context,
                                    onCharacterClick = onComponentClick
                                )
                            }
                        }
                    }
                    val highlightForms = (listOf(word) + alternateForms).toSet()
                    if (related.sentences.isNotEmpty()) {
                        item(key = "example-sentences") {
                            ExampleSentencesSection(
                                sentences = related.sentences,
                                highlight = highlightForms,
                                expanded = pageState.sentencesExpanded,
                                onToggle = { pageState.sentencesExpanded = !pageState.sentencesExpanded },
                                onWordClick = { token -> if (token !in highlightForms) onComponentClick(token) }
                            )
                        }
                    }
                    if (related.words.isNotEmpty()) {
                        item(key = "words-with-character") {
                            ExpandableWordsSection(
                                title = "Words with $word",
                                items = related.words,
                                expanded = pageState.wordsExpanded,
                                onToggle = { pageState.wordsExpanded = !pageState.wordsExpanded },
                                onItemClick = onComponentClick
                            )
                        }
                    }
                    if (related.characters.isNotEmpty()) {
                        item(key = "characters-with-component") {
                            ExpandableWordsSection(
                                title = "Characters with $word",
                                items = related.characters,
                                expanded = pageState.charactersExpanded,
                                onToggle = { pageState.charactersExpanded = !pageState.charactersExpanded },
                                onItemClick = onComponentClick
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(
            onClick = { showAddToListDialog = true },
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = MaterialTheme.shapes.medium
        ) {
            Icon(Icons.Default.Add, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Add to List", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(modifier = Modifier.height(8.dp))
        Button(
            onClick = { onPracticeClick(word) },
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = MaterialTheme.shapes.medium
        ) {
            Text("Practice", style = MaterialTheme.typography.titleMedium)
        }
    }

    if (showAddToListDialog) {
        AddToListDialog(item = word, onDismiss = { showAddToListDialog = false })
    }
}

@Composable
private fun StrokeAnimationStrip(
    text: String,
    context: Context,
    onCharacterClick: (String) -> Unit
) {
    val dao = remember { AppDatabase.getDatabase(context).hanziDao() }
    val glyphs = remember(text) { text.mapIndexed { index, character -> index to character.toString() } }
    // Centred like the summary card; a long word scrolls sideways.
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
    ) {
        itemsIndexed(glyphs, key = { _, glyph -> "${glyph.first}:${glyph.second}" }) { _, glyph ->
            StrokeAnimationTile(
                character = glyph.second,
                dao = dao,
                onClick = { onCharacterClick(glyph.second) }
            )
        }
    }
}

@Composable
private fun StrokeAnimationTile(
    character: String,
    dao: com.infdesk.hanziwriting.data.HanziDao,
    onClick: () -> Unit
) {
    var animationData by remember(character) { mutableStateOf<StrokeAnimationData?>(null) }
    var loaded by remember(character) { mutableStateOf(false) }

    LaunchedEffect(character) {
        // Measurement: this runs on Dispatchers.Main; log query vs parse cost and
        // the thread name so the report shows any main-thread Gson work.
        val t0 = SystemClock.uptimeMillis()
        val raw = dao.getGraphics(character)?.rawJson
        val tQ = SystemClock.uptimeMillis()
        animationData = raw?.let(::parseStrokeAnimationData)
        DebugLog.d(
            "WordPageParse",
            "char=$character queryMs=${tQ - t0} parseMs=${SystemClock.uptimeMillis() - tQ} " +
                "thread=${Thread.currentThread().name}"
        )
        loaded = true
    }

    Column(
        modifier = Modifier
            .width(STROKE_TILE_SIZE + 12.dp)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(character, style = MaterialTheme.typography.titleMedium)
        Box(
            modifier = Modifier.size(STROKE_TILE_SIZE),
            contentAlignment = Alignment.Center
        ) {
            val data = animationData
            if (data != null) {
                AnimationCanvas(
                    medians = data.medians,
                    strokes = data.strokes,
                    modifier = Modifier.size(STROKE_TILE_SIZE),
                    autoPlay = true,
                    loop = true,
                    showGuide = true,
                    useSvgFill = true,
                    frameDelayMs = 33,
                    canvasSize = STROKE_TILE_SIZE,
                    onComplete = {}
                )
            } else if (!loaded) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
    }
}

/** Two tiles side by side still fit a 360dp-wide phone. */
private val STROKE_TILE_SIZE = 140.dp

/** Tatoeba sentences; tapping a word in one opens that word. */
@Composable
private fun ExampleSentencesSection(
    sentences: List<ExampleSentence>,
    highlight: Set<String>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onWordClick: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Example Sentences", style = MaterialTheme.typography.titleMedium)
        Text(
            "Tap a word to open it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp)
        )
        Spacer(modifier = Modifier.height(10.dp))
        val shown = if (expanded) sentences else sentences.take(SENTENCES_COLLAPSED)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            shown.forEach { sentence ->
                SentenceCard(sentence, highlight, onWordClick)
            }
        }
        if (sentences.size > SENTENCES_COLLAPSED) {
            TextButton(onClick = onToggle) {
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (expanded) "Show fewer" else "Show ${sentences.size - SENTENCES_COLLAPSED} more")
            }
        }
    }
}

@Composable
private fun SentenceCard(
    sentence: ExampleSentence,
    highlight: Set<String>,
    onWordClick: (String) -> Unit
) {
    val primary = MaterialTheme.colorScheme.primary
    val text = remember(sentence.id, highlight, primary) {
        buildAnnotatedString {
            sentence.tokens.split('|').forEach { token ->
                val isWord = token.any { it.code in 0x3400..0x9FFF || it.isSurrogate() }
                if (isWord) pushStringAnnotation(WORD_TAG, token)
                if (token in highlight) {
                    withStyle(SpanStyle(color = primary, fontWeight = FontWeight.Bold)) { append(token) }
                } else {
                    append(token)
                }
                if (isWord) pop()
            }
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            ClickableText(
                text = text,
                style = MaterialTheme.typography.titleLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
                onClick = { offset ->
                    text.getStringAnnotations(WORD_TAG, offset, offset)
                        .firstOrNull()
                        ?.let { onWordClick(it.item) }
                }
            )
            Text(
                sentence.english,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

private const val WORD_TAG = "word"

/** A collapsed-by-default list of words or characters as tappable chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpandableWordsSection(
    title: String,
    items: List<String>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onItemClick: (String) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    if (items.size >= SEARCH_RESULT_LIMIT) "$SEARCH_RESULT_LIMIT+" else "${items.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand"
                )
            }
            if (expanded) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items.forEach { item ->
                        Surface(
                            onClick = { onItemClick(item) },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ) {
                            Text(
                                item,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

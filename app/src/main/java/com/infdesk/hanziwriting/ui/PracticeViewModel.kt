package com.infdesk.hanziwriting.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModel
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.infdesk.hanziwriting.data.AppDatabase
import com.infdesk.hanziwriting.data.HanziCharacter
import com.infdesk.hanziwriting.utils.DebugLog
import com.infdesk.hanziwriting.utils.Diagnostics
import com.infdesk.hanziwriting.utils.HanziTransform
import com.infdesk.hanziwriting.utils.IdsNode
import com.infdesk.hanziwriting.utils.IdsParser
import com.infdesk.hanziwriting.utils.ProgressStore
import com.infdesk.hanziwriting.utils.StrokeEvaluator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The learning steps, easiest first. Each step removes a clue: a worked
 * example, then guided tracing, then fading templates, then retrieval from
 * memory (meaning and sound only). The final step has no clue at all.
 *
 * [templateAlpha]: opacity of the full character outline (0 = hidden).
 * [highlightNext]: the next stroke is always highlighted with a start dot.
 * [hintAfterMistakes]: after this many wrong attempts at one stroke, highlight
 *   it (0 = never).
 */
enum class PracticePhase(
    val title: String,
    val templateAlpha: Float,
    val highlightNext: Boolean,
    val hintAfterMistakes: Int
) {
    WATCH_AND_TRACE("Watch, then trace each stroke", 0.25f, true, 0),
    GUIDED_TRACE("Trace the highlighted stroke", 0.25f, true, 0),
    TRACE("Trace in stroke order", 0.25f, false, 2),
    STRUCTURE_QUIZ("Pick the components in writing order", 0f, false, 0),
    FADED_OUTLINE("Write over the faint outline", 0.08f, false, 2),
    RECALL_WITH_HINTS("Write from memory · a hint follows 2 misses", 0f, false, 2),
    MEMORY_DRAW("Write from memory · no hints", 0f, false, 0),

    /** Spaced retrieval of every character at the end of a one-at-a-time session. */
    REVIEW("Review · write from memory", 0f, false, 0);

    val isStrokePhase: Boolean get() = this != STRUCTURE_QUIZ
}

data class ComponentInfo(
    val char: Char,
    val leafIndex: Int,
    val order: Int
)

data class CharacterProgress(
    val character: String,
    val charData: HanziCharacter? = null,
    val medians: List<List<List<Double>>> = emptyList(),
    val strokes: List<String> = emptyList(),
    val orderedComponents: List<ComponentInfo> = emptyList(),
    val idsRoot: IdsNode? = null,
    val leafRank: Map<Int, Int> = emptyMap(),
    /** The decomposition is complete and drawable; see isStructureQuizUsable. */
    val structureQuizAvailable: Boolean = false,
    /** True when the character has no dictionary row or no stroke graphics
     * (punctuation, Latin letters, rare glyphs). It has no phases and is skipped,
     * instead of leaving the practice screen blank or impossible to finish. */
    val unavailable: Boolean = false
) {
    /** Steps for this character, excluding the end-of-session REVIEW. */
    fun getPhases(): List<PracticePhase> {
        if (unavailable) return emptyList()
        return PracticePhase.entries.filter { phase ->
            when (phase) {
                PracticePhase.STRUCTURE_QUIZ -> structureQuizAvailable
                PracticePhase.REVIEW -> false
                else -> true
            }
        }
    }
}

private val IDS_OPERATORS = setOf('⿰', '⿱', '⿲', '⿳', '⿴', '⿵', '⿶', '⿷', '⿸', '⿹', '⿺', '⿻')

/**
 * The structure quiz is only offered when it can be shown correctly:
 * - no unknown component ('？'): MakeMeAHanzi writes e.g. 乎 as ⿻丿⿻？丷;
 * - no overlay operator ⿻: overlapping parts cannot be drawn as separate boxes;
 * - the IDS string parses exactly (every operator has all its operands);
 * - at least two components, none of them the character itself;
 * - every component owns at least one stroke, so "writing order" is defined.
 */
internal fun isStructureQuizUsable(
    character: String,
    decomposition: String,
    leafCount: Int,
    leavesWithStrokes: Int
): Boolean {
    val ids = decomposition.trim()
    if (ids.isEmpty() || '？' in ids || '?' in ids || '⿻' in ids) return false
    if (leafCount < 2 || leavesWithStrokes != leafCount) return false
    // Exact parse: operators need 2 (or 3) operands; nothing may be left over.
    var needed = 1
    for (c in ids) {
        if (needed <= 0) return false
        needed -= 1
        when (c) {
            '⿲', '⿳' -> needed += 3
            in IDS_OPERATORS -> needed += 2
            else -> if (c.toString() == character || c.isWhitespace()) return false
        }
    }
    return needed == 0
}

/** One step of a session: a character (index) and the phase practised on it. */
private data class Step(val charIndex: Int, val phase: PracticePhase)

class PracticeViewModel(
    private val database: AppDatabase,
    private val practiceCharactersIndividually: Boolean = true
) : ViewModel() {
    val characters = mutableStateListOf<CharacterProgress>()
    var currentCharIndex by mutableIntStateOf(0)
        private set
    var currentPhase by mutableStateOf(PracticePhase.entries.first())
        private set
    val currentChar: CharacterProgress?
        get() = characters.getOrNull(currentCharIndex)
    var isAllComplete by mutableStateOf(false)
        private set
    var waitingForNext by mutableStateOf(false)
        private set
    var currentStrokeIndex by mutableIntStateOf(0)
        private set
    var totalErrors by mutableIntStateOf(0)
        private set
    /** Wrong attempts at the current stroke; drives the delayed hint. */
    var mistakesOnStroke by mutableIntStateOf(0)
        private set
    /** True once every requested character has been loaded or skipped. */
    var loadFinished by mutableStateOf(false)
        private set
    /** Characters that could not be practised, shown to the user. */
    val skippedCharacters = mutableStateListOf<String>()
    val currentStrokePoints = mutableStateListOf<Offset>()
    val completedStrokes = mutableStateListOf<List<Offset>>()
    val selectedComponents = mutableStateListOf<String>()
    val usedOptionIds = mutableStateListOf<Int>()

    /** Highlight the next stroke: always in guided steps, or after repeated misses. */
    val highlightNextStroke: Boolean
        get() = currentPhase.highlightNext ||
            (currentPhase.hintAfterMistakes > 0 && mistakesOnStroke >= currentPhase.hintAfterMistakes)

    /** 1-based position of the current step within the current character's steps. */
    val stepNumber: Int
        get() = currentChar?.getPhases()?.indexOf(currentPhase)?.plus(1) ?: 0
    val stepCount: Int
        get() = currentChar?.getPhases()?.size ?: 0

    private val gson = Gson()
    private var workerScope: CoroutineScope? = null
    private var loadJob: Job? = null
    private val disposed = AtomicBoolean(false)

    init {
        Diagnostics.vm.incrementAndGet()
        DebugLog.d("Probe", "PracticeViewModel created vm=${Diagnostics.vm.get()}")
    }

    /**
     * A ViewModel's own viewModelScope cannot be revived after cancel(), which
     * permanently killed loading if dispose() ever ran while the screen was
     * alive. This worker scope is recreated on demand instead.
     */
    private fun scope(): CoroutineScope {
        val existing = workerScope
        if (existing != null && existing.isActive) return existing
        return CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            .also { workerScope = it }
    }

    fun dispose() {
        loadJob?.cancel()
        loadJob = null
        workerScope?.cancel()
        workerScope = null
        if (disposed.compareAndSet(false, true)) {
            Diagnostics.vm.decrementAndGet()
        }
        DebugLog.d("Probe", "PracticeViewModel disposed vm=${Diagnostics.vm.get()}")
    }

    override fun onCleared() {
        dispose()
        super.onCleared()
    }

    fun loadCharacters(input: String) {
        loadJob?.cancel()
        if (disposed.compareAndSet(true, false)) {
            Diagnostics.vm.incrementAndGet()
        }
        characters.clear()
        skippedCharacters.clear()
        loadFinished = false
        resetStrokeState()
        isAllComplete = false
        waitingForNext = false
        currentCharIndex = 0
        currentPhase = PracticePhase.entries.first()
        // Whitespace can never be practised; other non-Hanzi symbols are
        // skipped after lookup so the user can see what was left out.
        input.filterNot { it.isWhitespace() }
            .forEach { characters.add(CharacterProgress(character = it.toString())) }
        DebugLog.d(
            "PracticeLoad",
            "request chars=${characters.size} distinct=${input.toList().distinct().size}"
        )
        if (characters.isEmpty()) {
            isAllComplete = true
            loadFinished = true
            return
        }
        Diagnostics.vmJobs.incrementAndGet()
        val t0 = SystemClock.elapsedRealtime()
        loadJob = scope().launch {
            val cache = HashMap<String, CharacterProgress>()
            var firstReady = false
            try {
                for (index in characters.indices) {
                    val character = characters[index].character
                    val loaded = cache[character]
                        ?: runCatching { buildProgress(character) }
                            .onFailure { DebugLog.e("PracticeLoad", "load failed for $character", it) }
                            .getOrNull()
                            ?.also { cache[character] = it }
                    if (loaded == null) {
                        characters[index] = CharacterProgress(character, unavailable = true)
                        if (character !in skippedCharacters) skippedCharacters.add(character)
                    } else {
                        characters[index] = loaded
                        if (!firstReady) {
                            firstReady = true
                            DebugLog.d(
                                "PracticeLoad",
                                "first ready index=$index ms=${SystemClock.elapsedRealtime() - t0}"
                            )
                        }
                    }
                    // The current step may have become invalid (its character
                    // was skipped): move to the next valid one.
                    if (index == currentCharIndex && !waitingForNext) alignCurrentPosition()
                    // Cooperate so a long list never monopolises the main thread.
                    if (index % 8 == 0) yield()
                }
                loadFinished = true
                if (!waitingForNext) alignCurrentPosition()
                DebugLog.d(
                    "PracticeLoad",
                    "done chars=${characters.size} cached=${cache.size} " +
                        "ms=${SystemClock.elapsedRealtime() - t0}"
                )
            } finally {
                Diagnostics.vmJobs.decrementAndGet()
            }
        }
    }

    /** Loads one character; all JSON/IDS parsing happens off the main thread. */
    private suspend fun buildProgress(character: String): CharacterProgress? {
        val dao = database.hanziDao()
        val rawJson = dao.getGraphics(character)?.rawJson
        // Without stroke graphics nothing can be drawn or traced.
        if (rawJson.isNullOrBlank()) return null
        // Some traditional glyphs have graphics but no dictionary row (they only
        // occur inside multi-character words). They are still writable.
        val charData = dao.getCharacterExact(character)
            ?: HanziCharacter(character = character, pinyin = "", definition = "")
        return withContext(Dispatchers.Default) {
            var medians: List<List<List<Double>>> = emptyList()
            var strokes: List<String> = emptyList()
            if (!rawJson.isNullOrBlank()) {
                runCatching {
                    val type = object : TypeToken<Map<String, Any>>() {}.type
                    val jsonMap: Map<String, Any> = gson.fromJson(rawJson, type)
                    @Suppress("UNCHECKED_CAST")
                    medians = jsonMap["medians"] as? List<List<List<Double>>> ?: emptyList()
                    @Suppress("UNCHECKED_CAST")
                    strokes = jsonMap["strokes"] as? List<String> ?: emptyList()
                }
            }
            if (medians.isEmpty()) return@withContext null
            val idsRoot = IdsParser.parse(charData.decomposition)
            val leaves = IdsParser.getLeavesWithIndex(idsRoot)
            val firstAppearance = mutableMapOf<Int, Int>()
            if (leaves.size > 1 && charData.matchesJson.isNotBlank()) {
                runCatching {
                    val matchesType = object : TypeToken<List<List<Number>?>>() {}.type
                    val matches: List<List<Number>?> =
                        gson.fromJson(charData.matchesJson, matchesType)
                    matches.forEachIndexed { strokeIndex, path ->
                        if (path != null) {
                            val leafIndex = IdsParser.resolvePath(idsRoot, path.map { it.toInt() })
                            if (leafIndex >= 0 && !firstAppearance.containsKey(leafIndex)) {
                                firstAppearance[leafIndex] = strokeIndex
                            }
                        }
                    }
                }.onFailure { DebugLog.e("PracticeVM", "matches parse failed", it) }
            }
            val orderedComponents = mutableListOf<ComponentInfo>()
            val leafRank = mutableMapOf<Int, Int>()
            leaves.sortedBy { firstAppearance[it.index] ?: Int.MAX_VALUE }
                .forEachIndexed { rank, leaf ->
                    orderedComponents.add(ComponentInfo(leaf.char, leaf.index, rank))
                    leafRank[leaf.index] = rank
                }
            val quizUsable = isStructureQuizUsable(
                character = character,
                decomposition = charData.decomposition,
                leafCount = leaves.size,
                leavesWithStrokes = firstAppearance.size
            )
            if (!quizUsable && leaves.size > 1) {
                DebugLog.d("PracticeVM", "structure quiz skipped for $character: ${charData.decomposition}")
            }
            CharacterProgress(
                character = character,
                charData = charData,
                medians = medians,
                strokes = strokes,
                orderedComponents = orderedComponents,
                idsRoot = idsRoot,
                leafRank = leafRank,
                structureQuizAvailable = quizUsable
            )
        }
    }

    // ---- Step order ---------------------------------------------------------
    //
    // A step's position is a sort key, so the order is recomputed from the
    // current character data at every move. Characters finishing loading (a
    // structure quiz appearing) or being skipped never corrupt the position.
    //
    // One at a time: every step of character 1, then character 2, ..., then a
    //   REVIEW of each character (when there is more than one).
    // Interleaved: step 1 for every character, then step 2 for every one, ...

    private fun sortKey(step: Step): Long = if (practiceCharactersIndividually) {
        if (step.phase == PracticePhase.REVIEW) (1L shl 40) + step.charIndex
        else step.charIndex.toLong() * 16 + step.phase.ordinal
    } else {
        (step.phase.ordinal.toLong() shl 32) + step.charIndex
    }

    /** A review round only makes sense with at least two practicable characters. */
    private fun reviewEnabled(): Boolean =
        practiceCharactersIndividually &&
            characters.asSequence().filter { !it.unavailable }.take(2).count() > 1

    private fun isValid(step: Step, reviewEnabled: Boolean = reviewEnabled()): Boolean {
        val cp = characters.getOrNull(step.charIndex) ?: return false
        if (step.phase == PracticePhase.REVIEW) return reviewEnabled && !cp.unavailable
        return step.phase in cp.getPhases()
    }

    private fun allSteps(): Sequence<Step> {
        val review = reviewEnabled()
        return sequence {
            if (practiceCharactersIndividually) {
                for (i in characters.indices) {
                    for (phase in characters[i].getPhases()) yield(Step(i, phase))
                }
                for (i in characters.indices) yield(Step(i, PracticePhase.REVIEW))
            } else {
                for (phase in PracticePhase.entries) {
                    if (phase == PracticePhase.REVIEW) continue
                    for (i in characters.indices) yield(Step(i, phase))
                }
            }
        }.filter { isValid(it, review) }
    }

    /** The first valid step at or after [from] (strictly after when [strict]). */
    private fun stepFrom(from: Step, strict: Boolean): Step? {
        val key = sortKey(from)
        return allSteps().firstOrNull {
            val k = sortKey(it)
            if (strict) k > key else k >= key
        }
    }

    private val currentStep: Step get() = Step(currentCharIndex, currentPhase)

    private fun moveTo(step: Step?) {
        if (step == null) {
            isAllComplete = true
        } else {
            currentCharIndex = step.charIndex
            currentPhase = step.phase
        }
    }

    private fun alignCurrentPosition() {
        if (isAllComplete) return
        if (!isValid(currentStep)) moveTo(stepFrom(currentStep, strict = false))
    }

    fun onPhaseTaskComplete() {
        val finished = currentChar
        // Count a success when the unaided step of a character is done.
        if (finished != null && currentPhase == PracticePhase.MEMORY_DRAW) {
            ProgressStore.incrementSuccess(finished.character)
        }
        if (stepFrom(currentStep, strict = true) == null) {
            isAllComplete = true
        } else {
            waitingForNext = true
        }
    }

    fun proceedNext() {
        waitingForNext = false
        moveTo(stepFrom(currentStep, strict = true))
        resetStrokeState()
    }

    fun selectComponent(optionId: Int, component: String): Boolean {
        val cp = currentChar ?: return false
        val expectedIndex = selectedComponents.size
        if (expectedIndex >= cp.orderedComponents.size) return false
        if (usedOptionIds.contains(optionId)) return false
        return if (component == cp.orderedComponents[expectedIndex].char.toString()) {
            selectedComponents.add(component)
            usedOptionIds.add(optionId)
            if (selectedComponents.size == cp.orderedComponents.size) {
                onPhaseTaskComplete()
            }
            true
        } else {
            totalErrors++
            false
        }
    }

    fun addPointToCurrentStroke(point: Offset) {
        currentStrokePoints.add(point)
    }

    fun finishStroke(canvasSize: Float) {
        val cp = currentChar ?: return
        if (waitingForNext || isAllComplete) {
            currentStrokePoints.clear()
            return
        }
        if (cp.medians.isEmpty()) {
            currentStrokePoints.clear()
            onPhaseTaskComplete()
            return
        }
        if (currentStrokeIndex >= cp.medians.size) return
        val scale = canvasSize / HanziTransform.GRID_WIDTH
        val expected = cp.medians[currentStrokeIndex].map { HanziTransform.toCanvas(it, scale) }
        val isCorrect = StrokeEvaluator.evaluateStroke(
            currentStrokePoints.toList(),
            expected,
            canvasSize
        )
        if (isCorrect) {
            completedStrokes.add(currentStrokePoints.toList())
            currentStrokePoints.clear()
            currentStrokeIndex++
            mistakesOnStroke = 0
            if (currentStrokeIndex >= cp.medians.size) {
                onPhaseTaskComplete()
            }
        } else {
            totalErrors++
            mistakesOnStroke++
            currentStrokePoints.clear()
        }
    }

    private fun resetStrokeState() {
        currentStrokeIndex = 0
        totalErrors = 0
        mistakesOnStroke = 0
        currentStrokePoints.clear()
        completedStrokes.clear()
        selectedComponents.clear()
        usedOptionIds.clear()
    }
}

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

enum class PracticePhase {
    ANIMATION,
    TRACE_WITH_TEMPLATE,
    STRUCTURE_QUIZ,
    TRACE_BLIND_TEMPLATE,
    MEMORY_DRAW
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
    /** True when the character has no dictionary row or no stroke graphics
     * (punctuation, Latin letters, rare glyphs). It has no phases and is skipped,
     * instead of leaving the practice screen blank or impossible to finish. */
    val unavailable: Boolean = false
) {
    fun getPhases(): List<PracticePhase> {
        if (unavailable) return emptyList()
        val list = mutableListOf(
            PracticePhase.ANIMATION,
            PracticePhase.TRACE_WITH_TEMPLATE
        )
        if (orderedComponents.size > 1) {
            list.add(PracticePhase.STRUCTURE_QUIZ)
        }
        list.add(PracticePhase.TRACE_BLIND_TEMPLATE)
        list.add(PracticePhase.MEMORY_DRAW)
        return list
    }
}

class PracticeViewModel(
    private val database: AppDatabase,
    private val practiceCharactersIndividually: Boolean = false
) : ViewModel() {
    val characters = mutableStateListOf<CharacterProgress>()
    val allPossiblePhases = listOf(
        PracticePhase.ANIMATION,
        PracticePhase.TRACE_WITH_TEMPLATE,
        PracticePhase.STRUCTURE_QUIZ,
        PracticePhase.TRACE_BLIND_TEMPLATE,
        PracticePhase.MEMORY_DRAW
    )
    var currentGlobalPhaseIndex by mutableIntStateOf(0)
        private set
    var currentCharIndex by mutableIntStateOf(0)
        private set
    val currentGlobalPhase: PracticePhase
        get() = allPossiblePhases[
            currentGlobalPhaseIndex.coerceIn(0, allPossiblePhases.lastIndex)
        ]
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
    /** True once every requested character has been loaded or skipped. */
    var loadFinished by mutableStateOf(false)
        private set
    /** Characters that could not be practised, shown to the user. */
    val skippedCharacters = mutableStateListOf<String>()
    val currentStrokePoints = mutableStateListOf<Offset>()
    val completedStrokes = mutableStateListOf<List<Offset>>()
    val selectedComponents = mutableStateListOf<String>()
    val usedOptionIds = mutableStateListOf<Int>()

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
        currentGlobalPhaseIndex = 0
        currentCharIndex = 0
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
                        // The user may be waiting on this slot: move past it.
                        if (firstReady && index == currentCharIndex && !waitingForNext) {
                            alignCurrentPosition()
                        }
                    } else {
                        characters[index] = loaded
                        if (!firstReady) {
                            firstReady = true
                            currentCharIndex = index
                            alignCurrentPosition()
                            DebugLog.d(
                                "PracticeLoad",
                                "first ready index=$index ms=${SystemClock.elapsedRealtime() - t0}"
                            )
                        }
                    }
                    // Cooperate so a long list never monopolises the main thread.
                    if (index % 8 == 0) yield()
                }
                if (!waitingForNext) alignCurrentPosition()
                loadFinished = true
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
            CharacterProgress(
                character = character,
                charData = charData,
                medians = medians,
                strokes = strokes,
                orderedComponents = orderedComponents,
                idsRoot = idsRoot,
                leafRank = leafRank
            )
        }
    }

    private fun alignCurrentPosition() {
        if (characters.isEmpty()) {
            isAllComplete = true
            return
        }
        if (practiceCharactersIndividually) {
            // Sequential mode: finish every available phase for this Hanzi before
            // moving to the next one. Characters without a structure quiz simply
            // skip that phase.
            while (currentCharIndex < characters.size) {
                val availablePhases = characters[currentCharIndex].getPhases()
                val nextPhaseIndex = (currentGlobalPhaseIndex..allPossiblePhases.lastIndex)
                    .firstOrNull { allPossiblePhases[it] in availablePhases }
                if (nextPhaseIndex != null) {
                    currentGlobalPhaseIndex = nextPhaseIndex
                    return
                }
                currentCharIndex++
                currentGlobalPhaseIndex = 0
            }
            isAllComplete = true
            return
        }
        // Original interleaved mode: complete a phase across the whole set before
        // advancing to the next phase.
        while (
            currentCharIndex < characters.size &&
            !characters[currentCharIndex].getPhases().contains(currentGlobalPhase)
        ) {
            currentCharIndex++
        }
        while (
            currentCharIndex >= characters.size &&
            currentGlobalPhaseIndex < allPossiblePhases.lastIndex
        ) {
            currentGlobalPhaseIndex++
            currentCharIndex = 0
            while (
                currentCharIndex < characters.size &&
                !characters[currentCharIndex].getPhases().contains(currentGlobalPhase)
            ) {
                currentCharIndex++
            }
        }
        if (currentCharIndex >= characters.size) {
            isAllComplete = true
        }
    }

    fun onPhaseTaskComplete() {
        if (characters.isEmpty()) {
            isAllComplete = true
            return
        }
        if (isAbsoluteLastStep()) {
            isAllComplete = true
            currentChar?.let { ProgressStore.incrementSuccess(it.character) }
        } else {
            waitingForNext = true
        }
    }

    fun proceedNext() {
        waitingForNext = false
        advancePhase()
    }

    private fun isAbsoluteLastStep(): Boolean {
        if (practiceCharactersIndividually) {
            val phasesForCurrentCharacter = currentChar?.getPhases().orEmpty()
            // Later characters without phases (unavailable) do not count.
            val hasLaterCharacter = (currentCharIndex + 1 until characters.size)
                .any { characters[it].getPhases().isNotEmpty() }
            return !hasLaterCharacter &&
                phasesForCurrentCharacter.lastOrNull() == currentGlobalPhase
        }
        if (currentGlobalPhaseIndex != allPossiblePhases.lastIndex) return false
        var next = currentCharIndex + 1
        while (
            next < characters.size &&
            !characters[next].getPhases().contains(currentGlobalPhase)
        ) {
            next++
        }
        return next >= characters.size
    }

    private fun advancePhase() {
        if (characters.isEmpty()) {
            isAllComplete = true
            return
        }
        if (practiceCharactersIndividually) {
            val phasesForCurrentCharacter = currentChar?.getPhases().orEmpty()
            val currentPhasePosition = phasesForCurrentCharacter.indexOf(currentGlobalPhase)
            if (currentPhasePosition >= 0 && currentPhasePosition < phasesForCurrentCharacter.lastIndex) {
                val nextPhase = phasesForCurrentCharacter[currentPhasePosition + 1]
                currentGlobalPhaseIndex = allPossiblePhases.indexOf(nextPhase)
            } else {
                // alignCurrentPosition skips unavailable characters and marks the
                // session complete when nothing is left.
                currentCharIndex++
                currentGlobalPhaseIndex = 0
                alignCurrentPosition()
            }
            resetStrokeState()
            return
        }
        var nextIndex = currentCharIndex + 1
        while (
            nextIndex < characters.size &&
            !characters[nextIndex].getPhases().contains(currentGlobalPhase)
        ) {
            nextIndex++
        }
        if (nextIndex < characters.size) {
            currentCharIndex = nextIndex
        } else {
            if (currentGlobalPhaseIndex < allPossiblePhases.lastIndex) {
                currentGlobalPhaseIndex++
                currentCharIndex = 0
                while (
                    currentCharIndex < characters.size &&
                    !characters[currentCharIndex].getPhases().contains(currentGlobalPhase)
                ) {
                    currentCharIndex++
                }
                if (currentCharIndex >= characters.size) {
                    advancePhase()
                }
            } else {
                isAllComplete = true
                currentChar?.let { ProgressStore.incrementSuccess(it.character) }
            }
        }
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
            if (currentStrokeIndex >= cp.medians.size) {
                onPhaseTaskComplete()
            }
        } else {
            totalErrors++
            currentStrokePoints.clear()
        }
    }

    private fun resetStrokeState() {
        currentStrokeIndex = 0
        totalErrors = 0
        currentStrokePoints.clear()
        completedStrokes.clear()
        selectedComponents.clear()
        usedOptionIds.clear()
    }
}

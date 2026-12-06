package com.infdesk.hanziwriting.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infdesk.hanziwriting.data.AppDatabase
import com.infdesk.hanziwriting.utils.DebugLog
import com.infdesk.hanziwriting.utils.PinyinUtils

private data class QuizOption(
    val id: Int,
    val label: String
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PracticeScreen(
    wordToPractice: String? = null,
    onBackClick: () -> Unit = {}
) {
    BackHandler(enabled = true) { onBackClick() }
    val context = LocalContext.current
    val practicePreferences = remember {
        context.getSharedPreferences(PracticePreferences.PREFS_NAME, Context.MODE_PRIVATE)
    }
    val practiceCharactersIndividually = remember {
        practicePreferences.getBoolean(
            PracticePreferences.PRACTICE_CHARACTERS_INDIVIDUALLY,
            PracticePreferences.PRACTICE_CHARACTERS_INDIVIDUALLY_DEFAULT
        )
    }
    val useOriginalStrokes = remember {
        practicePreferences.getBoolean(
            PracticePreferences.USE_ORIGINAL_STROKES,
            PracticePreferences.USE_ORIGINAL_STROKES_DEFAULT
        )
    }
    val viewModel = remember(practiceCharactersIndividually) {
        PracticeViewModel(
            AppDatabase.getDatabase(context),
            practiceCharactersIndividually = practiceCharactersIndividually
        )
    }
    // This VM is not owned by a ViewModelStore, so onCleared() is never called.
    // dispose() stops background work; the VM can still load again afterwards.
    DisposableEffect(viewModel) {
        onDispose {
            DebugLog.d("Probe", "PracticeScreen left composition")
            viewModel.dispose()
        }
    }
    LaunchedEffect(wordToPractice) {
        if (wordToPractice != null) {
            DebugLog.d("PracticeLoad", "screen request len=${wordToPractice.length}")
            viewModel.loadCharacters(wordToPractice)
        }
    }
    val currentChar = viewModel.currentChar
    val phase = viewModel.currentPhase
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
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Exit practice"
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            val stepLabel = if (phase == PracticePhase.REVIEW) {
                "Review"
            } else if (viewModel.stepCount > 0) {
                "Step ${viewModel.stepNumber}/${viewModel.stepCount}"
            } else ""
            val charLabel = if (viewModel.characters.size > 1) {
                "Char ${viewModel.currentCharIndex + 1}/${viewModel.characters.size}"
            } else ""
            Text(
                listOf(stepLabel, charLabel).filter { it.isNotEmpty() }.joinToString("  ·  "),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.weight(1f))
            Spacer(modifier = Modifier.width(48.dp))
        }
        if (currentChar == null || currentChar.charData == null) {
            if (viewModel.isAllComplete && viewModel.loadFinished) {
                // Every requested character was skipped (no stroke data), or the
                // request was empty. Never leave the user on a blank page.
                PracticeUnavailable(
                    skipped = viewModel.skippedCharacters,
                    onBackClick = onBackClick,
                    modifier = Modifier.weight(1f)
                )
            } else {
                // Hold the page layout steady while the first character loads.
                Spacer(modifier = Modifier.weight(1f))
            }
            return
        }
        if (viewModel.skippedCharacters.isNotEmpty()) {
            Text(
                "Skipped (no stroke data): " + viewModel.skippedCharacters.joinToString(" "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        }
        val data = currentChar.charData!!
        Box(
            modifier = Modifier
                .height(120.dp)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            // The prompt gets weaker step by step: an animated model, then the
            // glyph, then only the instruction (with pinyin and meaning below).
            when (phase) {
                PracticePhase.WATCH_AND_TRACE -> AnimationCanvas(
                    medians = currentChar.medians,
                    strokes = currentChar.strokes,
                    modifier = Modifier.size(100.dp),
                    autoPlay = true,
                    loop = true,
                    showGuide = true,
                    useSvgFill = true,
                    frameDelayMs = 16,
                    onComplete = {}
                )
                PracticePhase.GUIDED_TRACE, PracticePhase.TRACE -> Text(
                    data.character,
                    style = MaterialTheme.typography.displayLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                else -> Text(
                    phase.title,
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    color = if (phase == PracticePhase.MEMORY_DRAW || phase == PracticePhase.REVIEW) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
        // Instruction line for the steps whose header shows the model itself.
        if (phase == PracticePhase.WATCH_AND_TRACE || phase == PracticePhase.GUIDED_TRACE ||
            phase == PracticePhase.TRACE
        ) {
            Text(
                phase.title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 80.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    PinyinUtils.convertToToneMarks(data.pinyin),
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    data.definition,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        if (phase == PracticePhase.STRUCTURE_QUIZ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                StructureView(
                    root = currentChar.idsRoot,
                    leafRank = currentChar.leafRank,
                    selectedCount = viewModel.selectedComponents.size,
                    modifier = Modifier.size(220.dp)
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                HanziCanvas(
                    viewModel = viewModel,
                    templateAlpha = phase.templateAlpha,
                    highlightNextStroke = viewModel.highlightNextStroke,
                    useOriginalStrokes = useOriginalStrokes,
                    modifier = Modifier.size(300.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        if (phase == PracticePhase.STRUCTURE_QUIZ) {
            // Build correct options AND distractors inside remember so the visible
            // quiz cannot reshuffle on unrelated recompositions.
            val options = remember(currentChar.character, currentChar.orderedComponents) {
                val correct = currentChar.orderedComponents.mapIndexed { index, component ->
                    QuizOption(id = index, label = component.char.toString())
                }
                val correctLabels = correct.map { it.label }.toSet()
                val distractors = listOf(
                    "氵", "木", "口", "扌", "忄", "艹", "辶", "阝",
                    "刂", "日", "月", "女", "心", "人", "大", "小"
                ).filter { it !in correctLabels }
                    .shuffled()
                    .take(4)
                    .mapIndexed { index, label ->
                        QuizOption(id = correct.size + index, label = label)
                    }
                (correct + distractors).shuffled()
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                options.forEach { option ->
                    val used = viewModel.usedOptionIds.contains(option.id)
                    Button(
                        onClick = {
                            if (!used && !viewModel.waitingForNext) {
                                viewModel.selectComponent(option.id, option.label)
                            }
                        },
                        enabled = !used && !viewModel.waitingForNext,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            disabledContainerColor = if (used) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            disabledContentColor = if (used) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    ) {
                        Text(
                            option.label,
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }
            }
        } else {
            // Keep the status panel and the action in one footer row.
            // Done and Finish share the same size, position, and Material 3 styling.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "Stroke: " +
                            "${minOf(viewModel.currentStrokeIndex + 1, currentChar.medians.size)}" +
                            "/${currentChar.medians.size}",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        "Errors: ${viewModel.totalErrors}",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
                if (viewModel.waitingForNext || viewModel.isAllComplete) {
                    Spacer(modifier = Modifier.weight(1f))
                    Button(
                        onClick = {
                            if (viewModel.isAllComplete) onBackClick()
                            else viewModel.proceedNext()
                        },
                        modifier = Modifier.size(width = 88.dp, height = 40.dp),
                        shape = MaterialTheme.shapes.large,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp)
                    ) {
                        Text(
                            if (viewModel.isAllComplete) "Finish!" else "Done",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
        if (phase == PracticePhase.STRUCTURE_QUIZ &&
            (viewModel.waitingForNext || viewModel.isAllComplete)
        ) {
            // The structure quiz has no Stroke/Errors panel; keep its action
            // aligned to the same bottom-right footer position.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(modifier = Modifier.weight(1f))
                Button(
                    onClick = {
                        if (viewModel.isAllComplete) onBackClick()
                        else viewModel.proceedNext()
                    },
                    modifier = Modifier.size(width = 88.dp, height = 40.dp),
                    shape = MaterialTheme.shapes.large,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp)
                ) {
                    Text(
                        if (viewModel.isAllComplete) "Finish!" else "Done",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@Composable
private fun PracticeUnavailable(
    skipped: List<String>,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Bottom
    ) {
        Text(
            "Nothing to practise here",
            style = MaterialTheme.typography.titleLarge
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            if (skipped.isEmpty()) {
                "There are no characters to write."
            } else {
                "No stroke data is available for: " + skipped.joinToString(" ")
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onBackClick,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = MaterialTheme.shapes.large
        ) {
            Text("Go back", style = MaterialTheme.typography.titleMedium)
        }
    }
}

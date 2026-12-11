package com.infdesk.hanziwriting.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.infdesk.hanziwriting.BuildConfig
import com.infdesk.hanziwriting.utils.Diagnostics

private const val REPOSITORY_URL = "https://github.com/infdeskj5/hanziwriting"

/**
 * A page that never scrolls when its content fits: the content is at least as
 * tall as the screen, and [content] pushes groups apart with weighted spacers
 * (the app keeps controls near the bottom, within thumb reach). It only
 * scrolls if the content is taller than the screen (very large font sizes).
 */
@Composable
fun FitOrScrollColumn(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight),
            content = content
        )
    }
}

/** Back arrow and title, the same header as Word Details. */
@Composable
private fun SubPageHeader(title: String, onBackClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBackClick) {
            Icon(Icons.Default.ArrowBack, contentDescription = "Back")
        }
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
fun OptionsScreen(onBackClick: () -> Unit) {
    BackHandler(enabled = true) { onBackClick() }
    val context = LocalContext.current
    val practicePreferences = remember {
        context.getSharedPreferences(PracticePreferences.PREFS_NAME, Context.MODE_PRIVATE)
    }
    var practiceCharactersIndividually by remember {
        mutableStateOf(practicePreferences.getBoolean(PracticePreferences.PRACTICE_CHARACTERS_INDIVIDUALLY, PracticePreferences.PRACTICE_CHARACTERS_INDIVIDUALLY_DEFAULT))
    }
    var useOriginalStrokes by remember {
        mutableStateOf(practicePreferences.getBoolean(PracticePreferences.USE_ORIGINAL_STROKES, PracticePreferences.USE_ORIGINAL_STROKES_DEFAULT))
    }

    FitOrScrollColumn(modifier = Modifier.padding(16.dp)) {
        SubPageHeader("Options", onBackClick)
        Spacer(modifier = Modifier.weight(1f))
        Text(
            "Practice",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )
        PracticeSettingCard(
            title = "Use original Hanzi strokes",
            description = "After each correct stroke, show the original filled stroke shape instead of your rounded pen line.",
            checked = useOriginalStrokes,
            onCheckedChange = { enabled ->
                useOriginalStrokes = enabled
                practicePreferences.edit()
                    .putBoolean(PracticePreferences.USE_ORIGINAL_STROKES, enabled)
                    .apply()
            }
        )
        Spacer(modifier = Modifier.height(8.dp))
        PracticeSettingCard(
            title = "Practice one character at a time",
            description = "Complete every learning step for one Hanzi before moving to the next, then review them all from memory at the end.",
            checked = practiceCharactersIndividually,
            onCheckedChange = { enabled ->
                practiceCharactersIndividually = enabled
                practicePreferences.edit()
                    .putBoolean(PracticePreferences.PRACTICE_CHARACTERS_INDIVIDUALLY, enabled)
                    .apply()
            }
        )
        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
fun AboutScreen(onBackClick: () -> Unit) {
    BackHandler(enabled = true) { onBackClick() }
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val installSummary = remember { Diagnostics.installSummary(context) }

    FitOrScrollColumn(modifier = Modifier.padding(16.dp)) {
        SubPageHeader("About", onBackClick)
        Spacer(modifier = Modifier.weight(1f))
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
                Text(
                    "Hanzi Writing",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "Learn to write Chinese characters stroke by stroke.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    "Version ${BuildConfig.VERSION_NAME} · build ${BuildConfig.BUILD_ID}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline
                )
                Text(
                    installSummary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                Spacer(modifier = Modifier.height(14.dp))
                FilledTonalButton(
                    onClick = { runCatching { uriHandler.openUri(REPOSITORY_URL) } },
                    shape = MaterialTheme.shapes.large
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Source code on GitHub")
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceVariant,
            tonalElevation = 1.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                Text("Data sources", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(8.dp))
                DataSource("CC-CEDICT", "Dictionary · CC BY-SA 4.0")
                DataSource("Make Me a Hanzi", "Strokes and components · LGPL-3.0, Arphic Public License")
                DataSource("HSK 3.0 word list by Gushi", "CC BY-SA 4.0")
                DataSource("TOCFL vocabulary by LinZi", "CC BY-SA 4.0")
                DataSource("Tatoeba", "Example sentences and translations · CC BY 2.0 FR")
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun DataSource(name: String, detail: String) {
    Column(modifier = Modifier.padding(vertical = 3.dp)) {
        Text(name, style = MaterialTheme.typography.bodyMedium)
        Text(
            detail,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PracticeSettingCard(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

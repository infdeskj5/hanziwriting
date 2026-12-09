package com.infdesk.hanziwriting.ui

import android.content.Intent
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.infdesk.hanziwriting.BuildConfig
import com.infdesk.hanziwriting.data.AppDatabase
import com.infdesk.hanziwriting.data.ListItem
import com.infdesk.hanziwriting.data.PracticeList
import com.infdesk.hanziwriting.utils.CrashHandler
import com.infdesk.hanziwriting.utils.DebugLog
import com.infdesk.hanziwriting.utils.Diagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val LIST_BACKUP_VERSION = 1

/** [onListsChanged] lets the app reload My Lists right away, so the Lists page
 * is already up to date when the user swipes to it. */
@Composable
fun SettingsScreen(
    onListsChanged: () -> Unit = {},
    // Hoisted by the caller so the position survives leaving Settings.
    scrollState: ScrollState = rememberScrollState()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = remember { AppDatabase.getDatabase(context).hanziDao() }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    val practicePreferences = remember {
        context.getSharedPreferences(PracticePreferences.PREFS_NAME, Context.MODE_PRIVATE)
    }
    var practiceCharactersIndividually by remember {
        mutableStateOf(practicePreferences.getBoolean(PracticePreferences.PRACTICE_CHARACTERS_INDIVIDUALLY, PracticePreferences.PRACTICE_CHARACTERS_INDIVIDUALLY_DEFAULT))
    }
    var useOriginalStrokes by remember {
        mutableStateOf(practicePreferences.getBoolean(PracticePreferences.USE_ORIGINAL_STROKES, PracticePreferences.USE_ORIGINAL_STROKES_DEFAULT))
    }

    val exportListsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isBusy = true
                statusMessage = null
                try {
                    val count = withContext(Dispatchers.IO) {
                        val root = JsonObject().apply {
                            addProperty("app", "Hanzi Writing")
                            addProperty("formatVersion", LIST_BACKUP_VERSION)
                            addProperty("exportedAt", System.currentTimeMillis())
                        }
                        val listArray = JsonArray()
                        val allLists = dao.getAllLists()
                        val byId = allLists.associateBy { it.listId }
                        val savedOrderIds = context.getSharedPreferences(
                            "hanzi_list_order",
                            android.content.Context.MODE_PRIVATE
                        ).getString("bottom_to_top_ids", null)
                            ?.split(',')
                            ?.mapNotNull { it.toIntOrNull() }
                            .orEmpty()
                        val orderedLists = if (savedOrderIds.isEmpty()) {
                            allLists
                        } else {
                            savedOrderIds.mapNotNull(byId::get) +
                                allLists.filterNot { it.listId in savedOrderIds }
                        }
                        for (list in orderedLists) {
                            val entry = JsonObject().apply {
                                addProperty("name", list.name)
                                addProperty("createdAt", list.createdAt)
                                add("characters", JsonArray().also { chars ->
                                    dao.getCharactersInList(list.listId).forEach { character -> chars.add(character) }
                                })
                            }
                            listArray.add(entry)
                        }
                        root.add("lists", listArray)
                        val json = GsonBuilder().setPrettyPrinting().create().toJson(root)
                        val output = context.contentResolver.openOutputStream(uri, "wt")
                            ?: error("Couldn't open the selected destination.")
                        output.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
                        orderedLists.size
                    }
                    statusMessage = "Exported $count list(s)."
                } catch (error: Exception) {
                    statusMessage = "Export failed: ${error.localizedMessage ?: "Unknown error"}"
                } finally {
                    isBusy = false
                }
            }
        }
    }

    val importListsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isBusy = true
                statusMessage = null
                try {
                    val result = withContext(Dispatchers.IO) {
                        val jsonText = context.contentResolver.openInputStream(uri)
                            ?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readText() }
                            ?: error("Couldn't read the selected file.")
                        val root = JsonParser.parseString(jsonText).asJsonObject
                        val version = root.get("formatVersion")?.asInt
                            ?: error("This file isn't a Hanzi Writing list backup.")
                        require(version == LIST_BACKUP_VERSION) {
                            "Unsupported backup version: $version"
                        }
                        val listArray = root.getAsJsonArray("lists")
                            ?: error("The backup doesn't contain a lists array.")
                        var listsProcessed = 0
                        var newItems = 0
                        val importedListIds = mutableListOf<Int>()
                        for (element in listArray) {
                            if (!element.isJsonObject) continue
                            val entry = element.asJsonObject
                            val name = entry.get("name")?.takeUnless { it.isJsonNull }
                                ?.asString?.trim().orEmpty()
                            if (name.isBlank()) continue
                            val createdAt = entry.get("createdAt")
                                ?.takeUnless { it.isJsonNull }?.asLong
                                ?: System.currentTimeMillis()
                            val existingList = dao.getListByName(name)
                            val targetListId = existingList?.listId ?: run {
                                val insertedId = dao.insertList(
                                    PracticeList(name = name, createdAt = createdAt)
                                )
                                if (insertedId > 0L) insertedId.toInt()
                                else dao.getListByName(name)?.listId
                                    ?: error("Couldn't create or locate list '$name'.")
                            }
                            importedListIds += targetListId
                            val alreadyPresent = if (existingList != null) {
                                dao.getCharactersInList(targetListId).toSet()
                            } else emptySet()
                            val characters = entry.getAsJsonArray("characters")
                                ?.mapNotNull { value ->
                                    runCatching { value.asString.trim() }.getOrNull()
                                }
                                ?.filter { it.isNotEmpty() }
                                ?.distinct()
                                .orEmpty()
                            characters.forEach { character ->
                                dao.addCharacterToList(
                                    ListItem(listId = targetListId, character = character)
                                )
                                if (character !in alreadyPresent) newItems++
                            }
                            listsProcessed++
                        }
                        // Preserve the backup's bottom-to-top order, then retain any
                        // local lists that were not part of this backup.
                        val orderPreferences = context.getSharedPreferences(
                            "hanzi_list_order",
                            android.content.Context.MODE_PRIVATE
                        )
                        val previousOrder = orderPreferences.getString("bottom_to_top_ids", null)
                            ?.split(',')
                            ?.mapNotNull { it.toIntOrNull() }
                            .orEmpty()
                        val mergedOrder = importedListIds.distinct() +
                            previousOrder.filterNot { it in importedListIds }
                        orderPreferences.edit()
                            .putString("bottom_to_top_ids", mergedOrder.joinToString(","))
                            .apply()
                        "Imported/merged $listsProcessed list(s) and $newItems item(s)."
                    }
                    statusMessage = result
                } catch (error: Exception) {
                    statusMessage = "Import failed: ${error.localizedMessage ?: "Invalid backup file"}"
                } finally {
                    isBusy = false
                    // Also after a partial failure: some lists may exist already.
                    onListsChanged()
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp, vertical = 18.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineLarge)
        Text(
            "Back up your study lists and share diagnostics when troubleshooting.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 5.dp)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            "Hanzi Writing · v1.0 · build ${BuildConfig.BUILD_ID}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline
        )
        Text(
            Diagnostics.installSummary(context),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )
        Spacer(modifier = Modifier.height(12.dp))
        statusMessage?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = if (it.startsWith("Import failed") || it.startsWith("Export failed")) {
                    MaterialTheme.colorScheme.error
                } else MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
            )
        }
        VocabularyListsSetting(dao = dao, onListsChanged = onListsChanged)
        Text(
            "HSK 3.0 data by Gushi · TOCFL data by LinZi · CC BY-SA 4.0",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.fillMaxWidth().padding(top = 5.dp)
        )
        Spacer(modifier = Modifier.height(8.dp))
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
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedButton(
            onClick = {
                scope.launch {
                    isBusy = true
                    statusMessage = null
                    try {
                        val report = withContext(Dispatchers.IO) {
                            // Make sure every queued log line is on disk first.
                            DebugLog.flushSync()
                            val sb = StringBuilder()
                            sb.append("=== HANZI WRITING DEBUG LOG ===\n")
                            DebugLog.getLogFile()?.let { file ->
                                if (file.exists()) sb.append(file.readText()) else sb.append("(empty)")
                            }
                            val crashLogs = CrashHandler.getCrashLogs()
                            sb.append("\n=== CRASH LOGS (${crashLogs.size}) ===\n")
                            if (crashLogs.isEmpty()) sb.append("(none)")
                            else crashLogs.forEach { file ->
                                sb.append(file.readText()).append("\n---\n")
                            }
                            sb.append("\n=== LIVE DIAGNOSTICS ===\n")
                            sb.append(Diagnostics.fullReport(context))
                            File(context.cacheDir, "hanzi_report.txt").apply {
                                writeText(sb.toString())
                            }
                        }
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            report
                        )
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "Export Hanzi Report"))
                        CrashHandler.clearCrashLogs()
                        statusMessage = "Debug report ready to share."
                    } catch (error: Exception) {
                        statusMessage = "Couldn't export logs: ${error.localizedMessage ?: "Unknown error"}"
                    } finally {
                        isBusy = false
                    }
                }
            },
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = MaterialTheme.shapes.large
        ) {
            Icon(Icons.Default.BugReport, contentDescription = null)
            Spacer(modifier = Modifier.width(9.dp))
            Text("Export Logs & Debug Report")
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = { importListsLauncher.launch(arrayOf("application/json", "text/*")) },
                enabled = !isBusy,
                modifier = Modifier.weight(1f).height(54.dp),
                shape = MaterialTheme.shapes.large
            ) {
                Icon(Icons.Default.FileUpload, contentDescription = null)
                Spacer(modifier = Modifier.width(7.dp))
                Text("Import")
            }
            Button(
                onClick = {
                    val fileName = "HanziWriting-lists-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.json"
                    exportListsLauncher.launch(fileName)
                },
                enabled = !isBusy,
                modifier = Modifier.weight(1f).height(54.dp),
                shape = MaterialTheme.shapes.large
            ) {
                Icon(Icons.Default.FileDownload, contentDescription = null)
                Spacer(modifier = Modifier.width(7.dp))
                Text("Export")
            }
        }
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
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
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

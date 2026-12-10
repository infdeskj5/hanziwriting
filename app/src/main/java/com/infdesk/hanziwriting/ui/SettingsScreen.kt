package com.infdesk.hanziwriting.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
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

/** [onListsChanged] lets the app reload My Lists right away. The practice
 * toggles and app information live on their own pages ([onOptionsClick],
 * [onAboutClick]), so this page fits the screen without scrolling. */
@Composable
fun SettingsScreen(
    onListsChanged: () -> Unit = {},
    onOptionsClick: () -> Unit = {},
    onAboutClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = remember { AppDatabase.getDatabase(context).hanziDao() }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }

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

    fun exportDebugReport() {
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
    }

    FitOrScrollColumn(modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineLarge)
        // The motto takes only the space the controls leave over, so it can
        // never make the page scroll.
        FittedToSpace(modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp)) {
            PracticeMotto()
        }
        // Everything below stays at the bottom, within thumb reach.
        VocabularyListsSetting(dao = dao, onListsChanged = onListsChanged)
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = onOptionsClick,
                modifier = Modifier.weight(1f).height(50.dp),
                shape = MaterialTheme.shapes.large
            ) {
                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Options")
            }
            FilledTonalButton(
                onClick = onAboutClick,
                modifier = Modifier.weight(1f).height(50.dp),
                shape = MaterialTheme.shapes.large
            ) {
                Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("About")
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceVariant,
            tonalElevation = 1.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                Text("Backup", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    "Save your lists to a file, or restore them from one.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { importListsLauncher.launch(arrayOf("application/json", "text/*")) },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f).height(40.dp),
                        contentPadding = CompactButtonPadding
                    ) {
                        Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import")
                    }
                    Button(
                        onClick = {
                            val fileName = "HanziWriting-lists-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.json"
                            exportListsLauncher.launch(fileName)
                        },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f).height(40.dp),
                        contentPadding = CompactButtonPadding
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Export")
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(
                    onClick = { exportDebugReport() },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth().height(36.dp),
                    contentPadding = CompactButtonPadding
                ) {
                    Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export debug report", style = MaterialTheme.typography.labelMedium)
                }
                statusMessage?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (it.startsWith("Import failed") || it.startsWith("Export failed") ||
                            it.startsWith("Couldn't")
                        ) {
                            MaterialTheme.colorScheme.error
                        } else MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    )
                }
            }
        }
    }
}

/**
 * Centres [content] in the space it is given, shrinking it uniformly when it
 * is taller than that space and hiding it when it would be too small to read.
 */
@Composable
private fun FittedToSpace(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val placeable = measurables.first().measure(
            constraints.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity)
        )
        val width = constraints.maxWidth
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else placeable.height
        val scale = if (placeable.height > height) height.toFloat() / placeable.height else 1f
        layout(width, height) {
            if (scale >= 0.45f) {
                placeable.placeWithLayer(
                    x = (width - placeable.width) / 2,
                    y = (height - placeable.height) / 2
                ) {
                    scaleX = scale
                    scaleY = scale
                }
            }
        }
    }
}

/**
 * The opening line of the Analects: "To learn, and to practise it in due
 * time: is that not a joy?" 习 (習 in its old form) pictures a young bird
 * beating its wings again and again, so the seal carries 習.
 */
@Composable
private fun PracticeMotto() {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // A red seal (印章), as stamped on calligraphy.
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(SealRed)
                .padding(4.dp)
                .border(1.5.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(7.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "習",
                color = Color.White,
                fontSize = 30.sp,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            "学而时习之",
            style = MaterialTheme.typography.headlineMedium,
            fontFamily = FontFamily.Serif,
            letterSpacing = 6.sp,
            color = colors.onSurface
        )
        Text(
            "不亦说乎",
            style = MaterialTheme.typography.headlineMedium,
            fontFamily = FontFamily.Serif,
            letterSpacing = 6.sp,
            color = colors.onSurface,
            modifier = Modifier.padding(top = 2.dp)
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            "xué ér shí xí zhī, bù yì yuè hū",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.primary,
            textAlign = TextAlign.Center
        )
        Text(
            "To learn and to practise it in due time — is that not a joy?",
            style = MaterialTheme.typography.bodySmall,
            fontStyle = FontStyle.Italic,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp, start = 12.dp, end = 12.dp)
        )
        Text(
            "Confucius, Analects 1.1",
            style = MaterialTheme.typography.labelSmall,
            color = colors.outline,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}

private val SealRed = Color(0xFFB7312C)

private val CompactButtonPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)

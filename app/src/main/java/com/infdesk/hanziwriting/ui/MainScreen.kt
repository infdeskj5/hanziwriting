package com.infdesk.hanziwriting.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import com.infdesk.hanziwriting.data.AppDatabase
import com.infdesk.hanziwriting.data.HanziCharacter
import com.infdesk.hanziwriting.data.PracticeList
import com.infdesk.hanziwriting.utils.AppState
import com.infdesk.hanziwriting.utils.DebugLog
import com.infdesk.hanziwriting.utils.Diagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen(val title: String, val icon: ImageVector) {
    Search("Search", Icons.Default.Search),
    Lists("Lists", Icons.Default.List),
    Settings("Settings", Icons.Default.Settings)
}

@Composable
fun MainScreen() {
    HanziWritingApp()
}

@Composable
fun LoadingScreen() {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "Hanzi Writing",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(28.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(AppState.initProgress.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            AppState.initMessage,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun InitializationFailureScreen(onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("Couldn't prepare Hanzi Writing", style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            AppState.initMessage,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(20.dp))
        Button(onClick = onRetry) { Text("Try again") }
    }
}

@Composable
fun HanziWritingApp() {
    val context = LocalContext.current
    val listDao = remember { AppDatabase.getDatabase(context).hanziDao() }
    var cachedLists by remember { mutableStateOf<List<PracticeList>?>(null) }

    fun applySavedListOrder(databaseLists: List<PracticeList>): List<PracticeList> {
        val orderPreferences = context.getSharedPreferences(
            "hanzi_list_order",
            android.content.Context.MODE_PRIVATE
        )
        val savedIds = orderPreferences.getString("bottom_to_top_ids", null)
            ?.split(',')
            ?.mapNotNull { it.toIntOrNull() }
            ?.distinct()
            .orEmpty()
        val byId = databaseLists.associateBy { it.listId }
        val saved = savedIds.mapNotNull(byId::get)
        val savedSet = saved.map { it.listId }.toSet()
        val additions = databaseLists
            .filterNot { it.listId in savedSet }
            .sortedWith(compareBy<PracticeList> { it.createdAt }.thenBy { it.listId })
        return if (savedIds.isEmpty()) {
            databaseLists.sortedWith(compareBy<PracticeList> { it.createdAt }.thenBy { it.listId })
        } else saved + additions
    }

    // Reload the small list table. Called when Lists becomes visible and right
    // after Settings creates, imports or removes lists.
    suspend fun reloadLists() {
        runCatching { listDao.getAllLists() }
            .onSuccess { cachedLists = applySavedListOrder(it) }
    }

    LaunchedEffect(Unit) {
        Diagnostics.start(context)
        runCatching {
            withContext(Dispatchers.IO) { Diagnostics.dbReport(context) }
        }.onSuccess { DebugLog.d("DB", it) }
        runCatching { listDao.getAllLists() }
            .onSuccess { cachedLists = applySavedListOrder(it) }
    }

    val scope = rememberCoroutineScope()
    // The three top-level tabs switch only by tapping the bottom bar, as in
    // standard Material navigation. There is no horizontal swiping.
    var currentScreen by rememberSaveable { mutableStateOf(Screen.Search) }
    var wordBackStack by remember { mutableStateOf<List<String>>(emptyList()) }
    // One scroll position per Word Details page in wordBackStack (same index),
    // so going back from a component restores where the user was. A plain
    // list: it is only synced to the stack's depth during composition.
    val wordScrollStates = remember { ArrayList<WordPageState>() }
    var practiceCharacter by remember { mutableStateOf<String?>(null) }
    var practiceListId by remember { mutableStateOf<Int?>(null) }
    var listContentsId by remember { mutableStateOf<Int?>(null) }
    // List Contents data and scroll position live here, not in the screen, so
    // returning from Word Details or Practice restores the exact position.
    var listContentsName by remember { mutableStateOf<String?>(null) }
    var listContentsItems by remember { mutableStateOf<List<String>?>(null) }
    var listContentsListState by remember { mutableStateOf(LazyListState()) }
    // Keep selected entries when returning from custom practice to list contents.
    var selectedListItems by remember { mutableStateOf<Set<String>>(emptySet()) }
    var customPracticeItems by remember { mutableStateOf<List<String>?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<HanziCharacter>>(emptyList()) }
    // Search state lives above SearchScreen so opening Word Details does not discard
    // the completed query, results, or the user's scroll position.
    var completedSearchQuery by remember { mutableStateOf("") }
    // Replaced for every new result set. The list is bottom-anchored
    // (reverseLayout), so a fresh state shows the bottom from the first frame
    // with no scrolling, and the kept state survives Word Details and the
    // keyboard opening or closing.
    var searchResultsListState by remember { mutableStateOf(LazyListState()) }
    // Keep Lists scroll position alive while List Contents is displayed.
    val listsScrollState = rememberScrollState()
    // Child page opened from Settings: "Options" or "About".
    var settingsPage by rememberSaveable { mutableStateOf<String?>(null) }
    val currentWord = wordBackStack.lastOrNull()
    // Leaving Word Details entirely forgets its scroll positions.
    if (wordBackStack.isEmpty()) wordScrollStates.clear()
    val displayState = when {
        customPracticeItems != null -> "CustomListPractice"
        practiceListId != null -> "ListPractice"
        practiceCharacter != null -> "Practice"
        // A word opened from List Contents temporarily takes over this route.
        // Popping its wordBackStack returns to the still-selected list.
        currentWord != null -> "WordPage"
        listContentsId != null -> "ListContents"
        settingsPage != null -> "Settings$settingsPage"
        else -> currentScreen.name
    }
    val systemNavigationBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val systemBarsPadding = WindowInsets.systemBars.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    LaunchedEffect(displayState) {
        DebugLog.d("Route", "display=$displayState")
        // Any route can create a list (Add to List dialogs, Settings), so refresh
        // the small list table whenever Lists becomes visible. Unchanged data is
        // structurally equal, so it causes no recomposition or scroll change.
        if (displayState == "Lists") reloadLists()
    }
    val isTopLevel = displayState == "Search" || displayState == "Lists" || displayState == "Settings"
    // Back from Lists or Settings returns to Search instead of leaving the app.
    BackHandler(enabled = isTopLevel && currentScreen != Screen.Search) {
        currentScreen = Screen.Search
    }
    // A child page must not leave the search field focused (and its keyboard
    // open) underneath it.
    val focusManager = LocalFocusManager.current
    LaunchedEffect(isTopLevel) {
        if (!isTopLevel) focusManager.clearFocus(force = true)
    }

    // Two layers. The tabs layer (Search, Lists or Settings plus the bottom bar)
    // is always composed and laid out, even while a child page is open. Child
    // pages (Word Details, Practice, List Contents, Options, About) are an opaque
    // layer drawn over it. Going back only removes that layer, so the tab page
    // and the bar are already in their final place: they are never rebuilt, and
    // no first frame can show them at a different position (rebuilding them put
    // the results and the bar slightly lower for one frame).
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                // Hidden, not removed: alpha 0 skips drawing, and the cleared
                // semantics keep TalkBack out of it. Touches never reach it,
                // because the child layer's Surface covers the whole screen.
                .graphicsLayer { alpha = if (isTopLevel) 1f else 0f }
                .then(if (isTopLevel) Modifier else Modifier.clearAndSetSemantics { })
        ) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                bottomBar = {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        tonalElevation = 0.dp
                    ) {
                        // Material 3 1.2's colors(...) overload leaves every colour not
                        // passed as Unspecified (rendered black), so set all of them.
                        val itemColors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            disabledIconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                            disabledTextColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                        )
                        Screen.entries.forEach { screen ->
                            NavigationBarItem(
                                icon = { Icon(screen.icon, contentDescription = screen.title) },
                                label = { Text(screen.title) },
                                selected = currentScreen == screen,
                                colors = itemColors,
                                onClick = {
                                    currentScreen = screen
                                    wordBackStack = emptyList()
                                    practiceCharacter = null
                                    practiceListId = null
                                    listContentsId = null
                                    selectedListItems = emptySet()
                                    customPracticeItems = null
                                    settingsPage = null
                                }
                            )
                        }
                    }
                }
            ) { paddingValues ->
                Box(Modifier.fillMaxSize().padding(paddingValues)) {
                    when (currentScreen) {
                        Screen.Search -> SearchScreen(
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            searchResults = searchResults,
                            onResultsChange = {
                                searchResultsListState = LazyListState()
                                searchResults = it
                            },
                            completedSearchQuery = completedSearchQuery,
                            onSearchCompleted = { completedSearchQuery = it },
                            resultsListState = searchResultsListState,
                            onWordClick = { wordBackStack = listOf(it) }
                        )
                        Screen.Lists -> ListsScreen(
                            cachedLists = cachedLists,
                            scrollState = listsScrollState,
                            onListsChanged = { cachedLists = it },
                            onPracticeListClick = {
                                Diagnostics.mark("practiceTap:$it")
                                practiceListId = it
                            },
                            onListContentsClick = {
                                Diagnostics.mark("listTap:$it")
                                Diagnostics.openSequence(it)
                                selectedListItems = emptySet()
                                listContentsName = cachedLists?.firstOrNull { list -> list.listId == it }?.name
                                listContentsItems = null
                                listContentsListState = LazyListState()
                                listContentsId = it
                            }
                        )
                        Screen.Settings -> SettingsScreen(
                            onListsChanged = { scope.launch { reloadLists() } },
                            onOptionsClick = { settingsPage = "Options" },
                            onAboutClick = { settingsPage = "About" }
                        )
                    }
                }
            }
        }
        if (!isTopLevel) {
            // Material 3 Surface blocks touches to the tabs layer underneath.
            // Child pages use the full height above the system navigation area.
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
                contentColor = MaterialTheme.colorScheme.onBackground
            ) {
                Box(
                    Modifier.fillMaxSize().padding(
                        start = systemBarsPadding.calculateStartPadding(layoutDirection),
                        top = systemBarsPadding.calculateTopPadding(),
                        end = systemBarsPadding.calculateEndPadding(layoutDirection),
                        bottom = systemNavigationBottom
                    )
                ) {
                    when (displayState) {
                    "SettingsOptions" -> OptionsScreen(onBackClick = { settingsPage = null })
                    "SettingsAbout" -> AboutScreen(onBackClick = { settingsPage = null })
                    // Each page in the stack is its own composition. Without the
                    // key, opening the same character again (its stroke tile) kept
                    // one composition with two scroll states, and going back did
                    // not restore the original position.
                    "WordPage" -> key(wordBackStack.size) {
                        WordPage(
                            word = currentWord.orEmpty(),
                            pageState = wordScrollStates.syncedTo(wordBackStack.size).last(),
                            onBackClick = { wordBackStack = wordBackStack.dropLast(1) },
                            onComponentClick = { comp -> wordBackStack = wordBackStack + comp },
                            onPracticeClick = { practiceCharacter = it }
                        )
                    }
                    "Practice" -> PracticeScreen(
                        wordToPractice = practiceCharacter,
                        onBackClick = { practiceCharacter = null }
                    )
                    "ListContents" -> {
                        val activeListId = listContentsId
                        if (activeListId != null) {
                            ListContentsScreen(
                                listId = activeListId,
                                listState = listContentsListState,
                                cachedName = listContentsName,
                                cachedItems = listContentsItems,
                                onItemsLoaded = { name, items ->
                                    if (listContentsItems == null) {
                                        // First load of this list: open scrolled to the
                                        // bottom (the first-added item). The LazyColumn is
                                        // first composed with this state, so the top is
                                        // never shown for a frame. Later refreshes keep
                                        // the user's position.
                                        listContentsListState = LazyListState(
                                            firstVisibleItemIndex = (items.size - 1).coerceAtLeast(0)
                                        )
                                    }
                                    listContentsName = name
                                    listContentsItems = items
                                },
                                selectedItems = selectedListItems,
                                onSelectionChange = { selectedListItems = it },
                                onBackClick = {
                                    listContentsId = null
                                    listContentsItems = null
                                    selectedListItems = emptySet()
                                },
                                onWordClick = { item -> wordBackStack = listOf(item) },
                                onPracticeItemClick = { item -> practiceCharacter = item },
                                onPracticeSelectedClick = { selected ->
                                    Diagnostics.mark("customPracticeTap:${selected.size}")
                                    customPracticeItems = selected
                                }
                            )
                        } else {
                            Spacer(Modifier.fillMaxSize())
                        }
                    }
                    "CustomListPractice" -> PracticeScreen(
                        wordToPractice = customPracticeItems.orEmpty().joinToString(""),
                        onBackClick = { customPracticeItems = null }
                    )
                    "ListPractice" -> {
                        val activeListId = practiceListId
                        if (activeListId != null) {
                            ListPracticeScreen(
                                listId = activeListId,
                                onBackClick = { practiceListId = null }
                            )
                        } else {
                            Spacer(Modifier.fillMaxSize())
                        }
                    }
                        else -> Spacer(Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

/** Keeps exactly [depth] scroll states: drops those of popped pages and adds
 * fresh ones for pushed pages. */
private fun ArrayList<WordPageState>.syncedTo(depth: Int): ArrayList<WordPageState> {
    while (size > depth) removeAt(lastIndex)
    while (size < depth) add(WordPageState())
    return this
}

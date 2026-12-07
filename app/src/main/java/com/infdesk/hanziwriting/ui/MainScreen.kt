package com.infdesk.hanziwriting.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import kotlinx.coroutines.delay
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

// Short pause after the first frame before the off-screen tabs are composed.
private const val PAGE_WARM_UP_DELAY_MS = 300L

@OptIn(ExperimentalFoundationApi::class)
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
    // after Settings creates, imports or removes lists, so an adjacent Lists page
    // revealed by a swipe never shows the old set for a frame.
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
    // The three top-level tabs live in a HorizontalPager: swipe between them, or
    // tap the bottom bar. The pager state is the single source of the current tab.
    val pagerState = rememberPagerState(pageCount = { Screen.entries.size })
    val currentScreen = Screen.entries[pagerState.currentPage]
    var wordBackStack by remember { mutableStateOf<List<String>>(emptyList()) }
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
    val searchResultsListState = rememberLazyListState()
    // Keep Lists scroll position alive while List Contents is displayed.
    val listsLazyListState = rememberLazyListState()
    val currentWord = wordBackStack.lastOrNull()
    val displayState = when {
        customPracticeItems != null -> "CustomListPractice"
        practiceListId != null -> "ListPractice"
        practiceCharacter != null -> "Practice"
        // A word opened from List Contents temporarily takes over this route.
        // Popping its wordBackStack returns to the still-selected list.
        currentWord != null -> "WordPage"
        listContentsId != null -> "ListContents"
        else -> currentScreen.name
    }
    LaunchedEffect(displayState) {
        DebugLog.d("Route", "display=$displayState")
        // Any route can create a list (Add to List dialogs, Settings), so refresh
        // the small list table whenever Lists becomes visible. Unchanged data is
        // structurally equal, so it causes no recomposition or scroll change.
        if (displayState == "Lists") reloadLists()
    }
    val isTopLevel = displayState == "Search" || displayState == "Lists" || displayState == "Settings"
    // The first swipe used to stutter: Lists and Settings were composed only when
    // the drag began, while their code was still cold. Once the first screen has
    // been drawn, compose the other tabs off-screen so the first swipe is as
    // smooth as later ones. Deferred so it does not delay the first frame.
    var pagesWarm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        delay(PAGE_WARM_UP_DELAY_MS)
        pagesWarm = true
    }
    // Back from Lists or Settings returns to Search instead of leaving the app.
    BackHandler(enabled = isTopLevel && pagerState.currentPage != 0) {
        scope.launch { pagerState.animateScrollToPage(0) }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            // Render the bar only on the three top-level tabs. It used to stay in
            // place on child pages with alpha 0, but an invisible NavigationBar
            // still absorbs touches, which swallowed taps on bottom buttons such
            // as Word Details "Practice" and the practice "Done" button. Child
            // pages never use the Scaffold's bottom padding, so removing the bar
            // does not move any content.
            if (isTopLevel) {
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
                    Screen.entries.forEachIndexed { index, screen ->
                        NavigationBarItem(
                            icon = { Icon(screen.icon, contentDescription = screen.title) },
                            label = { Text(screen.title) },
                            selected = pagerState.targetPage == index,
                            colors = itemColors,
                            onClick = {
                                scope.launch { pagerState.animateScrollToPage(index) }
                                wordBackStack = emptyList()
                                practiceCharacter = null
                                practiceListId = null
                                listContentsId = null
                                selectedListItems = emptySet()
                                customPracticeItems = null
                            }
                        )
                    }
                }
            }
        }
    ) { paddingValues ->
        // The bottom bar's inset applies only to the three top-level tabs; child
        // pages use the full height above the system navigation area.
        val mainTabContent = isTopLevel
        val layoutDirection = LocalLayoutDirection.current
        val contentPadding = PaddingValues(
            start = paddingValues.calculateStartPadding(layoutDirection),
            top = paddingValues.calculateTopPadding(),
            end = paddingValues.calculateEndPadding(layoutDirection),
            bottom = if (mainTabContent) {
                paddingValues.calculateBottomPadding()
            } else {
                // No app NavigationBar on child pages, but the Android system
                // navigation area must still remain unobstructed.
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            }
        )
        // Deliberately switch pages directly instead of Crossfade. Crossfade keeps
        // both pages composed for its duration; WordPage contains looping stroke
        // animations, so that doubles rendering work during navigation and caused
        // avoidable frame drops on mid-range devices.
        Box(Modifier.fillMaxSize().padding(contentPadding)) {
            when (displayState) {
                "Search", "Lists", "Settings" -> HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    // Keep every tab composed once warm-up has run, so a swipe only
                    // moves already-built pages instead of composing one mid-drag.
                    beyondBoundsPageCount = if (pagesWarm) Screen.entries.size - 1 else 0,
                    key = { Screen.entries[it].name }
                ) { page ->
                    when (Screen.entries[page]) {
                        Screen.Search -> SearchScreen(
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            searchResults = searchResults,
                            onResultsChange = { searchResults = it },
                            completedSearchQuery = completedSearchQuery,
                            onSearchCompleted = { completedSearchQuery = it },
                            resultsListState = searchResultsListState,
                            onWordClick = { wordBackStack = listOf(it) },
                            isCurrentPage = pagerState.currentPage == page
                        )
                        Screen.Lists -> ListsScreen(
                            cachedLists = cachedLists,
                            listState = listsLazyListState,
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
                            onListsChanged = { scope.launch { reloadLists() } }
                        )
                    }
                }
                "WordPage" -> WordPage(
                    word = currentWord.orEmpty(),
                    onBackClick = { wordBackStack = wordBackStack.dropLast(1) },
                    onComponentClick = { comp -> wordBackStack = wordBackStack + comp },
                    onPracticeClick = { practiceCharacter = it }
                )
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

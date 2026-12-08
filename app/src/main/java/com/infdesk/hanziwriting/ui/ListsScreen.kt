package com.infdesk.hanziwriting.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import com.infdesk.hanziwriting.utils.ListReorder
import kotlin.math.roundToInt
import com.infdesk.hanziwriting.data.AppDatabase
import com.infdesk.hanziwriting.data.PracticeList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val LIST_ORDER_PREFS = "hanzi_list_order"
private const val LIST_ORDER_KEY = "bottom_to_top_ids"
private val LIST_CARD_SPACING = 9.dp
private val LIST_VERTICAL_PADDING = 4.dp
private val CARD_MOVE_SPEC = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow
)

/** Slot geometry from the last layout pass, read by the drag handlers. */
private class ListGeometry {
    val tops = HashMap<Int, Float>()
    val heights = HashMap<Int, Int>()
    var totalHeight = 0f
    var viewportHeight = 0f
    var paddingTop = 0f
    var paddingBottom = 0f
    var spacing = 0

    fun update(ids: List<Int>, slotTops: List<Int>, slotHeights: List<Int>, total: Int, viewport: Int, padding: Int, cardSpacing: Int) {
        tops.clear()
        heights.clear()
        ids.forEachIndexed { i, id ->
            tops[id] = slotTops[i].toFloat()
            heights[id] = slotHeights[i]
        }
        totalHeight = total.toFloat()
        viewportHeight = viewport.toFloat()
        paddingTop = padding.toFloat()
        paddingBottom = padding.toFloat()
        spacing = cardSpacing
    }
}

/**
 * Where one card is drawn. The card glides to its slot whenever the slot
 * changes (reorder, delete, import), always from where it is currently drawn.
 */
private class CardMotion {
    val top = Animatable(0f)
    /** True once [top] holds a real position. */
    var ready by mutableStateOf(false)
    /** While set, the card is held here (just released by the finger). */
    var pinned by mutableFloatStateOf(Float.NaN)
    /** Slot the current animation is heading to. Plain field: layout-only. */
    var target = Float.NaN

    val isMoving: Boolean get() = !pinned.isNaN() || top.isRunning

    /** Called from the placement pass; returns the y to draw the card at. */
    fun positionFor(slot: Float, isDragging: Boolean, dragTop: Float, scope: CoroutineScope): Float {
        if (isDragging) return dragTop
        if (!pinned.isNaN()) return pinned
        if (!ready) {
            // First placement: appear in the slot, no animation.
            if (target != slot) {
                target = slot
                scope.launch {
                    top.snapTo(slot)
                    ready = true
                }
            }
            return slot
        }
        if (target != slot) {
            target = slot
            scope.launch { top.animateTo(slot, CARD_MOVE_SPEC) }
        }
        return top.value
    }
}

@Composable
fun ListsScreen(
    cachedLists: List<PracticeList>?,
    scrollState: ScrollState,
    onListsChanged: (List<PracticeList>) -> Unit,
    onPracticeListClick: (Int) -> Unit,
    onListContentsClick: (Int) -> Unit
) {
    val context = LocalContext.current
    val dao = remember { AppDatabase.getDatabase(context).hanziDao() }
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current
    val haptic = LocalHapticFeedback.current
    val nameFocusRequester = remember { FocusRequester() }
    val listPreferences = remember {
        context.getSharedPreferences(LIST_ORDER_PREFS, android.content.Context.MODE_PRIVATE)
    }
    var showCreateListDialog by remember { mutableStateOf(false) }
    var newListName by remember { mutableStateOf("") }
    var isCreating by remember { mutableStateOf(false) }
    // Drag-to-reorder state. While a drag is active the screen renders its own
    // private order (dragOrder) and ignores cachedLists, so a database refresh
    // arriving mid-drag can never reorder cards under the finger. The order is
    // committed once, when the finger lifts.
    var draggingListId by remember { mutableStateOf<Int?>(null) }
    var dragOrder by remember { mutableStateOf<List<PracticeList>?>(null) } // top-to-bottom
    // Top of the dragged card in list-content coordinates: it follows the finger.
    var dragTop by remember { mutableFloatStateOf(0f) }
    // Per-card slot geometry from the last layout pass, and per-card motion.
    val geometry = remember { ListGeometry() }
    val motions = remember { HashMap<Int, CardMotion>() }
    var listPendingDeletion by remember { mutableStateOf<PracticeList?>(null) }
    var isDeleting by remember { mutableStateOf(false) }
    // Canonical storage order: index 0 is the physical bottom item.
    val bottomToTopLists = cachedLists.orEmpty()
    // The screen draws top-to-bottom, so reverse only the presentation copy.
    val visualLists = dragOrder ?: bottomToTopLists.asReversed()
    val latestBottomToTop = rememberUpdatedState(bottomToTopLists)

    fun saveOrder(orderBottomToTop: List<PracticeList>) {
        onListsChanged(orderBottomToTop)
        listPreferences.edit()
            .putString(LIST_ORDER_KEY, orderBottomToTop.joinToString(",") { it.listId.toString() })
            .apply()
    }

    fun orderFromDatabase(databaseLists: List<PracticeList>): List<PracticeList> {
        val byId = databaseLists.associateBy { it.listId }
        val savedIds = listPreferences.getString(LIST_ORDER_KEY, null)
            ?.split(',')
            ?.mapNotNull { it.toIntOrNull() }
            ?.distinct()
            .orEmpty()
        val baseOrder = if (savedIds.isEmpty()) {
            databaseLists.sortedWith(compareBy<PracticeList> { it.createdAt }.thenBy { it.listId })
        } else {
            val saved = savedIds.mapNotNull(byId::get)
            val savedIdsSet = saved.map { it.listId }.toSet()
            saved + databaseLists
                .filterNot { it.listId in savedIdsSet }
                .sortedWith(compareBy<PracticeList> { it.createdAt }.thenBy { it.listId })
        }
        return baseOrder
    }

    LaunchedEffect(showCreateListDialog) {
        if (showCreateListDialog) {
            delay(100)
            nameFocusRequester.requestFocus()
            keyboardController?.show()
        } else {
            keyboardController?.hide()
        }
    }

    fun startDrag(listId: Int) {
        val slot = geometry.tops[listId] ?: return
        val order = latestBottomToTop.value.asReversed()
        if (order.none { it.listId == listId }) return
        val motion = motions[listId]
        // Pick the card up exactly where it is drawn, even mid-animation.
        dragTop = if (motion != null && motion.ready && motion.pinned.isNaN()) motion.top.value
        else if (motion != null && !motion.pinned.isNaN()) motion.pinned
        else slot
        dragOrder = order
        draggingListId = listId
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun dragBy(listId: Int, deltaY: Float) {
        if (draggingListId != listId) return
        val order = dragOrder ?: return
        val height = geometry.heights[listId] ?: return
        // Keep the whole card inside the visible part of the list.
        val visibleTop = maxOf(geometry.paddingTop, scrollState.value.toFloat())
        val visibleBottom = minOf(
            geometry.totalHeight - geometry.paddingBottom,
            scrollState.value + geometry.viewportHeight
        )
        val maxTop = maxOf(visibleTop, visibleBottom - height)
        dragTop = (dragTop + deltaY).coerceIn(visibleTop, maxTop)
        val dragged = order.firstOrNull { it.listId == listId } ?: return
        val currentIndex = order.indexOf(dragged)
        val otherHeights = order.filterNot { it.listId == listId }
            .map { geometry.heights[it.listId] ?: return }
        val target = ListReorder.targetIndex(
            otherHeights = otherHeights,
            draggedHeight = height,
            spacing = geometry.spacing,
            paddingTop = geometry.paddingTop.toInt(),
            paddingBottom = geometry.paddingBottom.toInt(),
            minHeight = geometry.viewportHeight.toInt(),
            dragTop = dragTop,
            currentIndex = currentIndex
        )
        if (target != currentIndex) {
            dragOrder = ListReorder.moveTo(order, dragged, target)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    fun endDrag(listId: Int) {
        if (draggingListId != listId) return
        val order = dragOrder
        if (order != null) {
            // Commit once. Merge with the current lists in case one was added or
            // removed while the finger was down (new lists go on top).
            val latest = latestBottomToTop.value
            val latestById = latest.associateBy { it.listId }
            val ordered = order.mapNotNull { latestById[it.listId] }
            val orderedIds = ordered.map { it.listId }.toSet()
            val additions = latest.asReversed().filterNot { it.listId in orderedIds }
            saveOrder((additions + ordered).asReversed())
        }
        // Hold the card where the finger left it, then let it glide into its slot.
        val motion = motions.getOrPut(listId) { CardMotion() }
        val releasedAt = dragTop
        motion.pinned = releasedAt
        motion.target = Float.NaN
        // Clear the drag in the same snapshot as the commit: no stale frame.
        dragOrder = null
        draggingListId = null
        scope.launch {
            try {
                motion.top.snapTo(releasedAt)
                motion.ready = true
            } finally {
                // Always unpin, even if cancelled: the layout then animates the
                // card from where it is to its slot.
                motion.pinned = Float.NaN
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        Text("My Lists", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Your saved characters and words, ready for review.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
        )
        when {
            cachedLists == null -> Spacer(modifier = Modifier.weight(1f))
            bottomToTopLists.isEmpty() -> {
                Surface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Default.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(42.dp)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("Your lists will appear here", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Create a list to collect characters and words you want to review.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            else -> {
                Text(
                    "Hold the grip and drag to reorder. New lists appear above older ones.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                // Every card is laid out by this screen, not by a LazyColumn:
                // the slots are computed from the current order, and each card
                // glides from where it is drawn to its slot. A card can only ever
                // rest in its own slot, so cards cannot get stuck after a drag or
                // leave a gap after a delete. A few dozen lists at most, so
                // composing all of them is cheap.
                val visualIds = visualLists.map { it.listId }
                Layout(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(scrollState),
                    content = {
                        // Composition order is fixed (by id), so reordering moves
                        // nothing in the tree and never disturbs a running gesture.
                        bottomToTopLists.sortedBy { it.listId }.forEach { list ->
                            key(list.listId) {
                                val isDragging = draggingListId == list.listId
                                Card(
                                    modifier = Modifier
                                        .layoutId(list.listId)
                                        .fillMaxWidth()
                                        // Never toggle `enabled` here: a disabled clickable drops
                                        // its hoverable pointer node, and removing a pointer node
                                        // mid-gesture cancels every gesture beneath it, i.e. the
                                        // drag that just started on the grip. Ignore taps instead.
                                        .clickable {
                                            if (draggingListId == null) {
                                                onListContentsClick(list.listId)
                                            }
                                        }
                                        .graphicsLayer {
                                            val active = draggingListId == list.listId
                                            scaleX = if (active) 1.025f else 1f
                                            scaleY = if (active) 1.025f else 1f
                                            shadowElevation = if (active) 18.dp.toPx() else 1.dp.toPx()
                                        }
                                        .then(
                                            if (isDragging) Modifier.border(
                                                width = 1.dp,
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.9f),
                                                shape = MaterialTheme.shapes.large
                                            ) else Modifier
                                        ),
                                    shape = MaterialTheme.shapes.large,
                                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (isDragging) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                        } else MaterialTheme.colorScheme.surfaceVariant
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 78.dp)
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Surface(
                                            modifier = Modifier
                                                .size(width = 42.dp, height = 48.dp)
                                                .pointerInput(list.listId) {
                                                    detectDragGesturesAfterLongPress(
                                                        onDragStart = { startDrag(list.listId) },
                                                        onDrag = { change, dragAmount ->
                                                            change.consume()
                                                            dragBy(list.listId, dragAmount.y)
                                                        },
                                                        onDragEnd = { endDrag(list.listId) },
                                                        onDragCancel = { endDrag(list.listId) }
                                                    )
                                                },
                                            shape = RoundedCornerShape(15.dp),
                                            color = if (isDragging) MaterialTheme.colorScheme.primaryContainer
                                            else MaterialTheme.colorScheme.surface
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    Icons.Default.DragHandle,
                                                    contentDescription = "Hold and drag to reorder ${list.name}",
                                                    tint = if (isDragging) MaterialTheme.colorScheme.onPrimaryContainer
                                                    else MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(
                                            text = list.name,
                                            style = MaterialTheme.typography.titleMedium,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 2
                                        )
                                        IconButton(onClick = { listPendingDeletion = list }) {
                                            Icon(
                                                Icons.Default.DeleteOutline,
                                                contentDescription = "Delete ${list.name}",
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                        IconButton(onClick = { onPracticeListClick(list.listId) }) {
                                            Icon(
                                                Icons.Default.School,
                                                contentDescription = "Practice ${list.name}",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                ) { measurables, constraints ->
                    val childConstraints = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
                    val placeables = measurables.associate { it.layoutId as Int to it.measure(childConstraints) }
                    val ids = visualIds.filter { it in placeables }
                    val spacing = LIST_CARD_SPACING.roundToPx()
                    val padding = LIST_VERTICAL_PADDING.roundToPx()
                    val (tops, total) = ListReorder.bottomAnchoredTops(
                        heights = ids.map { placeables.getValue(it).height },
                        spacing = spacing,
                        paddingTop = padding,
                        paddingBottom = padding,
                        minHeight = constraints.minHeight
                    )
                    geometry.update(ids, tops, ids.map { placeables.getValue(it).height }, total,
                        constraints.minHeight, padding, spacing)
                    motions.keys.retainAll(placeables.keys)
                    layout(constraints.maxWidth, total) {
                        val dragging = draggingListId
                        ids.forEachIndexed { i, id ->
                            val slot = tops[i].toFloat()
                            val motion = motions.getOrPut(id) { CardMotion() }
                            val y = motion.positionFor(slot, isDragging = id == dragging, dragTop = dragTop, scope = scope)
                            val z = when {
                                id == dragging -> 2f
                                motion.isMoving -> 1f
                                else -> 0f
                            }
                            placeables.getValue(id).place(0, y.roundToInt(), z)
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Button(
            onClick = { showCreateListDialog = true },
            modifier = Modifier.fillMaxWidth().height(54.dp),
            shape = MaterialTheme.shapes.large,
            enabled = !isCreating && !isDeleting
        ) {
            Icon(Icons.Default.Add, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Create New List", style = MaterialTheme.typography.titleMedium)
        }
    }

    if (showCreateListDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!isCreating) {
                    showCreateListDialog = false
                    newListName = ""
                }
            },
            title = { Text("New Practice List") },
            text = {
                OutlinedTextField(
                    value = newListName,
                    onValueChange = { newListName = it },
                    label = { Text("List name") },
                    singleLine = true,
                    enabled = !isCreating,
                    modifier = Modifier.fillMaxWidth().focusRequester(nameFocusRequester),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        val name = newListName.trim()
                        if (name.isNotEmpty() && !isCreating) {
                            scope.launch {
                                isCreating = true
                                try {
                                    dao.insertList(PracticeList(name = name))
                                    saveOrder(orderFromDatabase(dao.getAllLists()))
                                    newListName = ""
                                    showCreateListDialog = false
                                } finally {
                                    isCreating = false
                                }
                            }
                        }
                    })
                )
            },
            confirmButton = {
                Button(
                    enabled = newListName.isNotBlank() && !isCreating,
                    onClick = {
                        val name = newListName.trim()
                        scope.launch {
                            isCreating = true
                            try {
                                dao.insertList(PracticeList(name = name))
                                saveOrder(orderFromDatabase(dao.getAllLists()))
                                newListName = ""
                                showCreateListDialog = false
                            } finally {
                                isCreating = false
                            }
                        }
                    }
                ) { Text(if (isCreating) "Creating…" else "Create") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        if (!isCreating) {
                            showCreateListDialog = false
                            newListName = ""
                        }
                    },
                    enabled = !isCreating
                ) { Text("Cancel") }
            }
        )
    }

    listPendingDeletion?.let { list ->
        AlertDialog(
            onDismissRequest = { if (!isDeleting) listPendingDeletion = null },
            title = { Text("Delete '${list.name}'?") },
            text = {
                Text("This permanently deletes the list and all its saved items. This action cannot be undone.")
            },
            confirmButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = {
                        scope.launch {
                            isDeleting = true
                            try {
                                dao.deleteListItems(list.listId)
                                dao.deletePracticeList(list.listId)
                                saveOrder(latestBottomToTop.value.filterNot { it.listId == list.listId })
                                listPendingDeletion = null
                            } finally {
                                isDeleting = false
                            }
                        }
                    }
                ) {
                    Text(if (isDeleting) "Deleting…" else "Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = { listPendingDeletion = null }
                ) { Text("Cancel") }
            }
        )
    }
}

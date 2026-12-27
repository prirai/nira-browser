package com.prirai.android.nira.browser.tabs.tree

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FilterNone
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.KeyboardDoubleArrowUp
import androidx.compose.material.icons.filled.KeyboardDoubleArrowDown
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import kotlinx.coroutines.withContext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.drawBehind
import com.prirai.android.nira.ext.components
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prirai.android.nira.R
import com.prirai.android.nira.browser.tabs.compose.FaviconImage
import com.prirai.android.nira.browser.tabs.compose.TabDragHub
import com.prirai.android.nira.browser.tabs.compose.TabViewModel
import com.prirai.android.nira.browser.tabs.compose.focusedTabColor
import com.prirai.android.nira.theme.ColorConstants
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import mozilla.components.browser.state.state.TabSessionState
import kotlin.math.abs

private const val POS_NONE = 0
private const val POS_TOP = 1
private const val POS_MIDDLE = 2
private const val POS_BOTTOM = 3
private const val POS_ALONE = 4

private sealed interface Row {
    val key: String

    val groupPos: Int

    data class Folder(
        val groupId: String,
        val name: String,
        val color: Int,
        val collapsed: Boolean,
        val count: Int,
        val iconKey: String,
        override val groupPos: Int = POS_ALONE,
    ) : Row {
        override val key get() = "folder-$groupId"
    }

    data class TabRow(
        val tab: TabSessionState,
        val depth: Int,
        val container: String?,
        val hasChildren: Boolean,
        val collapsed: Boolean,
        val hidden: Int,
        override val groupPos: Int = POS_NONE,
    ) : Row {
        override val key get() = "tab-${tab.id}"
    }
}

private val FolderColors = listOf(
    ColorConstants.TabGroups.BLUE, ColorConstants.TabGroups.RED, ColorConstants.TabGroups.GREEN,
    ColorConstants.TabGroups.ORANGE, ColorConstants.TabGroups.PURPLE, ColorConstants.TabGroups.PINK,
    ColorConstants.TabGroups.TEAL, ColorConstants.TabGroups.YELLOW,
)

/**
 * Sidebery-style tab tree: nested tabs with fold arrows and guide lines, folders, drag and drop
 * (long-press and drag; drop onto a profile pill to move), multi-select and per-tab actions.
 */
@Composable
fun TabTreeSheet(
    viewModel: TabViewModel,
    profileId: String,
    onTabClick: (String) -> Unit,
    onMoveToProfile: (List<String>) -> Unit,
    onNewChildTab: (String) -> Unit,
    modifier: Modifier = Modifier,
    onSelectingChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val controller = remember { TabTreeController.getInstance(context) }
    val scope = rememberCoroutineScope()
    val tabs by viewModel.tabs.collectAsState()
    val order by viewModel.currentOrder.collectAsState()
    val selectedId by viewModel.selectedTabId.collectAsState()
    val version by controller.version.collectAsState()

    val liveIds = remember(tabs) { tabs.map { it.id } }
    val tabById = remember(tabs) { tabs.associateBy { it.id } }
    val layout = remember(order, liveIds) { TabTree.flatten(order?.takeIf { it.profileId == profileId }, liveIds) }
    val treeState = remember(version, profileId) { controller.state(profileId) }
    val depths = remember(layout, treeState) { TabTree.depths(layout.items, treeState.parents) }

    val rows = remember(layout, depths, treeState, tabById) {
        buildRows(layout, depths, treeState.collapsed, tabById) { controller.folderIcon(it) }
    }

    var selection by remember(profileId) { mutableStateOf<Set<String>>(emptySet()) }
    var selecting by remember(profileId) { mutableStateOf(false) }
    LaunchedEffect(selecting) { onSelectingChange(selecting) }
    DisposableEffect(Unit) { onDispose { onSelectingChange(false) } }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var renameFolder by remember { mutableStateOf<String?>(null) }
    var newFolderFor by remember { mutableStateOf<List<String>?>(null) }
    var confirmCloseAll by remember { mutableStateOf(false) }

    LaunchedEffect(selectedId, profileId) {
        if (TabTreePrefs.autoReveal(context)) selectedId?.let { controller.reveal(profileId, it) }
    }

    fun refresh() = viewModel.refreshOrder()
    fun subtree(id: String) = controller.subtreeOf(profileId, liveIds, id)
    fun closeWithPolicy(id: String, folded: Boolean): List<String> = when (TabTreePrefs.closePolicy(context)) {
        "all" -> subtree(id)
        "keep" -> listOf(id)
        else -> if (folded) subtree(id) else listOf(id)
    }

    val listState = rememberLazyListState()

    // Drag state
    var dragging by remember { mutableStateOf<List<String>>(emptyList()) }
    var draggedFolder by remember { mutableStateOf<String?>(null) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var target by remember { mutableStateOf<DropTarget?>(null) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var viewportHeight by remember { mutableStateOf(0) }
    val dragActive = dragging.isNotEmpty() || draggedFolder != null

    fun targetAt(y: Float): DropTarget? {
        val info = listState.layoutInfo.visibleItemsInfo
        val hit = info.firstOrNull { y >= it.offset && y < it.offset + it.size }
        if (hit == null) {
            return if (info.isNotEmpty() && y >= info.last().offset + info.last().size) DropTarget.RootEnd else null
        }
        val row = rows.getOrNull(hit.index) ?: return DropTarget.RootEnd
        val frac = (y - hit.offset) / hit.size
        val blockIds = dragging.flatMap { subtree(it) }.toSet()
        return when (row) {
            is Row.Folder -> when {
                draggedFolder != null -> if (frac < 0.5f) DropTarget.BeforeFolder(row.groupId) else DropTarget.AfterFolder(row.groupId)
                frac < 0.3f -> DropTarget.BeforeFolder(row.groupId)
                row.collapsed && frac > 0.8f -> DropTarget.AfterFolder(row.groupId)
                else -> DropTarget.IntoFolder(row.groupId, atStart = !row.collapsed)
            }
            is Row.TabRow -> {
                val id = row.tab.id
                if (draggedFolder != null) {
                    val c = row.container
                    when {
                        c == draggedFolder -> null
                        c != null -> if (frac < 0.5f) DropTarget.BeforeFolder(c) else DropTarget.AfterFolder(c)
                        frac < 0.5f -> DropTarget.Before(id)
                        else -> DropTarget.After(id)
                    }
                } else if (id in blockIds) {
                    null
                } else when {
                    frac < 0.28f -> DropTarget.Before(id)
                    frac > 0.72f -> DropTarget.After(id)
                    else -> DropTarget.Into(id)
                }
            }
        }
    }

    fun endDrag(commit: Boolean, moved: Boolean) {
        val ids = dragging
        val folder = draggedFolder
        val t = target
        val pillProfile = TabDragHub.hoverProfile
        dragging = emptyList()
        draggedFolder = null
        target = null
        TabDragHub.hoverProfile = null
        if (!commit) return
        scope.launch {
            when {
                !moved -> Unit
                pillProfile != null && pillProfile != profileId -> {
                    if (folder != null) viewModel.moveGroupToProfile(folder, pillProfile)
                    else ids.forEach { viewModel.moveTabToProfile(it, pillProfile) }
                }
                t != null -> {
                    val ok = if (folder != null) controller.moveFolder(profileId, liveIds, folder, t)
                    else controller.move(profileId, liveIds, ids, t)
                    if (ok) {
                        // Dropping into a branch should show the dropped tab.
                        if (t is DropTarget.Into) controller.setCollapsed(profileId, listOf(t.tabId), false)
                        refresh()
                    }
                }
            }
        }
    }

    // Auto-scroll near the viewport edges while dragging.
    val edge = with(LocalDensity.current) { 72.dp.toPx() }
    LaunchedEffect(dragActive) {
        while (dragActive) {
            val y = pointer.y
            val delta = when {
                y < edge -> -((edge - y) / edge) * 28f
                y > viewportHeight - edge -> ((y - (viewportHeight - edge)) / edge) * 28f
                else -> 0f
            }
            if (delta != 0f) {
                listState.scrollBy(delta)
                target = targetAt(pointer.y)
            }
            delay(16)
        }
    }

    // The gesture handler must outlive recompositions (page loads re-emit the tab list constantly),
    // so it reads everything through these.
    val rowsNow by rememberUpdatedState(rows)
    val selectingNow by rememberUpdatedState(selecting)
    val selectionNow by rememberUpdatedState(selection)
    val targetAtNow by rememberUpdatedState<(Float) -> DropTarget?> { targetAt(it) }
    val endDragNow by rememberUpdatedState<(Boolean, Boolean) -> Unit> { c, m -> endDrag(c, m) }

    if (confirmCloseAll) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmCloseAll = false },
            text = { Text(stringResource(R.string.tree_close_everything_confirm, liveIds.size)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmCloseAll = false
                    liveIds.forEach { viewModel.closeTab(it) }
                }) { Text(stringResource(R.string.tree_close)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCloseAll = false }) { Text(stringResource(R.string.tree_cancel)) }
            },
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        TreeToolbar(
            selecting = selecting,
            selectedCount = selection.size,
            onSelectToggle = {
                selecting = !selecting
                if (!selecting) selection = emptySet()
            },
            onSelectAll = { selection = liveIds.toSet() },
            onClose = {
                selection.forEach { viewModel.closeTab(it) }
                selection = emptySet()
                selecting = false
            },
            onGroup = {
                val ids = selection.toList()
                newFolderFor = ids
            },
            onMove = { onMoveToProfile(selection.toList()) },
            menu = { dismiss ->
                PanelMenuContent(
                    dismiss = dismiss,
                    tabs = tabs,
                    selectedId = selectedId,
                    rows = rows,
                    layout = layout,
                    treeState = treeState,
                    profileId = profileId,
                    liveIds = liveIds,
                    controller = controller,
                    viewModel = viewModel,
                    onSelectAll = { selecting = true; selection = liveIds.toSet() },
                    onCloseAll = { confirmCloseAll = true },
                    onChanged = { refresh() },
                )
            },
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onGloballyPositioned {
                    origin = it.positionInRoot()
                    viewportHeight = it.size.height
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        // Rows consume the down event for their own click, so the stock long-press helper
                        // would always cancel; time it here in the Initial pass instead.
                        val cancelled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            while (true) {
                                val e = awaitPointerEvent(PointerEventPass.Initial)
                                val c = e.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
                                if (!c.pressed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                    return@withTimeoutOrNull true
                                }
                            }
                            @Suppress("UNREACHABLE_CODE")
                            false
                        }
                        if (cancelled != null) return@awaitEachGesture
                        val press = down
                        val startY = press.position.y
                        val info = listState.layoutInfo.visibleItemsInfo
                        val hit = info.firstOrNull { startY >= it.offset && startY < it.offset + it.size }
                        val row = hit?.let { rowsNow.getOrNull(it.index) } ?: return@awaitEachGesture
                        pointer = press.position
                        var moved = false
                        when (row) {
                            is Row.Folder -> draggedFolder = row.groupId
                            is Row.TabRow -> dragging =
                                if (selectingNow && row.tab.id in selectionNow) selectionNow.toList() else listOf(row.tab.id)
                        }
                        val pressedId = (row as? Row.TabRow)?.tab?.id
                        val pressedFolder = (row as? Row.Folder)?.groupId
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) break
                            pointer = change.position
                            if (!moved && (pointer - press.position).getDistance() > viewConfiguration.touchSlop) moved = true
                            if (moved) {
                                target = targetAtNow(pointer.y)
                                TabDragHub.hoverProfile = TabDragHub.profileAt(origin + pointer)
                            }
                        }
                        if (!moved) {
                            endDragNow(false, false)
                            if (pressedId != null) menuFor = pressedId
                            else if (pressedFolder != null) menuFor = "folder-$pressedFolder"
                        } else {
                            endDragNow(true, true)
                        }
                    }
                },
        ) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), userScrollEnabled = !dragActive) {
                itemsIndexed(rows, key = { _, r -> r.key }) { _, row ->
                    val indicator = target
                    CardFrame(row.groupPos) {
                    when (row) {
                        is Row.Folder -> FolderRow(
                            row = row,
                            indicator = indicator,
                            dimmed = draggedFolder == row.groupId,
                            menuOpen = menuFor == row.key,
                            onMenuDismiss = { menuFor = null },
                            onToggle = { controller.toggleCollapsed(profileId, row.groupId) },
                            onRename = { renameFolder = row.groupId },
                            onColor = { viewModel.changeGroupColor(row.groupId, it) },
                            onIcon = { controller.setFolderIcon(row.groupId, it) },
                            onMenu = { menuFor = row.key },
                            onUngroup = {
                                viewModel.ungroupAll(row.groupId)
                                refresh()
                            },
                            onCloseAll = { viewModel.closeAllTabsInGroup(row.groupId) },
                            onMove = {
                                onMoveToProfile(rows.filterIsInstance<Row.TabRow>()
                                    .filter { it.container == row.groupId }.map { it.tab.id })
                            },
                        )
                        is Row.TabRow -> TabNodeRow(
                            row = row,
                            profileTabs = tabById,
                            selected = row.tab.id == selectedId,
                            checked = selecting && row.tab.id in selection,
                            selecting = selecting,
                            indicator = indicator,
                            dimmed = row.tab.id in dragging,
                            menuOpen = menuFor == row.tab.id,
                            onMenuDismiss = { menuFor = null },
                            onClick = {
                                if (selecting) {
                                    selection = if (row.tab.id in selection) selection - row.tab.id else selection + row.tab.id
                                } else onTabClick(row.tab.id)
                            },
                            onFold = {
                                if (row.collapsed && TabTreePrefs.accordion(context)) {
                                    val siblings = rows.filterIsInstance<Row.TabRow>()
                                        .filter { it.depth == row.depth && it.container == row.container && it.hasChildren && !it.collapsed && it.tab.id != row.tab.id }
                                        .map { it.tab.id }
                                    controller.setCollapsed(profileId, siblings, true)
                                }
                                controller.toggleCollapsed(profileId, row.tab.id)
                            },
                            onClose = {
                                closeWithPolicy(row.tab.id, row.collapsed).forEach { viewModel.closeTab(it) }
                            },
                            actions = TabActions(
                                select = {
                                    selecting = true
                                    selection = selection + row.tab.id
                                },
                                duplicate = { viewModel.duplicateTab(row.tab.id) },
                                reload = { context.reloadTab(row.tab.id) },
                                newChild = { onNewChildTab(row.tab.id) },
                                closeDescendants = { subtree(row.tab.id).drop(1).forEach { viewModel.closeTab(it) } },
                                detach = {
                                    scope.launch {
                                        if (controller.detach(profileId, liveIds, row.tab.id)) refresh()
                                    }
                                },
                                toFolder = { newFolderFor = subtree(row.tab.id).take(1) },
                                removeFromFolder = {
                                    scope.launch {
                                        val f = row.container ?: return@launch
                                        if (controller.move(profileId, liveIds, listOf(row.tab.id), DropTarget.AfterFolder(f))) refresh()
                                    }
                                },
                                moveToProfile = { onMoveToProfile(listOf(row.tab.id)) },
                                copyUrl = { context.copyText(row.tab.content.url) },
                                copyTitle = { context.copyText(row.tab.content.title.ifBlank { row.tab.content.url }) },
                                sleep = { context.components.sleepingTabsManager.sleepTab(context.components.store, row.tab.id) },
                                bookmark = {
                                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                        val manager = com.prirai.android.nira.browser.bookmark.repository.BookmarkManager.getInstance(context)
                                        manager.add(
                                            manager.root,
                                            com.prirai.android.nira.browser.bookmark.items.BookmarkSiteItem(
                                                row.tab.content.title.ifBlank { row.tab.content.url }, row.tab.content.url,
                                                com.prirai.android.nira.utils.BookmarkUtils.getNewId(),
                                            ),
                                        )
                                        manager.save()
                                    }
                                },
                                close = { closeWithPolicy(row.tab.id, row.collapsed).forEach { viewModel.closeTab(it) } },
                            ),
                        )
                    }
                    }
                }
                item(key = "tree-end") {
                    Box(Modifier.fillMaxWidth().height(140.dp)) {
                        if (target == DropTarget.RootEnd) DropLine(Alignment.TopCenter)
                    }
                }
            }

            if (dragActive) {
                val label = dragging.firstOrNull()?.let { tabById[it]?.content?.title?.ifBlank { null } ?: tabById[it]?.content?.url }
                    ?: layout.folders[draggedFolder]?.groupName.orEmpty()
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shadowElevation = 8.dp,
                    modifier = Modifier
                        .offset { IntOffset(48, (pointer.y - 24.dp.toPx()).toInt()) }
                        .alpha(0.92f),
                ) {
                    Text(
                        text = if (dragging.size > 1) "$label +${dragging.size - 1}" else label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 240.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }

    renameFolder?.let { groupId ->
        NameDialog(
            initial = layout.folders[groupId]?.groupName.orEmpty(),
            onDismiss = { renameFolder = null },
            onConfirm = {
                viewModel.renameGroup(groupId, it)
                renameFolder = null
            },
        )
    }
    newFolderFor?.let { ids ->
        NameDialog(
            initial = "",
            onDismiss = { newFolderFor = null },
            onConfirm = { name ->
                newFolderFor = null
                scope.launch {
                    if (controller.wrapInFolder(profileId, liveIds, ids, name)) {
                        selection = emptySet()
                        selecting = false
                        refresh()
                    }
                }
            },
        )
    }
}

private fun buildRows(
    layout: TreeLayout,
    depths: IntArray,
    collapsed: Set<String>,
    tabs: Map<String, TabSessionState>,
    iconOf: (String) -> String,
): List<Row> {
    val out = mutableListOf<Row>()
    val items = layout.items
    var hideFolder: String? = null
    var hideDepth = -1
    items.forEachIndexed { i, item ->
        when (item) {
            is Flat.Folder -> {
                hideDepth = -1
                val meta = layout.folders[item.groupId]
                val count = items.count { it is Flat.Tab && it.container == item.groupId }
                val isCollapsed = item.groupId in collapsed
                hideFolder = if (isCollapsed) item.groupId else null
                out += Row.Folder(item.groupId, meta?.groupName.orEmpty(), meta?.color ?: 0, isCollapsed, count, iconOf(item.groupId))
            }
            is Flat.Tab -> {
                val tab = tabs[item.id] ?: return@forEachIndexed
                if (item.container != null && item.container == hideFolder) return@forEachIndexed
                if (hideDepth >= 0 && depths[i] > hideDepth) return@forEachIndexed
                hideDepth = -1
                val end = TabTree.subtreeEnd(items, depths, i)
                val hasChildren = end > i + 1
                val isCollapsed = hasChildren && item.id in collapsed
                if (isCollapsed) hideDepth = depths[i]
                out += Row.TabRow(tab, depths[i], item.container, hasChildren, isCollapsed, end - i - 1)
            }
        }
    }
    // Folder members share one card with their header.
    return out.mapIndexed { i, row ->
        val next = out.getOrNull(i + 1)
        val nextInSame = { id: String? -> next is Row.TabRow && next.container == id }
        when (row) {
            is Row.Folder -> row.copy(groupPos = if (nextInSame(row.groupId)) POS_TOP else POS_ALONE)
            is Row.TabRow -> if (row.container == null) row
            else row.copy(groupPos = if (nextInSame(row.container)) POS_MIDDLE else POS_BOTTOM)
        }
    }
}

private class TabActions(
    val select: () -> Unit,
    val duplicate: () -> Unit,
    val reload: () -> Unit,
    val newChild: () -> Unit,
    val closeDescendants: () -> Unit,
    val detach: () -> Unit,
    val toFolder: () -> Unit,
    val removeFromFolder: () -> Unit,
    val moveToProfile: () -> Unit,
    val copyUrl: () -> Unit,
    val close: () -> Unit,
    val bookmark: () -> Unit,
    val copyTitle: () -> Unit,
    val sleep: () -> Unit,
)

@Composable
private fun CardFrame(pos: Int, content: @Composable () -> Unit) {
    if (pos == POS_NONE) {
        content()
        return
    }
    val shape = when (pos) {
        POS_TOP -> RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
        POS_BOTTOM -> RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
        POS_ALONE -> RoundedCornerShape(16.dp)
        else -> androidx.compose.ui.graphics.RectangleShape
    }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .padding(bottom = if (pos == POS_BOTTOM || pos == POS_ALONE) 6.dp else 0.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
    ) { content() }
}

@Composable
private fun DropLine(alignment: Alignment) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .align(alignment)
                .fillMaxWidth()
                .height(3.dp)
                .padding(horizontal = 8.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
        )
    }
}

@Composable
private fun TabNodeRow(
    row: Row.TabRow,
    profileTabs: Map<String, TabSessionState>,
    selected: Boolean,
    checked: Boolean,
    selecting: Boolean,
    indicator: DropTarget?,
    dimmed: Boolean,
    menuOpen: Boolean,
    onMenuDismiss: () -> Unit,
    onClick: () -> Unit,
    onFold: () -> Unit,
    onClose: () -> Unit,
    actions: TabActions,
) {
    val tab = row.tab
    val into = indicator is DropTarget.Into && indicator.tabId == tab.id
    val before = indicator is DropTarget.Before && indicator.tabId == tab.id
    val after = indicator is DropTarget.After && indicator.tabId == tab.id
    val base = when {
        selected -> focusedTabColor(null)
        checked -> MaterialTheme.colorScheme.secondaryContainer
        else -> Color.Transparent
    }
    val bg by animateColorAsState(if (into) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else base, label = "rowBg")
    val guide = MaterialTheme.colorScheme.outlineVariant

    val showGuides = TabTreePrefs.showGuides(LocalContext.current)
    val indent = TabTreePrefs.indentDp(LocalContext.current).dp
    val guideStart = if (row.groupPos != POS_NONE) 8.dp else 12.dp
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .alpha(if (dimmed) 0.35f else if (!selected && row.tab.engineState.engineSession == null && row.tab.content.url.isNotBlank()) 0.55f else 1f)
            .drawBehind {
                if (showGuides) repeat(row.depth) { i ->
                    val x = (guideStart + indent * i + indent / 2).toPx()
                    drawLine(guide, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.5.dp.toPx())
                }
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = if (row.groupPos != POS_NONE) 4.dp else 8.dp, vertical = 2.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(bg)
                .clickable(onClick = onClick)
                .padding(start = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(row.depth) {
                Box(
                    Modifier
                        .width(indent)
                        .height(40.dp)
                )
            }
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                if (row.hasChildren) {
                    IconButton(onClick = onFold, modifier = Modifier.size(28.dp)) {
                        Icon(
                            if (row.collapsed) Icons.Default.KeyboardArrowRight else Icons.Default.KeyboardArrowDown,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            FaviconImage(tab = tab, size = 20.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                text = tab.content.title.ifBlank { tab.content.url },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (row.collapsed && row.hidden > 0 && TabTreePrefs.hiddenCount(LocalContext.current)) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    Text("+${row.hidden}", fontSize = 11.sp, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
                }
                Spacer(Modifier.width(4.dp))
            }
            if (!selecting) {
                IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.tree_close), modifier = Modifier.size(18.dp))
                }
            }
        }
        if (before) DropLine(Alignment.TopCenter)
        if (after) DropLine(Alignment.BottomCenter)

        DropdownMenu(expanded = menuOpen, onDismissRequest = onMenuDismiss) {
            TabMenuContent(row, actions, onMenuDismiss, onFold)
        }
    }
}

@Composable
private fun TabMenuContent(row: Row.TabRow, a: TabActions, dismiss: () -> Unit, onFold: () -> Unit) {
    @Composable
    fun Item(label: Int, run: () -> Unit) {
        DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = { dismiss(); run() })
    }
    Item(R.string.tree_select, a.select)
    Item(R.string.tree_new_child, a.newChild)
    Item(R.string.tree_duplicate, a.duplicate)
    Item(R.string.tree_reload, a.reload)
    if (row.hasChildren) {
        Item(if (row.collapsed) R.string.tree_unfold else R.string.tree_fold, onFold)
        Item(R.string.tree_close_descendants, a.closeDescendants)
    }
    if (row.depth > 0) Item(R.string.tree_detach, a.detach)
    Item(R.string.tree_to_folder, a.toFolder)
    if (row.container != null) Item(R.string.tree_remove_from_folder, a.removeFromFolder)
    Item(R.string.tree_move_profile, a.moveToProfile)
    Item(R.string.tree_bookmark, a.bookmark)
    Item(R.string.tree_copy_url, a.copyUrl)
    Item(R.string.tree_copy_title, a.copyTitle)
    Item(R.string.tree_sleep, a.sleep)
    Item(R.string.tree_close, a.close)
}

private fun Modifier.drawGuide(color: Color): Modifier = this.then(
    Modifier.drawBehind {
        val x = size.width / 2f
        drawLine(color, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.5.dp.toPx())
    }
)

@Composable
private fun FolderRow(
    row: Row.Folder,
    indicator: DropTarget?,
    dimmed: Boolean,
    menuOpen: Boolean,
    onMenuDismiss: () -> Unit,
    onToggle: () -> Unit,
    onRename: () -> Unit,
    onColor: (Int) -> Unit,
    onIcon: (String) -> Unit,
    onMenu: () -> Unit,
    onUngroup: () -> Unit,
    onCloseAll: () -> Unit,
    onMove: () -> Unit,
) {
    val into = indicator is DropTarget.IntoFolder && indicator.groupId == row.groupId
    val before = indicator is DropTarget.BeforeFolder && indicator.groupId == row.groupId
    val after = indicator is DropTarget.AfterFolder && indicator.groupId == row.groupId
    val tint = if (row.color != 0) Color(row.color) else MaterialTheme.colorScheme.primary
    val bg by animateColorAsState(
        if (into) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color.Transparent,
        label = "folderBg",
    )
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).alpha(if (dimmed) 0.35f else 1f)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 4.dp, vertical = 2.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(bg)
                .clickable(onClick = onToggle)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (row.iconKey.isEmpty()) Icons.Default.Folder
                else com.prirai.android.nira.browser.profile.ProfileIcons.iconFor(row.iconKey),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = row.name.ifBlank { stringResource(R.string.tree_untitled_folder) },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            Text("${row.count}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(
                if (row.collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                contentDescription = null,
                modifier = Modifier.padding(start = 6.dp).size(20.dp),
            )
            IconButton(onClick = onMenu, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.MoreVert, contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
        if (before) DropLine(Alignment.TopCenter)
        if (after) DropLine(Alignment.BottomCenter)
        DropdownMenu(expanded = menuOpen, onDismissRequest = onMenuDismiss) {
            DropdownMenuItem(text = { Text(stringResource(R.string.tree_rename)) }, onClick = { onMenuDismiss(); onRename() })
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FolderColors.forEach { c ->
                    Box(
                        Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(c))
                            .clickable { onMenuDismiss(); onColor(c) }
                    )
                }
            }
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp).widthIn(max = 260.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf("").plus(com.prirai.android.nira.browser.profile.ProfileIcons.KEYS.take(5)).forEach { key ->
                    Icon(
                        if (key.isEmpty()) Icons.Default.Folder else com.prirai.android.nira.browser.profile.ProfileIcons.iconFor(key),
                        contentDescription = null,
                        tint = if (key == row.iconKey) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp).clip(CircleShape).clickable { onMenuDismiss(); onIcon(key) }.padding(3.dp),
                    )
                }
            }
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp).widthIn(max = 260.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                com.prirai.android.nira.browser.profile.ProfileIcons.KEYS.drop(5).forEach { key ->
                    Icon(
                        com.prirai.android.nira.browser.profile.ProfileIcons.iconFor(key),
                        contentDescription = null,
                        tint = if (key == row.iconKey) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp).clip(CircleShape).clickable { onMenuDismiss(); onIcon(key) }.padding(3.dp),
                    )
                }
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.tree_move_profile)) }, onClick = { onMenuDismiss(); onMove() })
            DropdownMenuItem(text = { Text(stringResource(R.string.tree_ungroup)) }, onClick = { onMenuDismiss(); onUngroup() })
            DropdownMenuItem(text = { Text(stringResource(R.string.tree_close_all)) }, onClick = { onMenuDismiss(); onCloseAll() })
        }
    }
}

@Composable
private fun TreeToolbar(
    selecting: Boolean,
    selectedCount: Int,
    onSelectToggle: () -> Unit,
    onSelectAll: () -> Unit,
    onClose: () -> Unit,
    onGroup: () -> Unit,
    onMove: () -> Unit,
    menu: @Composable (dismiss: () -> Unit) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (selecting) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.tree_selected_count, selectedCount),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 2.dp),
                )
                val bg = MaterialTheme.colorScheme.surface
                CompositionLocalProvider(LocalPanelMenuBg provides bg) {
                    PanelMenuGroup {
                        PanelMenuRow(stringResource(R.string.tree_select_all), Icons.Default.SelectAll) { onSelectAll() }
                        PanelMenuDivider()
                        Box(Modifier.alpha(if (selectedCount > 0) 1f else 0.4f)) {
                            Column {
                                PanelMenuRow(stringResource(R.string.tree_to_folder), Icons.Default.Folder) { if (selectedCount > 0) onGroup() }
                                PanelMenuDivider()
                                PanelMenuRow(stringResource(R.string.tree_move_profile), Icons.AutoMirrored.Filled.KeyboardArrowRight) { if (selectedCount > 0) onMove() }
                                PanelMenuDivider()
                                PanelMenuRow(stringResource(R.string.tree_close), Icons.Default.Delete) { if (selectedCount > 0) onClose() }
                            }
                        }
                        PanelMenuDivider()
                        PanelMenuRow(stringResource(R.string.tree_cancel), Icons.Default.Close) { onSelectToggle() }
                    }
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onSelectToggle) {
                Icon(Icons.Default.Checklist, contentDescription = stringResource(R.string.tree_select))
            }
            var open by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { open = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.tree_more))
                }
                val ctx = LocalContext.current
                val menuColor = if (com.prirai.android.nira.theme.ThemeManager.isAmoledActive(ctx)) Color.Black
                else MaterialTheme.colorScheme.surfaceContainerLow
                CompositionLocalProvider(LocalPanelMenuBg provides menuColor) {
                    DropdownMenu(
                        expanded = open,
                        onDismissRequest = { open = false },
                        modifier = Modifier.width(280.dp),
                        shape = MaterialTheme.shapes.medium,
                        containerColor = menuColor,
                        tonalElevation = 0.dp,
                        shadowElevation = 6.dp,
                        offset = androidx.compose.ui.unit.DpOffset(0.dp, 0.dp),
                    ) {
                        menu { open = false }
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelMenuContent(
    dismiss: () -> Unit,
    tabs: List<TabSessionState>,
    selectedId: String?,
    rows: List<Row>,
    layout: TreeLayout,
    treeState: TabTreeController.State,
    profileId: String,
    liveIds: List<String>,
    controller: TabTreeController,
    viewModel: TabViewModel,
    onSelectAll: () -> Unit,
    onCloseAll: () -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sortPage by remember { mutableStateOf(false) }
    val byId = remember(tabs) { tabs.associateBy { it.id } }

    @Composable
    fun Item(label: Int, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, run: () -> Unit) {
        PanelMenuRow(stringResource(label), icon) { dismiss(); run() }
    }

    fun sort(cmp: Comparator<String>, keepTree: Boolean) {
        scope.launch { if (controller.sort(profileId, liveIds, cmp, keepTree)) onChanged() }
    }
    fun title(id: String) = byId[id]?.content?.title?.ifBlank { byId[id]?.content?.url }.orEmpty().lowercase()
    fun url(id: String) = byId[id]?.content?.url.orEmpty().lowercase()
    fun access(id: String) = byId[id]?.lastAccess ?: 0L

    if (sortPage) {
        Column(Modifier.padding(top = 4.dp)) {
            PanelMenuGroup {
                PanelMenuRow(stringResource(R.string.tree_back), Icons.AutoMirrored.Filled.ArrowBack) { sortPage = false }
            }
            val options: List<Triple<Int, Comparator<String>, Boolean>> = listOf(
                Triple(R.string.tree_sort_title_asc, compareBy<String> { title(it) }, true),
                Triple(R.string.tree_sort_title_desc, compareByDescending<String> { title(it) }, false),
                Triple(R.string.tree_sort_url_asc, compareBy<String> { url(it) }, true),
                Triple(R.string.tree_sort_url_desc, compareByDescending<String> { url(it) }, false),
                Triple(R.string.tree_sort_access_asc, compareBy<String> { access(it) }, true),
                Triple(R.string.tree_sort_access_desc, compareByDescending<String> { access(it) }, false),
            )
            PanelMenuGroup {
                options.forEachIndexed { i, (label, cmp, asc) ->
                    if (i > 0) PanelMenuDivider()
                    Item(label, if (asc) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward) { sort(cmp, true) }
                }
            }
        }
        return
    }

    val collapseAll = {
        controller.setCollapsed(
            profileId,
            rows.filterIsInstance<Row.TabRow>().filter { it.hasChildren }.map { it.tab.id } + layout.folders.keys,
            true,
        )
    }
  Column(Modifier.padding(top = 4.dp)) {
    PanelMenuGroup {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        @Composable
        fun IconAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, run: () -> Unit) {
            IconButton(onClick = { dismiss(); run() }) {
                Icon(icon, contentDescription = stringResource(label))
            }
        }
        IconAction(Icons.AutoMirrored.Filled.Undo, R.string.tree_undo_close) { context.components.tabsUseCases.undo.invoke() }
        IconAction(Icons.Default.Refresh, R.string.tree_reload_all) { tabs.forEach { context.reloadTab(it.id) } }
        IconAction(Icons.Default.SelectAll, R.string.tree_select_all, onSelectAll)
        IconAction(Icons.Default.KeyboardDoubleArrowDown, R.string.tree_collapse_all) { collapseAll() }
        IconAction(Icons.Default.KeyboardDoubleArrowUp, R.string.tree_expand_all) {
            controller.setCollapsed(profileId, treeState.collapsed, false)
        }
    }
    }
    PanelMenuGroup {
    Item(R.string.tree_pause_media, Icons.Default.Pause) {
        tabs.forEach { t ->
            if (t.mediaSessionState?.playbackState == mozilla.components.concept.engine.mediasession.MediaSession.PlaybackState.PLAYING) {
                t.mediaSessionState?.controller?.pause()
            }
        }
    }
    PanelMenuDivider()
    Item(R.string.tree_sleep_others, Icons.Default.Bedtime) {
        val sleeping = context.components.sleepingTabsManager
        tabs.filter { it.id != selectedId }.forEach { sleeping.sleepTab(context.components.store, it.id) }
    }
    PanelMenuDivider()
    PanelMenuRow(stringResource(R.string.tree_sort), Icons.AutoMirrored.Filled.Sort, trailing = Icons.AutoMirrored.Filled.KeyboardArrowRight) { sortPage = true }
    }
    PanelMenuGroup {
    Item(R.string.tree_collapse_inactive, Icons.Default.UnfoldLess) {
        val keep = selectedId?.let { TabTree.ancestorsOf(layout.items, treeState.parents, it).toSet() + it }.orEmpty()
        controller.setCollapsed(
            profileId,
            rows.filterIsInstance<Row.TabRow>().filter { it.hasChildren && it.tab.id !in keep }.map { it.tab.id },
            true,
        )
    }
    PanelMenuDivider()
    Item(R.string.tree_close_duplicates, Icons.Default.FilterNone) {
        fun key(u: String) = u.substringBefore('#').trimEnd('/')
        val seen = HashSet<String>()
        val ordered = liveIds.sortedByDescending { it == selectedId }
        val dupes = ordered.filter { id ->
            val u = byId[id]?.content?.url.orEmpty()
            u.isNotBlank() && !u.startsWith("about:") && !seen.add(key(u) + "|" + byId[id]?.contextId)
        }
        dupes.forEach { viewModel.closeTab(it) }
        android.widget.Toast.makeText(context, context.getString(R.string.tree_duplicates_closed, dupes.size), android.widget.Toast.LENGTH_SHORT).show()
    }
    PanelMenuDivider()
    Item(R.string.tree_close_everything, Icons.Default.DeleteSweep, onCloseAll)
    PanelMenuDivider()
    Item(R.string.tree_bookmark_all, Icons.Default.BookmarkAdd) {
        scope.launch {
            val n = withContext(kotlinx.coroutines.Dispatchers.IO) {
                val manager = com.prirai.android.nira.browser.bookmark.repository.BookmarkManager.getInstance(context)
                val folder = com.prirai.android.nira.browser.bookmark.items.BookmarkFolderItem(
                    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date()),
                    manager.root,
                    com.prirai.android.nira.utils.BookmarkUtils.getNewId(),
                )
                manager.root.add(folder)
                var count = 0
                tabs.filter { !it.content.url.startsWith("about:") }.forEach {
                    manager.add(
                        folder,
                        com.prirai.android.nira.browser.bookmark.items.BookmarkSiteItem(
                            it.content.title.ifBlank { it.content.url }, it.content.url,
                            com.prirai.android.nira.utils.BookmarkUtils.getNewId(),
                        ),
                    )
                    count++
                }
                manager.save()
                count
            }
            android.widget.Toast.makeText(context, context.getString(R.string.tree_bookmarked_n, n), android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    }
  }
}

private val LocalPanelMenuBg = androidx.compose.runtime.compositionLocalOf { Color.Unspecified }

@Composable
private fun PanelMenuGroup(content: @Composable ColumnScope.() -> Unit) {
    val shape = MaterialTheme.shapes.large
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Column(Modifier.clip(shape), content = content)
    }
}

@Composable
private fun PanelMenuDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 8.dp),
        thickness = 1.dp,
        color = LocalPanelMenuBg.current,
    )
}

@Composable
private fun PanelMenuRow(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    trailing: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(48.dp).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(16.dp))
        }
        Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (trailing != null) Icon(trailing, contentDescription = null, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun NameDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tree_folder_name)) },
        text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onConfirm(text.trim()) }) { Text(stringResource(R.string.tree_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.tree_cancel)) } },
    )
}

private fun Context.copyText(text: String) {
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("url", text))
}

private fun Context.reloadTab(tabId: String) {
    components.sessionUseCases.reload(tabId)
}

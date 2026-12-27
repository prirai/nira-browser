@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.prirai.android.nira.browser.tabs.compose

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawBehind
import com.prirai.android.nira.R
import mozilla.components.browser.state.state.TabSessionState
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Horizontal tab bar with Chromium-style drag & drop support
 * Uses two-layer rendering: static layer + floating drag layer
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TabBarCompose(
    tabs: List<TabSessionState>,
    viewModel: TabViewModel,
    orderManager: TabOrderManager,
    selectedTabId: String?,
    onTabClick: (String) -> Unit,
    onTabClose: (String) -> Unit,
    modifier: Modifier = Modifier,
    autoScrollTrigger: Long = 0L
) {
    val scope = rememberCoroutineScope()
    val order by orderManager.currentOrder.collectAsState()
    val listState = rememberLazyListState()

    // Create drag coordinator
    val coordinator = rememberDragCoordinator(
        scope = scope,
        viewModel = viewModel,
        orderManager = orderManager
    )

    // Tree nesting for ungrouped tabs, drawn as a branch connector before the pill.
    val barContext = androidx.compose.ui.platform.LocalContext.current
    val treeController = remember { com.prirai.android.nira.browser.tabs.tree.TabTreeController.getInstance(barContext) }
    val treeVersion by treeController.version.collectAsState()
    val treeParents = remember(order?.profileId, treeVersion) {
        if (!com.prirai.android.nira.browser.tabs.tree.TabTreePrefs.barOutline(barContext)) emptyMap()
        else order?.profileId?.let { treeController.state(it).parents }.orEmpty()
    }
    val parentsWithChildren = remember(treeParents) { treeParents.values.filter { it.isNotEmpty() }.toSet() }
    fun depthOf(id: String): Int {
        var d = 0
        var p = treeParents[id].orEmpty()
        while (p.isNotEmpty() && d < 3) {
            d++
            p = treeParents[p].orEmpty()
        }
        return d
    }

    fun rootOf(id: String): String {
        var cur = id
        var n = 0
        while (treeParents[cur].orEmpty().isNotEmpty() && n++ < 20) cur = treeParents[cur]!!
        return cur
    }
    fun inTree(id: String) = treeParents[id].orEmpty().isNotEmpty() || id in parentsWithChildren

    // Build items from order
    val items = remember(order, tabs) {
        buildBarItems(order, tabs)
    }
    
    val uniqueItems = remember(items) {
        items.distinctBy { item ->
            when (item) {
                is BarItem.SingleTab -> "tab-${item.id}"
                is BarItem.Group -> "group-${item.id}"
            }
        }
    }

    // Scroll to selected tab once on initial composition (e.g. app open).
    // Grouped tabs only ensure the group is visible; the selected tab pill
    // inside the group is aligned by its own BringIntoViewRequester.
    // Ungrouped tabs are centered in the viewport when possible.
    var hasInitialScrolled by remember { mutableStateOf(false) }
    LaunchedEffect(order, selectedTabId, listState.layoutInfo.viewportSize) {
        if (!hasInitialScrolled && order != null && selectedTabId != null) {
            val selectedLocation = findSelectedTabLocation(order!!, selectedTabId)
            if (selectedLocation != null) {
                if (selectedLocation.isGrouped) {
                    val isGroupVisible = listState.layoutInfo.visibleItemsInfo.any { it.index == selectedLocation.itemIndex }
                    if (!isGroupVisible) {
                        listState.scrollToItem(selectedLocation.itemIndex)
                    }
                    hasInitialScrolled = true
                } else {
                    // Wait for layout to be ready
                    val viewportSize = listState.layoutInfo.viewportSize.width
                    if (viewportSize > 0) {
                        // Negative offset moves the item towards the center
                        val averageItemSize = 180 // Approximate tab width in pixels (150dp + spacing)
                        val scrollOffset = -(viewportSize / 2 - averageItemSize / 2)
                        listState.scrollToItem(selectedLocation.itemIndex, scrollOffset.coerceAtLeast(-viewportSize))
                        hasInitialScrolled = true
                    }
                }
            }
        }
    }

    var lastSelectedTabId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(selectedTabId, order) {
        val currentOrder = order ?: return@LaunchedEffect
        val currentTabId = selectedTabId ?: return@LaunchedEffect
        if (currentTabId == lastSelectedTabId || !hasInitialScrolled) {
            lastSelectedTabId = currentTabId
            return@LaunchedEffect
        }

        if (!listState.isScrollInProgress) {
            val selectedLocation = findSelectedTabLocation(currentOrder, currentTabId)
            if (selectedLocation != null) {
                if (selectedLocation.isGrouped) {
                    val isGroupVisible = listState.layoutInfo.visibleItemsInfo.any { it.index == selectedLocation.itemIndex }
                    if (!isGroupVisible) {
                        listState.scrollToItem(selectedLocation.itemIndex)
                    }
                } else {
                    val viewportSize = listState.layoutInfo.viewportSize.width
                    if (viewportSize > 0) {
                        val averageItemSize = 180
                        val scrollOffset = -(viewportSize / 2 - averageItemSize / 2)
                        listState.scrollToItem(selectedLocation.itemIndex, scrollOffset.coerceAtLeast(-viewportSize))
                    }
                }
            }
        }

        lastSelectedTabId = currentTabId
    }

    // Auto-scroll to selected tab when explicitly triggered (tab sheet dismissed,
    // new tab created, etc.). Only fires when autoScrollTrigger changes, so it
    // never interrupts the user while they are manually scrolling the tab bar.
    // Grouped tabs keep intra-group alignment handled by BringIntoViewRequester.
    LaunchedEffect(autoScrollTrigger, order) {
        if (autoScrollTrigger > 0L && System.currentTimeMillis() - autoScrollTrigger < 2000L) {
            val currentOrder = order ?: return@LaunchedEffect
            val currentTabId = selectedTabId ?: return@LaunchedEffect
            val selectedLocation = findSelectedTabLocation(currentOrder, currentTabId)
            if (selectedLocation != null) {
                if (selectedLocation.isGrouped) {
                    val isGroupVisible = listState.layoutInfo.visibleItemsInfo.any { it.index == selectedLocation.itemIndex }
                    if (!isGroupVisible) {
                        listState.animateScrollToItem(selectedLocation.itemIndex)
                    }
                } else {
                    val viewportSize = listState.layoutInfo.viewportSize.width
                    if (viewportSize > 0) {
                        val averageItemSize = 180 // Approximate tab width in pixels
                        val scrollOffset = -(viewportSize / 2 - averageItemSize / 2)
                        listState.animateScrollToItem(selectedLocation.itemIndex, scrollOffset.coerceAtLeast(-viewportSize))
                    }
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxWidth()) {
        // Static layer - main tab bar
        // Same colour as the address bar and contextual toolbar so the chrome reads as one block
        val tabBarContext = androidx.compose.ui.platform.LocalContext.current
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Color(
                com.prirai.android.nira.theme.ThemeManager.getToolbarBackgroundColor(tabBarContext, true, 3f)
            ),
            tonalElevation = 0.dp
        ) {
            LazyRow(
                state = listState,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                itemsIndexed(
                    uniqueItems,
                    key = { _, item ->
                        when (item) {
                            is BarItem.SingleTab -> "tab-${item.id}"
                            is BarItem.Group -> "group-${item.id}"
                        }
                    }
                ) { index, item ->
                    when (item) {
                        is BarItem.SingleTab -> {
                            var offsetY by remember { mutableStateOf(0f) }
                            var showMenu by remember { mutableStateOf(false) }

                            Box(
                                modifier = Modifier
                                    .draggableItem(
                                        itemType = DraggableItemType.Tab(item.tab.id),
                                        coordinator = coordinator
                                    )
                                    .dropTarget(
                                        id = item.tab.id,
                                        type = DropTargetType.TAB,
                                        coordinator = coordinator,
                                        metadata = mapOf(
                                            "tabId" to item.tab.id,
                                            "contextId" to (item.tab.contextId ?: "")
                                        )
                                    )
                                    .dragVisualFeedback(item.tab.id, coordinator)
                                    .pointerInput(item.tab.id) {
                                        detectVerticalDragGestures(
                                            onDragEnd = {
                                                if (abs(offsetY) > 50) {
                                                    if (offsetY < 0) {
                                                        // Swipe up - delete
                                                        onTabClose(item.tab.id)
                                                    } else {
                                                        // Swipe down - menu
                                                        showMenu = true
                                                    }
                                                }
                                                offsetY = 0f
                                            },
                                            onDragCancel = { offsetY = 0f },
                                            onVerticalDrag = { _, dragAmount ->
                                                offsetY += dragAmount
                                            }
                                        )
                                    }
                            ) {
                                TabPill(
                                    tab = item.tab,
                                    isSelected = item.tab.id == selectedTabId,
                                    coordinator = coordinator,
                                    onTabClick = onTabClick,
                                    onTabClose = onTabClose,
                                    isDragging = false,
                                    treePos = run {
                                        val me = item.tab.id
                                        if (!inTree(me)) 0 else {
                                            val r = rootOf(me)
                                            val prev = (uniqueItems.getOrNull(index - 1) as? BarItem.SingleTab)?.tab?.id
                                            val next = (uniqueItems.getOrNull(index + 1) as? BarItem.SingleTab)?.tab?.id
                                            val p = prev != null && inTree(prev) && rootOf(prev) == r
                                            val n = next != null && inTree(next) && rootOf(next) == r
                                            when { p && n -> 2; n -> 1; p -> 3; else -> 0 }
                                        }
                                    },
                                    hasChildren = item.tab.id in parentsWithChildren,
                                    modifier = Modifier
                                        .offset { IntOffset(0, offsetY.roundToInt()) }
                                        .zIndex(1f)
                                )

                                // Swipe feedback
                                if (abs(offsetY) > 10) {
                                    Box(
                                        modifier = Modifier
                                            .matchParentSize()
                                            .background(
                                                if (offsetY < 0)
                                                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                                                else
                                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                            ),
                                        contentAlignment = if (offsetY < 0) Alignment.TopCenter else Alignment.BottomCenter
                                    ) {
                                        Icon(
                                            imageVector = if (offsetY < 0) Icons.Default.Delete else Icons.Default.MoreVert,
                                            contentDescription = null,
                                            tint = if (offsetY < 0)
                                                MaterialTheme.colorScheme.onErrorContainer
                                            else
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                }
                            }

                            if (showMenu) {
                                ShowTabMenu(
                                    tab = item.tab,
                                    isInGroup = false,
                                    onDismiss = { showMenu = false },
                                    viewModel = viewModel,
                                    scope = scope
                                )
                            }
                        }

                        is BarItem.Group -> {
                            var offsetY by remember { mutableStateOf(0f) }
                            var showMenu by remember { mutableStateOf(false) }

                            Box(
                                modifier = Modifier
                                    .draggableItem(
                                        itemType = DraggableItemType.Group(item.groupId),
                                        coordinator = coordinator
                                    )
                                    .dropTarget(
                                        id = item.groupId,
                                        type = DropTargetType.GROUP_HEADER,
                                        coordinator = coordinator,
                                        metadata = mapOf<String, Any>(
                                            "groupId" to item.groupId,
                                            "contextId" to (item.contextId ?: "")
                                        )
                                    )
                                    .dragVisualFeedback(item.groupId, coordinator)
                                    .pointerInput(item.groupId) {
                                        detectVerticalDragGestures(
                                            onDragEnd = {
                                                if (abs(offsetY) > 50) {
                                                    if (offsetY < 0) {
                                                        // Swipe up - ungroup all
                                                        viewModel.ungroupAll(item.groupId)
                                                    } else {
                                                        // Swipe down - menu
                                                        showMenu = true
                                                    }
                                                }
                                                offsetY = 0f
                                            },
                                            onDragCancel = { offsetY = 0f },
                                            onVerticalDrag = { _, dragAmount ->
                                                offsetY += dragAmount
                                            }
                                        )
                                    }
                            ) {
                                GroupPill(
                                    group = item,
                                    isSelected = selectedTabId in item.tabIds,
                                    selectedTabId = selectedTabId,
                                    coordinator = coordinator,
                                    onTabClick = onTabClick,
                                    onTabClose = onTabClose,
                                    onGroupClick = { groupId ->
                                        viewModel.toggleGroupExpanded(groupId)
                                    },
                                    viewModel = viewModel,
                                    isDragging = false,
                                    modifier = Modifier
                                        .offset { IntOffset(0, offsetY.roundToInt()) }
                                        .zIndex(1f)
                                )

                                // Swipe feedback
                                if (abs(offsetY) > 10) {
                                    Box(
                                        modifier = Modifier
                                            .matchParentSize()
                                            .background(
                                                if (offsetY < 0)
                                                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                                                else
                                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                            ),
                                        contentAlignment = if (offsetY < 0) Alignment.TopCenter else Alignment.BottomCenter
                                    ) {
                                        Icon(
                                            imageVector = if (offsetY < 0) Icons.Default.Close else Icons.Default.MoreVert,
                                            contentDescription = null,
                                            tint = if (offsetY < 0)
                                                MaterialTheme.colorScheme.onErrorContainer
                                            else
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                }
                            }

                            if (showMenu) {
                                ShowGroupMenu(
                                    groupId = item.groupId,
                                    groupName = item.groupName,
                                    onDismiss = { showMenu = false },
                                    viewModel = viewModel,
                                    scope = scope
                                )
                            }
                        }
                    }

                    // Add invisible divider after each item for drag-and-drop (except the last one)
                    if (index < uniqueItems.size - 1) {
                        TabDivider(
                            id = "divider_${index + 1}",
                            coordinator = coordinator,
                            position = index + 1
                        )
                    }
                }
            }
        }

        // Drag layer - floating item that follows pointer
        DragLayer(coordinator = coordinator) { draggedItem ->
            when (draggedItem) {
                is DraggableItemType.Tab -> {
                    val tab = tabs.find { it.id == draggedItem.tabId }
                    if (tab != null) {
                        // Glass-morphic dragged tab with pill shape
                        Surface(
                            modifier = Modifier
                                .height(32.dp)
                                .width(100.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            tonalElevation = 8.dp,
                            shadowElevation = 8.dp
                        ) {
                            TabPill(
                                tab = tab,
                                isSelected = false,
                                coordinator = coordinator,
                                onTabClick = {},
                                onTabClose = {},
                                isDragging = true
                            )
                        }
                    }
                }

                is DraggableItemType.Group -> {
                    val item = items.find {
                        it is BarItem.Group && it.groupId == draggedItem.groupId
                    } as? BarItem.Group
                    if (item != null) {
                        GroupPill(
                            group = item,
                            isSelected = false,
                            selectedTabId = null,
                            coordinator = coordinator,
                            onTabClick = {},
                            onTabClose = {},
                            onGroupClick = null,
                            viewModel = viewModel,
                            isDragging = true
                        )
                    }
                }
            }
        }
    }
}

/**
 * Build bar items from order
 */
private fun buildBarItems(order: UnifiedTabOrder?, tabs: List<TabSessionState>): List<BarItem> {
    if (order == null) return tabs.map { BarItem.SingleTab(it) }

    return order.primaryOrder.mapNotNull { orderItem ->
        when (orderItem) {
            is UnifiedTabOrder.OrderItem.SingleTab -> {
                tabs.find { it.id == orderItem.tabId }?.let { BarItem.SingleTab(it) }
            }

            is UnifiedTabOrder.OrderItem.TabGroup -> {
                val groupTabs = orderItem.tabIds.mapNotNull { tabId ->
                    tabs.find { it.id == tabId }
                }
                if (groupTabs.isNotEmpty()) {
                    BarItem.Group(
                        groupId = orderItem.groupId,
                        groupName = orderItem.groupName,
                        color = orderItem.color,
                        contextId = groupTabs.first().contextId,
                        tabs = groupTabs,
                        tabIds = orderItem.tabIds,
                        isExpanded = orderItem.isExpanded
                    )
                } else null
            }
        }
    }
}

/**
 * Sealed class for bar items
 */
sealed class BarItem {
    abstract val id: String

    data class SingleTab(val tab: TabSessionState) : BarItem() {
        override val id = tab.id
    }

    data class Group(
        val groupId: String,
        val groupName: String,
        val color: Int,
        val contextId: String?,
        val tabs: List<TabSessionState>,
        val tabIds: List<String>,
        val isExpanded: Boolean
    ) : BarItem() {
        override val id = groupId
    }
}

private data class SelectedTabLocation(
    val itemIndex: Int,
    val isGrouped: Boolean
)

private fun findSelectedTabLocation(order: UnifiedTabOrder, tabId: String): SelectedTabLocation? {
    val index = order.primaryOrder.indexOfFirst { item ->
        when (item) {
            is UnifiedTabOrder.OrderItem.SingleTab -> item.tabId == tabId
            is UnifiedTabOrder.OrderItem.TabGroup -> tabId in item.tabIds
        }
    }
    if (index < 0) return null
    return SelectedTabLocation(
        itemIndex = index,
        isGrouped = order.primaryOrder.getOrNull(index) is UnifiedTabOrder.OrderItem.TabGroup
    )
}

/**
 * Tab pill composable - matches grouped tab pill appearance
 */
@Composable
private fun TabPill(
    tab: TabSessionState,
    isSelected: Boolean,
    coordinator: DragCoordinator,
    onTabClick: (String) -> Unit,
    onTabClose: (String) -> Unit,
    isDragging: Boolean = false,
    treePos: Int = 0,
    hasChildren: Boolean = false,
    modifier: Modifier = Modifier
) {
    // Only the focused tab shows its title; resting tabs collapse to their favicon.
    val showTitle = isSelected || isDragging
    val pillWidth by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (showTitle) 100.dp else 36.dp,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "tabPillWidth",
    )
    val branch = MaterialTheme.colorScheme.outline
    // Tabs of one tree share a single outline: caps on the first/last pill, rails between.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .drawBehind {
            if (treePos == 0) return@drawBehind
            val stroke = 1.5.dp.toPx()
            val r = 14.dp.toPx()
            val gap = 4.dp.toPx()
            val h = size.height
            val top = (h - 32.dp.toPx()) / 2f
            val bottom = top + 32.dp.toPx()
            val left = if (treePos == 1) 0f else -gap
            val right = if (treePos == 3) size.width else size.width + gap
            val path = androidx.compose.ui.graphics.Path().apply {
                if (treePos == 1) {
                    moveTo(right, top)
                    lineTo(r, top)
                    arcTo(androidx.compose.ui.geometry.Rect(0f, top, 2 * r, top + 2 * r), 270f, -90f, false)
                    lineTo(0f, bottom - r)
                    arcTo(androidx.compose.ui.geometry.Rect(0f, bottom - 2 * r, 2 * r, bottom), 180f, -90f, false)
                    lineTo(right, bottom)
                } else if (treePos == 3) {
                    moveTo(left, top)
                    lineTo(size.width - r, top)
                    arcTo(androidx.compose.ui.geometry.Rect(size.width - 2 * r, top, size.width, top + 2 * r), 270f, 90f, false)
                    lineTo(size.width, bottom - r)
                    arcTo(androidx.compose.ui.geometry.Rect(size.width - 2 * r, bottom - 2 * r, size.width, bottom), 0f, 90f, false)
                    lineTo(left, bottom)
                } else {
                    moveTo(left, top); lineTo(right, top)
                    moveTo(left, bottom); lineTo(right, bottom)
                }
            }
            drawPath(path, branch, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
        }
    ) {
    Surface(
        modifier = Modifier
            .alpha(if (!isSelected && tab.engineState.engineSession == null && tab.content.url.isNotBlank()) 0.55f else 1f)
            .height(32.dp)
            .width(pillWidth),
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) {
            focusedTabColor()
        } else {
            Color.Transparent
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .clickable { onTabClick(tab.id) }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (showTitle) Arrangement.spacedBy(4.dp) else Arrangement.Center
        ) {
            // Favicon
            FaviconImage(
                tab = tab,
                size = 14.dp,
                modifier = Modifier
            )

            // Title
            if (showTitle) Text(
                text = getTabDisplayTitle(tab, stringResource(R.string.tab_history_new_tab)),
                style =
                    if (isSelected) {
                        MaterialTheme.typography.labelSmallEmphasized
                    } else {
                        MaterialTheme.typography.labelSmall
                    },
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (hasChildren) Box(
                Modifier
                    .size(5.dp)
                    .background(branch, androidx.compose.foundation.shape.CircleShape)
            )
        }
    }
    }
}

/**
 * Invisible divider that acts as a drop target for reordering
 * Used for drag-and-drop but not visually rendered
 */
@Composable
private fun TabDivider(
    id: String,
    coordinator: DragCoordinator,
    position: Int,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(32.dp)
            .width(4.dp)
            .dropTarget(
                id = id,
                type = DropTargetType.ROOT_POSITION,
                coordinator = coordinator,
                metadata = mapOf("position" to position)
            )
    ) {
        // No visual divider - just an invisible drop target
    }
}

/**
 * Reusable tab context menu wrapper - used by tab bar
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShowTabMenu(
    tab: TabSessionState,
    isInGroup: Boolean,
    onDismiss: () -> Unit,
    viewModel: TabViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    modifier: Modifier = Modifier
) {
    com.prirai.android.nira.browser.tabs.compose.TabContextMenu(
        tab = tab,
        isInGroup = isInGroup,
        onDismiss = onDismiss,
        viewModel = viewModel,
        scope = scope,
        modifier = modifier
    )
}

/**
 * Reusable group context menu wrapper - used by tab bar
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShowGroupMenu(
    groupId: String,
    groupName: String,
    onDismiss: () -> Unit,
    viewModel: TabViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    modifier: Modifier = Modifier
) {
    com.prirai.android.nira.browser.tabs.compose.GroupContextMenu(
        groupId = groupId,
        groupName = groupName,
        onDismiss = onDismiss,
        viewModel = viewModel,
        scope = scope,
        modifier = modifier
    )
}

/**
 * Group pill composable - solid background with dividers between tabs
 */
@Composable
private fun GroupPill(
    group: BarItem.Group,
    isSelected: Boolean,
    selectedTabId: String?,
    coordinator: DragCoordinator,
    onTabClick: (String) -> Unit,
    onTabClose: (String) -> Unit,
    onGroupClick: ((String) -> Unit)? = null,
    viewModel: TabViewModel,
    isDragging: Boolean = false,
    modifier: Modifier = Modifier
) {
    // Get expanded state from centralized group manager
    val expanded = group.isExpanded
    
    var menuTab by remember { mutableStateOf<TabSessionState?>(null) }
    var showTabMenu by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .then(
                if (expanded) Modifier.wrapContentHeight().defaultMinSize(minHeight = 32.dp)
                else Modifier.height(32.dp)
            )
            .wrapContentWidth()
            .then(
                if (isDragging) Modifier else Modifier
            ),
        shape = RoundedCornerShape(12.dp),
        // Neutral M3 container (anti-slop: containers are theme tokens,
        // never tinted with the group's accent); the group color remains
        // on the name, badge, expand icon and dividers - its identity.
        color = Color.Transparent,
        border = androidx.compose.foundation.BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline),
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .wrapContentWidth()
                .then(if (expanded) Modifier.wrapContentHeight() else Modifier.fillMaxHeight())
                .clickable(
                    enabled = true,
                    onClick = {
                        onGroupClick?.invoke(group.groupId)
                    }
                )
                  .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Collapse/Expand icon
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = stringResource(if (expanded) R.string.collapse else R.string.expand),
                tint = Color(group.color),
                modifier = Modifier.size(20.dp)
            )

            if (!expanded) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val key = remember(group.groupId) {
                    com.prirai.android.nira.browser.tabs.tree.TabTreeController.getInstance(ctx).folderIcon(group.groupId)
                }
                Icon(
                    imageVector = if (key.isEmpty()) Icons.Default.Folder
                    else com.prirai.android.nira.browser.profile.ProfileIcons.iconFor(key),
                    contentDescription = null,
                    tint = Color(group.color),
                    modifier = Modifier.size(16.dp)
                )
            }

            // Group name - use onSurface color when dragging, no ellipsis
            Text(
                text = group.groupName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                color = if (isDragging) MaterialTheme.colorScheme.onSurface else Color(group.color)
            )

            // Tab count badge
            Surface(
                shape = CircleShape,
                color = Color(group.color).copy(alpha = 0.3f)
            ) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .defaultMinSize(minWidth = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "${group.tabs.size}",
                        style = MaterialTheme.typography.labelSmallEmphasized,
                        color = Color(group.color)
                    )
                }
            }

            if (expanded) {
                // Show tab pills in group with dividers
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    group.tabs.forEachIndexed { index, tab ->
                        // Key each pill by tab id so its remembered state (drag offset,
                        // BringIntoViewRequester) travels with the tab across insertions
                        // and removals instead of being reused by whichever tab now sits
                        // in the same slot. Without this, closing a tab caused the next
                        // pill to inherit the closed pill's transient state and disappear.
                        key(tab.id) {

                            // Wrap SwipeableTabPill with draggable and drop target for individual tab reordering
                            val isTabSelected = selectedTabId == tab.id
                            val bringIntoViewRequester = remember { BringIntoViewRequester() }
                            LaunchedEffect(isTabSelected) {
                                if (isTabSelected) {
                                    bringIntoViewRequester.bringIntoView()
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .draggableItem(
                                        itemType = DraggableItemType.Tab(tab.id),
                                        coordinator = coordinator
                                    )
                                    .bringIntoViewRequester(bringIntoViewRequester)
                                    .dropTarget(
                                        id = tab.id,
                                        type = DropTargetType.TAB,
                                        coordinator = coordinator,
                                        metadata = mapOf(
                                            "tabId" to tab.id,
                                            "groupId" to group.groupId,
                                            "isInGroup" to true
                                        )
                                    )
                            ) {
                                SwipeableTabPill(
                                    tab = tab,
                                    isSelected = isTabSelected,
                                    groupColor = group.color,
                                    onTabClick = { onTabClick(tab.id) },
                                    onTabClose = { onTabClose(tab.id) },
                                    onShowMenu = {
                                        menuTab = tab
                                        showTabMenu = true
                                    },
                                    modifier = Modifier.alpha(
                                        if (!isTabSelected && tab.engineState.engineSession == null && tab.content.url.isNotBlank()) 0.55f else 1f
                                    ),
                                    swipeThreshold = 40f
                                )
                            }
                        }
                    }

                    // Add tab button
                    IconButton(
                        onClick = {
                            // Create new tab and add to this group. Default-profile
                            // groups now carry contextId == null (shared with
                            // custom tabs' Gecko partition).
                            viewModel.createNewTabInGroup(group.groupId, group.contextId)
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(R.string.add_tab_to_group),
                            tint = Color(group.color),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }

    // Show tab menu when triggered
    if (showTabMenu && menuTab != null) {
        ShowTabMenu(
            tab = menuTab!!,
            isInGroup = true,
            onDismiss = {
                showTabMenu = false
                menuTab = null
            },
            viewModel = viewModel,
            scope = rememberCoroutineScope()
        )
    }
}

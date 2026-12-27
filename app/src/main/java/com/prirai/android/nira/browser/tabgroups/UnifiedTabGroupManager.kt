package com.prirai.android.nira.browser.tabgroups

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import androidx.core.net.toUri

/**
 * Unified Tab Group Manager - Single source of truth for all tab grouping operations.
 * Synchronizes between tab bar and tab sheet automatically.
 * 
 * Best Practices:
 * - Single Responsibility: Manages groups and their persistence
 * - Observer Pattern: UI components observe changes via StateFlow
 * - Immutable Data: Groups are immutable, changes create new instances
 * - Thread Safety: All DB operations on IO dispatcher
 * - Lifecycle Aware: Cleanup methods for memory management
 */
class UnifiedTabGroupManager private constructor(private val context: Context) {

    private val database = TabGroupDatabase.getInstance(context)
    private val dao = database.tabGroupDao()
    private val scope = CoroutineScope(Dispatchers.IO)

    // In-memory cache of groups for fast access.
    //
    // Writes come from suspend fns dispatched to Dispatchers.IO (createGroup,
    // addTabToGroup, loadGroupsFromDatabase, etc.). Reads come from the Main
    // thread via Compose recomposition in ComposeTabBarWithProfileSwitcher,
    // awesomebar providers, and callers inside TabsBottomSheetFragment /
    // TabSearchFragment.
    //
    // A plain HashMap here is a cross-thread race: structural mutation on IO
    // concurrent with iteration on Main can throw ConcurrentModificationException
    // or return corrupt reads. ConcurrentHashMap gives weakly-consistent
    // iterators and lock-free reads, which is exactly what the read paths need
    // (they only ever snapshot values and sort/filter).
    private val groupsCache = ConcurrentHashMap<String, TabGroupData>()

    // Map tab ID to group ID for quick lookup. Same cross-thread access
    // pattern as groupsCache, so same reasoning applies.
    private val tabToGroupMap = ConcurrentHashMap<String, String>()

    /**
     * Serializes every membership mutation. Groups enforce single membership
     * (a tab belongs to at most one group), but the check-then-act sequences in
     * createGroup/addTabToGroup raced when two coroutines (auto-grouping
     * middleware, drag-and-drop, tab-bar "+" button) mutated the same tab
     * concurrently — both passed the "already grouped?" check and the tab
     * ended up in two groups, rendering as two pills that highlighted and
     * closed together. Every mutating public function takes this mutex and
     * delegates to its `*Locked` body; the `*Locked` variants assume the mutex
     * is held and may call each other (Mutex is NOT reentrant, so only the
     * public wrappers acquire it).
     */
    private val membershipMutex = Mutex()

    // State flows for reactive UI updates
    private val _groupsState = MutableStateFlow<List<TabGroupData>>(emptyList())
    val groupsState: StateFlow<List<TabGroupData>> = _groupsState.asStateFlow()

    // Event flow for fine-grained updates (e.g., single group changed)
    private val _groupEvents = MutableSharedFlow<GroupEvent>(replay = 0)
    val groupEvents: SharedFlow<GroupEvent> = _groupEvents.asSharedFlow()

    companion object {
        private val AVAILABLE_COLORS = listOf(
            0xFFE57373.toInt(), // Red
            0xFF81C784.toInt(), // Green
            0xFF64B5F6.toInt(), // Blue
            0xFFFFB74D.toInt(), // Orange
            0xFFBA68C8.toInt(), // Purple
            0xFFF06292.toInt(), // Pink
            0xFF4DD0E1.toInt(), // Cyan
            0xFFFFF176.toInt()  // Yellow
        )

        /**
         * The color a new group wears: the first palette entry no active
         * group uses yet, falling back to a positional pick when the
         * palette is exhausted. Deterministic - two groups created in a
         * row always get different colors, instead of the old
         * [AVAILABLE_COLORS.random] which could hand both the same one.
         */
        private fun nextAvailableColor(existingGroups: List<TabGroupData>): Int {
            val used = existingGroups.map { it.color }.toSet()
            AVAILABLE_COLORS.firstOrNull { it !in used }?.let { return it }
            return AVAILABLE_COLORS[existingGroups.size % AVAILABLE_COLORS.size]
        }

        @Volatile
        private var instance: UnifiedTabGroupManager? = null

        fun getInstance(context: Context): UnifiedTabGroupManager {
            return instance ?: synchronized(this) {
                instance ?: UnifiedTabGroupManager(context.applicationContext).also { 
                    instance = it
                    it.initialize()
                }
            }
        }
    }

    private fun initialize() {
        scope.launch {
            loadGroupsFromDatabase()
            // Groups with null contextId are now valid - they represent the
            // default profile which shares Gecko's default partition with
            // custom tabs. The inverse migration
            // (DefaultProfileTabMigration) handles flipping legacy
            // "profile_default" rows back to null on first launch of this
            // release.
        }
    }

    private suspend fun loadGroupsFromDatabase() = membershipMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                val groups = dao.getAllActiveGroups().first()
                val groupDataList = mutableListOf<TabGroupData>()

                for (dbGroup in groups) {
                    val tabIds = dao.getTabIdsInGroup(dbGroup.id)
                    val groupData = TabGroupData(
                        id = dbGroup.id,
                        name = dbGroup.name,
                        color = parseColor(dbGroup.color),
                        tabIds = tabIds,
                        createdAt = dbGroup.createdAt,
                        isCollapsed = dbGroup.isCollapsed,
                        contextId = dbGroup.contextId
                    )
                    groupDataList.add(groupData)
                }

                // Self-heal duplicated memberships from pre-mutex data: the
                // same tab in two groups rendered as two pills that selected
                // and closed together. Keep the oldest group's membership
                // (stable, matches creation order) and strip the rest from
                // both the loaded model and the database.
                val seenTabs = mutableSetOf<String>()
                val healed = groupDataList
                    .sortedBy { it.createdAt }
                    .map { group ->
                        var changed = false
                        val kept = group.tabIds.filter { tabId ->
                            if (tabId in seenTabs) {
                                runCatching { dao.removeTabFromGroup(tabId, group.id) }
                                changed = true
                                false
                            } else {
                                seenTabs.add(tabId)
                                true
                            }
                        }
                        if (changed) group.copy(tabIds = kept) else group
                    }

                groupsCache.clear()
                tabToGroupMap.clear()

                healed.forEach { groupData ->
                    groupsCache[groupData.id] = groupData
                    groupData.tabIds.forEach { tabId ->
                        tabToGroupMap[tabId] = groupData.id
                    }
                }

                _groupsState.value = healed
            } catch (e: Exception) {
                // Loading groups from Room failed - schema mismatch or DB
                // corruption. Log so the empty tab-group state has an
                // explanation instead of appearing to work fine but with
                // no groups.
                android.util.Log.e("UnifiedTabGroupManager", "Failed to load groups from database", e)
            }
        }
    }

    /**
     * Creates a new group with the specified tabs
     */
    suspend fun createGroup(
        tabIds: List<String>,
        name: String? = null,
        color: Int? = null,
        profileId: String? = null,
        contextId: String? = null
    ): TabGroupData = membershipMutex.withLock {
        withContext(Dispatchers.IO) {
            if (tabIds.isEmpty()) {
                throw IllegalArgumentException("Cannot create group with no tabs")
            }

            // Remove tabs from existing groups first
            tabIds.forEach { tabId ->
                removeTabFromGroupLocked(tabId, notifyChange = false)
            }

        val groupId = UUID.randomUUID().toString()
        val groupName = name ?: ""
        val groupColor = color ?: nextAvailableColor(groupsCache.values.toList())
        val now = System.currentTimeMillis()

        // Create database entity
        val group = TabGroup(
            id = groupId,
            name = groupName,
            color = colorToString(groupColor),
            createdAt = now,
            isActive = true,
            contextId = contextId
        )

        dao.insertGroup(group)

        // Add tab associations
        tabIds.forEachIndexed { index, tabId ->
            val member = TabGroupMember(
                tabId = tabId,
                groupId = groupId,
                position = index
            )
            dao.insertTabGroupMember(member)
        }

        val groupData = TabGroupData(
            id = groupId,
            name = groupName,
            color = groupColor,
            tabIds = tabIds,
            createdAt = now,
            contextId = contextId
        )

        // Update cache
        groupsCache[groupId] = groupData
        tabIds.forEach { tabId ->
            tabToGroupMap[tabId] = groupId
        }

        emitStateUpdate()
        _groupEvents.emit(GroupEvent.GroupCreated(groupData))

        groupData
        }
    }

    /**
     * Adds a tab to an existing group
     */
    suspend fun addTabToGroup(
        tabId: String,
        groupId: String,
        position: Int? = null,
        notifyChange: Boolean = true
    ): Boolean = membershipMutex.withLock {
        withContext(Dispatchers.IO) {
            addTabToGroupLocked(tabId, groupId, position, notifyChange)
        }
    }

    /**
     * Membership mutation; caller must hold [membershipMutex].
     */
    private suspend fun addTabToGroupLocked(
        tabId: String,
        groupId: String,
        position: Int? = null,
        notifyChange: Boolean = true
    ): Boolean = withContext(Dispatchers.IO) {
        val group = groupsCache[groupId] ?: return@withContext false

        // Check if tab is already in this group
        if (group.tabIds.contains(tabId)) {
            return@withContext true
        }

        // Remove from other groups first
        removeTabFromGroupLocked(tabId, notifyChange = false)

        val insertPosition = position ?: group.tabIds.size
        val newTabIds = group.tabIds.toMutableList().apply {
            add(insertPosition.coerceIn(0, size), tabId)
        }

        // Update database
        val member = TabGroupMember(
            tabId = tabId,
            groupId = groupId,
            position = insertPosition
        )
        dao.insertTabGroupMember(member)

        // Update cache
        val updatedGroup = group.copy(tabIds = newTabIds)
        groupsCache[groupId] = updatedGroup
        tabToGroupMap[tabId] = groupId

        if (notifyChange) {
            emitStateUpdate()
            _groupEvents.emit(GroupEvent.TabAddedToGroup(tabId, groupId))
        }

        true
    }

    /**
     * Removes a tab from its group
     */
    suspend fun removeTabFromGroup(
        tabId: String,
        notifyChange: Boolean = true
    ): Boolean = membershipMutex.withLock {
        withContext(Dispatchers.IO) {
            removeTabFromGroupLocked(tabId, notifyChange)
        }
    }

    /**
     * Membership mutation; caller must hold [membershipMutex].
     */
    private suspend fun removeTabFromGroupLocked(
        tabId: String,
        notifyChange: Boolean = true
    ): Boolean = withContext(Dispatchers.IO) {
        val groupId = tabToGroupMap[tabId] ?: return@withContext false
        val group = groupsCache[groupId] ?: return@withContext false

        // Remove from database
        dao.removeTabFromGroup(tabId, groupId)

        // Update cache
        val newTabIds = group.tabIds - tabId
        tabToGroupMap.remove(tabId)

        if (newTabIds.isEmpty()) {
            // Delete empty group
            deleteGroupLocked(groupId, notifyChange = false)
        } else {
            val updatedGroup = group.copy(tabIds = newTabIds)
            groupsCache[groupId] = updatedGroup
        }

        if (notifyChange) {
            emitStateUpdate()
            _groupEvents.emit(GroupEvent.TabRemovedFromGroup(tabId, groupId))
        }

        true
    }

    /**
     * Renames a group
     */
    suspend fun renameGroup(groupId: String, newName: String): Boolean = withContext(Dispatchers.IO) {
        val group = groupsCache[groupId] ?: return@withContext false
        val dbGroup = dao.getGroupById(groupId) ?: return@withContext false

        val updatedDbGroup = dbGroup.copy(name = newName)
        dao.updateGroup(updatedDbGroup)

        val updatedGroup = group.copy(name = newName)
        groupsCache[groupId] = updatedGroup

        emitStateUpdate()
        _groupEvents.emit(GroupEvent.GroupRenamed(groupId, newName))

        true
    }

    /**
     * Changes group color
     */
    suspend fun changeGroupColor(groupId: String, newColor: Int): Boolean = withContext(Dispatchers.IO) {
        val group = groupsCache[groupId] ?: return@withContext false
        val dbGroup = dao.getGroupById(groupId) ?: return@withContext false

        val updatedDbGroup = dbGroup.copy(color = colorToString(newColor))
        dao.updateGroup(updatedDbGroup)

        val updatedGroup = group.copy(color = newColor)
        groupsCache[groupId] = updatedGroup

        emitStateUpdate()
        _groupEvents.emit(GroupEvent.GroupColorChanged(groupId, newColor))

        true
    }

    /**
     * Toggles group collapsed/expanded state
     */
    suspend fun toggleGroupCollapsed(groupId: String): Boolean = withContext(Dispatchers.IO) {
        val group = groupsCache[groupId] ?: return@withContext false
        val dbGroup = dao.getGroupById(groupId) ?: return@withContext false

        val newCollapsedState = !group.isCollapsed
        val updatedDbGroup = dbGroup.copy(isCollapsed = newCollapsedState)
        dao.updateGroup(updatedDbGroup)

        val updatedGroup = group.copy(isCollapsed = newCollapsedState)
        groupsCache[groupId] = updatedGroup

        emitStateUpdate()
        _groupEvents.emit(GroupEvent.GroupCollapsedChanged(groupId, newCollapsedState))

        true
    }

    /**
     * Updates a group with new properties
     */
    suspend fun updateGroup(
        groupId: String,
        name: String? = null,
        color: Int? = null,
        tabIds: List<String>? = null,
        contextId: String? = null
    ): Boolean = membershipMutex.withLock {
        withContext(Dispatchers.IO) { updateGroupLocked(groupId, name, color, tabIds, contextId) }
    }

    /**
     * Membership mutation; caller must hold [membershipMutex].
     */
    private suspend fun updateGroupLocked(
        groupId: String,
        name: String? = null,
        color: Int? = null,
        tabIds: List<String>? = null,
        contextId: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val group = groupsCache[groupId] ?: return@withContext false
        val dbGroup = dao.getGroupById(groupId) ?: return@withContext false

        val updatedName = name ?: group.name
        val updatedColor = color ?: group.color
        val updatedTabIds = tabIds ?: group.tabIds
        val updatedContextId = contextId ?: group.contextId

        // Update database
        val updatedDbGroup = dbGroup.copy(
            name = updatedName,
            color = colorToString(updatedColor),
            contextId = updatedContextId
        )
        dao.updateGroup(updatedDbGroup)

        // Update tab associations if changed
        if (tabIds != null) {
            dao.removeAllTabsFromGroup(groupId)
            tabIds.forEachIndexed { index, tabId ->
                val member = TabGroupMember(
                    tabId = tabId,
                    groupId = groupId,
                    position = index
                )
                dao.insertTabGroupMember(member)
            }
        }

        // Update cache
        val updatedGroup = group.copy(
            name = updatedName,
            color = updatedColor,
            tabIds = updatedTabIds,
            contextId = updatedContextId
        )
        groupsCache[groupId] = updatedGroup

        // Update tab to group map
        if (tabIds != null) {
            group.tabIds.forEach { tabToGroupMap.remove(it) }
            updatedTabIds.forEach { tabToGroupMap[it] = groupId }
        }

        emitStateUpdate()
        _groupEvents.emit(GroupEvent.GroupUpdated(groupId))

        true
    }

    /**
     * Deletes a group (ungroups all tabs)
     */
    suspend fun deleteGroup(groupId: String, notifyChange: Boolean = true): Boolean =
        membershipMutex.withLock {
            withContext(Dispatchers.IO) { deleteGroupLocked(groupId, notifyChange) }
        }

    /**
     * Membership mutation; caller must hold [membershipMutex].
     */
    private suspend fun deleteGroupLocked(groupId: String, notifyChange: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        val group = groupsCache[groupId] ?: return@withContext false

        // Remove all tab associations
        dao.removeAllTabsFromGroup(groupId)
        dao.markGroupAsInactive(groupId)

        // Update cache
        group.tabIds.forEach { tabId ->
            tabToGroupMap.remove(tabId)
        }
        groupsCache.remove(groupId)

        if (notifyChange) {
            emitStateUpdate()
            _groupEvents.emit(GroupEvent.GroupDeleted(groupId))
        }

        true
    }

    /** Color the next created group would get. */
    fun suggestColor(): Int = nextAvailableColor(groupsCache.values.toList())

    /** A folder created by the tab tree together with the tabs it holds. */
    data class NewGroup(val id: String, val name: String, val color: Int, val contextId: String?)

    /**
     * Applies a whole tab-tree layout atomically: exact membership (and inner order) for every group in
     * [memberships], creation of [created] groups, and deletion of groups left empty. A single event is
     * emitted at the end, and only when something changed, so listeners never see a half-applied move.
     */
    suspend fun applyLayout(
        memberships: Map<String, List<String>>,
        created: List<NewGroup> = emptyList(),
    ): Boolean = membershipMutex.withLock {
        withContext(Dispatchers.IO) {
            var changed = false
            val now = System.currentTimeMillis()
            created.forEach { new ->
                if (groupsCache.containsKey(new.id)) return@forEach
                dao.insertGroup(
                    TabGroup(
                        id = new.id,
                        name = new.name,
                        color = colorToString(new.color),
                        createdAt = now,
                        isActive = true,
                        contextId = new.contextId,
                    )
                )
                groupsCache[new.id] = TabGroupData(new.id, new.name, new.color, emptyList(), now, contextId = new.contextId)
                changed = true
            }
            memberships.forEach { (groupId, tabIds) ->
                val group = groupsCache[groupId] ?: return@forEach
                if (tabIds.isEmpty()) {
                    deleteGroupLocked(groupId, notifyChange = false)
                    changed = true
                } else if (group.tabIds != tabIds) {
                    dao.removeAllTabsFromGroup(groupId)
                    tabIds.forEachIndexed { index, tabId ->
                        dao.insertTabGroupMember(TabGroupMember(tabId = tabId, groupId = groupId, position = index))
                    }
                    groupsCache[groupId] = group.copy(tabIds = tabIds)
                    changed = true
                }
            }
            if (changed) {
                tabToGroupMap.clear()
                groupsCache.values.forEach { g -> g.tabIds.forEach { tabToGroupMap[it] = g.id } }
                emitStateUpdate()
                _groupEvents.emit(GroupEvent.GroupUpdated(memberships.keys.firstOrNull() ?: ""))
            }
            changed
        }
    }

    /**
     * Gets the group containing the specified tab
     */
    fun getGroupForTab(tabId: String): TabGroupData? {
        val groupId = tabToGroupMap[tabId] ?: return null
        return groupsCache[groupId]
    }

    /**
     * Gets a group by ID
     */
    fun getGroup(groupId: String): TabGroupData? {
        return groupsCache[groupId]
    }

    /**
     * Gets all groups
     */
    fun getAllGroups(): List<TabGroupData> {
        return groupsCache.values.sortedBy { it.createdAt }
    }

    /**
     * Checks if a tab is in any group
     */
    fun isTabGrouped(tabId: String): Boolean {
        return tabToGroupMap.containsKey(tabId)
    }


    /**
     * Merges two groups together
     */
    suspend fun mergeGroups(sourceGroupId: String, targetGroupId: String): Boolean =
        membershipMutex.withLock {
            if (sourceGroupId == targetGroupId) return@withLock false

            val sourceGroup = groupsCache[sourceGroupId] ?: return@withLock false

            withContext(Dispatchers.IO) {
            // Add all tabs from source to target without individual notifications
            sourceGroup.tabIds.forEach { tabId ->
                val member = TabGroupMember(
                    tabId = tabId,
                    groupId = targetGroupId,
                    position = groupsCache[targetGroupId]?.tabIds?.size ?: 0
                )
                dao.insertTabGroupMember(member)
                tabToGroupMap[tabId] = targetGroupId
            }

            // Delete source group from database
            dao.removeAllTabsFromGroup(sourceGroupId)
            dao.markGroupAsInactive(sourceGroupId)
            groupsCache.remove(sourceGroupId)

            // Update target group cache
            val targetGroup = groupsCache[targetGroupId]
            if (targetGroup != null) {
                val newTabIds = targetGroup.tabIds + sourceGroup.tabIds
                groupsCache[targetGroupId] = targetGroup.copy(tabIds = newTabIds)
            }

            emitStateUpdate()
            _groupEvents.emit(GroupEvent.GroupsMerged(sourceGroupId, targetGroupId))

            }
            true
        }

    /**
     * Handles tab closure - removes from group
     */
    suspend fun onTabClosed(tabId: String) {
        removeTabFromGroup(tabId)
    }

    /**
     * Clears all groups
     */
    suspend fun clearAllGroups() = membershipMutex.withLock {
        withContext(Dispatchers.IO) {
            val groupIds = groupsCache.keys.toList()
            groupIds.forEach { groupId ->
                deleteGroupLocked(groupId, notifyChange = false)
            }
            emitStateUpdate()
            _groupEvents.emit(GroupEvent.AllGroupsCleared)
        }
    }

    /**
     * Handles new tab creation from a link in another tab.
     *
     * This method automatically groups tabs opened from links to maintain browsing context.
     * It works for both same-domain and cross-domain links, creating or extending groups
     * to keep related tabs together.
     *
     * Grouping behavior:
     * - If source tab is already in a group → adds new tab to that group
     * - If source tab is not in a group → creates new group for both tabs
     * - Skips system URLs (about:, chrome:) which should not be grouped
     *
     * This is typically called by TabGroupMiddleware when it detects a tab was
     * opened from a link in another tab (via context menu, middle-click, etc.)
     *
     * Thread safety:
     * - Runs on IO dispatcher via withContext
     * - Safe to call from any thread
     *
     * @param newTabId ID of the newly created tab
     * @param newTabUrl URL being loaded in the new tab
     * @param sourceTabId ID of the tab the link was opened from (null if unknown)
     * @param sourceTabUrl URL of the source tab (null if unknown)
     */
    suspend fun handleNewTabFromLink(
        newTabId: String,
        newTabUrl: String,
        sourceTabId: String?,
        sourceTabUrl: String?,
        contextId: String? = null
    ) = withContext(Dispatchers.IO) {
        // Only proceed if we have source information
        if (sourceTabId == null || sourceTabUrl == null) {
            return@withContext
        }

        // Skip system URLs
        if (newTabUrl.startsWith("about:") || newTabUrl.startsWith("chrome:")) {
            return@withContext
        }

        // Get the source tab's group
        val sourceGroupId = tabToGroupMap[sourceTabId]

        if (sourceGroupId != null) {
            // Add new tab to the same group as source
            addTabToGroup(newTabId, sourceGroupId)
            // Repairs groups created without a contextId, which non-default profiles hide.
            if (contextId != null && groupsCache[sourceGroupId]?.contextId != contextId) {
                updateGroup(sourceGroupId, contextId = contextId)
            }
        }
        // An ungrouped source needs no group: the tab tree nests the new tab under its opener.
    }

    /**
     * Extract domain from URL for comparison
     */
    private fun extractDomain(url: String): String {
        return try {
            url.toUri().host?.replace("www.", "") ?: "unknown"
        } catch (e: Exception) {
            "unknown"
        }
    }

    private suspend fun emitStateUpdate() {
        _groupsState.value = groupsCache.values.sortedBy { it.createdAt }
    }

    private fun parseColor(colorString: String): Int {
        return com.prirai.android.nira.theme.ColorConstants.TabGroups.parseColor(colorString)
    }

    private fun colorToString(color: Int): String {
        return com.prirai.android.nira.theme.ColorConstants.TabGroups.getColorName(color)
    }
}

/**
 * Immutable data class representing a tab group
 */
data class TabGroupData(
    val id: String,
    val name: String,
    val color: Int,
    val tabIds: List<String>,
    val createdAt: Long,
    val isCollapsed: Boolean = false,
    val contextId: String? = null
) {
    val tabCount: Int get() = tabIds.size
    val isEmpty: Boolean get() = tabIds.isEmpty()
    val isNotEmpty: Boolean get() = tabIds.isNotEmpty()
}

/**
 * Events emitted when groups change
 */
sealed class GroupEvent {
    data class GroupCreated(val group: TabGroupData) : GroupEvent()
    data class GroupDeleted(val groupId: String) : GroupEvent()
    data class GroupRenamed(val groupId: String, val newName: String) : GroupEvent()
    data class GroupColorChanged(val groupId: String, val newColor: Int) : GroupEvent()
    data class GroupCollapsedChanged(val groupId: String, val isCollapsed: Boolean) : GroupEvent()
    data class GroupUpdated(val groupId: String) : GroupEvent()
    data class TabAddedToGroup(val tabId: String, val groupId: String) : GroupEvent()
    data class TabRemovedFromGroup(val tabId: String, val groupId: String) : GroupEvent()
    data class GroupsMerged(val sourceGroupId: String, val targetGroupId: String) : GroupEvent()
    object AllGroupsCleared : GroupEvent()
}

package com.prirai.android.nira.browser.tabs.tree

import android.content.Context
import com.prirai.android.nira.browser.profile.BrowserProfile
import com.prirai.android.nira.browser.tabgroups.UnifiedTabGroupManager
import com.prirai.android.nira.browser.tabs.compose.TabOrderManager
import com.prirai.android.nira.browser.tabs.compose.UnifiedTabOrder
import com.prirai.android.nira.browser.tabs.compose.UnifiedTabOrder.OrderItem
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mozilla.components.browser.state.state.TabSessionState
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Owns the tab tree: parent links and fold state (persisted per profile) and every structural edit.
 * Folder membership and top-level order still live in [TabOrderManager] / [UnifiedTabGroupManager]; each edit
 * is computed on the pure [TabTree] model and written back through [persist] in one pass.
 */
class TabTreeController private constructor(context: Context) {

    data class State(val parents: Map<String, String>, val collapsed: Set<String>)

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("tab_tree", Context.MODE_PRIVATE)
    private val groupManager = UnifiedTabGroupManager.getInstance(app)
    private val orderManager = TabOrderManager.getInstance(app, groupManager)
    private val mutex = Mutex()
    private val cache = HashMap<String, State>()

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    fun state(profileId: String): State = synchronized(cache) {
        cache.getOrPut(profileId) { load(profileId) }
    }

    private fun load(profileId: String): State {
        val parents = runCatching {
            val obj = JSONObject(prefs.getString("parents_$profileId", "{}") ?: "{}")
            obj.keys().asSequence().associateWith { obj.getString(it) }
        }.getOrDefault(emptyMap())
        val collapsed = runCatching {
            val arr = JSONArray(prefs.getString("collapsed_$profileId", "[]") ?: "[]")
            (0 until arr.length()).map { arr.getString(it) }.toSet()
        }.getOrDefault(emptySet())
        return State(parents, collapsed)
    }

    private fun store(profileId: String, state: State) {
        synchronized(cache) { cache[profileId] = state }
        prefs.edit()
            .putString("parents_$profileId", JSONObject(state.parents as Map<*, *>).toString())
            .putString("collapsed_$profileId", JSONArray(state.collapsed.toList()).toString())
            .apply()
        _version.value++
    }

    private fun contextId(profileId: String) = BrowserProfile.contextIdFor(profileId, isPrivate = profileId == "private")

    private suspend fun currentOrder(profileId: String): UnifiedTabOrder =
        orderManager.currentOrder.value?.takeIf { it.profileId == profileId } ?: orderManager.loadOrder(profileId)

    /** Writes [items] as the new order and group layout, and the parents map. */
    private suspend fun persist(
        profileId: String,
        old: UnifiedTabOrder,
        items: List<Flat>,
        folders: Map<String, OrderItem.TabGroup>,
        parents: Map<String, String>,
    ) {
        val order = TabTree.toOrder(profileId, items, folders)
        orderManager.saveOrder(order)
        val groups = order.primaryOrder.filterIsInstance<OrderItem.TabGroup>()
        val known = groupManager.getAllGroups().map { it.id }.toSet()
        val created = groups.filter { it.groupId !in known }
            .map { UnifiedTabGroupManager.NewGroup(it.groupId, it.groupName, it.color, contextId(profileId)) }
        val memberships = groups.associate { it.groupId to it.tabIds } +
            old.primaryOrder.filterIsInstance<OrderItem.TabGroup>()
                .filter { o -> groups.none { it.groupId == o.groupId } }
                .associate { it.groupId to emptyList() }
        groupManager.applyLayout(memberships, created)
        val live = items.filterIsInstance<Flat.Tab>().map { it.id }.toSet()
        val st = state(profileId)
        store(profileId, st.copy(parents = parents.filterKeys { it in live }))
    }

    /** Aligns order, folders and parents with the live tabs. Returns true when the order changed. */
    suspend fun sync(profileId: String, tabs: List<TabSessionState>): Boolean = mutex.withLock {
        withContext(NonCancellable) {
            val old = currentOrder(profileId)
            val layout = TabTree.flatten(old, tabs.map { it.id })
            val st = state(profileId)
            val byId = tabs.associateBy { it.id }
            val rec = TabTree.reconcile(layout.items, st.parents) { byId[it]?.parentId }
            val order = TabTree.toOrder(profileId, rec.items, layout.folders)
            val orderChanged = order.primaryOrder != old.primaryOrder
            val parentsChanged = rec.parents != st.parents
            val live = byId.keys
            if (orderChanged) {
                persist(profileId, old, rec.items, layout.folders, rec.parents)
            } else if (parentsChanged || st.collapsed.any { it !in live }) {
                store(profileId, State(rec.parents, st.collapsed.filter { it in live }.toSet()))
            }
            orderChanged
        }
    }

    private suspend fun edit(
        profileId: String,
        liveIds: List<String>,
        op: (TreeLayout, Map<String, String>) -> TabTree.Moved?,
    ): Boolean = mutex.withLock {
        withContext(NonCancellable) {
            val old = currentOrder(profileId)
            val layout = TabTree.flatten(old, liveIds)
            val moved = op(layout, state(profileId).parents) ?: return@withContext false
            persist(profileId, old, moved.items, layout.folders, moved.parents)
            true
        }
    }

    suspend fun move(profileId: String, liveIds: List<String>, moving: Collection<String>, target: DropTarget): Boolean =
        edit(profileId, liveIds) { layout, parents -> TabTree.move(layout.items, parents, moving, target) }

    suspend fun sort(profileId: String, liveIds: List<String>, cmp: Comparator<String>, keepTree: Boolean): Boolean =
        edit(profileId, liveIds) { layout, parents -> TabTree.sorted(layout.items, parents, cmp, keepTree) }

    suspend fun moveFolder(profileId: String, liveIds: List<String>, groupId: String, target: DropTarget): Boolean =
        edit(profileId, liveIds) { layout, parents -> TabTree.moveFolder(layout.items, parents, groupId, target) }

    /** Moves the tab (and its subtree) out to the level of its parent, right after it. */
    suspend fun detach(profileId: String, liveIds: List<String>, tabId: String): Boolean {
        val parent = state(profileId).parents[tabId].orEmpty()
        if (parent.isEmpty()) return false
        return move(profileId, liveIds, listOf(tabId), DropTarget.After(parent))
    }

    suspend fun wrapInFolder(profileId: String, liveIds: List<String>, tabIds: Collection<String>, name: String = ""): Boolean {
        val groupId = UUID.randomUUID().toString()
        val color = groupManager.suggestColor()
        return mutex.withLock {
            withContext(NonCancellable) {
                val old = currentOrder(profileId)
                val layout = TabTree.flatten(old, liveIds)
                val moved = TabTree.wrapInFolder(layout.items, state(profileId).parents, tabIds, groupId) ?: return@withContext false
                val folders = layout.folders + (groupId to OrderItem.TabGroup(groupId, name, color, true, emptyList()))
                persist(profileId, old, moved.items, folders, moved.parents)
                true
            }
        }
    }

    /** Tabs of [tabId]'s subtree, [tabId] first. */
    fun subtreeOf(profileId: String, liveIds: List<String>, tabId: String): List<String> {
        val layout = TabTree.flatten(orderManager.currentOrder.value?.takeIf { it.profileId == profileId }, liveIds)
        val depths = TabTree.depths(layout.items, state(profileId).parents)
        val i = layout.items.indexOfFirst { it is Flat.Tab && it.id == tabId }
        if (i < 0) return listOf(tabId)
        return (i until TabTree.subtreeEnd(layout.items, depths, i)).map { (layout.items[it] as Flat.Tab).id }
    }

    /** Folder icon key from [com.prirai.android.nira.browser.profile.ProfileIcons], or "" for the default folder icon. */
    fun folderIcon(groupId: String): String = prefs.getString("folder_icon_$groupId", "") ?: ""

    fun setFolderIcon(groupId: String, key: String) {
        prefs.edit().putString("folder_icon_$groupId", key).apply()
        _version.value++
    }

    fun toggleCollapsed(profileId: String, tabId: String) {
        val st = state(profileId)
        store(profileId, st.copy(collapsed = if (tabId in st.collapsed) st.collapsed - tabId else st.collapsed + tabId))
    }

    fun setCollapsed(profileId: String, tabIds: Collection<String>, collapsed: Boolean) {
        val st = state(profileId)
        store(profileId, st.copy(collapsed = if (collapsed) st.collapsed + tabIds else st.collapsed - tabIds.toSet()))
    }

    /** Unfolds every ancestor of [tabId] so it is visible. */
    fun reveal(profileId: String, tabId: String) {
        val st = state(profileId)
        val ancestors = TabTree.ancestorsOf(emptyList(), st.parents, tabId).toSet()
        if (ancestors.any { it in st.collapsed }) store(profileId, st.copy(collapsed = st.collapsed - ancestors))
    }

    companion object {
        @Volatile private var instance: TabTreeController? = null

        fun getInstance(context: Context): TabTreeController =
            instance ?: synchronized(this) {
                instance ?: TabTreeController(context.applicationContext).also { instance = it }
            }
    }
}

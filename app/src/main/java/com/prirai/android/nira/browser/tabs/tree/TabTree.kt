package com.prirai.android.nira.browser.tabs.tree

import com.prirai.android.nira.browser.tabs.compose.UnifiedTabOrder
import com.prirai.android.nira.browser.tabs.compose.UnifiedTabOrder.OrderItem

/**
 * Pure tab-tree model (no Android dependencies).
 *
 * The persisted [UnifiedTabOrder] is flattened to a single list where a folder is a [Flat.Folder] entry
 * followed by its tabs, and nesting between tabs is a separate `parents` map (child -> parent, "" = root).
 * A child's depth is derived while walking the list: a tab is nested only when its parent is on the stack
 * of ancestors of the previous entry, i.e. every subtree is contiguous. All edits keep that invariant and
 * [reconcile] repairs anything that external code (tab bar drags, new tabs) broke.
 */
sealed interface Flat {
    data class Folder(val groupId: String) : Flat
    data class Tab(val id: String, val container: String?) : Flat
}

sealed interface DropTarget {
    data class Before(val tabId: String) : DropTarget
    data class After(val tabId: String) : DropTarget
    data class Into(val tabId: String) : DropTarget
    data class BeforeFolder(val groupId: String) : DropTarget
    data class AfterFolder(val groupId: String) : DropTarget
    data class IntoFolder(val groupId: String, val atStart: Boolean) : DropTarget
    data object RootEnd : DropTarget
}

class TreeLayout(
    val items: List<Flat>,
    val parents: Map<String, String>,
    val folders: Map<String, OrderItem.TabGroup>,
)

object TabTree {

    const val ROOT = ""

    fun flatten(order: UnifiedTabOrder?, liveIds: List<String>): TreeLayout {
        val items = mutableListOf<Flat>()
        val folders = mutableMapOf<String, OrderItem.TabGroup>()
        val seen = mutableSetOf<String>()
        val live = liveIds.toSet()
        order?.primaryOrder?.forEach { item ->
            when (item) {
                is OrderItem.SingleTab -> if (item.tabId in live && seen.add(item.tabId)) {
                    items += Flat.Tab(item.tabId, null)
                }
                is OrderItem.TabGroup -> {
                    val ids = item.tabIds.filter { it in live && seen.add(it) }
                    if (ids.isNotEmpty()) {
                        items += Flat.Folder(item.groupId)
                        folders[item.groupId] = item
                        ids.forEach { items += Flat.Tab(it, item.groupId) }
                    }
                }
            }
        }
        liveIds.forEach { if (seen.add(it)) items += Flat.Tab(it, null) }
        return TreeLayout(items, emptyMap(), folders)
    }

    fun toOrder(
        profileId: String,
        items: List<Flat>,
        folders: Map<String, OrderItem.TabGroup>,
    ): UnifiedTabOrder {
        val out = mutableListOf<OrderItem>()
        var open: String? = null
        var buffer = mutableListOf<String>()
        fun close() {
            val id = open ?: return
            val meta = folders[id]
            if (meta != null && buffer.isNotEmpty()) out += meta.copy(tabIds = buffer.toList())
            open = null
            buffer = mutableListOf()
        }
        items.forEach { item ->
            when (item) {
                is Flat.Folder -> {
                    close()
                    open = item.groupId
                }
                is Flat.Tab -> {
                    if (item.container != null && item.container == open) {
                        buffer += item.id
                    } else {
                        if (item.container != open) close()
                        out += OrderItem.SingleTab(item.id)
                    }
                }
            }
        }
        close()
        return UnifiedTabOrder(profileId, out)
    }

    /** Depth of every entry; folders and container changes reset the ancestor stack. */
    fun depths(items: List<Flat>, parents: Map<String, String>): IntArray {
        val depths = IntArray(items.size)
        val stack = ArrayList<String>()
        var container: String? = null
        items.forEachIndexed { i, item ->
            when (item) {
                is Flat.Folder -> {
                    stack.clear()
                    container = item.groupId
                }
                is Flat.Tab -> {
                    if (item.container != container) {
                        stack.clear()
                        container = item.container
                    }
                    val parent = parents[item.id].orEmpty()
                    if (parent.isEmpty()) {
                        stack.clear()
                    } else {
                        while (stack.isNotEmpty() && stack.last() != parent) stack.removeAt(stack.lastIndex)
                    }
                    depths[i] = stack.size
                    stack += item.id
                }
            }
        }
        return depths
    }

    fun subtreeEnd(items: List<Flat>, depths: IntArray, index: Int): Int {
        var j = index + 1
        while (j < items.size && items[j] is Flat.Tab && depths[j] > depths[index]) j++
        return j
    }

    private fun folderEnd(items: List<Flat>, index: Int): Int {
        val id = (items[index] as Flat.Folder).groupId
        var j = index + 1
        while (j < items.size && (items[j] as? Flat.Tab)?.container == id) j++
        return j
    }

    private fun indexOfTab(items: List<Flat>, id: String) = items.indexOfFirst { it is Flat.Tab && it.id == id }

    private fun indexOfFolder(items: List<Flat>, id: String) = items.indexOfFirst { it is Flat.Folder && it.groupId == id }

    class Moved(val items: List<Flat>, val parents: Map<String, String>)

    /**
     * Sorts tabs inside each folder / root run. With [keepTree] siblings are sorted among themselves and
     * every branch stays attached to its parent; otherwise the tabs are sorted flat and un-nested.
     */
    fun sorted(items: List<Flat>, parents: Map<String, String>, cmp: Comparator<String>, keepTree: Boolean): Moved {
        class Node(val id: String) { val kids = mutableListOf<Node>() }
        val depths = depths(items, parents)
        val out = mutableListOf<Flat>()
        val newParents = parents.toMutableMap()
        var i = 0
        while (i < items.size) {
            val first = items[i]
            if (first !is Flat.Tab) { out += first; i++; continue }
            var j = i
            while (j < items.size && items[j].let { it is Flat.Tab && it.container == first.container }) j++
            val container = first.container
            if (!keepTree) {
                (i until j).map { (items[it] as Flat.Tab).id }.sortedWith(cmp).forEach {
                    out += Flat.Tab(it, container)
                    newParents[it] = ROOT
                }
            } else {
                val roots = mutableListOf<Node>()
                val stack = ArrayList<Pair<Int, Node>>()
                for (k in i until j) {
                    val node = Node((items[k] as Flat.Tab).id)
                    while (stack.isNotEmpty() && stack.last().first >= depths[k]) stack.removeAt(stack.size - 1)
                    if (stack.isEmpty()) roots += node else stack.last().second.kids += node
                    stack += depths[k] to node
                }
                fun emit(nodes: List<Node>) {
                    nodes.sortedWith { a, b -> cmp.compare(a.id, b.id) }.forEach {
                        out += Flat.Tab(it.id, container)
                        emit(it.kids)
                    }
                }
                emit(roots)
            }
            i = j
        }
        return Moved(out, newParents)
    }

    /** Moves the subtrees of [moving] to [target]. Returns null when the drop is not allowed. */
    fun move(items: List<Flat>, parents: Map<String, String>, moving: Collection<String>, target: DropTarget): Moved? {
        val depths = depths(items, parents)
        val blockIdx = sortedSetOf<Int>()
        moving.forEach { id ->
            val i = indexOfTab(items, id)
            if (i >= 0) for (k in i until subtreeEnd(items, depths, i)) blockIdx += k
        }
        if (blockIdx.isEmpty()) return null

        var container: String? = null
        var newParent = ROOT
        val insertAt: Int
        when (target) {
            is DropTarget.Before, is DropTarget.After, is DropTarget.Into -> {
                val refId = when (target) {
                    is DropTarget.Before -> target.tabId
                    is DropTarget.After -> target.tabId
                    is DropTarget.Into -> target.tabId
                    else -> return null
                }
                val ref = indexOfTab(items, refId)
                if (ref < 0 || ref in blockIdx) return null
                container = (items[ref] as Flat.Tab).container
                val effParent = if (depths[ref] > 0) parents[refId].orEmpty() else ROOT
                when (target) {
                    is DropTarget.Before -> {
                        insertAt = ref
                        newParent = effParent
                    }
                    is DropTarget.After -> {
                        insertAt = subtreeEnd(items, depths, ref)
                        newParent = effParent
                    }
                    else -> {
                        insertAt = subtreeEnd(items, depths, ref)
                        newParent = refId
                    }
                }
            }
            is DropTarget.BeforeFolder -> {
                val f = indexOfFolder(items, target.groupId)
                if (f < 0) return null
                insertAt = f
            }
            is DropTarget.AfterFolder -> {
                val f = indexOfFolder(items, target.groupId)
                if (f < 0) return null
                insertAt = folderEnd(items, f)
            }
            is DropTarget.IntoFolder -> {
                val f = indexOfFolder(items, target.groupId)
                if (f < 0) return null
                container = target.groupId
                insertAt = if (target.atStart) f + 1 else folderEnd(items, f)
            }
            DropTarget.RootEnd -> insertAt = items.size
        }

        val blockIds = blockIdx.map { (items[it] as Flat.Tab).id }.toSet()
        val block = blockIdx.map { Flat.Tab((items[it] as Flat.Tab).id, container) }
        val rest = items.filterIndexed { i, _ -> i !in blockIdx }
        val restIndex = insertAt - blockIdx.count { it < insertAt }
        val result = rest.toMutableList().apply { addAll(restIndex.coerceIn(0, size), block) }

        val newParents = parents.toMutableMap()
        block.forEach { tab ->
            val parent = parents[tab.id].orEmpty()
            if (parent.isEmpty() || parent !in blockIds) newParents[tab.id] = newParent
        }
        return Moved(result, newParents)
    }

    /** Moves a whole folder (with its tabs) to a root-level position. */
    fun moveFolder(items: List<Flat>, parents: Map<String, String>, groupId: String, target: DropTarget): Moved? {
        val f = indexOfFolder(items, groupId)
        if (f < 0) return null
        val end = folderEnd(items, f)
        val depths = depths(items, parents)
        val insertAt = when (target) {
            is DropTarget.BeforeFolder -> indexOfFolder(items, target.groupId).takeIf { it >= 0 }
            is DropTarget.AfterFolder -> indexOfFolder(items, target.groupId).takeIf { it >= 0 }?.let { folderEnd(items, it) }
            is DropTarget.Before -> indexOfTab(items, target.tabId).takeIf { it >= 0 }
            is DropTarget.After -> indexOfTab(items, target.tabId).takeIf { it >= 0 }?.let { subtreeEnd(items, depths, it) }
            DropTarget.RootEnd -> items.size
            else -> null
        } ?: return null
        if (insertAt in f..end) return null
        val block = items.subList(f, end).toList()
        val rest = items.filterIndexed { i, _ -> i < f || i >= end }
        val restIndex = if (insertAt >= end) insertAt - block.size else insertAt
        return Moved(rest.toMutableList().apply { addAll(restIndex, block) }, parents)
    }

    /** Wraps [tabIds] (and their subtrees) in a new folder placed where the first one was. */
    fun wrapInFolder(items: List<Flat>, parents: Map<String, String>, tabIds: Collection<String>, groupId: String): Moved? {
        val depths = depths(items, parents)
        val blockIdx = sortedSetOf<Int>()
        tabIds.forEach { id ->
            val i = indexOfTab(items, id)
            if (i >= 0) for (k in i until subtreeEnd(items, depths, i)) blockIdx += k
        }
        if (blockIdx.isEmpty()) return null
        val ids = blockIdx.map { (items[it] as Flat.Tab).id }.toSet()
        val block = blockIdx.map { Flat.Tab((items[it] as Flat.Tab).id, groupId) }
        val first = blockIdx.first()
        val rest = items.filterIndexed { i, _ -> i !in blockIdx }
        val at = first - blockIdx.count { it < first }
        val result = rest.toMutableList().apply {
            add(at, Flat.Folder(groupId))
            addAll(at + 1, block)
        }
        val newParents = parents.toMutableMap()
        block.forEach { tab ->
            val parent = parents[tab.id].orEmpty()
            if (parent.isEmpty() || parent !in ids) newParents[tab.id] = ROOT
        }
        return Moved(result, newParents)
    }

    class Reconciled(val items: List<Flat>, val parents: Map<String, String>)

    /**
     * Brings [parents] and [items] in line with the live tabs: drops dead tabs (their children move up to
     * the nearest live ancestor), adopts [openerOf] for tabs not seen before and moves those next to their
     * parent, and unparents anything whose subtree is no longer contiguous.
     */
    fun reconcile(
        items: List<Flat>,
        oldParents: Map<String, String>,
        openerOf: (String) -> String?,
    ): Reconciled {
        val live = items.filterIsInstance<Flat.Tab>().map { it.id }.toSet()
        val resolved = mutableMapOf<String, String>()
        val fresh = mutableSetOf<String>()
        live.forEach { id ->
            var parent = if (id in oldParents) oldParents[id].orEmpty() else {
                fresh += id
                openerOf(id).orEmpty()
            }
            var hops = 0
            while (parent.isNotEmpty() && parent !in live && hops++ < 64) parent = oldParents[parent].orEmpty()
            if (parent == id || parent !in live) parent = ROOT
            resolved[id] = parent
        }

        var current = items
        fresh.filter { resolved[it]!!.isNotEmpty() }.forEach { id ->
            val parentId = resolved.getValue(id)
            val from = indexOfTab(current, id)
            if (from < 0) return@forEach
            val without = current.filterIndexed { i, _ -> i != from }
            val pIdx = indexOfTab(without, parentId)
            if (pIdx < 0) return@forEach
            val dd = depths(without, resolved)
            val end = subtreeEnd(without, dd, pIdx)
            val container = (without[pIdx] as Flat.Tab).container
            current = without.toMutableList().apply { add(end, Flat.Tab(id, container)) }
        }

        val d = depths(current, resolved)
        val fixed = resolved.toMutableMap()
        current.forEachIndexed { i, item ->
            if (item is Flat.Tab && d[i] == 0 && fixed[item.id].orEmpty().isNotEmpty()) fixed[item.id] = ROOT
        }
        return Reconciled(current, fixed)
    }

    fun ancestorsOf(items: List<Flat>, parents: Map<String, String>, tabId: String): List<String> {
        val out = mutableListOf<String>()
        var p = parents[tabId].orEmpty()
        var hops = 0
        while (p.isNotEmpty() && hops++ < 64) {
            out += p
            p = parents[p].orEmpty()
        }
        return out
    }
}

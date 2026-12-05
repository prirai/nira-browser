package com.prirai.android.nira.browser.bookmark.repository

import android.content.Context
import com.prirai.android.nira.browser.bookmark.items.BookmarkFolderItem
import com.prirai.android.nira.browser.bookmark.items.BookmarkItem
import com.prirai.android.nira.browser.bookmark.items.BookmarkSiteItem
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.utils.BookmarkUtils
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import mozilla.components.concept.storage.BookmarkInfo
import mozilla.components.concept.storage.BookmarkNode
import mozilla.components.concept.storage.BookmarkNodeType
import mozilla.components.support.base.log.logger.Logger
import okio.Buffer
import okio.buffer
import okio.source
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory bookmark tree backed by the Application Services Places database
 * (`components.bookmarksStorage`), so bookmarks sync with Firefox accounts in both directions.
 *
 * The tree is edited in place by the UI; [save] reconciles it against Places. The top level
 * is Places' mobile root. Desktop roots (menu, toolbar, other) show up as read-write folders at
 * the end of the top level and are never moved or deleted themselves.
 */
class BookmarkManager private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val legacyFile = File(appContext.getDir("bookmarks", Context.MODE_PRIVATE), "bookmarks.dat")
    val root = BookmarkFolderItem(null, null, -1)
    private val urls: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val lock = Any()
    private val logger = Logger("BookmarkManager")

    private val storage get() = appContext.components.bookmarksStorage

    init {
        initialize()
    }

    companion object {
        private const val PLACES_ROOT = "root________"
        private const val MOBILE_ROOT = "mobile______"
        private val DESKTOP_ROOTS = mapOf(
            "menu________" to "Bookmarks Menu",
            "toolbar_____" to "Bookmarks Toolbar",
            "unfiled_____" to "Other Bookmarks",
        )

        @Volatile
        private var instance: BookmarkManager? = null

        fun getInstance(context: Context): BookmarkManager {
            return instance ?: synchronized(this) {
                instance ?: BookmarkManager(context.applicationContext).also { instance = it }
            }
        }
    }

    /** Reloads the tree from Places (blocking) and imports the pre-Places `bookmarks.dat` once. */
    fun initialize(): Boolean = synchronized(lock) {
        val children = runBlocking(Dispatchers.IO) { loadFromPlaces() } ?: return false
        replaceChildren(children)
        migrateLegacyFile()
        true
    }

    /** Reloads from Places, e.g. after a sync. The swap happens on the main thread. */
    suspend fun reload() {
        val children = withContext(Dispatchers.IO) { loadFromPlaces() } ?: return
        withContext(Dispatchers.Main) { synchronized(lock) { replaceChildren(children) } }
    }

    fun save(): Boolean = synchronized(lock) {
        rebuildIndex()
        runBlocking(Dispatchers.IO) { reconcile() }
    }

    /** Removes every bookmark, including those in the desktop roots. */
    fun clear(): Boolean = synchronized(lock) {
        root.clear()
        rebuildIndex()
        save()
    }

    /** Serialises the tree in Nira's JSON export format. */
    fun exportJson(): ByteArray = synchronized(lock) {
        val buffer = Buffer()
        JsonWriter.of(buffer).use { root.writeForRoot(it) }
        buffer.readByteArray()
    }

    /** Replaces all bookmarks with a Nira JSON export. Returns false if [content] is not one. */
    fun importJson(content: String): Boolean = synchronized(lock) {
        val imported = BookmarkFolderItem(null, null, -1)
        val ok = try {
            JsonReader.of(Buffer().writeUtf8(content)).use { imported.readForRoot(it) }
        } catch (e: IOException) {
            logger.error("Failed to parse bookmarks export", e)
            false
        }
        if (!ok) return false
        root.clear()
        imported.list.toList().forEach { reparent(it, root) }
        rebuildIndex()
        save()
    }

    fun addFirst(folder: BookmarkFolderItem, item: BookmarkItem) {
        folder.list.add(0, item)
        indexAdded(item)
    }

    fun add(folder: BookmarkFolderItem, item: BookmarkItem) {
        folder.add(item)
        indexAdded(item)
    }

    fun moveToFirst(folder: BookmarkFolderItem, item: BookmarkItem) {
        folder.list.remove(item)
        folder.list.add(0, item)
    }

    fun remove(folder: BookmarkFolderItem, index: Int) {
        folder.list.removeAt(index)
        rebuildIndex()
    }

    fun removeAll(url: String) {
        removeUrlFrom(root, url)
        rebuildIndex()
    }

    fun flattenFolder(parentFolder: BookmarkFolderItem, folderToFlatten: BookmarkFolderItem) {
        ArrayList(folderToFlatten.list).forEach { item ->
            folderToFlatten.list.remove(item)
            parentFolder.add(item)
            if (item is BookmarkFolderItem) item.parent = parentFolder
        }
        parentFolder.list.remove(folderToFlatten)
    }

    fun moveTo(from: BookmarkFolderItem, to: BookmarkFolderItem, siteIndex: Int) {
        val item = from.list.removeAt(siteIndex)
        to.list.add(item)
        if (item is BookmarkFolderItem) item.parent = to
    }

    fun isBookmarked(url: String?): Boolean = url != null && url in urls

    operator fun get(id: Long): BookmarkItem? = if (id < 0) null else find(id, root)

    private fun find(id: Long, folder: BookmarkFolderItem): BookmarkItem? {
        for (item in folder.list) {
            if (item.id == id) return item
            if (item is BookmarkFolderItem) find(id, item)?.let { return it }
        }
        return null
    }

    private fun removeUrlFrom(folder: BookmarkFolderItem, url: String) {
        folder.list.removeAll { it is BookmarkSiteItem && it.url == url }
        folder.list.forEach { if (it is BookmarkFolderItem) removeUrlFrom(it, url) }
    }

    private fun reparent(item: BookmarkItem, parent: BookmarkFolderItem) {
        if (item is BookmarkFolderItem) item.parent = parent
        parent.list.add(item)
    }

    private fun indexAdded(item: BookmarkItem) {
        if (item is BookmarkSiteItem) urls.add(item.url) else rebuildIndex()
    }

    private fun rebuildIndex() {
        urls.clear()
        fun walk(folder: BookmarkFolderItem) {
            folder.list.forEach {
                if (it is BookmarkFolderItem) walk(it) else if (it is BookmarkSiteItem) urls.add(it.url)
            }
        }
        walk(root)
    }

    private fun replaceChildren(children: List<BookmarkItem>) {
        root.clear()
        children.forEach { root.list.add(it) }
        rebuildIndex()
    }

    private suspend fun loadFromPlaces(): List<BookmarkItem>? {
        val tree = storage.getTree(PLACES_ROOT, true).getOrNull() ?: return null
        val top = mutableListOf<BookmarkItem>()
        val desktop = mutableListOf<BookmarkItem>()
        for (rootNode in tree.children.orEmpty()) {
            if (rootNode.guid == MOBILE_ROOT) {
                top.addAll(buildItems(rootNode.children, root))
            } else if (rootNode.guid in DESKTOP_ROOTS && !rootNode.children.isNullOrEmpty()) {
                val folder = BookmarkFolderItem(DESKTOP_ROOTS.getValue(rootNode.guid), root, BookmarkUtils.getNewId())
                folder.guid = rootNode.guid
                folder.list.addAll(buildItems(rootNode.children, folder))
                desktop.add(folder)
            }
        }
        return top + desktop
    }

    private fun buildItems(nodes: List<BookmarkNode>?, parent: BookmarkFolderItem): List<BookmarkItem> {
        val items = mutableListOf<BookmarkItem>()
        for (node in nodes.orEmpty().sortedBy { it.position }) {
            when (node.type) {
                BookmarkNodeType.FOLDER -> {
                    val folder = BookmarkFolderItem(node.title ?: "", parent, BookmarkUtils.getNewId())
                    folder.guid = node.guid
                    folder.list.addAll(buildItems(node.children, folder))
                    items.add(folder)
                }
                BookmarkNodeType.ITEM -> {
                    val url = node.url ?: continue
                    val site = BookmarkSiteItem(node.title?.ifBlank { null } ?: url, url, BookmarkUtils.getNewId())
                    site.guid = node.guid
                    items.add(site)
                }
                BookmarkNodeType.SEPARATOR -> Unit
            }
        }
        return items
    }

    private fun migrateLegacyFile() {
        if (!legacyFile.exists() || legacyFile.isDirectory) return
        val legacy = BookmarkFolderItem(null, null, -1)
        try {
            JsonReader.of(legacyFile.source().buffer()).use { legacy.readForRoot(it) }
        } catch (e: IOException) {
            logger.error("Failed to read legacy bookmarks from ${legacyFile.path}", e)
            return
        }
        mergeLegacy(legacy, root)
        rebuildIndex()
        if (save()) {
            legacyFile.renameTo(File(legacyFile.parentFile, "bookmarks.dat.migrated"))
        }
    }

    private fun mergeLegacy(from: BookmarkFolderItem, into: BookmarkFolderItem) {
        for (item in from.list.toList()) {
            when (item) {
                is BookmarkSiteItem -> if (item.url !in urls) {
                    into.list.add(item)
                    urls.add(item.url)
                }
                is BookmarkFolderItem -> {
                    val existing = into.list.filterIsInstance<BookmarkFolderItem>()
                        .firstOrNull { it.title == item.title && it.guid !in DESKTOP_ROOTS }
                    if (existing != null) {
                        mergeLegacy(item, existing)
                    } else {
                        item.parent = into
                        into.list.add(item)
                        item.guid = null
                        urls.addAll(collectUrls(item))
                    }
                }
            }
        }
    }

    private fun collectUrls(folder: BookmarkFolderItem): List<String> =
        folder.list.flatMap { if (it is BookmarkFolderItem) collectUrls(it) else listOfNotNull((it as? BookmarkSiteItem)?.url) }

    /** Writes the in-memory tree to Places: adds new nodes, updates changed ones, then deletes removed ones. */
    private suspend fun reconcile(): Boolean {
        val snapshot = storage.getTree(PLACES_ROOT, true).getOrNull() ?: return false
        val existing = HashMap<String, BookmarkNode>()
        fun flatten(node: BookmarkNode) {
            existing[node.guid] = node
            node.children?.forEach { flatten(it) }
        }
        flatten(snapshot)

        val present = HashSet<String>()
        var ok = true

        suspend fun sync(folder: BookmarkFolderItem, parentGuid: String) {
            var dirty = false
            var position = 0
            for (child in folder.list.toList()) {
                if (child.guid in DESKTOP_ROOTS) {
                    present.add(child.guid!!)
                    sync(child as BookmarkFolderItem, child.guid!!)
                    continue
                }
                val url = (child as? BookmarkSiteItem)?.url
                val title = child.title ?: url ?: ""
                val node = child.guid?.let { existing[it] }
                if (node == null) {
                    val result = if (child is BookmarkFolderItem) {
                        storage.addFolder(parentGuid, title, position.toUInt())
                    } else {
                        storage.addItem(parentGuid, url!!, title, position.toUInt())
                    }
                    result.onSuccess { child.guid = it; dirty = true }
                        .onFailure { ok = false; logger.error("Failed to add bookmark", it) }
                } else if (dirty || node.parentGuid != parentGuid || node.position != position.toUInt() ||
                    node.title != title || (url != null && node.url != url)
                ) {
                    storage.updateNode(node.guid, BookmarkInfo(parentGuid, position.toUInt(), title, url))
                        .onFailure { ok = false; logger.error("Failed to update bookmark", it) }
                    dirty = true
                }
                child.guid?.let { present.add(it) }
                if (child is BookmarkFolderItem && child.guid != null) sync(child, child.guid!!)
                position++
            }
        }

        sync(root, MOBILE_ROOT)

        val removed = existing.keys.filter {
            it !in present && it != PLACES_ROOT && it != MOBILE_ROOT && it !in DESKTOP_ROOTS
        }.toSet()
        for (guid in removed) {
            if (existing.getValue(guid).parentGuid in removed) continue
            storage.deleteNode(guid).onFailure { ok = false; logger.error("Failed to delete bookmark", it) }
        }
        return ok
    }
}

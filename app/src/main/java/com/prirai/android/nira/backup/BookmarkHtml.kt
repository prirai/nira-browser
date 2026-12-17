package com.prirai.android.nira.backup

import com.prirai.android.nira.browser.bookmark.items.BookmarkFolderItem
import com.prirai.android.nira.browser.bookmark.items.BookmarkItem
import com.prirai.android.nira.browser.bookmark.items.BookmarkSiteItem
import com.prirai.android.nira.browser.bookmark.repository.BookmarkManager
import com.prirai.android.nira.utils.BookmarkUtils

/** Bookmarks as a Netscape bookmark file, the HTML format every desktop and mobile browser reads and writes. */
object BookmarkHtml {

    private val HREF = Regex("""href\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
    private val ANCHOR_TITLE = Regex(""">([^<]*)</a>""", RegexOption.IGNORE_CASE)
    private val FOLDER_TITLE = Regex("""<h3[^>]*>(.*?)</h3>""", RegexOption.IGNORE_CASE)

    fun export(manager: BookmarkManager): String = buildString {
        appendLine("<!DOCTYPE NETSCAPE-Bookmark-file-1>")
        appendLine("<!-- This is an automatically generated file. It will be read and overwritten. DO NOT EDIT! -->")
        appendLine("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">")
        appendLine("<TITLE>Bookmarks</TITLE>")
        appendLine("<H1>Bookmarks</H1>")
        writeFolder(manager.root, 0)
    }

    private fun StringBuilder.writeFolder(folder: BookmarkFolderItem, depth: Int) {
        val pad = "    ".repeat(depth)
        appendLine("$pad<DL><p>")
        for (item in folder.itemList) {
            when (item) {
                is BookmarkFolderItem -> {
                    appendLine("$pad    <DT><H3>${escape(item.title.orEmpty())}</H3>")
                    writeFolder(item, depth + 1)
                }
                is BookmarkSiteItem ->
                    appendLine("$pad    <DT><A HREF=\"${escape(item.url)}\">${escape(item.title?.ifBlank { null } ?: item.url)}</A>")
            }
        }
        appendLine("$pad</DL><p>")
    }

    /**
     * Merges the bookmarks in [html] into [manager]: folders with the same name are joined and
     * bookmarks already present in a folder are skipped. Returns how many bookmarks were added.
     */
    fun import(manager: BookmarkManager, html: String): Int {
        require(html.contains("<a", ignoreCase = true) && html.contains("href", ignoreCase = true)) {
            "No bookmarks found"
        }
        val stack = ArrayDeque<BookmarkFolderItem>().apply { addLast(manager.root) }
        var pendingFolder: BookmarkFolderItem? = null
        var added = 0

        for (raw in html.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() || line.startsWith("<hr", ignoreCase = true) -> Unit
                line.contains("<h3", ignoreCase = true) -> {
                    val name = FOLDER_TITLE.find(line)?.groupValues?.get(1)?.let(::unescape)?.trim().orEmpty()
                    val parent = stack.last()
                    pendingFolder = if (name.isEmpty()) null else
                        parent.itemList.filterIsInstance<BookmarkFolderItem>().firstOrNull { it.title == name }
                            ?: BookmarkFolderItem(name, parent, BookmarkUtils.getNewId()).also { manager.add(parent, it) }
                }
                line.startsWith("<dl", ignoreCase = true) -> {
                    pendingFolder?.let { stack.addLast(it) }
                    pendingFolder = null
                }
                line.startsWith("</dl", ignoreCase = true) -> if (stack.size > 1) stack.removeLast()
                line.contains("<a", ignoreCase = true) -> {
                    val url = HREF.find(line)?.groupValues?.get(1)?.let(::unescape)?.trim().orEmpty()
                    if (url.isEmpty() || url.startsWith("place:") || url.startsWith("javascript:", ignoreCase = true)) continue
                    val parent = stack.last()
                    if (parent.itemList.any { it is BookmarkSiteItem && it.url == url }) continue
                    val title = ANCHOR_TITLE.find(line)?.groupValues?.get(1)?.let(::unescape)?.trim()
                        ?.takeIf { it.isNotEmpty() } ?: url
                    manager.add(parent, BookmarkSiteItem(title, url, BookmarkUtils.getNewId()))
                    added++
                }
            }
        }
        manager.save()
        return added
    }

    private fun escape(text: String) = text
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun unescape(text: String) = text
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&")
}

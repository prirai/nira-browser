package com.prirai.android.nira.feeds

import android.util.Xml
import java.io.StringReader
import java.net.URL
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

/** Parses RSS 2.0, RDF/RSS 1.0, Atom and JSON Feed documents. */
object FeedParser {

    fun looksLikeFeed(body: String): Boolean {
        val head = body.take(2048).trimStart()
        return head.startsWith("{") && head.contains("jsonfeed.org") ||
            head.contains("<rss", ignoreCase = true) ||
            head.contains("<feed", ignoreCase = true) ||
            head.contains("<rdf:RDF", ignoreCase = true)
    }

    fun parse(body: String, baseUrl: String): ParsedFeed? = runCatching {
        if (body.trimStart().startsWith("{")) parseJson(body, baseUrl) else parseXml(body, baseUrl)
    }.getOrNull()?.takeIf { it.items.isNotEmpty() || it.title.isNotBlank() }

    private fun parseJson(body: String, baseUrl: String): ParsedFeed {
        val json = JSONObject(body)
        val arr = json.optJSONArray("items")
        val items = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
            val o = arr!!.getJSONObject(i)
            val link = o.optString("url").ifBlank { o.optString("external_url") }
            val id = o.optString("id").ifBlank { link }
            if (id.isBlank()) null else FeedItem(id, o.optString("title").ifBlank { link }, resolve(baseUrl, link))
        }
        return ParsedFeed(json.optString("title"), json.optString("home_page_url"), items)
    }

    private fun parseXml(body: String, baseUrl: String): ParsedFeed {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(body))

        var feedTitle = ""
        var siteUrl = ""
        val items = mutableListOf<FeedItem>()

        var inItem = false
        var title = ""
        var link = ""
        var id = ""
        var text = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.lowercase()
                    text = StringBuilder()
                    when {
                        name == "item" || name == "entry" -> {
                            inItem = true; title = ""; link = ""; id = ""
                        }
                        name == "link" && parser.attributeCount > 0 -> {
                            val href = parser.getAttributeValue(null, "href")
                            val rel = parser.getAttributeValue(null, "rel")
                            if (href != null && (rel == null || rel == "alternate")) {
                                if (inItem) link = href else if (siteUrl.isEmpty()) siteUrl = href
                            }
                        }
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> text.append(parser.text)
                XmlPullParser.END_TAG -> {
                    val name = parser.name.lowercase()
                    val value = text.toString().trim()
                    if (inItem) {
                        when (name) {
                            "title" -> title = value
                            "link" -> if (value.isNotEmpty()) link = value
                            "guid", "id" -> id = value
                            "item", "entry" -> {
                                inItem = false
                                val key = id.ifBlank { link }
                                if (key.isNotBlank()) items += FeedItem(key, title.ifBlank { link }, resolve(baseUrl, link))
                            }
                        }
                    } else when (name) {
                        "title" -> if (feedTitle.isEmpty()) feedTitle = value
                        "link" -> if (siteUrl.isEmpty() && value.isNotEmpty()) siteUrl = value
                    }
                    text = StringBuilder()
                }
            }
            event = parser.next()
        }
        return ParsedFeed(feedTitle, siteUrl, items)
    }

    private fun resolve(base: String, link: String): String =
        if (link.isBlank()) base else runCatching { URL(URL(base), link).toString() }.getOrDefault(link)

    private val linkTag = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)

    /** Finds feed `<link rel="alternate">` tags in [html]. */
    fun discover(html: String, baseUrl: String): List<FeedLink> {
        val types = setOf("application/rss+xml", "application/atom+xml", "application/feed+json", "application/json")
        return linkTag.findAll(html.take(200_000)).mapNotNull { m ->
            val tag = m.value
            fun attr(name: String) = Regex("$name\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
                .find(tag)?.groupValues?.get(1)
            val rel = attr("rel")?.lowercase().orEmpty()
            val type = attr("type")?.lowercase()
            val href = attr("href")
            if (!rel.contains("alternate") || type !in types || href.isNullOrBlank()) return@mapNotNull null
            FeedLink(resolve(baseUrl, href.replace("&amp;", "&")), attr("title").orEmpty())
        }.distinctBy { it.url }.toList()
    }
}

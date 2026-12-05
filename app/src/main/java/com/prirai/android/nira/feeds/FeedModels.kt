package com.prirai.android.nira.feeds

data class FeedItem(val id: String, val title: String, val link: String)

data class ParsedFeed(val title: String, val siteUrl: String, val items: List<FeedItem>)

data class FeedSubscription(
    val url: String,
    val title: String,
    val seenIds: List<String>,
    val lastChecked: Long = 0L,
    val notify: Boolean = true,
)

/** A feed found on a page (via `<link rel="alternate">`). */
data class FeedLink(val url: String, val title: String)

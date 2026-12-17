package com.prirai.android.nira.webapp

import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.prirai.android.nira.ext.components
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Discover catalogue: the bundled, verified web apps plus any the user imported from a
 * text file of URLs. An import only keeps sites that pass the installability check.
 */
class PwaSuggestionManager(private val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences(
        "pwa_suggestions_prefs",
        Context.MODE_PRIVATE
    )

    private val _suggestedPwas = MutableLiveData<List<PwaSuggestion>>()
    val suggestedPwas: LiveData<List<PwaSuggestion>> = _suggestedPwas

    private val _importProgress = MutableLiveData<ImportProgress?>(null)
    val importProgress: LiveData<ImportProgress?> = _importProgress

    private val _importReport = MutableLiveData<ImportReport?>(null)
    val importReport: LiveData<ImportReport?> = _importReport

    data class PwaSuggestion(
        val url: String,
        val name: String,
        val description: String,
        val iconUrl: String? = null,
        val category: String = CATEGORY_OTHER
    )

    data class ImportProgress(val done: Int, val total: Int)

    /** Outcome of one import: a row per URL with what happened to it. */
    data class ImportReport(val rows: List<Row>) {
        data class Row(val url: String, val outcome: String, val detail: String)

        val added get() = rows.count { it.outcome == "ADDED" }
        val existing get() = rows.count { it.outcome == "EXISTING" }
        val rejected get() = rows.count { it.outcome == "REJECTED" || it.outcome == "UNREACHABLE" }
    }

    @Volatile private var importing = false

    private val imported: MutableList<PwaSuggestion> = loadImported()

    private val catalogue: List<PwaSuggestion> by lazy { bundled() }

    companion object {
        const val CATEGORY_OTHER = "Other"
        const val CATEGORY_IMPORTED = "Imported"
        private const val PREF_IMPORTED = "imported_pwas"

        private val REGION_TAGS = setOf("India", "USA", "UK", "Deutschland", "Popular")

        private val TAG_CATEGORIES = mapOf(
            "Social" to "Social Media", "Social Content" to "Social Media", "Communication" to "Social Media",
            "Games" to "Games", "Fun" to "Games",
            "Music & Videos" to "Music & Video", "Movies and TV" to "Music & Video",
            "News" to "News", "Weather" to "News",
            "Shopping" to "Shopping",
            "Travel" to "Travel",
            "Tools & Productivity" to "Productivity", "Email" to "Productivity", "Search" to "Productivity",
            "AI - Artificial Intelligence" to "AI",
            "Technology" to "Tech & Dev", "Programming" to "Tech & Dev", "Privacy" to "Tech & Dev",
            "Education" to "Education", "Books" to "Education",
            "Graphics" to "Design & Photo", "Art and Photography" to "Design & Photo",
            "Sports" to "Sports",
            "Food and Cuisine" to "Lifestyle", "Home and Lifestyle" to "Lifestyle",
            "Banking & Financial" to "Finance",
        )

        fun categoryFor(tags: List<String>): String =
            tags.filter { it !in REGION_TAGS }.firstNotNullOfOrNull { TAG_CATEGORIES[it] } ?: CATEGORY_OTHER

        private fun normalize(url: String) = url.lowercase().removePrefix("https://").removePrefix("http://")
            .removePrefix("www.").trimEnd('/')
    }

    // Predefined list of popular web apps
    private val handPicked = listOf(
        PwaSuggestion(
            url = "https://web.telegram.org/k/",
            name = "Telegram",
            description = "Fast and secure messaging"
        ),
        PwaSuggestion(
            url = "https://www.instagram.com/",
            name = "Instagram",
            description = "Photo and video sharing"
        ),
        PwaSuggestion(
            url = "https://x.com/",
            name = "X - Formerly Twitter",
            description = "Social networking"
        ),
        PwaSuggestion(
            url = "https://music.youtube.com/",
            name = "YouTube Music",
            description = "Music streaming service"
        ),
        PwaSuggestion(
            url = "https://open.spotify.com/",
            name = "Spotify",
            description = "Music and podcasts"
        ),
        PwaSuggestion(
            url = "https://soundcloud.com/",
            name = "SoundCloud",
            description = "Music and audio"
        ),
        PwaSuggestion(
            url = "https://www.figma.com/",
            name = "Figma",
            description = "Design and prototyping"
        ),
        PwaSuggestion(
            url = "https://www.canva.in/",
            name = "Canva",
            description = "Graphic design platform"
        ),
        PwaSuggestion(
            url = "https://excalidraw.com/",
            name = "Excalidraw",
            description = "Virtual whiteboard"
        ),
        PwaSuggestion(
            url = "https://github.com/",
            name = "GitHub",
            description = "Code hosting platform"
        ),
        PwaSuggestion(
            url = "https://maps.google.com/",
            name = "Google Maps",
            description = "Maps and navigation"
        ),
        PwaSuggestion(
            url = "https://Gemini.google.com/",
            name = "Google Gemini",
            description = "AI chatbot"
        ),
        PwaSuggestion(
            url = "https://www.photopea.com/",
            name = "Photopea",
            description = "Online photo editor"
        ),
        PwaSuggestion(
            url = "https://squoosh.app/",
            name = "Squoosh",
            description = "Image compression"
        ),
        PwaSuggestion(
            url = "https://app.diagrams.net/",
            name = "Draw.io",
            description = "Diagram creation"
        ),
        PwaSuggestion(
            url = "https://www.ecosia.org/",
            name = "Ecosia",
            description = "Tree-planting search engine"
        ),
        PwaSuggestion(
            url = "https://www.duolingo.com/",
            name = "Duolingo",
            description = "Language learning"
        ),
        PwaSuggestion(
            url = "https://www.chess.com/",
            name = "Chess.com",
            description = "Online chess platform"
        ),
        PwaSuggestion(
            url = "https://www.lichess.org/",
            name = "Lichess",
            description = "Free online chess"
        ),
        PwaSuggestion(
            url = "https://www.geoguessr.com/",
            name = "GeoGuessr",
            description = "Geography game"
        ),
        PwaSuggestion(
            url = "https://monkeytype.com/",
            name = "Monkeytype",
            description = "Typing test"
        )
    )

    private val handPickedCategories = mapOf(
        "Telegram" to "Social Media", "Instagram" to "Social Media", "X - Formerly Twitter" to "Social Media",
        "YouTube Music" to "Music & Video", "Spotify" to "Music & Video", "SoundCloud" to "Music & Video",
        "Figma" to "Design & Photo", "Canva" to "Design & Photo", "Excalidraw" to "Design & Photo",
        "Photopea" to "Design & Photo", "Squoosh" to "Design & Photo", "Draw.io" to "Design & Photo",
        "GitHub" to "Tech & Dev", "Google Maps" to "Travel", "Google Gemini" to "AI",
        "Ecosia" to "Productivity", "Duolingo" to "Education",
        "Chess.com" to "Games", "Lichess" to "Games", "GeoGuessr" to "Games", "Monkeytype" to "Games",
    )

    init {
        // Imports saved before a catalogue update can now duplicate bundled entries.
        val catalogueUrls = catalogue.map { normalize(it.url) }.toSet()
        val seen = mutableSetOf<String>()
        val before = imported.size
        imported.removeAll { normalize(it.url) in catalogueUrls || !seen.add(normalize(it.url)) }
        if (imported.size != before) saveImported()
    }

    private fun bundled(): List<PwaSuggestion> {
        val hermit = try {
            val arr = JSONArray(context.assets.open("hermit_apps.json").bufferedReader().use { it.readText() })
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val tags = o.optJSONArray("tags")?.let { t -> (0 until t.length()).map { t.getString(it) } }.orEmpty()
                PwaSuggestion(
                    url = o.getString("url"),
                    name = o.getString("name"),
                    description = tags.joinToString(", "),
                    iconUrl = o.optString("icon").takeIf { it.isNotEmpty() },
                    category = categoryFor(tags)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
        val hermitIcons = hermit.filter { it.iconUrl != null }
        val byHost = hermitIcons.associate { hostOf(it.url) to it.iconUrl }
        val byName = hermitIcons.associate { it.name.lowercase() to it.iconUrl }
        val base = handPicked.map {
            it.copy(
                category = handPickedCategories[it.name] ?: CATEGORY_OTHER,
                iconUrl = it.iconUrl ?: byHost[hostOf(it.url)] ?: byName[it.name.lowercase()]
            )
        }
        val seen = base.map { normalize(it.url) }.toMutableSet()
        val seenHosts = base.map { hostOf(it.url) }.toMutableSet()
        // The same app can live on different hosts (maps.google.com vs google.com/maps), so match names too.
        val seenNames = base.map { nameKey(it.name) }.toMutableSet()
        val merged = base + hermit.filter {
            seen.add(normalize(it.url)) && seenHosts.add(hostOf(it.url)) && seenNames.add(nameKey(it.name))
        }
        return (merged + directory().filter {
            seen.add(normalize(it.url)) && seenHosts.add(hostOf(it.url)) && seenNames.add(nameKey(it.name))
        }).distinctBy { normalize(it.url) }
    }

    /** pwa.directory apps already verified installable by Nira's importer, with categories. */
    private fun directory(): List<PwaSuggestion> = try {
        val arr = JSONArray(context.assets.open("pwa_directory.json").bufferedReader().use { it.readText() })
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            PwaSuggestion(
                url = o.getString("url"),
                name = o.getString("name"),
                description = "",
                category = o.optString("category").ifEmpty { CATEGORY_OTHER }
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun nameKey(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

    private fun hostOf(url: String) = normalize(url).substringBefore('/')

    /** The bundled/imported icon URL for a site, matched by host, or null. */
    fun iconUrlFor(url: String): String? {
        val host = hostOf(url)
        return (catalogue + synchronized(imported) { imported.toList() })
            .firstOrNull { it.iconUrl != null && hostOf(it.url) == host }?.iconUrl
    }

    private fun loadImported(): MutableList<PwaSuggestion> {
        val raw = prefs.getString(PREF_IMPORTED, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                PwaSuggestion(
                    url = o.getString("url"),
                    name = o.getString("name"),
                    description = "",
                    iconUrl = o.optString("icon").takeIf { it.isNotEmpty() },
                    category = CATEGORY_IMPORTED
                )
            }.toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun saveImported() {
        val arr = JSONArray()
        imported.forEach {
            arr.put(JSONObject().put("url", it.url).put("name", it.name).put("icon", it.iconUrl ?: ""))
        }
        prefs.edit().putString(PREF_IMPORTED, arr.toString()).apply()
    }

    /** The sites added through import, i.e. the ones that are not part of the bundled catalogue. */
    fun importedSnapshot(): List<PwaSuggestion> = synchronized(imported) { imported.toList() }

    /** Adds backed-up imported sites that are not in Discover yet; returns how many were added. */
    fun restoreImported(sites: List<PwaSuggestion>): Int {
        val added = synchronized(imported) {
            val known = (catalogue + imported).map { normalize(it.url) }.toMutableSet()
            val fresh = sites.filter { known.add(normalize(it.url)) }
                .map { it.copy(category = CATEGORY_IMPORTED) }
            imported += fresh
            if (fresh.isNotEmpty()) saveImported()
            fresh.size
        }
        _suggestedPwas.postValue(catalogue + importedSnapshot())
        return added
    }

    fun clearImported() {
        synchronized(imported) {
            imported.clear()
            saveImported()
        }
        _suggestedPwas.postValue(catalogue)
    }

    fun getAllSuggestedPwas() {
        _suggestedPwas.value = catalogue + imported
    }

    fun consumeImportReport() {
        _importReport.value = null
    }

    /**
     * Imports a plain-text list of URLs (one per line; blank lines and `#` comments are ignored).
     * Sites already in Discover are skipped; the rest are checked and added only if installable.
     */
    fun importUrls(text: String) {
        if (importing) return
        val urls = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
            .distinct()
            .toList()
        if (urls.isEmpty()) {
            _importReport.value = ImportReport(emptyList())
            return
        }
        importing = true
        _importProgress.value = ImportProgress(0, urls.size)
        CoroutineScope(Dispatchers.IO).launch {
            val known = (catalogue + imported).map { normalize(it.url) }.toMutableSet()
            val rows = java.util.Collections.synchronizedList(mutableListOf<ImportReport.Row>())
            val gate = Semaphore(12)
            val geckoGate = Semaphore(3)
            val engine = context.components.engine
            val done = java.util.concurrent.atomic.AtomicInteger()
            try {
                kotlinx.coroutines.coroutineScope {
                    urls.forEach { url ->
                        if (!known.add(normalize(url))) {
                            rows += ImportReport.Row(url, "EXISTING", "Already in Discover")
                            _importProgress.postValue(ImportProgress(done.incrementAndGet(), urls.size))
                            return@forEach
                        }
                        launch {
                            gate.withPermit {
                                try {
                                    var outcome = PwaChecker.check(url)
                                    if (outcome !is PwaChecker.Result.Installable) {
                                        // Static HTML misses JS-injected manifests; let Gecko decide.
                                        outcome = geckoGate.withPermit {
                                            try {
                                                PwaGeckoVerifier.verify(engine, url)
                                            } catch (_: Exception) {
                                                PwaChecker.Result.Inconclusive
                                            }
                                        }
                                    }
                                    when (outcome) {
                                        is PwaChecker.Result.Installable -> {
                                            val pwa = PwaSuggestion(
                                                url = url,
                                                name = outcome.name?.takeIf { it.isNotBlank() } ?: nameFromHost(url),
                                                description = "",
                                                iconUrl = outcome.iconUrl,
                                                category = CATEGORY_IMPORTED
                                            )
                                            synchronized(imported) {
                                                imported += pwa
                                                saveImported()
                                            }
                                            _suggestedPwas.postValue(catalogue + synchronized(imported) { imported.toList() })
                                            rows += ImportReport.Row(url, "ADDED", pwa.name)
                                        }
                                        is PwaChecker.Result.NotInstallable ->
                                            rows += ImportReport.Row(url, "REJECTED", outcome.reason)
                                        PwaChecker.Result.Inconclusive ->
                                            rows += ImportReport.Row(url, "UNREACHABLE", "Could not load the site")
                                    }
                                } finally {
                                    _importProgress.postValue(ImportProgress(done.incrementAndGet(), urls.size))
                                }
                            }
                        }
                    }
                }
            } finally {
                importing = false
                _importProgress.postValue(null)
                _importReport.postValue(ImportReport(rows.toList()))
            }
        }
    }

    private fun nameFromHost(url: String): String {
        val host = android.net.Uri.parse(url).host.orEmpty().removePrefix("www.")
        val parts = host.split('.')
        val label = if (parts.size >= 2) parts[parts.size - 2] else host
        return label.replaceFirstChar { it.uppercase() }
    }

    /** CSV of the last import: one row per URL with its outcome. */
    fun reportCsv(report: ImportReport): String {
        fun esc(v: String) = "\"" + v.replace("\"", "\"\"") + "\""
        return buildString {
            append("outcome,url,detail\n")
            report.rows.sortedBy { it.outcome }.forEach {
                append(listOf(it.outcome, it.url, it.detail).joinToString(",") { v -> esc(v) })
                append('\n')
            }
        }
    }

    /** Writes the import report to the public Downloads folder; returns the file name, or null on failure. */
    fun saveReportToDownloads(report: ImportReport): String? {
        val name = "nira-pwa-import-" +
            java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".csv"
        val bytes = reportCsv(report).toByteArray(Charsets.UTF_8)
        return try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/csv")
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = context.contentResolver.insert(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: return null
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return null
            } else {
                val dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                java.io.File(dir, name).writeBytes(bytes)
            }
            name
        } catch (_: Exception) {
            null
        }
    }
}

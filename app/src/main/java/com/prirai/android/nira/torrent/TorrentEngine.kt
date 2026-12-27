package com.prirai.android.nira.torrent

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.prirai.android.nira.ext.components
import org.json.JSONArray
import org.json.JSONObject
import org.libtorrent4j.AlertListener
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.TorrentAlert
import java.io.File
import java.util.concurrent.ConcurrentHashMap

enum class TorrentPhase { METADATA, CHECKING, DOWNLOADING, SAVING, SEEDING, PAUSED, COMPLETE, ERROR }

/** What the user decided about seeding once the download finished. */
enum class SeedChoice { UNDECIDED, SEED, DECLINED }

data class TorrentItem(
    val hash: String,
    val name: String,
    val phase: TorrentPhase,
    val progress: Float,
    val totalWanted: Long,
    val totalDone: Long,
    val downRate: Int,
    val upRate: Int,
    val peers: Int,
    val seeds: Int,
    val etaSeconds: Long?,
    val sequential: Boolean,
    val seedChoice: SeedChoice,
    val uploaded: Long,
    val savePath: String,
    val error: String?,
    /** The data now lives only in the public Downloads folder; the torrent can no longer seed. */
    val released: Boolean = false,
    val fromMagnet: Boolean = false,
) {
    val isActive
        get() = phase == TorrentPhase.SAVING || phase == TorrentPhase.METADATA || phase == TorrentPhase.CHECKING ||
            phase == TorrentPhase.DOWNLOADING || phase == TorrentPhase.SEEDING
}

data class TorrentFileEntry(
    val index: Int,
    val path: String,
    val size: Long,
    val done: Long,
    val wanted: Boolean,
)

/** The torrent a magnet link or .torrent file describes, before the user commits to it. */
class TorrentPreview(val info: TorrentInfo, val bytes: ByteArray) {
    val hash: String get() = info.infoHash().toHex()
    val name: String get() = info.name()
    val totalSize: Long get() = info.totalSize()
    val files: List<Pair<String, Long>>
        get() = (0 until info.numFiles()).map { info.files().filePath(it) to info.files().fileSize(it) }
}

enum class PendingState { FETCHING, READY, FAILED }

/** A magnet link or .torrent that is being resolved, or waits for the user to pick files. */
data class PendingTorrent(
    val id: String,
    val source: String,
    val isMagnet: Boolean,
    val name: String,
    val state: PendingState,
    val preview: TorrentPreview? = null,
)

/**
 * Process-wide BitTorrent session (libtorrent). Torrents survive restarts: the .torrent metadata
 * and the user's choices live in `filesDir/torrents`, and libtorrent re-checks the payload on
 * start. Finished torrents are paused rather than seeded until the user opts in.
 */
class TorrentEngine private constructor(context: Context) {

    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val session = SessionManager(false)
    private val handles = ConcurrentHashMap<String, TorrentHandle>()
    private val records = ConcurrentHashMap<String, Record>()
    private val lock = Any()

    private val _items = MutableStateFlow<List<TorrentItem>>(emptyList())
    val items: StateFlow<List<TorrentItem>> = _items.asStateFlow()

    private var pollJob: Job? = null

    private val _pending = MutableStateFlow<List<PendingTorrent>>(emptyList())
    val pending: StateFlow<List<PendingTorrent>> = _pending.asStateFlow()

    /** Pending entry whose file-selection dialog should be open right now. */
    private val _prompt = MutableStateFlow<String?>(null)
    val prompt: StateFlow<String?> = _prompt.asStateFlow()

    fun showPrompt(id: String?) {
        _prompt.value = id
    }

    /** Lists the torrent immediately and resolves its metadata in the background. */
    fun enqueue(source: String, bytes: ByteArray? = null) {
        val isMagnet = source.startsWith("magnet:", ignoreCase = true)
        val id = java.util.UUID.randomUUID().toString()
        val name = if (isMagnet) {
            runCatching { Uri.parse("magnet://x?" + source.substringAfter('?', "")).getQueryParameter("dn") }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: source.substringAfter("btih:", source).substringBefore('&').take(40)
        } else {
            Uri.parse(source).lastPathSegment ?: source
        }
        _pending.value = _pending.value + PendingTorrent(id, source, isMagnet, name, PendingState.FETCHING)
        ensurePolling()
        scope.launch {
            val preview = resolve(source, bytes, isMagnet)
            if (!_pending.value.any { it.id == id }) return@launch
            when {
                preview == null -> updatePending(id) { it.copy(state = PendingState.FAILED) }
                records.containsKey(preview.hash) -> {
                    discardPending(id)
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(app, com.prirai.android.nira.R.string.torrent_already_added, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                else -> {
                    updatePending(id) { it.copy(state = PendingState.READY, preview = preview, name = preview.name) }
                    _prompt.value = id
                }
            }
        }
    }

    private fun updatePending(id: String, transform: (PendingTorrent) -> PendingTorrent) {
        _pending.value = _pending.value.map { if (it.id == id) transform(it) else it }
    }

    fun discardPending(id: String) {
        _pending.value = _pending.value.filterNot { it.id == id }
        if (_prompt.value == id) _prompt.value = null
    }

    fun confirmPending(id: String, wanted: List<Boolean>, sequential: Boolean) {
        val item = _pending.value.firstOrNull { it.id == id } ?: return
        val preview = item.preview ?: return
        discardPending(id)
        add(preview, wanted, sequential, item.isMagnet)
    }

    private suspend fun resolve(source: String, bytes: ByteArray?, isMagnet: Boolean): TorrentPreview? = when {
        bytes != null -> previewFile(bytes)
        isMagnet -> previewMagnet(source)
        else -> withContext(Dispatchers.IO) {
            runCatching {
                app.components.client.fetch(mozilla.components.concept.fetch.Request(url = source)).use { response ->
                    if (response.status in 200..299) response.body.useStream { it.readBytes() } else null
                }
            }.getOrNull()?.let { previewFile(it) }
        }
    }

    private data class Record(
        val hash: String,
        var name: String,
        val savePath: String,
        var seedChoice: SeedChoice,
        var finished: Boolean,
        var paused: Boolean,
        var sequential: Boolean,
        var wanted: List<Boolean>,
        var error: String? = null,
        var totalSize: Long = 0L,
        var released: Boolean = false,
        val fromMagnet: Boolean = false,
        @Volatile var exporting: Boolean = false,
        val exported: MutableMap<Int, String> = ConcurrentHashMap(),
    )

    private val torrentDir = File(app.filesDir, "torrents").apply { mkdirs() }
    private val indexFile = File(torrentDir, "index.json")

    // Internal storage on purpose: libtorrent's heavy open/rename traffic on FUSE-backed shared
    // storage crashed MediaProvider, which makes the system kill every app holding files open.
    val downloadDir: File
        get() = File(app.filesDir, "torrent-data").apply { mkdirs() }

    private val alertListener = object : AlertListener {
        override fun types(): IntArray = intArrayOf(
            AlertType.TORRENT_FINISHED.swig(),
            AlertType.TORRENT_ERROR.swig(),
        )

        override fun alert(alert: Alert<*>) {
            val handle = (alert as? TorrentAlert<*>)?.handle() ?: return
            val hash = handle.infoHash().toHex()
            when (alert.type()) {
                AlertType.TORRENT_FINISHED -> onFinished(hash, handle)
                AlertType.TORRENT_ERROR -> records[hash]?.let {
                    it.error = (alert as? org.libtorrent4j.alerts.TorrentErrorAlert)?.error()?.message
                    persist()
                }
                else -> Unit
            }
        }
    }

    init {
        session.addListener(alertListener)
        session.start()
        restore()
    }

    // region adding

    /** Resolves a magnet link to its metadata; blocks, so call off the main thread. */
    suspend fun previewMagnet(magnet: String, timeoutSeconds: Int = 90): TorrentPreview? =
        withContext(Dispatchers.IO) {
            try {
                val bytes = session.fetchMagnet(magnet, timeoutSeconds, File(app.cacheDir, "magnet").apply { mkdirs() })
                bytes?.let { TorrentPreview(TorrentInfo.bdecode(it), it) }
            } catch (t: Throwable) {
                Log.w(TAG, "Magnet metadata fetch failed", t)
                null
            }
        }

    fun previewFile(bytes: ByteArray): TorrentPreview? = try {
        TorrentPreview(TorrentInfo.bdecode(bytes), bytes)
    } catch (t: Throwable) {
        Log.w(TAG, "Invalid .torrent", t)
        null
    }

    fun contains(hash: String) = records.containsKey(hash)

    /** Starts [preview]; [wanted] has one entry per file, false entries are never downloaded. */
    fun add(preview: TorrentPreview, wanted: List<Boolean>, sequential: Boolean, fromMagnet: Boolean = false) {
        val hash = preview.hash
        if (records.containsKey(hash)) return
        File(torrentDir, "$hash.torrent").writeBytes(preview.bytes)
        val record = Record(
            hash = hash,
            name = preview.name,
            savePath = downloadDir.absolutePath,
            seedChoice = SeedChoice.UNDECIDED,
            finished = false,
            paused = false,
            sequential = sequential,
            wanted = wanted,
            totalSize = preview.totalSize,
            fromMagnet = fromMagnet,
        )
        records[hash] = record
        startTorrent(record, preview.info)
        persist()
        ensurePolling()
        TorrentService.start(app)
    }

    private fun startTorrent(record: Record, info: TorrentInfo, paused: Boolean = false) {
        val priorities = Array(info.numFiles()) { i ->
            if (record.wanted.getOrElse(i) { true }) Priority.DEFAULT else Priority.IGNORE
        }
        var flags = if (paused) TorrentFlags.PAUSED else TorrentFlags.AUTO_MANAGED
        if (record.sequential) flags = flags.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        session.download(info, File(record.savePath), null, priorities, null, flags)
        session.find(info.infoHash())?.let { handles[record.hash] = it }
    }

    // endregion

    // region control

    fun pause(hash: String) {
        val handle = handles[hash] ?: return
        handle.unsetFlags(TorrentFlags.AUTO_MANAGED)
        handle.pause()
        records[hash]?.paused = true
        persist()
    }

    /** Pauses every running torrent; the foreground service stops once nothing is active. */
    fun pauseAll() {
        handles.keys.toList().forEach { pause(it) }
    }

    fun resume(hash: String) {
        val handle = handles[hash] ?: return
        handle.setFlags(TorrentFlags.AUTO_MANAGED)
        handle.resume()
        records[hash]?.paused = false
        persist()
        TorrentService.start(app)
    }

    fun reannounce(hash: String) {
        handles[hash]?.forceReannounce()
    }

    fun setSequential(hash: String, sequential: Boolean) {
        val handle = handles[hash] ?: return
        if (sequential) {
            handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        } else {
            handle.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        }
        records[hash]?.sequential = sequential
        persist()
    }

    /** Selects which files are downloaded; a finished, non-seeding torrent resumes if it gains files. */
    fun setFileWanted(hash: String, index: Int, wanted: Boolean) {
        val handle = handles[hash] ?: return
        val record = records[hash] ?: return
        val list = record.wanted.toMutableList()
        while (list.size <= index) list.add(true)
        list[index] = wanted
        record.wanted = list
        handle.filePriority(index, if (wanted) Priority.DEFAULT else Priority.IGNORE)
        if (wanted && record.finished && record.seedChoice != SeedChoice.SEED) {
            record.finished = false
            resume(hash)
        }
        persist()
    }

    /** User opted in to seeding after the completion prompt (or later from the details window). */
    fun startSeeding(hash: String) {
        val record = records[hash] ?: return
        if (record.released) return
        record.seedChoice = SeedChoice.SEED
        TorrentNotifications.cancelPrompt(app, hash)
        resume(hash)
    }

    fun stopSeeding(hash: String) {
        val record = records[hash] ?: return
        record.seedChoice = SeedChoice.DECLINED
        TorrentNotifications.cancelPrompt(app, hash)
        pause(hash)
        if (record.finished) scope.launch { exportAndMaybeRelease(record) }
    }

    fun remove(hash: String, deleteFiles: Boolean) {
        val handle = handles.remove(hash)
        val record = records.remove(hash)
        if (deleteFiles && record != null) {
            record.exported.values.forEach { runCatching { app.contentResolver.delete(Uri.parse(it), null, null) } }
        }
        if (handle != null) session.remove(handle)
        // The app-storage copy is useless once the torrent is gone; the Downloads copy is the user's.
        if (record != null) scope.launch(Dispatchers.IO) { deleteAppCopy(record) }
        File(torrentDir, "$hash.torrent").delete()
        TorrentNotifications.cancelPrompt(app, hash)
        persist()
        refresh()
    }

    // endregion

    // region state

    fun files(hash: String): List<TorrentFileEntry> {
        val handle = handles[hash] ?: return emptyList()
        val info = handle.torrentFile() ?: return emptyList()
        val progress = handle.fileProgress(org.libtorrent4j.swig.file_progress_flags_t())
        val priorities = handle.filePriorities()
        val storage = info.files()
        return (0 until info.numFiles()).map { i ->
            TorrentFileEntry(
                index = i,
                path = storage.filePath(i),
                size = storage.fileSize(i),
                done = progress.getOrElse(i) { 0L },
                wanted = priorities.getOrNull(i) != Priority.IGNORE,
            )
        }
    }

    fun refresh() {
        _items.value = records.values.mapNotNull { record ->
            if (record.released) return@mapNotNull releasedItem(record)
            val handle = handles[record.hash]?.takeIf { it.isValid } ?: return@mapNotNull null
            toItem(record, handle.status())
        }.sortedBy { it.name.lowercase() }
    }

    private fun releasedItem(record: Record) = TorrentItem(
        hash = record.hash, name = record.name, phase = TorrentPhase.COMPLETE, progress = 1f,
        totalWanted = record.totalSize, totalDone = record.totalSize, downRate = 0, upRate = 0,
        peers = 0, seeds = 0, etaSeconds = null, sequential = record.sequential,
        seedChoice = record.seedChoice, uploaded = 0, savePath = "Downloads", error = null, released = true,
        fromMagnet = record.fromMagnet,
    )

    private fun toItem(record: Record, status: TorrentStatus): TorrentItem {
        val paused = status.flags().and_(TorrentFlags.PAUSED).non_zero()
        val phase = when {
            record.error != null -> TorrentPhase.ERROR
            record.finished && record.exporting -> TorrentPhase.SAVING
            record.finished -> if (paused) TorrentPhase.COMPLETE else TorrentPhase.SEEDING
            paused -> TorrentPhase.PAUSED
            status.state() == TorrentStatus.State.DOWNLOADING_METADATA -> TorrentPhase.METADATA
            status.state() == TorrentStatus.State.CHECKING_FILES ||
                status.state() == TorrentStatus.State.CHECKING_RESUME_DATA -> TorrentPhase.CHECKING
            else -> TorrentPhase.DOWNLOADING
        }
        val remaining = status.totalWanted() - status.totalWantedDone()
        val eta = if (phase == TorrentPhase.DOWNLOADING && status.downloadRate() > 0) {
            remaining / status.downloadRate()
        } else {
            null
        }
        return TorrentItem(
            hash = record.hash,
            name = record.name,
            phase = phase,
            progress = if (status.totalWanted() > 0) {
                (status.totalWantedDone().toFloat() / status.totalWanted()).coerceIn(0f, 1f)
            } else {
                status.progress()
            },
            totalWanted = status.totalWanted(),
            totalDone = status.totalWantedDone(),
            downRate = status.downloadRate(),
            upRate = status.uploadRate(),
            peers = status.numPeers(),
            seeds = status.numSeeds(),
            etaSeconds = eta,
            sequential = record.sequential,
            seedChoice = record.seedChoice,
            uploaded = status.allTimeUpload(),
            savePath = record.savePath,
            error = record.error,
            fromMagnet = record.fromMagnet,
        )
    }

    private fun onFinished(hash: String, handle: TorrentHandle) {
        val record = records[hash] ?: return
        if (record.finished) return
        record.finished = true
        if (record.seedChoice != SeedChoice.SEED) {
            // Never upload without consent; seeding is opt-in while downloading, so otherwise stop.
            record.seedChoice = SeedChoice.DECLINED
            handle.unsetFlags(TorrentFlags.AUTO_MANAGED)
            handle.pause()
            record.paused = true
        }
        persist()
        refresh()
        scope.launch {
            exportAndMaybeRelease(record)
        }
    }

    /**
     * libtorrent needs a real path, so data is downloaded into app storage and then copied into the
     * user's public Downloads folder. The app copy is dropped unless the user opted in to seeding.
     */
    private fun exportAndMaybeRelease(record: Record) {
        if (record.exporting || record.released) return
        record.exporting = true
        try {
            val handle = handles[record.hash]
            val info = handle?.takeIf { it.isValid }?.torrentFile()
            if (info != null) {
                val storage = info.files()
                val progress = handle.fileProgress(org.libtorrent4j.swig.file_progress_flags_t())
                for (i in 0 until info.numFiles()) {
                    if (i in record.exported || !record.wanted.getOrElse(i) { true }) continue
                    if (progress.getOrElse(i) { 0L } < storage.fileSize(i)) continue
                    val source = File(record.savePath, storage.filePath(i))
                    if (!source.exists()) continue
                    saveToDownloads(source, storage.filePath(i))?.let { record.exported[i] = it }
                }
            }
            val allExported = info != null && (0 until info.numFiles()).all {
                !record.wanted.getOrElse(it) { true } || it in record.exported
            }
            if (allExported && record.seedChoice != SeedChoice.SEED) release(record)
        } catch (t: Throwable) {
            Log.w(TAG, "Saving to Downloads failed", t)
        } finally {
            record.exporting = false
            persist()
            refresh()
        }
    }

    private fun release(record: Record) {
        handles.remove(record.hash)?.let { session.remove(it) }
        deleteAppCopy(record)
        record.released = true
    }

    private fun deleteAppCopy(record: Record) {
        File(record.savePath, record.name).let { if (it.isDirectory) it.deleteRecursively() else it.delete() }
    }

    /** Removes data in app storage that no live torrent owns (left by removed or older-build torrents). */
    suspend fun clearUnusedData(): Long = withContext(Dispatchers.IO) {
        var freed = 0L
        downloadDir.listFiles()?.forEach { entry ->
            if (records.values.none { !it.released && it.name == entry.name }) {
                freed += entry.walkTopDown().sumOf { if (it.isFile) it.length() else 0L }
                runCatching { entry.deleteRecursively() }
            }
        }
        freed
    }

    /** Copies [source] to `Download/<relativePath>`, returning a uri that identifies the copy. */
    private fun saveToDownloads(source: File, relativePath: String): String? {
        val dir = relativePath.substringBeforeLast('/', "")
        val name = relativePath.substringAfterLast('/')
        val extension = name.substringAfterLast('.', "")
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase())
            ?: "application/octet-stream"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, if (dir.isEmpty()) "Download" else "Download/$dir")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            app.contentResolver.openOutputStream(uri)?.use { out -> source.inputStream().use { it.copyTo(out) } }
            app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return uri.toString()
        }
        @Suppress("DEPRECATION")
        val target = File(File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), dir), name)
        target.parentFile?.mkdirs()
        source.copyTo(target, overwrite = true)
        return Uri.fromFile(target).toString()
    }

    private fun ensurePolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (true) {
                refresh()
                delay(1000)
            }
        }
    }

    // endregion

    // region persistence

    private fun persist() {
        synchronized(lock) {
            val arr = JSONArray()
            records.values.forEach { r ->
                arr.put(
                    JSONObject()
                        .put("hash", r.hash).put("name", r.name).put("savePath", r.savePath)
                        .put("seed", r.seedChoice.name).put("finished", r.finished)
                        .put("paused", r.paused).put("sequential", r.sequential)
                        .put("wanted", JSONArray(r.wanted))
                        .put("fromMagnet", r.fromMagnet).put("totalSize", r.totalSize).put("released", r.released)
                        .put("exported", JSONObject(r.exported.mapKeys { it.key.toString() }))
                )
            }
            indexFile.writeText(arr.toString())
        }
    }

    private fun restore() {
        if (!indexFile.exists()) return
        try {
            val arr = JSONArray(indexFile.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val hash = o.getString("hash")
                val file = File(torrentDir, "$hash.torrent")
                if (!file.exists()) continue
                val wantedArr = o.optJSONArray("wanted")
                val exportedObj = o.optJSONObject("exported")
                val record = Record(
                    hash = hash,
                    name = o.optString("name"),
                    savePath = o.getString("savePath").let { saved ->
                        // Older builds downloaded to shared storage; that path crashes MediaProvider.
                        if (saved.startsWith(app.filesDir.absolutePath)) saved else {
                            val old = File(saved)
                            scope.launch(Dispatchers.IO) { runCatching { old.deleteRecursively() } }
                            downloadDir.absolutePath
                        }
                    },
                    seedChoice = runCatching { SeedChoice.valueOf(o.optString("seed")) }
                        .getOrDefault(SeedChoice.UNDECIDED),
                    finished = o.optBoolean("finished"),
                    paused = o.optBoolean("paused"),
                    sequential = o.optBoolean("sequential"),
                    wanted = (0 until (wantedArr?.length() ?: 0)).map { wantedArr!!.getBoolean(it) },
                    totalSize = o.optLong("totalSize"),
                    fromMagnet = o.optBoolean("fromMagnet"),
                    released = o.optBoolean("released"),
                )
                exportedObj?.keys()?.forEach { record.exported[it.toInt()] = exportedObj.getString(it) }
                records[hash] = record
                if (record.released) continue
                val keepPaused = record.paused || (record.finished && record.seedChoice != SeedChoice.SEED)
                startTorrent(record, TorrentInfo.bdecode(file.readBytes()), paused = keepPaused)
                if (record.finished) scope.launch { exportAndMaybeRelease(record) }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to restore torrents", t)
        }
        scope.launch { clearUnusedData() }
        if (records.isNotEmpty()) {
            ensurePolling()
            if (records.values.any { !it.paused && (!it.finished || it.seedChoice == SeedChoice.SEED) }) {
                TorrentService.start(app)
            }
        }
    }

    // endregion

    companion object {
        private const val TAG = "TorrentEngine"

        @Volatile
        private var instance: TorrentEngine? = null

        /** The engine if it has already been created; never loads libtorrent. */
        fun peekInstance(): TorrentEngine? = instance

        fun getInstance(context: Context): TorrentEngine =
            instance ?: synchronized(this) {
                instance ?: TorrentEngine(context.applicationContext).also { instance = it }
            }

        fun isTorrentUrl(url: String?, contentType: String?): Boolean =
            url?.substringBefore('?')?.endsWith(".torrent", ignoreCase = true) == true ||
                contentType?.substringBefore(';')?.trim().equals("application/x-bittorrent", ignoreCase = true)
    }
}

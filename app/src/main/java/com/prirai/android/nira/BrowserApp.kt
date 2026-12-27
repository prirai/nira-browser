package com.prirai.android.nira

import android.app.Application
import android.content.Context
import android.view.Choreographer
import com.prirai.android.nira.components.Components
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mozilla.components.browser.state.action.SystemAction
import mozilla.components.feature.addons.update.GlobalAddonDependencyProvider
import mozilla.components.support.base.facts.Facts
import mozilla.components.support.base.facts.processor.LogFactProcessor
import mozilla.components.support.base.log.logger.Logger
import mozilla.components.support.ktx.android.content.isMainProcess
import mozilla.components.support.ktx.android.content.runOnlyInMainProcess
import mozilla.components.support.webextensions.WebExtensionSupport
import java.util.concurrent.TimeUnit

class BrowserApp : Application(), coil.ImageLoaderFactory {

    private val logger = Logger("BrowserApp")

    // Default to Dispatchers.Default so launches that don't explicitly ask for
    // Main don't pile onto the main looper right after draw. Sites that need
    // Main (GeckoView extension installs, store observers, flow collectors
    // that update UI) specify Dispatchers.Main explicitly.
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val components by lazy { Components(this) }
    
    // Track startup timing
    private var appStartTime = 0L

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        // Pre-warm the three SharedPreferences files that BrowserActivity.onCreate
        // touches synchronously on Main (scw_preferences via UserPreferences,
        // browser_preferences via Components.preferences, profile_manager via
        // ProfileManager.getInstance). The in-process SharedPreferences cache
        // is a thread-safe singleton per-file; the first getSharedPreferences
        // call on *any* thread parses the XML off disk, and all subsequent
        // reads on any thread hit the in-memory map for free. By kicking the
        // first reads to a background thread here (before Application.onCreate
        // even runs), the Activity's first-touch Main-thread read almost
        // always finds the file already loaded.
        //
        // We swallow exceptions and ignore results: if the warm thread hasn't
        // finished by the time the Activity reads, we lose the race and the
        // Activity does the parse itself (same behaviour as before this
        // change). We never pay a correctness tax.
        if (base != null) {
            Thread({
                runCatching { base.getSharedPreferences("scw_preferences", MODE_PRIVATE) }
                runCatching { base.getSharedPreferences(Components.BROWSER_PREFERENCES, MODE_PRIVATE) }
                runCatching { base.getSharedPreferences("profile_manager", MODE_PRIVATE) }
            }, "nira-prefs-warmup").apply { isDaemon = true }.start()
        }
    }

    override fun onCreate() {
        appStartTime = System.currentTimeMillis()
        super.onCreate()

        if (!isMainProcess()) {
            return
        }
        com.prirai.android.nira.browser.passwords.DeviceLock.install(this)
        if (BuildConfig.DEBUG) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build()
            )
            android.os.StrictMode.setVmPolicy(
                android.os.StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectLeakedSqlLiteObjects().detectActivityLeaks().penaltyLog().build()
            )
            mozilla.components.support.base.log.Log.addSink(
                mozilla.components.support.base.log.sink.AndroidLogSink()
            )
        } else {
            // R8 strips Log.d/i/w in release, so surface Firefox Account / sync failures at error level.
            mozilla.components.support.base.log.Log.addSink(object : mozilla.components.support.base.log.sink.LogSink {
                override fun log(
                    priority: mozilla.components.support.base.log.Log.Priority,
                    tag: String?,
                    throwable: Throwable?,
                    message: String,
                ) {
                    if (priority < mozilla.components.support.base.log.Log.Priority.WARN) return
                    if (tag?.contains("FxA", ignoreCase = true) != true && tag?.contains("Sync", ignoreCase = true) != true) return
                    android.util.Log.e("FxaDiag", "[$tag] $message", throwable)
                }
            })
        }

        // LogFactProcessor forwards every mozilla-components Fact to logcat
        // for the life of the process. That's useful while developing but it
        // is pure CPU + logcat spam in release builds (every URL load, every
        // engine action emits facts). Gate it behind BuildConfig.DEBUG so
        // release users don't pay for it.
        if (BuildConfig.DEBUG) {
            Facts.registerProcessor(LogFactProcessor())
        }

        // CRITICAL: Load NSS native libraries so the Rust megazord can find
        // them via dlopen(). The Rust fxaclient needs NSS for PKCE crypto.
        try {
            System.loadLibrary("mozglue");
            System.loadLibrary("nss3");
            System.loadLibrary("freebl3");
            System.loadLibrary("softokn3");

            // Initialize Rust component infrastructure (NSS, logging, etc.).
            // Use WARN in release so the Rust-side logging bridge is cheap
            // (DEBUG logs every HTTP header, every store action, every
            // syncable-store registration - ~2x the CPU of WARN under load).
            mozilla.components.support.AppServicesInitializer.init(
                mozilla.components.support.AppServicesInitializer.Config(
                    crashReporting = null,
                    logLevel = if (BuildConfig.DEBUG) {
                        mozilla.components.support.base.log.Log.Priority.DEBUG
                    } else {
                        mozilla.components.support.base.log.Log.Priority.WARN
                    },
                )
            )
            mozilla.components.support.rusthttp.RustHttpConfig.setClient(
                lazy { mozilla.components.lib.fetch.httpurlconnection.HttpURLConnectionClient() }
            )
        } catch (e: Exception) {
            android.util.Log.w("BrowserApp", "Rust/NSS init failed (sync may be unavailable)", e)
        }

        // GeckoRuntime.create requires the main thread. It calls
        // `ThreadUtils.assertOnUiThread()` as its first act and crashes with
        // IllegalThreadStateException otherwise. An earlier revision of this
        // file tried to kick engine construction off onto a background
        // thread with a `by lazy` SYNCHRONIZED latch for correctness; that
        // crashed on launch because `by lazy` runs its init block on
        // whichever thread first forces the lazy, not on Main. The whole
        // engine chain (runtime, UserJsManager disk write,
        // WebCompatFeature.install) therefore has to happen on Main.
        //
        // warmUp() itself is a cheap "run some pre-warm tasks on Gecko
        // threads" that returns immediately; the heavy work is inside
        // GeckoRuntime.create during the `engine` lazy's initialisation.
        // So this call is effectively equivalent to "force the engine
        // lazy on Main"; keeping warmUp() for its documented pre-warm
        // benefit.
        components.engine.warmUp()
        com.prirai.android.nira.push.PushService.sync(this)

        // Theme + DynamicColors are applied in BrowserActivity.onCreate before
        // super.onCreate - the Application-level pass was redundant work
        // (AppCompatDelegate.setDefaultNightMode is a no-op on repeat calls
        // but still touches resources, and DynamicColors.applyToActivitiesIfAvailable
        // registered an ActivityLifecycleCallbacks that fires on every activity
        // create - we don't need both the Application-wide hook *and* the
        // per-Activity apply call).

        logger.info("App onCreate completed in ${System.currentTimeMillis() - appStartTime}ms")

        // CRITICAL: Restore browser state as early as possible but async
        // This ensures tabs are available quickly without blocking
        restoreBrowserState()

        // Defer heavy initialization until **after the first frame is drawn**.
        //
        // Previously this was `applicationScope.launch(Dispatchers.Main) { ... }`,
        // which only posts to the main looper's message queue; the runnable
        // runs on the next main-loop iteration, which is almost always
        // *before* the Activity's first draw completes. That made the
        // "post-first-frame" scheduling name a lie and caused the fxa auth
        // feature, extension installs, PSL prefetch, etc. to pile up on Main
        // in the same frame the Activity is trying to lay out.
        //
        // Choreographer.postFrameCallback fires at the start of the next
        // frame vsync, which is after at least one frame commit has happened
        // on the main thread. That is a real "after first frame" signal.
        // We hop to applicationScope.launch(Dispatchers.Main) inside the
        // callback so initializeAfterFirstFrame runs in a coroutine as before.
        Choreographer.getInstance().postFrameCallback {
            applicationScope.launch(Dispatchers.Main) {
                initializeAfterFirstFrame()
            }
        }
    }

    private fun initializeAfterFirstFrame() {
        logger.info("Starting deferred initialization (${System.currentTimeMillis() - appStartTime}ms after app start)")

        // Install store-level side effects (icons engine observer,
        // webNotificationFeature delegate, MediaSessionFeature service bind,
        // sleepingTabsManager state-flow collector). All require Main and we
        // are already on Main here (Choreographer frame callback -> Main
        // launch). bootstrapStore is idempotent, so this is safe even if
        // some future caller forces components.store earlier.
        components.bootstrapStore()

        // Initialize web extensions - MUST run on Main thread due to GeckoView Handler requirements
        applicationScope.launch(Dispatchers.Main) {
            initializeWebExtensions()
        }
        
        applicationScope.launch(Dispatchers.Main) {
            try {
                com.prirai.android.nira.ai.PageTextBridge.install(components.engine)
            } catch (e: Exception) {
                android.util.Log.w("NiraAi", "page-text bridge setup failed", e)
            }
        }

        applicationScope.launch(Dispatchers.Main) {
            runCatching { com.prirai.android.nira.downloads.DownloadNameBridge.install(components.engine) }
        }

        applicationScope.launch(Dispatchers.IO) {
            runCatching { com.prirai.android.nira.feeds.FeedWorker.sync(this@BrowserApp) }
        }

        // Install the FxA WebChannel extension for OOB redirect handling
        applicationScope.launch(Dispatchers.Main) {
            try {
                components.engine.installBuiltInWebExtension(
                    url = "resource://android/assets/extensions/fxawebchannel/",
                    id = "fxa@mozac.org",
                    onSuccess = { ext ->
                        com.prirai.android.nira.browser.sync.FxaSyncManager.webChannelExtension = ext
                    },
                    onError = { err ->
                        android.util.Log.e("FxaAuth", "FxA extension install FAILED", err)
                    }
                )
            } catch (e: Exception) {
                android.util.Log.e("FxaAuth", "FxA extension install exception", e)
            }
        }

        // Background-playback extension: install/uninstall is reactive
        // to BackgroundPlaybackAllowlist.origins. Empty allow-list ->
        // extension not installed (nothing is injected into any page);
        // non-empty allow-list -> extension installed and the
        // per-origin bridge pushes the current set.
        //
        // See NiraBgPlayController for the state machine; see
        // assets/extensions/nira-bg-play/{manifest.json,background.js,
        // content.js} for the extension side (content.js gates per
        // window.location.origin via a background.js query, fail-closed
        // with a 250 ms timeout).
        applicationScope.launch(Dispatchers.Main) {
            try {
                val allowlist =
                    com.prirai.android.nira.permissions.BackgroundPlaybackAllowlist
                        .getInstance(this@BrowserApp)
                // One-time migration: if the deprecated global pref was
                // enabled, seed the allow-list with YouTube origins so
                // existing users keep working after upgrade.
                val legacyPref = com.prirai.android.nira.preferences
                    .UserPreferences(this@BrowserApp).backgroundPlaybackYoutube
                allowlist.migrateFromLegacyGlobalPref(enabledBefore = legacyPref)

                com.prirai.android.nira.permissions.NiraBgPlayController(
                    applicationContext = this@BrowserApp,
                    engine = components.engine,
                    allowlist = allowlist,
                    scope = applicationScope,
                ).start()

                // Pause tabs that are playing media when the app goes
                // into the background, UNLESS their origin is on the
                // allow-list. Covers every "left the app" path -
                // HOME button, back-to-launcher, screen-off, task
                // switch - not just the task-removed-from-recents
                // path handled by MediaSessionService.onTaskRemoved.
                com.prirai.android.nira.permissions.BackgroundPlaybackGuard
                    .install(components.store, allowlist)
            } catch (e: Exception) {
                android.util.Log.w("NiraBgPlay", "controller setup exception", e)
            }
        }

        com.prirai.android.nira.webapp.PwaIconFetcher.init(this)
        try {
            com.prirai.android.nira.webapp.WebAppUpdateWorker.ensureScheduled(this@BrowserApp)
        } catch (t: Throwable) {
            android.util.Log.w("WebAppManager", "WebAppUpdateWorker.ensureScheduled failed", t)
        }

        // fxaAuthFeature needs to be touched on Main before any FxA redirect
        // URL is processed by AppRequestInterceptor, because its lazy init
        // wires up `appRequestInterceptor.fxaInterceptor`. The old code did
        // this inline during initializeAfterFirstFrame, which forced a 30-100 ms
        // chain (FxaAccountManager construction, Rust appservices classload,
        // GlobalSyncableStoreProvider.configureStore x3) onto the Main-dispatched
        // continuation that runs the moment Choreographer fires.
        //
        // Routing it through visualCompletenessQueue.runIfReadyOrQueue
        // guarantees it runs on Main (the queue uses Dispatchers.Main
        // internally) but after .ready() is called further down in this
        // function - i.e. after everything else in initializeAfterFirstFrame
        // has at least been dispatched. The window between "frame drawn" and
        // "fxa auth feature ready" is still well under a second on any
        // real device, which is far faster than any plausible OAuth callback
        // the user could trigger.
        components.visualCompletenessQueue.runIfReadyOrQueue {
            try {
                components.fxaAuthFeature
                logger.info("FxA auth feature initialized")
            } catch (_: Exception) { /* sync unavailable */ }
        }

        // Initialize Firefox Sync (non-blocking — degrades gracefully if unavailable).
        // Pre-register the three syncable stores from IO so we don't pay the
        // three static-map puts + reflection overhead on Main inside the
        // fxaSyncManager lazy.
        applicationScope.launch(Dispatchers.IO) {
            try {
                android.util.Log.d("FxaAuth", "starting FxA")
                components.registerSyncableStores()
                components.fxaSyncManager.start()
                components.fxaSyncManager.startPublishingTabs(components.store, components.remoteTabsStorage)
                logger.info("FxA sync manager start() completed")
            } catch (e: Exception) {
                android.util.Log.e("FxaAuth", "FxA startup failed", e)
            }
        }

        // Schedule the periodic per-site cookie sweeper. Idempotent -
        // existing periodic work is KEPT, so this call is a no-op on
        // every cold-start after the first.
        applicationScope.launch(Dispatchers.IO) {
            try {
                com.prirai.android.nira.privacy.cookies.CookiePolicyScheduler
                    .ensureScheduled(this@BrowserApp)
            } catch (t: Throwable) {
                logger.warn("CookiePolicyScheduler.ensureScheduled failed", t)
            }
        }

        // Collect incoming FxA tabs (e.g. Send Tab from another device)
        applicationScope.launch(Dispatchers.Main) {
            try {
                components.fxaSyncManager.incomingTabs.collect { tabReceived ->
                    val entries = tabReceived.entries
                    entries.forEach { tab ->
                        components.tabsUseCases.addTab(
                            url = tab.url,
                            selectTab = entries.size == 1,
                        )
                    }
                }
            } catch (_: Exception) { /* sync unavailable */ }
        }
        
        // Queue storage warming for after visual completeness
        queueStorageWarmup()
        
        // Warm up web app manifest storage in background
        applicationScope.launch(Dispatchers.IO) {
            components.webAppManifestStorage.warmUpScopes(System.currentTimeMillis())
        }

        // Warm the Public Suffix List once per process on IO. Previously this
        // was done per-Activity-start on the main thread via view.post, which
        // forced the ~200 KB PSL parse into the first-frame budget.
        applicationScope.launch(Dispatchers.IO) {
            components.publicSuffixList.prefetch()
        }
        
        com.prirai.android.nira.webapp.WebAppLinkRouter.start(this, applicationScope)

        // Restore downloads in background
        applicationScope.launch(Dispatchers.Main) {
            components.downloadsUseCases.restoreDownloads()
            // No service survives a process death, so anything still marked active is really
            // stopped; show it as paused so Resume continues from the saved parts.
            components.store.state.downloads.values
                .filter {
                    it.status == mozilla.components.browser.state.state.content.DownloadState.Status.DOWNLOADING ||
                        it.status == mozilla.components.browser.state.state.content.DownloadState.Status.INITIATED
                }
                .forEach {
                    components.store.dispatch(
                        mozilla.components.browser.state.action.DownloadAction.UpdateDownloadAction(
                            it.copy(status = mozilla.components.browser.state.state.content.DownloadState.Status.PAUSED),
                        ),
                    )
                }
        }
        
        // Mark the visual completeness queue as ready - this will run all queued tasks
        applicationScope.launch(Dispatchers.Main) {
            components.visualCompletenessQueue.ready()
            logger.info("Visual completeness queue ready")
        }
    }
    
    private fun queueStorageWarmup() {
        // Previously went through visualCompletenessQueue.runIfReadyOrQueue
        // (which internally launches on Main) only to immediately launch
        // again on IO. We are already past the Choreographer first-frame
        // callback at this point, so one direct IO launch is enough.
        applicationScope.launch(Dispatchers.IO) {
            // Warm up available storage - resolving the lazy opens the
            // Places Rust DB.
            components.historyStorage
            logger.info("Storage warmup completed")
        }
    }

    private fun initializeWebExtensions() {
        try {
            GlobalAddonDependencyProvider.initialize(
                components.addonManager,
                components.addonUpdater,
                onCrash = { logger.error("Addon dependency provider crashed", it) },
            )
            WebExtensionSupport.initialize(
            components.engine,
            components.store,
            // AC 156 added an explicit `isPrivate` boolean as the 5th
            // parameter (previously the private-flag was inferred from the
            // browsing mode). `selected` is the 4th param - respect the
            // extension's choice instead of hard-coding `selectTab = true`.
            onNewTabOverride = { _, engineSession, url, selected, isPrivate ->
                components.tabsUseCases.addTab(
                    url = url,
                    selectTab = selected,
                    engineSession = engineSession,
                    private = isPrivate,
                )
            },
                onCloseTabOverride = { _, sessionId ->
                    components.tabsUseCases.removeTab(sessionId)
                },
                onSelectTabOverride = { _, sessionId ->
                    components.tabsUseCases.selectTab(sessionId)
                },
                onExtensionsLoaded = { extensions ->
                    components.addonUpdater.registerForFutureUpdates(extensions)
                    applicationScope.launch(Dispatchers.IO) {
                        val profileId = com.prirai.android.nira.browser.profile.ProfileManager
                            .getInstance(this@BrowserApp).getActiveProfile().id
                        com.prirai.android.nira.browser.profile.ProfileAddonPolicy
                            .applyForProfile(this@BrowserApp, profileId)
                    }
                },
                onUpdatePermissionRequest = components.addonUpdater::onUpdatePermissionRequest,
            )
        } catch (e: UnsupportedOperationException) {
            Logger.error("Failed to initialize web extension support", e)
        }
    }

    private fun restoreBrowserState() {
        // Do the heavy session-file deserialise on IO (that is what P1-11
        // originally targeted: the session file is potentially multi-megabyte
        // and historically blocked the first frame). But
        // AutoSave.periodicallyInForeground installs a lifecycle observer
        // on ProcessLifecycleOwner via LifecycleRegistry.addObserver, which
        // enforces Main-thread access. So hop to Main for just the autoSave
        // wiring.
        applicationScope.launch(Dispatchers.IO) {
            components.tabsUseCases.restore(components.sessionStorage)
            withContext(Dispatchers.Main) {
                components.sessionStorage.autoSave(components.store)
                    .periodicallyInForeground(interval = 30, unit = TimeUnit.SECONDS)
                    .whenGoingToBackground()
                    .whenSessionsChange()
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)

        runOnlyInMainProcess {
            components.icons.onTrimMemory(level)
            com.prirai.android.nira.utils.FaviconCache.getInstance(this).onTrimMemory(level)
            components.store.dispatch(SystemAction.LowMemoryAction(level))
            components.sleepingTabsManager.onTrimMemory(components.store, level)
        }
    }

    /**
     * Coil's default memory cache is 25% of the app's max heap - a triple-digit
     * MB allowance on this class of device. Nira only uses Coil for the homepage
     * background and a few addon icons, so a fixed 24MB keeps every image the
     * app actually shows resident while capping the bitmap floor.
     */
    override fun newImageLoader(): coil.ImageLoader =
        coil.ImageLoader.Builder(this)
            .memoryCache {
                coil.memory.MemoryCache.Builder(this)
                    .maxSizeBytes(24 * 1024 * 1024)
                    .build()
            }
            .crossfade(true)
            .build()
}

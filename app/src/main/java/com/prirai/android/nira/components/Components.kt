package com.prirai.android.nira.components

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import androidx.core.app.NotificationManagerCompat
import com.prirai.android.nira.BrowserActivity
import com.prirai.android.nira.R
import com.prirai.android.nira.downloads.DownloadService
import com.prirai.android.nira.media.MediaSessionService
import com.prirai.android.nira.middleware.FaviconMiddleware
import com.prirai.android.nira.perf.VisualCompletenessQueue
import com.prirai.android.nira.preferences.UserPreferences
import com.prirai.android.nira.request.AppRequestInterceptor
import com.prirai.android.nira.settings.ThemeChoice
import com.prirai.android.nira.share.SaveToPDFMiddleware
import com.prirai.android.nira.utils.ClipboardHandler
import com.prirai.android.nira.utils.FaviconCache
import com.prirai.android.nira.utils.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import mozilla.components.browser.engine.gecko.GeckoEngine
import mozilla.components.browser.engine.gecko.ext.toContentBlockingSetting
import mozilla.components.browser.engine.gecko.fetch.GeckoViewFetchClient
import mozilla.components.browser.engine.gecko.permission.GeckoSitePermissionsStorage
import mozilla.components.browser.icons.BrowserIcons
import mozilla.components.browser.session.storage.SessionStorage
import mozilla.components.browser.state.action.DefaultDesktopModeAction
import mozilla.components.browser.state.engine.EngineMiddleware
import mozilla.components.browser.state.engine.middleware.SessionPrioritizationMiddleware
import mozilla.components.browser.state.engine.middleware.TranslationsMiddleware
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.browser.storage.sync.PlacesBookmarksStorage
import mozilla.components.browser.storage.sync.PlacesHistoryStorage
import mozilla.components.browser.storage.sync.RemoteTabsStorage
import mozilla.components.concept.base.crash.CrashReporting
import mozilla.components.browser.thumbnails.ThumbnailsMiddleware
import mozilla.components.browser.thumbnails.storage.ThumbnailStorage
import mozilla.components.browser.thumbnails.loader.ThumbnailLoader
import mozilla.components.concept.engine.DefaultSettings
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.mediaquery.PreferredColorScheme
import mozilla.components.concept.fetch.Client
import mozilla.components.feature.accounts.FirefoxAccountsAuthFeature
import mozilla.components.feature.addons.AddonManager
import mozilla.components.feature.addons.amo.AMOAddonsProvider
import mozilla.components.feature.addons.migration.DefaultSupportedAddonsChecker
import mozilla.components.feature.addons.update.DefaultAddonUpdater
import mozilla.components.feature.app.links.AppLinksInterceptor
import mozilla.components.feature.app.links.AppLinksUseCases
import mozilla.components.feature.contextmenu.ContextMenuUseCases
import mozilla.components.feature.customtabs.store.CustomTabsServiceStore
import mozilla.components.support.utils.DefaultDateTimeProvider
import mozilla.components.feature.downloads.DefaultFileSizeFormatter
import com.prirai.android.nira.downloads.DownloadConfirmationMiddleware
import mozilla.components.feature.downloads.DownloadEstimator
import mozilla.components.feature.downloads.DownloadMiddleware
import mozilla.components.feature.downloads.DownloadsUseCases
import mozilla.components.feature.media.MediaSessionFeature
import mozilla.components.feature.media.middleware.RecordingDevicesMiddleware
import mozilla.components.feature.prompts.PromptMiddleware
import mozilla.components.feature.prompts.file.FileUploadsDirCleaner
import mozilla.components.feature.pwa.ManifestStorage
import mozilla.components.feature.pwa.WebAppInterceptor
import mozilla.components.feature.pwa.WebAppShortcutManager
import mozilla.components.feature.pwa.WebAppUseCases
import mozilla.components.feature.readerview.ReaderViewMiddleware
import mozilla.components.feature.recentlyclosed.RecentlyClosedMiddleware
import mozilla.components.feature.recentlyclosed.RecentlyClosedTabsStorage
import mozilla.components.feature.search.SearchApplicationName
import mozilla.components.feature.search.SearchDeviceType
import mozilla.components.feature.search.SearchUpdateChannel
import mozilla.components.feature.search.SearchUseCases
import mozilla.components.feature.search.middleware.SearchMiddleware
import mozilla.components.feature.search.region.RegionMiddleware
import mozilla.components.feature.search.storage.SearchEngineSelectorConfig
import mozilla.components.feature.session.HistoryDelegate
import mozilla.components.feature.session.SessionUseCases
import mozilla.components.feature.session.middleware.LastAccessMiddleware
import mozilla.components.feature.session.middleware.undo.UndoMiddleware
import mozilla.components.feature.sitepermissions.OnDiskSitePermissionsStorage
import mozilla.components.feature.tabs.TabsUseCases
import mozilla.components.feature.webcompat.WebCompatFeature
import mozilla.components.feature.webnotifications.WebNotificationFeature
import mozilla.components.lib.publicsuffixlist.PublicSuffixList
import mozilla.components.concept.sync.SyncEngine
import mozilla.components.service.fxa.sync.GlobalSyncableStoreProvider
import mozilla.components.service.location.LocationService
import com.prirai.android.nira.privacy.PrivateNotificationService
import mozilla.components.feature.privatemode.notification.PrivateNotificationFeature
import com.prirai.android.nira.browser.shortcuts.ShortcutsRepository
import mozilla.components.feature.tab.collections.TabCollectionStorage
import mozilla.components.feature.top.sites.PinnedSiteStorage
import mozilla.components.support.base.android.NotificationsDelegate
import mozilla.components.support.base.worker.Frequency
import mozilla.appservices.remotesettings.RemoteSettingsServer
import mozilla.components.support.remotesettings.RemoteSettingsService
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.util.concurrent.TimeUnit


private const val DAY_IN_MINUTES = 24 * 60L
private const val RECENTLY_CLOSED_MAX = 10

/** No-op [CrashReporting] for components that require one but Nira has no crash service. */
private val noOpCrashReporter = object : CrashReporting {
    override fun submitCaughtException(throwable: Throwable) = kotlinx.coroutines.Job()
    override fun recordCrashBreadcrumb(breadcrumb: mozilla.components.concept.base.crash.Breadcrumb) = Unit
}

open class Components(private val applicationContext: Context) {
    
    // Visual completeness queue for deferred initialization.
    // Lazy so the Mutex + mutableListOf allocation is skipped if nothing
    // ever queues against it (test fixtures, headless flows).
    val visualCompletenessQueue by lazy { VisualCompletenessQueue() }
    companion object {
        const val BROWSER_PREFERENCES = "browser_preferences"
    }

    val publicSuffixList by lazy { PublicSuffixList(applicationContext) }

    val clipboardHandler by lazy { ClipboardHandler(applicationContext) }

    val faviconCache by lazy { FaviconCache.getInstance(applicationContext) }

    val tabGroupManager by lazy {
        com.prirai.android.nira.browser.tabgroups.UnifiedTabGroupManager.getInstance(applicationContext)
    }

    val fileSizeFormatter by lazy { DefaultFileSizeFormatter(applicationContext) }

    val dateTimeProvider by lazy { DefaultDateTimeProvider() }

    val downloadEstimator by lazy { DownloadEstimator(dateTimeProvider) }

    // Method reference instead of lambda-wrapping-lambda - the previous form
    // `by lazy { { applicationContext.packageName } }` built the inner lambda
    // the first time the lazy was read; the method reference below produces
    // a single `Function0` instance with no captured closure.
    val packageNameProvider: () -> String = applicationContext::getPackageName

    // Lazy so that merely constructing Components does not open the
    // "browser_preferences" SharedPreferences file (a synchronous XML read).
    // The field is only touched from a handful of settings call sites, all
    // off the critical startup path.
    val preferences: SharedPreferences by lazy {
        applicationContext.getSharedPreferences(BROWSER_PREFERENCES, Context.MODE_PRIVATE)
    }


    fun darkEnabled(url: String? = null): PreferredColorScheme {
        val darkOn =
                (applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                        Configuration.UI_MODE_NIGHT_YES
        
        // Check per-site override first
        if (url != null) {
            val siteDarkMode = applicationContext.getSharedPreferences("site_dark_mode_override", Context.MODE_PRIVATE)
            if (siteDarkMode.contains(url)) {
                val override = siteDarkMode.getString(url, "")
                return when (override) {
                    "dark" -> PreferredColorScheme.Dark
                    "light" -> PreferredColorScheme.Light
                    else -> PreferredColorScheme.Dark // Fallback
                }
            }
        }
        
        // Use global web theme
        return when {
            UserPreferences(applicationContext).webThemeChoice == ThemeChoice.DARK.ordinal -> PreferredColorScheme.Dark
            UserPreferences(applicationContext).webThemeChoice == ThemeChoice.LIGHT.ordinal -> PreferredColorScheme.Light
            darkOn -> PreferredColorScheme.Dark
            else -> PreferredColorScheme.Light
        }
    }

    val appRequestInterceptor by lazy {
        AppRequestInterceptor(applicationContext)
    }

    // Engine Settings
    //
    // Memoised with `by lazy` so a second access does not rebuild DefaultSettings
    // and re-read 8+ SharedPreferences keys. The only consumer is the `engine`
    // lazy below (GeckoEngine takes the settings by reference at construction
    // time), so caching the instance is safe - runtime mutations go through
    // `engine.settings.X = Y` on the live settings object (see
    // applyPrivacyEngineSettings). The previous getter form was accidentally
    // reconstructing on every read.
    private val engineSettings: DefaultSettings by lazy {
        DefaultSettings().apply {
            historyTrackingDelegate = HistoryDelegate(lazyHistoryStorage)
            requestInterceptor = appRequestInterceptor
            // Off by default; user can flip via Advanced Settings.
            remoteDebuggingEnabled = UserPreferences(applicationContext).remoteDebugging
            supportMultipleWindows = true
            enterpriseRootsEnabled = false // SECURITY: Third-party certs disabled
            if (!UserPreferences(applicationContext).autoFontSize) {
                fontSizeFactor = UserPreferences(applicationContext).fontSizeFactor
                automaticFontSizeAdjustment = false
            }
            preferredColorScheme = darkEnabled()
            javascriptEnabled = UserPreferences(applicationContext).javaScriptEnabled
            val prefs = UserPreferences(applicationContext)
            httpsOnlyMode = prefs.getHttpsOnlyMode()
            dohSettingsMode = prefs.getDohSettingsMode()
            dohProviderUrl = prefs.dohProviderUrl
            globalPrivacyControlEnabled = prefs.globalPrivacyControl
        }
    }

    fun applyPrivacyEngineSettings() {
        val prefs = UserPreferences(applicationContext)
        engine.settings.httpsOnlyMode = prefs.getHttpsOnlyMode()
        engine.settings.dohSettingsMode = prefs.getDohSettingsMode()
        engine.settings.dohProviderUrl = prefs.dohProviderUrl
        engine.settings.globalPrivacyControlEnabled = prefs.globalPrivacyControl
    }

    // Lazy so NotificationManagerCompat.from is not resolved until the
    // notifications delegate is actually needed. The two consumers
    // (notificationsDelegate and webNotificationFeature) are both lazy.
    private val notificationManagerCompat by lazy {
        NotificationManagerCompat.from(applicationContext)
    }

    val notificationsDelegate: NotificationsDelegate by lazy {
        NotificationsDelegate(
            notificationManagerCompat,
        )
    }

    /**
     * Global web-notification feature. Initialised exactly once for the app
     * process (upstream doc: "Initialize this feature globally once on app
     * start"). The `init` block registers a delegate with the engine, so
     * simply resolving this lazy property is enough - we never call methods
     * on it directly. It is anchored here in Components so the graph owns
     * its lifetime; previously the constructor call was dropped on the floor
     * inside `store.apply { ... }`, leaving no strong reference outside the
     * engine's internal registration map.
     *
     * # PWA / Web Push status
     * Server-initiated web push (Notification subscribed via a service
     * worker's `pushManager.subscribe()`) additionally requires
     * `mozilla.components.feature.push.AutoPushFeature` and a concrete
     * `PushService`. As of mozilla-components v153 the only shipped service
     * implementation is `lib-push-firebase` (Firebase Cloud Messaging), which
     * requires adding `google-services.json`, the Google Services Gradle
     * plugin, and `firebase-messaging` - all Google-proprietary dependencies
     * that a privacy-focused browser probably should not ship by default.
     * The removed `lib-push-amazon` module and community UnifiedPush
     * adapters are no longer part of upstream. Foreground web notifications
     * still work via the [WebNotificationFeature] above; only background
     * server-pushed subscriptions are gated on adding a `PushService`.
     */
    val webNotificationFeature: WebNotificationFeature by lazy {
        WebNotificationFeature(
            context = applicationContext,
            engine = engine,
            browserIcons = icons,
            smallIcon = R.drawable.ic_notification,
            sitePermissionsStorage = permissionStorage,
            activityClass = BrowserActivity::class.java,
            notificationsDelegate = notificationsDelegate,
        )
    }

    // Lazy so that merely touching Components does not eagerly construct the
    // DefaultAddonUpdater (which registers WorkManager polling for addon
    // updates and resolves `notificationsDelegate`). Only consumed from
    // BrowserApp.initializeAfterFirstFrame.
    val addonUpdater by lazy {
        DefaultAddonUpdater(
            applicationContext,
            Frequency(1, TimeUnit.DAYS),
            store,
            Dispatchers.Main,
        )
    }

    // Engine
    open val engine: Engine by lazy {
        GeckoEngine(applicationContext, engineSettings, runtime).also {
            WebCompatFeature.install(it)
        }
    }

    open val client: Client by lazy { GeckoViewFetchClient(applicationContext, runtime) }

    val icons by lazy { BrowserIcons(applicationContext, client) }

    // Storage
    private val lazyHistoryStorage = lazy { PlacesHistoryStorage(applicationContext) }
    val historyStorage by lazy { lazyHistoryStorage.value }

    private val lazyBookmarksStorage = lazy { PlacesBookmarksStorage(applicationContext) }
    val bookmarksStorage by lazy { lazyBookmarksStorage.value }

    /** Firefox password manager: encrypted logins store that also syncs through Firefox Sync. */
    val passwordsStorage by lazy {
        mozilla.components.service.sync.logins.SyncableLoginsStorage(
            applicationContext,
            lazy {
                mozilla.components.lib.dataprotect.SecureAbove22Preferences(
                    applicationContext,
                    "nira_logins",
                    forceInsecure = false,
                    noOpCrashReporter,
                )
            },
        ).also {
            mozilla.components.service.sync.logins.GlobalLoginsDependencyProvider.initialize(lazyOf(it))
        }
    }

    /** Credit cards and addresses; encrypted at rest and synced through Firefox Sync. */
    private val lazyAutofillStorage = lazy {
        mozilla.components.service.sync.autofill.AutofillCreditCardsAddressesStorage(
            applicationContext,
            lazy {
                mozilla.components.lib.dataprotect.SecureAbove22Preferences(
                    applicationContext,
                    "nira_autofill",
                    forceInsecure = false,
                    noOpCrashReporter,
                )
            },
        ).also {
            mozilla.components.service.sync.autofill.GlobalAutofillDependencyProvider.initialize(lazyOf(it))
        }
    }
    val autofillStorage by lazy { lazyAutofillStorage.value }

    val remoteTabsStorage by lazy {
        RemoteTabsStorage(applicationContext, noOpCrashReporter)
    }

    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val sessionStorage by lazy { SessionStorage(applicationContext, engine, noOpCrashReporter, applicationScope) }

    val recentlyClosedTabsStorage by lazy {
        RecentlyClosedTabsStorage(applicationContext, engine, noOpCrashReporter)
    }

    val permissionStorage by lazy { GeckoSitePermissionsStorage(
            runtime,
            OnDiskSitePermissionsStorage(applicationContext, applicationScope, engine),
        ) }

    val thumbnailStorage by lazy { ThumbnailStorage(applicationContext) }
    val thumbnailLoader by lazy { ThumbnailLoader(thumbnailStorage) }
    
    val profileManager by lazy { 
        com.prirai.android.nira.browser.profile.ProfileManager.getInstance(applicationContext)
    }
    
    val downloadConfirmationMiddleware by lazy {
        DownloadConfirmationMiddleware(applicationContext)
    }

    val profileMiddleware by lazy {
        com.prirai.android.nira.browser.profile.ProfileMiddleware(profileManager)
    }

    /**
     * One-time migration that clears the legacy
     * `"profile_default"` sentinel from
     * [mozilla.components.browser.state.state.TabSessionState.contextId] back
     * to `null` on every restored tab, so the default profile shares Gecko's
     * default partition with custom tabs. Runs exactly once per install,
     * gated by the pref `nira.tabs.profile.defaultMigrate.v2` (see
     * [UserPreferences.defaultProfileMigrationDone]). Placed first in the
     * middleware chain so it can intercept
     * [mozilla.components.browser.state.action.TabListAction.RestoreAction]
     * before the reducer applies it.
     */
    val defaultProfileTabMigration by lazy {
        com.prirai.android.nira.browser.profile.DefaultProfileTabMigration(applicationContext)
    }

    val remoteSettingsService by lazy {
        RemoteSettingsService(
            applicationContext,
            RemoteSettingsServer.Prod,
            channel = "release",
            isLargeScreenSize = Utils.isTablet(applicationContext),
        )
    }

    val store by lazy {
        BrowserStore(
                middleware = listOf(
                        // MUST be first: rewrites TabListAction.RestoreAction so restored
                        // tabs with null/empty contextId get adopted by the default profile
                        // before any downstream middleware (Undo, Thumbnails, TabGroup, etc.)
                        // observes them. Guarded by the `nira.tabs.profile.defaultMigrate`
                        // pref so it self-disables after the first successful run.
                        defaultProfileTabMigration,
                        downloadConfirmationMiddleware,
                        DownloadMiddleware(
                            applicationContext,
                            DownloadService::class.java,
                            { true },
                            downloadFileUtils = mozilla.components.support.utils.DefaultDownloadFileUtils(
                                context = applicationContext,
                                downloadLocation = {
                                    android.os.Environment.getExternalStoragePublicDirectory(
                                        android.os.Environment.DIRECTORY_DOWNLOADS
                                    ).path
                                },
                            ),
                        ),
                        ReaderViewMiddleware(),
                        ThumbnailsMiddleware(thumbnailStorage),
                        FaviconMiddleware(faviconCache),
                        UndoMiddleware(),
                        RegionMiddleware(
                                applicationContext,
                                LocationService.default(),
                                applicationScope = applicationScope
                        ),
                        SearchMiddleware(
                            applicationContext,
                            searchEngineSelectorConfig = SearchEngineSelectorConfig(
                                appName = SearchApplicationName.FIREFOX_ANDROID,
                                appVersion = com.prirai.android.nira.BuildConfig.VERSION_NAME,
                                deviceType = if (Utils.isTablet(applicationContext)) {
                                    SearchDeviceType.TABLET
                                } else {
                                    SearchDeviceType.SMARTPHONE
                                },
                                experiment = "",
                                updateChannel = SearchUpdateChannel.RELEASE,
                                service = remoteSettingsService,
                            ),
                        ),
                        RecordingDevicesMiddleware(applicationContext, notificationsDelegate, applicationScope),
                        // NIRA: Throttle high-frequency media-session churn from YouTube
                        // et al. that would otherwise cause AC's AudioFocus.request() to
                        // fire multiple times in quick succession and trigger an
                        // AUDIOFOCUS_REQUEST_DELAYED -> controller.pause() cycle.
                        com.prirai.android.nira.middleware.MediaSessionThrottleMiddleware(),
                        PromptMiddleware(applicationScope),
                        LastAccessMiddleware(),
                        RecentlyClosedMiddleware(
                            lazy<RecentlyClosedMiddleware.Storage> { recentlyClosedTabsStorage },
                            RECENTLY_CLOSED_MAX,
                            applicationScope,
                        ),
                        SaveToPDFMiddleware(applicationContext),
                        // Pass the Lazy directly so adding the middleware to the
                        // store does not force tabGroupManager construction (which
                        // opens a Room database on first touch).
                        com.prirai.android.nira.browser.tabgroups.TabGroupMiddleware(
                            lazy { tabGroupManager }
                        ),
                        profileMiddleware,  // Use the exposed instance
                        SessionPrioritizationMiddleware(),
                        TranslationsMiddleware(
                            engine = engine,
                            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
                            isTranslationsEnabled = { UserPreferences(applicationContext).translationsEnabled },
                        )
                ) + EngineMiddleware.create(
                    engine,
                    trimMemoryAutomatically = false,
                )
        ).apply {
            // Only the desktop-mode initial dispatch stays here, because it
            // seeds state the reducer needs before any tab is restored. All
            // the heavy registrations below (icons.install, webNotificationFeature,
            // MediaSessionFeature.start, sleepingTabsManager.start) have moved
            // to bootstrapStore() so they run after the first frame instead of
            // during the store-construction burst on whichever thread first
            // touches components.store.
            val prefs = UserPreferences(applicationContext)
            val desktopDefault = if (prefs.hasDesktopModeDefault()) {
                prefs.desktopModeDefault
            } else {
                Utils.isTablet(applicationContext)
            }
            dispatch(DefaultDesktopModeAction.DesktopModeUpdated(desktopDefault))
        }
    }

    /**
     * Guards [bootstrapStore] against double-invocation. The method is called
     * from `BrowserApp.initializeAfterFirstFrame`; this flag makes a hypothetical
     * second call (e.g. a future test harness or a re-entry from a process
     * warm start) a no-op instead of double-registering engine observers.
     */
    @Volatile
    private var storeBootstrapped = false

    /**
     * Installs the store-level side effects that used to run inside
     * `store.apply { ... }`:
     *
     * - [BrowserIcons.install] (favicon fetching on page-load actions)
     * - [WebNotificationFeature] lazy touch (its `init` block registers the
     *   web-notification delegate with the engine; the field keeps the
     *   delegate strongly reachable beyond the engine's internal registry)
     * - [MediaSessionFeature.start] (binds [MediaSessionService] so media
     *   playback can continue in the background with a notification)
     * - [sleepingTabsManager.start] (observes tab selection and suspends
     *   idle non-selected tabs)
     *
     * Must be called on the **main thread** - all four callees ultimately
     * register observers with GeckoView, which requires a Handler bound to
     * the main looper. Called from [com.prirai.android.nira.BrowserApp]
     * once Choreographer confirms the first frame has been scheduled.
     *
     * Idempotent via [storeBootstrapped]; safe to call more than once.
     */
    fun bootstrapStore() {
        if (storeBootstrapped) return
        storeBootstrapped = true

        icons.install(engine, store)

        // Pre-create the "Site notifications" channel so it shows up under
        // System Settings -> Apps -> Nira -> Notifications before any site
        // has fired a notification. AC's WebNotificationFeature creates
        // the same channel lazily on first onShowNotification; because
        // NotificationManager.createNotificationChannel is idempotent on
        // channel ID, the later call is a no-op if the channel already
        // exists. This also lets users mute Nira's web notifications
        // without having to visit a website that triggers one first.
        preCreateWebNotificationChannel()

        // Force the WebNotificationFeature singleton to initialise. Its
        // `init { engine.registerWebNotificationDelegate(this) }` block
        // hooks into GeckoView so web-notification permission prompts and
        // dispatches to `NotificationsDelegate` work end-to-end. Storing
        // the reference in a lazy Components field (rather than throwing
        // the constructor result away) means the delegate is kept alive by
        // our Components graph, not just by the engine's internal
        // registration map.
        webNotificationFeature

        // Web Push (pushManager.subscribe) is routed by Gecko to this delegate; without it
        // sites report "Error retrieving push subscription".
        val webPush = com.prirai.android.nira.push.NiraWebPush.getInstance(applicationContext)
        webPush.attach(engine.registerWebPushDelegate(webPush))

        // Keep the MediaSessionFeature reachable so callers can stop it
        // explicitly on task-removal. AC's feature holds the bound-
        // service connection to MediaSessionService internally - once
        // started the only way to make that service exit is via
        // feature.stop() (cancels the observing scope) PLUS
        // handleNoMedia (unbinds). See BrowserActivity.onDestroy for
        // the shutdown hook that triggers both when the user closes
        // the task.
        mediaSessionFeature.start()

        // Start the sleeping-tabs manager. It observes tab selection and
        // periodically suspends idle non-selected tabs.
        sleepingTabsManager.start(store)
    }

    /**
     * Creates the Android notification channel that
     * [mozilla.components.feature.webnotifications.WebNotificationFeature]
     * uses for all site-triggered web notifications.
     *
     * Channel ID matches AC's hard-coded
     * `"mozac.feature.webnotifications.generic.channel"` so AC's own lazy
     * `ensureNotificationGroupAndChannelExists()` call sees the channel
     * already configured and skips creating it. Importance / badge /
     * lockscreen visibility match AC's values so there is no visible
     * behaviour difference after the first notification.
     *
     * Only runs on API 26+ (channels did not exist pre-Oreo).
     */
    private fun preCreateWebNotificationChannel() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return
        val channelId = "mozac.feature.webnotifications.generic.channel"
        if (notificationManagerCompat.getNotificationChannel(channelId) != null) return

        val channel = android.app.NotificationChannel(
            channelId,
            applicationContext.getString(mozilla.components.feature.webnotifications.R.string.mozac_feature_notification_channel_name),
            android.app.NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            setShowBadge(true)
            lockscreenVisibility = androidx.core.app.NotificationCompat.VISIBILITY_PRIVATE
        }
        notificationManagerCompat.createNotificationChannel(channel)
    }

    val sleepingTabsManager by lazy {
        com.prirai.android.nira.browser.tabs.sleep.SleepingTabsManager.getInstance(applicationContext)
    }

    /**
     * Retained reference to the media-session feature so
     * `BrowserActivity.onDestroy` can call `stop()` on task-removal.
     *
     * AC's `MediaSessionFeature.start()` binds `MediaSessionService`
     * with `BIND_AUTO_CREATE` and holds the connection privately
     * inside the feature. For a service that is bound-only (no
     * explicit `startService`), `android:stopWithTask` in the
     * manifest has no effect - Android only honors it for started
     * services. The only way to make the service go away when the
     * user swipes Nira from recents is to call `.stop()` on this
     * feature (which cancels the state-observing scope so the next
     * `showMediaStatus(null)` is the only path that would run) and
     * then explicitly `stopService` + unbind.
     *
     * See `BrowserActivity.onDestroy` for the task-removal shutdown
     * hook. Constructed lazily so the service bind happens only once
     * the feature is actually started.
     */
    val mediaSessionFeature: MediaSessionFeature by lazy {
        MediaSessionFeature(applicationContext, MediaSessionService::class.java, store)
    }

    val privateNotificationFeature: PrivateNotificationFeature<PrivateNotificationService> by lazy {
        PrivateNotificationFeature(applicationContext, store, PrivateNotificationService::class)
    }

    val pinnedSiteStorage by lazy { PinnedSiteStorage(applicationContext) }
    val tabCollectionStorage by lazy { TabCollectionStorage(applicationContext) }
    val shortcutsRepository by lazy { ShortcutsRepository(applicationContext, pinnedSiteStorage) }

    val sessionUseCases by lazy { SessionUseCases(store) }

    // Addons
    val addonManager by lazy {
        AddonManager(store, engine, addonCollectionProvider, addonUpdater)
    }

    val addonCollectionProvider by lazy {
        if(UserPreferences(applicationContext).customAddonCollection){
            AMOAddonsProvider(
                    applicationContext,
                    client,
                    collectionUser = UserPreferences(applicationContext).customAddonCollectionUser,
                    collectionName = UserPreferences(applicationContext).customAddonCollectionName,
                    maxCacheAgeInMinutes = 0,
            )
        }
        else{
            // Mozilla's official Extensions-for-Android collection; the add-ons page
            // reaches the rest of AMO through AmoClient search.
            AMOAddonsProvider(
                    applicationContext,
                    client,
                    collectionUser = "mozilla",
                    collectionName = "Extensions-for-Android",
                    maxCacheAgeInMinutes = DAY_IN_MINUTES,
                    serverURL = "https://addons.mozilla.org"
            )
        }
    }

    val supportedAddonsChecker by lazy {
        DefaultSupportedAddonsChecker(
                applicationContext, Frequency(
                1,
                TimeUnit.DAYS
        )
        )
    }

    val searchUseCases by lazy {
        SearchUseCases(store, tabsUseCases, sessionUseCases)
    }

    val defaultSearchUseCase by lazy {
        { searchTerms: String ->
            searchUseCases.defaultSearch.invoke(
                    searchTerms = searchTerms,
                    searchEngine = null,
                    parentSessionId = null
            )
        }
    }
    val appLinksUseCases by lazy { AppLinksUseCases(applicationContext) }

    val appLinksInterceptor by lazy {
        AppLinksInterceptor(
                applicationContext,
                launchInApp = { UserPreferences(applicationContext).shouldLaunchInApp() },
                // AppLinksFeature shows the prompt before the page loads.
                launchFromInterceptor = false,
                store = store
        )
    }

    val webAppInterceptor by lazy {
        WebAppInterceptor(
                applicationContext,
                webAppManifestStorage
        )
    }

    val fileUploadsDirCleaner: FileUploadsDirCleaner by lazy {
        FileUploadsDirCleaner(scope = applicationScope) { applicationContext.cacheDir }
    }

    /**
     * Cold-start note (field logcat, 2026-10-20):
     *
     * `geckoview-omni` 156.0.20260921121718 declares every child
     * process in its own `AndroidManifest.xml` with the suffix
     * `_disable_art_image_` (e.g. `:crashhelper_disable_art_image_`,
     * `:gpu_disable_art_image_`, `:tab_disable_art_image_<N>`). This
     * is a GeckoView-side build decision - the ART boot image is
     * disabled on all content/tab/gpu/utility child processes, so
     * each one has to re-link `libmozglue.so`, `libnss3.so`,
     * `libfreebl3.so`, `libsoftokn3.so`, `libjnidispatch.so` from
     * scratch (observed ~1.2 s per child spawn in device logs).
     *
     * Not a Nira-side bug and not configurable from here - the only
     * fix would be a GeckoView-side build change (or forking the
     * omni variant). Documented so future contributors do not spend
     * time trying to toggle this from the Nira Gradle layer.
     *
     * Reference: `geckoview-omni` cached AAR under
     * `~/.gradle/caches/.../transformed/geckoview-omni-<version>/AndroidManifest.xml`.
     */
    private val runtime by lazy {
        val builder = GeckoRuntimeSettings.Builder()

        UserJsManager.applyTo(applicationContext, builder)

        val runtimeSettings = builder
            .aboutConfigEnabled(true)
            .extensionsProcessEnabled(true)
            .debugLogging(false) // SECURITY: Debug logging disabled
            .extensionsWebAPIEnabled(true)
            .contentBlocking(trackingPolicy.toContentBlockingSetting())
            .build()

        UserJsManager.applyTypedSettings(applicationContext, runtimeSettings)

        runtimeSettings.contentBlocking.setSafeBrowsing(safeBrowsingPolicy)

        if(UserPreferences(applicationContext).safeBrowsing){
            runtimeSettings.contentBlocking.setSafeBrowsingProviders(
                ContentBlocking.GOOGLE_SAFE_BROWSING_PROVIDER,
                ContentBlocking.GOOGLE_LEGACY_SAFE_BROWSING_PROVIDER
            )
            runtimeSettings.contentBlocking.setSafeBrowsingMalwareTable(
                "goog-malware-proto",
                "goog-unwanted-proto"
            )
            runtimeSettings.contentBlocking.setSafeBrowsingPhishingTable(
                "goog-phish-proto"
            )
        }
        else {
            runtimeSettings.contentBlocking.setSafeBrowsingProviders()
            runtimeSettings.contentBlocking.setSafeBrowsingMalwareTable()
            runtimeSettings.contentBlocking.setSafeBrowsingPhishingTable()
        }

        GeckoRuntime.create(applicationContext, runtimeSettings).also { gecko ->
            gecko.autocompleteStorageDelegate =
                mozilla.components.browser.engine.gecko.autofill.GeckoAutocompleteStorageDelegate(
                    com.prirai.android.nira.browser.passwords.GatedCardsAddressesDelegate(
                        applicationContext,
                        mozilla.components.service.sync.autofill.GeckoCreditCardsAddressesStorageDelegate(
                            lazyAutofillStorage,
                            creditCardValidationDelegate,
                            { (UserPreferences(applicationContext).passwordManager == "firefox") },
                            { (UserPreferences(applicationContext).passwordManager == "firefox") },
                        ),
                    ),
                    loginStorageDelegate,
                    applicationScope,
                )
        }
    }

    private val loginStorageDelegate by lazy {
        com.prirai.android.nira.browser.passwords.GatedLoginStorageDelegate(
            applicationContext,
            mozilla.components.service.sync.logins.GeckoLoginStorageDelegate(
                lazyOf(passwordsStorage),
                applicationScope,
                { UserPreferences(applicationContext).passwordManager == "firefox" },
            ),
            applicationScope,
        )
    }

    val creditCardValidationDelegate by lazy {
        mozilla.components.service.sync.autofill.DefaultCreditCardValidationDelegate(lazyAutofillStorage)
    }

    val loginValidationDelegate by lazy {
        mozilla.components.service.sync.logins.DefaultLoginValidationDelegate(
            lazyOf(passwordsStorage),
            applicationScope,
            noOpCrashReporter,
        )
    }

    private val trackingPolicy by lazy{
        val prefs = UserPreferences(applicationContext)
        when (prefs.etpLevel) {
            0 -> EngineSession.TrackingProtectionPolicy.none()
            2 -> EngineSession.TrackingProtectionPolicy.strict()
            3 -> { // Custom
                val categories = mutableListOf<EngineSession.TrackingProtectionPolicy.TrackingCategory>().apply {
                    if (prefs.etpTrackingAds) add(EngineSession.TrackingProtectionPolicy.TrackingCategory.AD)
                    if (prefs.etpTrackingContent) add(EngineSession.TrackingProtectionPolicy.TrackingCategory.ANALYTICS)
                    if (prefs.etpCryptominers) add(EngineSession.TrackingProtectionPolicy.TrackingCategory.CRYPTOMINING)
                    if (prefs.etpFingerprinters) add(EngineSession.TrackingProtectionPolicy.TrackingCategory.FINGERPRINTING)
                    if (prefs.etpSocialTracking) {
                        add(EngineSession.TrackingProtectionPolicy.TrackingCategory.SOCIAL)
                        add(EngineSession.TrackingProtectionPolicy.TrackingCategory.MOZILLA_SOCIAL)
                    }
                    if (prefs.etpEmailTracking) add(EngineSession.TrackingProtectionPolicy.TrackingCategory.EMAIL)
                }
                if (categories.isEmpty()) EngineSession.TrackingProtectionPolicy.none()
                else EngineSession.TrackingProtectionPolicy.select(trackingCategories = categories.toTypedArray())
            }
            else -> EngineSession.TrackingProtectionPolicy.recommended() // 1 = Standard
        }
    }

    private val safeBrowsingPolicy by lazy{
        if(UserPreferences(applicationContext).safeBrowsing) ContentBlocking.SafeBrowsing.DEFAULT
        else ContentBlocking.SafeBrowsing.NONE
    }

    val webAppManifestStorage by lazy { ManifestStorage(applicationContext) }
    private val webAppShortcutManager by lazy { WebAppShortcutManager(
            applicationContext,
            client,
            webAppManifestStorage
    ) }
    val webAppUseCases by lazy { WebAppUseCases(applicationContext, store, webAppShortcutManager) }
    val webAppManager by lazy { com.prirai.android.nira.webapp.WebAppManager(applicationContext) }
    val pwaSuggestionManager by lazy { com.prirai.android.nira.webapp.PwaSuggestionManager(applicationContext) }

    val tabsUseCases: TabsUseCases by lazy { TabsUseCases(store) }
    val downloadsUseCases: DownloadsUseCases by lazy {
        DownloadsUseCases(
            store = store,
            downloadFileUtils = mozilla.components.support.utils.DefaultDownloadFileUtils(
                context = applicationContext,
                downloadLocation = {
                    android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS
                    ).path
                },
            ),
        )
    }
    val contextMenuUseCases: ContextMenuUseCases by lazy { ContextMenuUseCases(store) }
    
    // Custom Tabs
    val customTabsStore by lazy { CustomTabsServiceStore() }
    
    val customTabsUseCases by lazy { 
        mozilla.components.feature.tabs.CustomTabsUseCases(store, sessionUseCases.loadUrl) 
    }

    /**
     * Idempotently register the three syncable stores (history, tabs,
     * bookmarks) with [GlobalSyncableStoreProvider]. Previously this was done
     * inside the body of the [fxaSyncManager] lazy, which meant
     * `BrowserApp.initializeAfterFirstFrame` paid for three static-map puts
     * and the associated reflection-heavy registration on the Main thread
     * right at the moment it was trying to touch GeckoView for extension
     * installs. Moved out so [BrowserApp] can call it from an IO coroutine
     * before `fxaSyncManager.start()`.
     *
     * Thread-safety: `GlobalSyncableStoreProvider.configureStore` is a
     * static-map put with internal synchronization. The guard flag below
     * additionally prevents triple-cast overhead on repeat calls.
     */
    @Volatile
    private var syncableStoresRegistered = false

    @Suppress("UNCHECKED_CAST")
    fun registerSyncableStores() {
        if (syncableStoresRegistered) return
        syncableStoresRegistered = true
        // AC 156 tightened the `configureStore` signature to
        // `Pair<SyncEngine, Lazy<SyncableStore>>`; the `to` infix on our
        // concrete `Lazy<PlacesHistoryStorage>` etc. produces
        // `Pair<SyncEngine, Lazy<PlacesHistoryStorage>>` which doesn't fit
        // because `Pair` is invariant. Widening each `Lazy<T>` to
        // `Lazy<SyncableStore>` via an explicit cast makes inference happy.
        GlobalSyncableStoreProvider.configureStore(
            SyncEngine.History to (lazyHistoryStorage as Lazy<mozilla.components.concept.sync.SyncableStore>)
        )
        GlobalSyncableStoreProvider.configureStore(
            SyncEngine.Tabs to (lazy { remoteTabsStorage } as Lazy<mozilla.components.concept.sync.SyncableStore>)
        )
        GlobalSyncableStoreProvider.configureStore(
            SyncEngine.Passwords to (lazy { passwordsStorage } as Lazy<mozilla.components.concept.sync.SyncableStore>)
        )
        GlobalSyncableStoreProvider.configureStore(
            SyncEngine.CreditCards to (lazyAutofillStorage as Lazy<mozilla.components.concept.sync.SyncableStore>)
        )
        GlobalSyncableStoreProvider.configureStore(
            SyncEngine.Addresses to (lazyAutofillStorage as Lazy<mozilla.components.concept.sync.SyncableStore>)
        )
        GlobalSyncableStoreProvider.configureStore(
            SyncEngine.Bookmarks to (lazyBookmarksStorage as Lazy<mozilla.components.concept.sync.SyncableStore>)
        )
    }

    // Firefox Sync — default profile only
    val fxaSyncManager by lazy {
        // Belt-and-suspenders: if someone resolves this lazy without having
        // called registerSyncableStores() first, do it now so the sync engines
        // know where to find their storage. The flag makes this a cheap no-op
        // once the proper call site has run.
        registerSyncableStores()
        com.prirai.android.nira.browser.sync.FxaSyncManager.getInstance(applicationContext)
    }

    /**
     * Auth feature for Firefox Accounts sign-in. Opens the auth URL in the main browser so that
     * GeckoView's request interceptor can complete the OAuth flow via the redirect URL.
     * Must be accessed after [fxaSyncManager] has been initialised.
     */
    val fxaAuthFeature by lazy {
        FirefoxAccountsAuthFeature(
            accountManager = fxaSyncManager.accountManager,
            redirectUrl = com.prirai.android.nira.browser.sync.FxaSyncManager.REDIRECT_URL,
            onBeginAuthentication = { ctx, authUrl ->
                android.util.Log.d("FxaAuth", "authUrl=$authUrl")
                CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
                    // A leftover web session makes accounts.firefox.com skip the sync hand-off
                    // (it jumps straight to /settings and never sends oauth_login).
                    val open = {
                        tabsUseCases.addTab(authUrl, selectTab = true)
                        Unit
                    }
                    engine.clearData(
                        mozilla.components.concept.engine.Engine.BrowsingData.select(
                            mozilla.components.concept.engine.Engine.BrowsingData.COOKIES,
                            mozilla.components.concept.engine.Engine.BrowsingData.DOM_STORAGES,
                            mozilla.components.concept.engine.Engine.BrowsingData.AUTH_SESSIONS,
                        ),
                        host = "accounts.firefox.com",
                        onSuccess = { open() },
                        onError = { open() },
                    )
                    ctx.startActivity(
                        android.content.Intent(ctx, BrowserActivity::class.java).apply {
                            flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                    android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                        }
                    )
                }
            }
        ).also { feature ->
            appRequestInterceptor.fxaInterceptor = feature.interceptor
        }
    }
}

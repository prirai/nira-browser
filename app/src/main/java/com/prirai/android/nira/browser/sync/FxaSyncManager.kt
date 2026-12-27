package com.prirai.android.nira.browser.sync

import com.prirai.android.nira.ext.components
import android.content.Context
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import mozilla.components.lib.state.ext.flow
import kotlinx.coroutines.launch
import mozilla.appservices.fxaclient.FxaConfig
import mozilla.appservices.fxaclient.FxaServer
import mozilla.components.concept.sync.AccountEvent
import mozilla.components.concept.sync.AccountEventsObserver
import mozilla.components.concept.sync.AccountObserver
import mozilla.components.concept.sync.AuthType
import mozilla.components.concept.sync.DeviceCapability
import mozilla.components.concept.sync.DeviceCommandIncoming
import mozilla.components.concept.sync.DeviceConfig
import mozilla.components.concept.sync.DevicePushSubscription
import com.prirai.android.nira.push.NiraWebPush
import mozilla.components.concept.sync.DeviceType
import mozilla.components.concept.sync.OAuthAccount
import mozilla.components.concept.sync.Profile
import mozilla.components.service.fxa.FxaAuthData
import mozilla.components.concept.sync.PeriodicSyncConfig
import mozilla.components.concept.sync.SyncConfig
import mozilla.components.concept.sync.SyncEngine
import mozilla.components.service.fxa.manager.FxaAccountManager
import mozilla.components.service.fxa.sync.SyncReason
import mozilla.components.service.fxa.toAuthType

/**
 * Singleton wrapper around [FxaAccountManager].
 * Handles: initialization, sign-in, sign-out, sync trigger, and account state observation.
 * Only syncs data for the default profile (contextId == null; legacy
 * "profile_default" rows are migrated to null by DefaultProfileTabMigration).
 */
class FxaSyncManager private constructor(private val context: Context) {

    companion object {
        const val CLIENT_ID = "a2270f727f45f648"
        const val REDIRECT_URL = "urn:ietf:wg:oauth:2.0:oob:oauth-redirect-webchannel"
        const val WEB_CHANNEL_MESSAGING_ID = "mozacWebchannel"

        @Volatile private var instance: FxaSyncManager? = null

        /** The installed FxA WebChannel extension, set after successful installation. */
        @Volatile var webChannelExtension: mozilla.components.concept.engine.webextension.WebExtension? = null

        /** Debug info from the last finishAuthentication attempt. */
        private const val PUSH_SCOPE = "nira:fxa-push"

        @Volatile var lastAuthDebugInfo: String? = null
        @Volatile var lastAuthTimestamp: Long = 0L

        fun getInstance(context: Context): FxaSyncManager =
            instance ?: synchronized(this) {
                instance ?: FxaSyncManager(context.applicationContext).also { instance = it }
            }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val noOpLifecycleOwner = object : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
        init {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
    }

    /** Exposed for use by [mozilla.components.feature.accounts.FxaWebChannelFeature]. */
    val serverConfig = FxaConfig(FxaServer.Release, CLIENT_ID, REDIRECT_URL)

    private val _isSignedIn = MutableStateFlow(false)
    val isSignedIn: StateFlow<Boolean> = _isSignedIn.asStateFlow()

    private val _accountEmail = MutableStateFlow<String?>(null)
    val accountEmail: StateFlow<String?> = _accountEmail.asStateFlow()

    private val _lastSyncTime = MutableStateFlow<Long?>(null)
    val lastSyncTime: StateFlow<Long?> = _lastSyncTime.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()

    private val _authSuccessEvent = MutableSharedFlow<String?>(extraBufferCapacity = 1)
    val authSuccessEvent: SharedFlow<String?> = _authSuccessEvent.asSharedFlow()

    private val _incomingTabs = MutableSharedFlow<DeviceCommandIncoming.TabReceived>(extraBufferCapacity = 5)
    val incomingTabs: SharedFlow<DeviceCommandIncoming.TabReceived> = _incomingTabs.asSharedFlow()

    val accountManager: FxaAccountManager by lazy {
        FxaAccountManager(
            context = context,
            serverConfig = FxaConfig(FxaServer.Release, CLIENT_ID, REDIRECT_URL),
            deviceConfig = DeviceConfig(
                name = "Nira Browser on ${Build.MODEL}",
                type = DeviceType.MOBILE,
                capabilities = setOf(DeviceCapability.SEND_TAB, DeviceCapability.CLOSE_TABS),
                secureStateAtRest = true,
            ),
            syncConfig = SyncConfig(
                supportedEngines = setOf(
                    SyncEngine.History, SyncEngine.Tabs, SyncEngine.Bookmarks, SyncEngine.Passwords,
                    SyncEngine.CreditCards, SyncEngine.Addresses,
                ),
                periodicSyncConfig = PeriodicSyncConfig()
            ),
            applicationScopes = setOf("https://identity.mozilla.com/apps/oldsync")
        ).also { manager ->
            manager.register(accountObserver)
            manager.registerForAccountEvents(accountEventsObserver, noOpLifecycleOwner, false)
            // start() is called explicitly from BrowserApp.initializeAfterFirstFrame()
        }
    }

    private val accountObserver = object : AccountObserver {

        override fun onReady(authenticatedAccount: OAuthAccount?) {
            _isSignedIn.value = authenticatedAccount != null
            if (authenticatedAccount != null) {
                registerPush()
                scope.launch {
                    _accountEmail.value = accountManager.accountProfile()?.email
                    // Auto-sync on restart so previously synced data is available
                    triggerSync()
                }
            }
        }

        override fun onAuthenticated(account: OAuthAccount, authType: AuthType) {
            _isSignedIn.value = true
            _syncError.value = null
            registerPush()
            scope.launch {
                val profile = accountManager.accountProfile()
                _accountEmail.value = profile?.email
                _authSuccessEvent.emit(profile?.email)
                // Trigger initial sync after successful authentication so data
                // starts flowing immediately instead of waiting for manual "Sync Now".
                triggerSync()
            }
        }

        override fun onLoggedOut() {
            NiraWebPush.getInstance(context).unsubscribeInternal(PUSH_SCOPE)
            _isSignedIn.value = false
            _accountEmail.value = null
            _lastSyncTime.value = null
            _syncError.value = null
        }

        override fun onProfileUpdated(profile: Profile) {
            _accountEmail.value = profile.email
        }

        override fun onAuthenticationProblems() {
            _isSignedIn.value = false
            _syncError.value = "Authentication problem — please sign in again."
        }
    }

    /**
     * Registers Nira's autopush channel with the account so other devices' Send Tab commands
     * arrive immediately instead of waiting for the next sync poll (what Fenix's
     * FxaPushSupportFeature does, over [NiraWebPush] since Nira has no FCM).
     */
    private fun registerPush() {
        val subscriber = object : NiraWebPush.InternalSubscriber {
            override fun onMessage(payload: ByteArray) {
                scope.launch {
                    accountManager.authenticatedAccount()?.deviceConstellation()
                        ?.processRawEvent(String(payload, Charsets.UTF_8))
                }
            }

            override fun onSubscriptionLost() = registerPush()
        }
        NiraWebPush.getInstance(context).subscribeInternal(PUSH_SCOPE, subscriber) { sub ->
            if (sub == null) return@subscribeInternal
            scope.launch {
                accountManager.authenticatedAccount()?.deviceConstellation()?.setDevicePushSubscription(
                    DevicePushSubscription(sub.endpoint, b64(sub.publicKey), b64(sub.authSecret)),
                )
            }
        }
    }

    private fun b64(bytes: ByteArray) =
        android.util.Base64.encodeToString(bytes, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)

    /** Another device asked us to close these tabs (Firefox "Close Tab"). Private tabs are left alone. */
    private fun closeTabsRemotely(urls: Set<String>) {
        val components = context.components
        components.store.state.tabs
            .filter { !it.content.private && it.content.url in urls }
            .forEach { components.tabsUseCases.removeTab(it.id) }
    }

    private val accountEventsObserver = object : AccountEventsObserver {
        override fun onEvents(events: List<AccountEvent>) {
            events.forEach {
                when (it) {
                    is AccountEvent.DeviceCommandIncoming -> {
                        when (it.command) {
                            is DeviceCommandIncoming.TabReceived -> {
                                val cmd = it.command as DeviceCommandIncoming.TabReceived
                                scope.launch { _incomingTabs.emit(cmd) }
                            }
                            is DeviceCommandIncoming.TabsClosed -> {
                                val urls = (it.command as DeviceCommandIncoming.TabsClosed).urls.toSet()
                                scope.launch(kotlinx.coroutines.Dispatchers.Main) { closeTabsRemotely(urls) }
                            }
                        }
                    }
                    else -> { /* ignore other event types */ }
                }
            }
        }
    }

    /**
     * Publishes the open (non-private) tabs to the synced-tabs store so other devices can list
     * them; the Tabs engine uploads them on the next sync.
     */
    /** The one profile the signed-in account belongs to; only its tabs are published. */
    private val _syncProfileId = MutableStateFlow(com.prirai.android.nira.preferences.UserPreferences(context).syncProfileId)
    val syncProfileId: StateFlow<String> = _syncProfileId.asStateFlow()

    fun setSyncProfile(profileId: String) {
        com.prirai.android.nira.preferences.UserPreferences(context).syncProfileId = profileId
        _syncProfileId.value = profileId
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    fun startPublishingTabs(
        store: mozilla.components.browser.state.store.BrowserStore,
        tabsStorage: mozilla.components.browser.storage.sync.RemoteTabsStorage,
    ) {
        scope.launch {
            kotlinx.coroutines.flow.combine(store.flow(), _syncProfileId) { state, profileId -> state to profileId }
                .map { (state, profileId) ->
                    state.tabs.filter {
                        !it.content.private && it.content.url.startsWith("http") &&
                            com.prirai.android.nira.browser.profile.BrowserProfile.profileIdOf(it.contextId) == profileId
                    }
                        .map { Triple(it.content.url, it.content.title, it.lastAccess) }
                }
                .distinctUntilChanged()
                .debounce(5_000)
                .collect { tabs ->
                    if (!isSignedIn() || !com.prirai.android.nira.preferences.UserPreferences(context).syncTabsEnabled) {
                        return@collect
                    }
                    try {
                        tabsStorage.store(
                            tabs.map { (url, title, lastAccess) ->
                                mozilla.components.browser.storage.sync.Tab(
                                    history = listOf(mozilla.components.browser.storage.sync.TabEntry(title.ifBlank { url }, url, null)),
                                    active = 0,
                                    lastUsed = lastAccess,
                                    inactive = false,
                                )
                            },
                        )
                    } catch (t: Exception) {
                        android.util.Log.w("FxaSync", "Publishing tabs failed", t)
                    }
                }
        }
    }

    suspend fun start() {
        try {
            // The account manager registers lifecycle observers, which must happen on Main.
            kotlinx.coroutines.withContext(Dispatchers.Main) { accountManager.start() }
            android.util.Log.d("FxaAuth", "start() completed successfully")
        } catch (e: Exception) {
            android.util.Log.e("FxaAuth", "start() failed: ${e.message}")
        }
    }

    suspend fun signOut() {
        try {
            accountManager.logout()
        } catch (e: Exception) {
            android.util.Log.e("FxaAuth", "signOut error: ${e.message}")
        }
    }

    suspend fun finishAuthentication(code: String, state: String, action: String?) {
        val ts = System.currentTimeMillis()
        try {
            val authData = FxaAuthData(
                authType = action.toAuthType(),
                code = code,
                state = state,
            )
            val result = accountManager.finishAuthentication(authData)
            // Check account state RIGHT AFTER finishAuthentication returns
            val hasAccountNow = accountManager.authenticatedAccount() != null
            val emailNow = accountManager.accountProfile()?.email
            lastAuthDebugInfo = "SUCCESS: result=$result immediate after: hasAccount=$hasAccountNow email=$emailNow (action=$action, code=${code.take(6)}..., state=${state.take(6)}...)"
            lastAuthTimestamp = ts
            android.util.Log.d("FxaAuth", "finishAuthentication returned $result, hasAccount=$hasAccountNow email=$emailNow")

            // Re-check after a short delay to catch any tear-down
            if (!hasAccountNow) {
                kotlinx.coroutines.delay(2000)
                val hasAccountDelayed = accountManager.authenticatedAccount() != null
                val emailDelayed = accountManager.accountProfile()?.email
                lastAuthDebugInfo += " | 2s later: hasAccount=$hasAccountDelayed email=$emailDelayed"
                android.util.Log.d("FxaAuth", "2s later: hasAccount=$hasAccountDelayed email=$emailDelayed")
            }
        } catch (e: Exception) {
            lastAuthDebugInfo = "ERROR: finishAuthentication threw ${e::class.simpleName}: ${e.message}"
            lastAuthTimestamp = ts
            android.util.Log.e("FxaAuth", "finishAuthentication failed: ${e.message}")
            android.util.Log.e("FxaAuth", "stacktrace", e)
        }
    }

    suspend fun triggerSync() {
        try {
            _isSyncing.value = true
            _syncError.value = null
            accountManager.syncNow(reason = SyncReason.User)
            accountManager.authenticatedAccount()?.deviceConstellation()?.pollForCommands()
            _lastSyncTime.value = System.currentTimeMillis()
        } catch (e: Exception) {
            _syncError.value = "Sync failed: ${e.message ?: "network error"}"
        } finally {
            _isSyncing.value = false
        }
        // After sync completes, refresh the in-memory bookmark tree from Places
        syncBookmarksToLocal()
    }

    private suspend fun syncBookmarksToLocal() {
        try {
            com.prirai.android.nira.browser.bookmark.repository.BookmarkManager.getInstance(context).reload()
        } catch (e: Exception) {
            android.util.Log.e("FxaAuth", "Failed to reload bookmarks after sync", e)
        }
    }

    fun isSignedIn(): Boolean = accountManager.authenticatedAccount() != null

    fun getAccountEmail(): String? = accountManager.accountProfile()?.email

    fun close() {
        accountManager.close()
    }
}

package com.prirai.android.nira.browser.passwords

import android.content.Context
import com.prirai.android.nira.preferences.UserPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import mozilla.components.concept.storage.Address
import mozilla.components.concept.storage.CreditCard
import mozilla.components.concept.storage.CreditCardEntry
import mozilla.components.concept.storage.CreditCardsAddressesStorageDelegate
import mozilla.components.concept.storage.Login
import mozilla.components.concept.storage.LoginEntry
import mozilla.components.concept.storage.LoginStorageDelegate
import mozilla.components.feature.prompts.login.LoginExceptions

const val PASSWORD_MANAGER_FIREFOX = "firefox"
const val PASSWORD_MANAGER_ANDROID = "android"

fun UserPreferences.usesFirefoxPasswords(): Boolean = passwordManager == PASSWORD_MANAGER_FIREFOX

/**
 * Wraps AC's Gecko login delegate: does nothing unless the Firefox password manager is chosen,
 * and asks for the device lock before handing saved logins to a page.
 */
class GatedLoginStorageDelegate(
    context: Context,
    private val inner: LoginStorageDelegate,
    private val scope: CoroutineScope,
) : LoginStorageDelegate {
    private val prefs = UserPreferences(context.applicationContext)

    override fun onLoginUsed(login: Login) {
        if (prefs.usesFirefoxPasswords()) inner.onLoginUsed(login)
    }

    override fun onLoginSave(login: LoginEntry) {
        if (prefs.usesFirefoxPasswords()) inner.onLoginSave(login)
    }

    override fun onLoginFetch(domain: String): Deferred<List<Login>> {
        if (!prefs.usesFirefoxPasswords()) return CompletableDeferred(emptyList())
        val result = CompletableDeferred<List<Login>>()
        scope.launch {
            val logins = runCatching { inner.onLoginFetch(domain).await() }.getOrDefault(emptyList())
            if (logins.isEmpty() || !prefs.passwordLockEnabled || DeviceLock.isUnlocked()) {
                result.complete(logins)
            } else {
                DeviceLock.authenticate { ok -> result.complete(if (ok) logins else emptyList()) }
            }
        }
        return result
    }
}

/** Sites the user chose "Never save" for, kept in plain preferences (hostnames only). */
class SharedPrefsLoginExceptions(context: Context) : LoginExceptions {
    private val prefs = context.applicationContext.getSharedPreferences("login_exceptions", Context.MODE_PRIVATE)

    override suspend fun isLoginExceptionByOrigin(origin: String): Boolean =
        prefs.getStringSet(KEY, emptySet())?.contains(origin) == true

    override suspend fun addLoginException(origin: String) {
        val current = prefs.getStringSet(KEY, emptySet()).orEmpty()
        prefs.edit().putStringSet(KEY, current + origin).apply()
    }

    private companion object {
        const val KEY = "origins"
    }
}

/** Cards and addresses follow the same switch and device lock as passwords. */
class GatedCardsAddressesDelegate(
    context: Context,
    private val inner: CreditCardsAddressesStorageDelegate,
) : CreditCardsAddressesStorageDelegate {
    private val prefs = UserPreferences(context.applicationContext)

    override suspend fun onAddressesFetch(): List<Address> =
        if (prefs.usesFirefoxPasswords()) inner.onAddressesFetch() else emptyList()

    override suspend fun onAddressSave(address: Address) {
        if (prefs.usesFirefoxPasswords()) inner.onAddressSave(address)
    }

    override suspend fun onCreditCardsFetch(): List<CreditCard> {
        if (!prefs.usesFirefoxPasswords()) return emptyList()
        val cards = inner.onCreditCardsFetch()
        if (cards.isEmpty() || !prefs.passwordLockEnabled || DeviceLock.isUnlocked()) return cards
        return suspendCancellableCoroutine { cont ->
            DeviceLock.authenticate { ok -> if (cont.isActive) cont.resume(if (ok) cards else emptyList()) }
        }
    }

    override suspend fun onCreditCardSave(creditCard: CreditCardEntry) {
        if (prefs.usesFirefoxPasswords()) inner.onCreditCardSave(creditCard)
    }
}

package com.prirai.android.nira.browser.passwords

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.prirai.android.nira.R
import java.lang.ref.WeakReference

/**
 * Gate for saved passwords: screen lock (PIN / pattern / password) or biometrics.
 * A successful unlock stays valid for [GRACE_MS] so repeated autofills don't re-prompt.
 */
object DeviceLock {
    private const val GRACE_MS = 2 * 60 * 1000L
    private val AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    private var top: WeakReference<FragmentActivity>? = null

    @Volatile
    private var lastUnlock = 0L

    @Volatile
    private var prompting = false

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity is FragmentActivity) top = WeakReference(activity)
            }

            override fun onActivityCreated(a: Activity, s: Bundle?) = Unit
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, s: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
    }

    fun isUnlocked(): Boolean = System.currentTimeMillis() - lastUnlock < GRACE_MS

    fun isAvailable(activity: Activity): Boolean =
        BiometricManager.from(activity).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    fun lockNow() {
        lastUnlock = 0L
    }

    /** Prompts on the foreground activity; reports false when none is available or the user cancels. */
    fun authenticate(activity: FragmentActivity? = top?.get(), onResult: (Boolean) -> Unit) {
        if (activity == null || prompting || !isAvailable(activity)) {
            onResult(false)
            return
        }
        prompting = true
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    prompting = false
                    lastUnlock = System.currentTimeMillis()
                    onResult(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    prompting = false
                    onResult(false)
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(activity.getString(R.string.passwords_unlock_title))
            .setSubtitle(activity.getString(R.string.passwords_unlock_subtitle))
            .apply {
                if (Build.VERSION.SDK_INT >= 30) {
                    setAllowedAuthenticators(AUTHENTICATORS)
                } else {
                    @Suppress("DEPRECATION")
                    setDeviceCredentialAllowed(true)
                }
            }
            .build()
        prompt.authenticate(info)
    }

    fun topActivity(): FragmentActivity? = top?.get()
}

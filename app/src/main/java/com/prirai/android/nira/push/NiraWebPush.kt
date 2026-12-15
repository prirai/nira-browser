package com.prirai.android.nira.push

import android.content.Context
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mozilla.components.concept.engine.webpush.WebPushDelegate
import mozilla.components.concept.engine.webpush.WebPushHandler
import mozilla.components.concept.engine.webpush.WebPushSubscription
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Web Push for GeckoView without Google services: talks to Mozilla's autopush server over its
 * WebSocket protocol, keeps one channel per service-worker scope, decrypts RFC 8291 (aes128gcm)
 * messages and hands the payload to Gecko, which wakes the service worker to show the notification.
 *
 * Messages are only received while the app process (and so this socket) is alive.
 */
class NiraWebPush private constructor(context: Context) : WebPushDelegate {

    private val prefs = context.applicationContext.getSharedPreferences("nira_web_push", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build()
    private val lock = Any()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    @Volatile private var handler: WebPushHandler? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var ready = false
    private var connecting = false
    private var reconnectJob: Job? = null
    private var backoffMs = 2_000L

    private val subs = mutableMapOf<String, Sub>() // keyed by channelId
    private val pendingRegister = mutableMapOf<String, (String?) -> Unit>()

    private class Sub(
        val scope: String,
        val channelId: String,
        val endpoint: String,
        val appServerKey: ByteArray,
        val publicKey: ByteArray,
        val privateKey: ByteArray,
        val auth: ByteArray,
    ) {
        fun toSubscription() = WebPushSubscription(scope, endpoint, appServerKey, publicKey, auth)
    }

    init {
        load()
    }

    fun attach(webPushHandler: WebPushHandler) {
        handler = webPushHandler
        if (synchronized(lock) { subs.isNotEmpty() }) connect()
    }

    // region WebPushDelegate

    override fun onGetSubscription(scope: String, onSubscription: (WebPushSubscription?) -> Unit) {
        onSubscription(synchronized(lock) { subs.values.firstOrNull { it.scope == scope } }?.toSubscription())
    }

    override fun onSubscribe(scope: String, appServerKey: ByteArray?, onSubscription: (WebPushSubscription?) -> Unit) {
        // Gecko only accepts a restricted (VAPID) subscription with a 65-byte uncompressed key.
        val key = appServerKey ?: ByteArray(0)
        if (key.size != 65) {
            onSubscription(null)
            return
        }
        subscribe(scope, key, onSubscription)
    }

    /** Receives messages for a subscription owned by the app itself rather than a web page. */
    interface InternalSubscriber {
        fun onMessage(payload: ByteArray)

        /** The server dropped the subscription; subscribe again. */
        fun onSubscriptionLost()
    }

    private val internalSubscribers = java.util.concurrent.ConcurrentHashMap<String, InternalSubscriber>()

    /** Subscribes without a VAPID key (e.g. Firefox Account push) and routes its messages to [subscriber]. */
    fun subscribeInternal(scope: String, subscriber: InternalSubscriber, onSubscription: (WebPushSubscription?) -> Unit) {
        internalSubscribers[scope] = subscriber
        subscribe(scope, ByteArray(0), onSubscription)
    }

    fun unsubscribeInternal(scope: String) {
        internalSubscribers.remove(scope)
        onUnsubscribe(scope) {}
    }

    private fun subscribe(scope: String, key: ByteArray, onSubscription: (WebPushSubscription?) -> Unit) {
        val existing = synchronized(lock) { subs.values.firstOrNull { it.scope == scope } }
        if (existing != null && existing.appServerKey.contentEquals(key)) {
            onSubscription(existing.toSubscription())
            return
        }
        existing?.let { removeSub(it, notifyServer = true) }

        val keyPair = generateKeyPair()
        val auth = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val channelId = UUID.randomUUID().toString()
        connect()
        this.scope.launch {
            val endpoint = awaitRegister(channelId, key)
            if (endpoint == null) {
                main.post { onSubscription(null) }
                return@launch
            }
            val sub = Sub(
                scope, channelId, endpoint, key,
                publicKey = uncompressed(keyPair.public as ECPublicKey),
                privateKey = keyPair.private.encoded,
                auth = auth,
            )
            synchronized(lock) { subs[channelId] = sub }
            save()
            main.post { onSubscription(sub.toSubscription()) }
        }
    }

    override fun onUnsubscribe(scope: String, onResult: (Boolean) -> Unit) {
        val sub = synchronized(lock) { subs.values.firstOrNull { it.scope == scope } }
        if (sub != null) removeSub(sub, notifyServer = true)
        onResult(sub != null)
    }

    // endregion

    private fun removeSub(sub: Sub, notifyServer: Boolean) {
        synchronized(lock) { subs.remove(sub.channelId) }
        save()
        if (notifyServer && ready) {
            socket?.send(JSONObject().put("messageType", "unregister").put("channelID", sub.channelId).put("code", 200).toString())
        }
    }

    private suspend fun awaitRegister(channelId: String, key: ByteArray): String? {
        var result: String? = null
        var done = false
        synchronized(lock) {
            pendingRegister[channelId] = { endpoint ->
                result = endpoint
                done = true
            }
        }
        val deadline = System.currentTimeMillis() + 20_000
        var sent = false
        while (!done && System.currentTimeMillis() < deadline) {
            if (!sent && ready) {
                val msg = JSONObject().put("messageType", "register").put("channelID", channelId)
                if (key.isNotEmpty()) msg.put("key", b64(key))
                socket?.send(msg.toString())
                sent = true
            }
            delay(100)
        }
        synchronized(lock) { pendingRegister.remove(channelId) }
        return result
    }

    private fun connect() {
        synchronized(lock) {
            if (ready || connecting) return
            connecting = true
        }
        val request = Request.Builder().url("wss://push.services.mozilla.com/").build()
        client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                socket = webSocket
                val hello = JSONObject().put("messageType", "hello").put("use_webpush", true)
                prefs.getString(KEY_UAID, null)?.let { hello.put("uaid", it) }
                val channels = synchronized(lock) { subs.keys.toList() }
                hello.put("channelIDs", JSONArray(channels))
                webSocket.send(hello.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    handleMessage(webSocket, JSONObject(text))
                } catch (t: Exception) {
                    Log.w(TAG, "Bad push message", t)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = disconnected()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "Push socket failed: ${t.message}")
                disconnected()
            }
        })
    }

    private fun disconnected() {
        synchronized(lock) {
            ready = false
            connecting = false
        }
        socket = null
        if (synchronized(lock) { subs.isEmpty() && pendingRegister.isEmpty() }) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(5 * 60_000L)
            connect()
        }
    }

    private fun handleMessage(ws: WebSocket, json: JSONObject) {
        when (json.optString("messageType")) {
            "hello" -> {
                val uaid = json.optString("uaid")
                val old = prefs.getString(KEY_UAID, null)
                if (old != null && old != uaid) {
                    // Server forgot us: every subscription is gone, let sites resubscribe.
                    val dropped = synchronized(lock) { subs.values.toList().also { subs.clear() } }
                    save()
                    main.post {
                        dropped.forEach { internalSubscribers[it.scope]?.onSubscriptionLost() ?: handler?.onSubscriptionChanged(it.scope) }
                    }
                }
                prefs.edit().putString(KEY_UAID, uaid).apply()
                synchronized(lock) {
                    ready = true
                    connecting = false
                }
                backoffMs = 2_000L
            }
            "register" -> {
                val id = json.optString("channelID")
                val endpoint = json.optString("pushEndpoint").takeIf { json.optInt("status") == 200 && it.isNotEmpty() }
                synchronized(lock) { pendingRegister.remove(id) }?.invoke(endpoint)
            }
            "notification" -> {
                val id = json.optString("channelID")
                val sub = synchronized(lock) { subs[id] }
                if (sub != null) {
                    val payload = json.optString("data").takeIf { it.isNotEmpty() }?.let {
                        try {
                            decrypt(sub, Base64.decode(it, Base64.URL_SAFE))
                        } catch (t: Exception) {
                            Log.w(TAG, "Decrypt failed", t)
                            null
                        }
                    }
                    main.post {
                        val data = payload ?: ByteArray(0)
                        internalSubscribers[sub.scope]?.onMessage(data) ?: handler?.onPushMessage(sub.scope, data)
                    }
                }
                val ack = JSONObject().put("channelID", id).put("version", json.optString("version")).put("code", 100)
                ws.send(JSONObject().put("messageType", "ack").put("updates", JSONArray().put(ack)).toString())
            }
        }
    }

    // region RFC 8291 aes128gcm

    private fun decrypt(sub: Sub, body: ByteArray): ByteArray {
        val salt = body.copyOfRange(0, 16)
        val idLen = body[20].toInt() and 0xFF
        val asPublic = body.copyOfRange(21, 21 + idLen)
        val cipherText = body.copyOfRange(21 + idLen, body.size)

        val privateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(sub.privateKey)) as ECPrivateKey
        val peer = KeyFactory.getInstance("EC").generatePublic(
            ECPublicKeySpec(
                ECPoint(BigInteger(1, asPublic.copyOfRange(1, 33)), BigInteger(1, asPublic.copyOfRange(33, 65))),
                privateKey.params,
            ),
        )
        val shared = KeyAgreement.getInstance("ECDH").run {
            init(privateKey)
            doPhase(peer, true)
            generateSecret()
        }
        val prkKey = hmac(sub.auth, shared)
        val ikm = hmac(prkKey, "WebPush: info\u0000".toByteArray() + sub.publicKey + asPublic + byteArrayOf(1))
        val prk = hmac(salt, ikm)
        val cek = hmac(prk, "Content-Encoding: aes128gcm\u0000".toByteArray() + byteArrayOf(1)).copyOf(16)
        val nonce = hmac(prk, "Content-Encoding: nonce\u0000".toByteArray() + byteArrayOf(1)).copyOf(12)

        val plain = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce))
            doFinal(cipherText)
        }
        var end = plain.size
        while (end > 0 && plain[end - 1].toInt() == 0) end--
        return plain.copyOf((end - 1).coerceAtLeast(0))
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    // endregion

    private fun generateKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun uncompressed(key: ECPublicKey): ByteArray {
        fun BigInteger.fixed(): ByteArray = toByteArray().let {
            when {
                it.size == 32 -> it
                it.size > 32 -> it.copyOfRange(it.size - 32, it.size)
                else -> ByteArray(32 - it.size) + it
            }
        }
        return byteArrayOf(4) + key.w.affineX.fixed() + key.w.affineY.fixed()
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun save() {
        val array = JSONArray()
        synchronized(lock) {
            subs.values.forEach {
                array.put(
                    JSONObject()
                        .put("scope", it.scope).put("channel", it.channelId).put("endpoint", it.endpoint)
                        .put("key", b64(it.appServerKey)).put("pub", b64(it.publicKey))
                        .put("priv", b64(it.privateKey)).put("auth", b64(it.auth)),
                )
            }
        }
        prefs.edit().putString(KEY_SUBS, array.toString()).apply()
    }

    private fun load() {
        try {
            val array = JSONArray(prefs.getString(KEY_SUBS, "[]"))
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                fun d(name: String) = Base64.decode(o.getString(name), Base64.URL_SAFE)
                val sub = Sub(o.getString("scope"), o.getString("channel"), o.getString("endpoint"), d("key"), d("pub"), d("priv"), d("auth"))
                subs[sub.channelId] = sub
            }
        } catch (t: Exception) {
            Log.w(TAG, "Could not load subscriptions", t)
        }
    }

    companion object {
        private const val TAG = "NiraWebPush"
        private const val KEY_SUBS = "subscriptions"
        private const val KEY_UAID = "uaid"

        @Volatile private var instance: NiraWebPush? = null

        fun getInstance(context: Context): NiraWebPush =
            instance ?: synchronized(this) {
                instance ?: NiraWebPush(context.applicationContext).also { instance = it }
            }
    }
}

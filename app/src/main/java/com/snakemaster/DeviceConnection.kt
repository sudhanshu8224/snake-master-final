package com.snakemaster

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DeviceConnection private constructor(
    context: Context,
    private val wsUrl: String,
    private val deviceId: String,
    private val secret: String,
    private val deviceName: String,
    private val permanentAddressCode: String?,
    private val listener: Listener
) {
    interface Listener {
        fun onStatus(status: String)
        fun onPairingCode(code: String, expiresAt: Long)
        fun onPermanentAddressCode(code: String, accessPasswordSet: Boolean)
        fun onAccessSettingsUpdated(success: Boolean, accessPasswordSet: Boolean, message: String)
        fun onViewerConnected()
        fun onAccessDenied()
        fun onAdminRequestSharing()
        fun onAdminStopSharing()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val keepalive = Executors.newSingleThreadScheduledExecutor()
    private val client = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var closed = false
    @Volatile private var activeNetwork: Network? = connectivityManager.activeNetwork
    @Volatile private var activeNetworkValidated = isValidatedInternet(activeNetwork)
    private var reconnectRunnable: Runnable? = null
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(this@DeviceConnection) {
                if (activeNetwork != network) {
                    activeNetwork = network
                    activeNetworkValidated = false
                }
            }
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val becameUsable = synchronized(this@DeviceConnection) {
                if (activeNetwork != null && activeNetwork != network) {
                    false
                } else {
                    val changed = activeNetwork != network || (validated && !activeNetworkValidated)
                    activeNetwork = network
                    activeNetworkValidated = validated
                    changed
                }
            }
            if (validated && becameUsable) reconnectImmediately()
        }

        override fun onLost(network: Network) {
            val lostActiveNetwork = synchronized(this@DeviceConnection) {
                if (activeNetwork != network) {
                    false
                } else {
                    activeNetwork = null
                    activeNetworkValidated = false
                    true
                }
            }
            if (lostActiveNetwork) scheduleReconnect()
        }
    }

    init {
        connectivityManager.registerDefaultNetworkCallback(networkCallback)
        connect()
        keepalive.scheduleAtFixedRate({
            val current = socket
            if (!closed && current != null && !current.send("""{"type":"ping"}""")) {
                scheduleReconnect()
            }
        }, 60, 60, TimeUnit.SECONDS)
    }

    @Synchronized
    private fun connect() {
        if (closed) return
        mainHandler.post { listener.onStatus("Connecting to server…") }
        val request = Request.Builder().url(wsUrl).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!isCurrent(webSocket)) return
                val registration = JSONObject()
                    .put("type", "device_register")
                    .put("deviceId", deviceId)
                    .put("secret", secret)
                    .put("name", deviceName)
                if (permanentAddressCode != null) {
                    registration.put("permanentAddressCode", permanentAddressCode)
                }
                if (!webSocket.send(registration.toString())) {
                    onFailure(webSocket, IllegalStateException("Could not send device registration."), null)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!isCurrent(webSocket)) return
                try {
                    val message = JSONObject(text)
                    when (message.optString("type")) {
                        "registered" -> {
                            val code = message.optString("pairingCode")
                            val expiresAt = message.optLong("expiresAt")
                            val addressCode = message.optString("permanentAddressCode")
                            val passwordSet = message.optBoolean("accessPasswordSet")
                            mainHandler.post { listener.onStatus("Connected securely") }
                            mainHandler.post { listener.onPermanentAddressCode(addressCode, passwordSet) }
                            mainHandler.post { listener.onPairingCode(code, expiresAt) }
                        }
                        "pairing_code" -> {
                            val code = message.optString("code")
                            val expiresAt = message.optLong("expiresAt")
                            mainHandler.post { listener.onPairingCode(code, expiresAt) }
                        }
                        "viewer_connected" -> mainHandler.post { listener.onViewerConnected() }
                        "admin_request_sharing" -> mainHandler.post { listener.onAdminRequestSharing() }
                        "admin_stop_sharing" -> mainHandler.post { listener.onAdminStopSharing() }
                        "access_settings_updated" -> mainHandler.post {
                            listener.onAccessSettingsUpdated(
                                message.optBoolean("success"),
                                message.optBoolean("accessPasswordSet"),
                                message.optString("message")
                            )
                        }
                    }
                } catch (_: Exception) {
                    mainHandler.post { listener.onStatus("The server sent an invalid response") }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!isCurrent(webSocket)) return
                socket = null
                if (response?.code == 403) {
                    stopRetrying("Server denied this device or its country.")
                } else {
                    mainHandler.post { listener.onStatus("Connection lost; reconnecting…") }
                    scheduleReconnect()
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!isCurrent(webSocket)) return
                socket = null
                if (!closed && code == 1008) {
                    stopRetrying("Server rejected this device. Check admin restrictions.")
                } else if (!closed) {
                    scheduleReconnect()
                }
            }
        })
    }

    private fun stopRetrying(status: String) {
        close()
        mainHandler.post {
            listener.onStatus(status)
            listener.onAccessDenied()
        }
    }

    @Synchronized
    private fun scheduleReconnect() {
        if (closed || reconnectRunnable != null) return
        val reconnect = Runnable {
            synchronized(this) {
                reconnectRunnable = null
                connect()
            }
        }
        reconnectRunnable = reconnect
        mainHandler.postDelayed(reconnect, RECONNECT_DELAY_MS)
    }

    @Synchronized
    private fun reconnectImmediately() {
        if (closed) return
        reconnectRunnable?.let(mainHandler::removeCallbacks)
        reconnectRunnable = null
        val previousSocket = socket
        socket = null
        previousSocket?.cancel()
        connect()
    }

    @Synchronized
    private fun isCurrent(webSocket: WebSocket): Boolean = !closed && socket === webSocket

    private fun isValidatedInternet(network: Network?): Boolean =
        network?.let { connectivityManager.getNetworkCapabilities(it) }?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } ?: false

    private fun unregisterNetworkCallback() {
        connectivityManager.unregisterNetworkCallback(networkCallback)
    }

    fun sendFrame(jpeg: ByteArray) {
        val current = socket ?: return
        if (current.queueSize() < 1_000_000L) current.send(ByteString.of(*jpeg))
    }

    fun sendControl(message: String) {
        socket?.send(message)
    }

    fun updateAccessSettings(permanentAddressCode: String, accessPassword: String?): Boolean {
        val message = JSONObject()
            .put("type", "access_settings")
            .put("permanentAddressCode", permanentAddressCode)
            .put("accessPassword", accessPassword ?: JSONObject.NULL)
        return socket?.send(message.toString()) == true
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        reconnectRunnable?.let(mainHandler::removeCallbacks)
        reconnectRunnable = null
        socket?.close(1000, "Sharing stopped")
        socket = null
        keepalive.shutdownNow()
        unregisterNetworkCallback()
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    companion object {
        @Volatile private var instance: DeviceConnection? = null

        @Synchronized
        fun connect(
            context: Context,
            baseUrl: String,
            deviceId: String,
            secret: String,
            deviceName: String,
            listener: Listener,
            permanentAddressCode: String? = null
        ): DeviceConnection {
            val base = baseUrl.trim().removeSuffix("/")
            val parsed = try {
                URI(base)
            } catch (_: Exception) {
                throw IllegalArgumentException("Enter a valid HTTPS server address.")
            }
            val path = parsed.path.orEmpty()
            if ((parsed.scheme != "https" && parsed.scheme != "wss") || parsed.host.isNullOrBlank() ||
                (path.isNotEmpty() && path != "/" && path != "/admin") ||
                parsed.userInfo != null || parsed.query != null || parsed.fragment != null) {
                throw IllegalArgumentException("Enter the HTTPS server address or its admin page.")
            }
            instance?.close()
            val host = parsed.rawAuthority
            val wsUrl = when {
                parsed.scheme == "https" -> "wss://$host/ws"
                parsed.scheme == "wss" -> "wss://$host/ws"
                else -> throw IllegalArgumentException("Use an HTTPS or WSS server address.")
            }
            return DeviceConnection(
                context.applicationContext,
                wsUrl,
                deviceId,
                secret,
                deviceName,
                permanentAddressCode,
                listener
            ).also { instance = it }
        }

        fun current(): DeviceConnection? = instance

        @Synchronized
        fun disconnect() {
            instance?.close()
            instance = null
        }

        private const val RECONNECT_DELAY_MS = 5_000L
    }
}

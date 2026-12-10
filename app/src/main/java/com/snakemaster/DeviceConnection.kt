package com.snakemaster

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
    private val keepalive = Executors.newSingleThreadScheduledExecutor()
    private val client = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var closed = false
    private var retryDelayMs = 1000L

    init {
        connect()
        keepalive.scheduleAtFixedRate({
            socket?.send("""{"type":"ping"}""")
        }, 60, 60, TimeUnit.SECONDS)
    }

    @Synchronized
    private fun connect() {
        if (closed) return
        listener.onStatus("Connecting to server…")
        val request = Request.Builder().url(wsUrl).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                retryDelayMs = 1000L
                val registration = JSONObject()
                    .put("type", "device_register")
                    .put("deviceId", deviceId)
                    .put("secret", secret)
                    .put("name", deviceName)
                if (permanentAddressCode != null) {
                    registration.put("permanentAddressCode", permanentAddressCode)
                }
                webSocket.send(registration.toString())
                mainHandler.post { listener.onStatus("Connected securely") }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val message = JSONObject(text)
                    when (message.optString("type")) {
                        "registered" -> {
                            val code = message.optString("pairingCode")
                            val expiresAt = message.optLong("expiresAt")
                            val addressCode = message.optString("permanentAddressCode")
                            val passwordSet = message.optBoolean("accessPasswordSet")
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
                if (response?.code == 403) {
                    stopRetrying("Server denied this device or its country.")
                } else {
                    mainHandler.post { listener.onStatus("Connection lost; reconnecting…") }
                    scheduleReconnect()
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!closed && code == 1008) {
                    stopRetrying("Server rejected this device. Check admin restrictions.")
                } else if (!closed) {
                    scheduleReconnect()
                }
            }
        })
    }

    private fun stopRetrying(status: String) {
        closed = true
        keepalive.shutdownNow()
        mainHandler.post {
            listener.onStatus(status)
            listener.onAccessDenied()
        }
    }

    private fun scheduleReconnect() {
        if (closed) return
        val delay = retryDelayMs
        retryDelayMs = (retryDelayMs * 2).coerceAtMost(30_000L)
        mainHandler.postDelayed({ connect() }, delay)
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
        closed = true
        socket?.close(1000, "Sharing stopped")
        socket = null
        keepalive.shutdownNow()
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    companion object {
        @Volatile private var instance: DeviceConnection? = null

        @Synchronized
        fun connect(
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
    }
}

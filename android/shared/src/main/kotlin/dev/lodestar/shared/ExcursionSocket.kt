package dev.lodestar.shared

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

interface ExcursionConnection {
    fun send(event: ClientEvent): Boolean
    fun close()
}

interface ExcursionSocketListener {
    fun onEvent(event: ServerEvent)
    fun onClosed(reason: String?)
    fun onFailure(error: LodestarError)
}

fun interface ExcursionSocketFactory {
    fun connect(
        excursionId: String,
        sessionToken: String,
        listener: ExcursionSocketListener,
    ): ExcursionConnection
}

/**
 * Owns a single lifecycle-managed [OkHttpClient] shared by REST and WebSocket traffic.
 * Call [close] when the owning scope (e.g. ViewModel) is cleared to release threads and connections.
 */
class LodestarNetwork internal constructor(
    baseUrl: String,
    private val okHttpClient: OkHttpClient,
) : AutoCloseable {
    constructor(baseUrl: String) : this(baseUrl, defaultOkHttpClient())

    val client: LodestarClient = LodestarClient(OkHttpTransport(baseUrl, okHttpClient))
    val socketFactory: ExcursionSocketFactory = OkHttpExcursionSocketFactory(baseUrl, okHttpClient)

    override fun close() {
        okHttpClient.dispatcher.cancelAll()
        okHttpClient.connectionPool.evictAll()
        okHttpClient.dispatcher.executorService.shutdown()
    }

    internal companion object {
        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }
}

internal class OkHttpExcursionSocketFactory(
    private val baseUrl: String,
    private val okHttpClient: OkHttpClient,
) : ExcursionSocketFactory {
    override fun connect(
        excursionId: String,
        sessionToken: String,
        listener: ExcursionSocketListener,
    ): ExcursionConnection {
        val wsBase = baseUrl.trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        val request = Request.Builder()
            .url("$wsBase/v1/excursions/$excursionId/ws")
            .header("Authorization", "Bearer $sessionToken")
            .build()

        val closed = AtomicBoolean(false)

        val ws = okHttpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (closed.get()) return
                    val event = runCatching {
                        LodestarJson.decodeFromString(ServerEvent.serializer(), text)
                    }.getOrNull()
                    if (event != null && !closed.get()) {
                        listener.onEvent(event)
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (closed.get()) return
                    listener.onClosed(reason.ifBlank { null })
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (closed.get()) return
                    val err = when (response?.code) {
                        401 -> LodestarError.Unauthorized("Unauthorized")
                        404 -> LodestarError.NotFound("Excursion ended")
                        else -> LodestarError.NetworkError(t.message ?: "Connection failed")
                    }
                    listener.onFailure(err)
                }
            },
        )

        return object : ExcursionConnection {
            override fun send(event: ClientEvent): Boolean {
                if (closed.get()) return false
                val payload = LodestarJson.encodeToString(ClientEvent.serializer(), event)
                return ws.send(payload)
            }

            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    ws.close(1000, "client leaving")
                }
            }
        }
    }
}

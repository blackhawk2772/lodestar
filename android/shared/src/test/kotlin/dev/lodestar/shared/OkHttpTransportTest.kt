package dev.lodestar.shared

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals

class OkHttpTransportTest {
    @Test
    fun executesPostWithHeadersAndReadsSuccessAndErrorStreams() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val okHttpClient = LodestarNetwork.defaultOkHttpClient()
        try {
            var seenAuth: String? = null
            var seenBody: String? = null
            server.createContext("/v1/excursions") { exchange ->
                seenAuth = exchange.requestHeaders.getFirst("Authorization")
                seenBody = exchange.requestBody.bufferedReader(Charsets.UTF_8).readText()
                val resp = """{"status":"created"}""".toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(201, resp.size.toLong())
                exchange.responseBody.use { it.write(resp) }
            }
            server.createContext("/v1/fail") { exchange ->
                val resp = """{"error":"boom"}""".toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(400, resp.size.toLong())
                exchange.responseBody.use { it.write(resp) }
            }
            server.start()

            val baseUrl = "http://127.0.0.1:${server.address.port}/"
            val transport = OkHttpTransport(baseUrl, okHttpClient)

            val ok = transport.execute(
                HttpRequest(
                    method = HttpMethod.POST,
                    path = "v1/excursions",
                    headers = mapOf("Authorization" to "Bearer secret-token"),
                    jsonBody = """{"display_name":"Alex"}""",
                ),
            )
            assertEquals(201, ok.statusCode)
            assertEquals("""{"status":"created"}""", ok.body)
            assertEquals("Bearer secret-token", seenAuth)
            assertEquals("""{"display_name":"Alex"}""", seenBody)

            val err = transport.execute(
                HttpRequest(
                    method = HttpMethod.POST,
                    path = "/v1/fail",
                    jsonBody = "{}",
                ),
            )
            assertEquals(400, err.statusCode)
            assertEquals("""{"error":"boom"}""", err.body)
        } finally {
            okHttpClient.dispatcher.cancelAll()
            okHttpClient.connectionPool.evictAll()
            okHttpClient.dispatcher.executorService.shutdown()
            server.stop(0)
        }
    }
}

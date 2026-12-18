package com.bbbond.dshapp.remoteupdate

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

/** JVM 客户端测试：本机 HttpServer 模拟新旧网关，验证 Bearer 头、协议校验与错误分类。 */
class RemoteUpdateClientTest {
    private val stub = LocalHttpStub()
    private lateinit var baseUrl: String
    private val requests get() = stub.requests

    @Before
    fun setUp() {
        stub.start()
        baseUrl = stub.baseUrl
    }

    @After
    fun tearDown() {
        stub.stop()
    }

    private var responder: (StubRecord) -> StubResponse
        get() = stub.responder
        set(value) { stub.responder = value }

    private fun client(readTimeoutMs: Int = 5_000) = HttpRemoteUpdateClient(
        connectTimeoutMs = 2_000,
        readTimeoutMs = readTimeoutMs,
    )

    private suspend fun HttpRemoteUpdateClient.fetch(baseUrl: String, token: String) =
        fetch(RemoteUpdateRequest(RemoteUpdateProfile("test", baseUrl), token) { true })

    private suspend fun HttpRemoteUpdateClient.start(baseUrl: String, token: String) =
        start(RemoteUpdateRequest(RemoteUpdateProfile("test", baseUrl), token) { true })

    private fun statusJson(
        protocol: Int = 1,
        supported: Boolean = true,
        current: String = "0.3.0-rc.3",
        channel: String = "rc",
        latest: String? = "0.3.0-rc.4",
        updateAvailable: Boolean = true,
        checkedAt: Long? = 1766000000,
        job: String? = null,
    ): String {
        fun jsonString(value: String?): String = if (value == null) "null" else "\"$value\""
        return buildString {
            append("{")
            append("\"protocol\":").append(protocol).append(",")
            append("\"supported\":").append(supported).append(",")
            append("\"current\":").append(jsonString(current)).append(",")
            append("\"channel\":").append(jsonString(channel)).append(",")
            append("\"latest\":").append(jsonString(latest)).append(",")
            append("\"updateAvailable\":").append(updateAvailable).append(",")
            append("\"checkedAt\":").append(checkedAt ?: "null").append(",")
            append("\"job\":").append(job ?: "null")
            append("}")
        }
    }

    @Test
    fun getParsesSupportedStatusWithFullJobAndSendsBearerHeader() = runBlocking {
        responder = {
            StubResponse(
                200,
                statusJson(
                    job = """{"id":"job-1","state":"staging","target":"0.3.0-rc.4","previous":"0.3.0-rc.3",""" +
                        """"updated":false,"restarted":false,"error":null,"startedAt":1766000001,"finishedAt":null}""",
                ),
            )
        }
        val result = client().fetch("$baseUrl/", "device-token-123")
        assertTrue(result is RemoteUpdateFetchResult.Supported)
        val status = (result as RemoteUpdateFetchResult.Supported).status
        assertEquals(1, status.protocol)
        assertEquals("0.3.0-rc.3", status.current)
        assertEquals("rc", status.channel)
        assertEquals("0.3.0-rc.4", status.latest)
        assertTrue(status.updateAvailable)
        assertEquals(1766000000L, status.checkedAt)
        val job = status.job!!
        assertEquals("job-1", job.id)
        assertEquals("staging", job.state)
        assertEquals("0.3.0-rc.4", job.target)
        assertEquals("0.3.0-rc.3", job.previous)
        assertEquals(false, job.updated)
        assertEquals(false, job.restarted)
        assertNull(job.error)
        assertEquals(1766000001L, job.startedAt)
        assertNull(job.finishedAt)
        assertTrue(job.isActive)

        val request = requests.single()
        assertEquals("GET", request.method)
        assertEquals("/__dshctl/v1/dsh/update", request.uri)
        assertEquals(listOf("Bearer device-token-123"), request.authorization)
        assertNull("原生请求不能携带 WebView Cookie", request.cookie)
        assertTrue("token 不能拼进 URL", !request.uri.contains("device-token-123"))
    }

    @Test
    fun getWithoutTrailingSlashUsesTheSameControlPath() = runBlocking {
        responder = { StubResponse(200, statusJson(updateAvailable = false, latest = null)) }
        val result = client().fetch(baseUrl, "t")
        val status = (result as RemoteUpdateFetchResult.Supported).status
        assertFalse(status.updateAvailable)
        assertNull(status.latest)
        assertEquals("/__dshctl/v1/dsh/update", requests.single().uri)
    }

    @Test
    fun endpointResolutionTrimsTrailingSlashesAndDropsQuery() {
        assertEquals(
            "https://dsh.example.com/__dshctl/v1/dsh/update",
            RemoteUpdateEndpoint.resolve("https://dsh.example.com"),
        )
        assertEquals(
            "https://dsh.example.com/__dshctl/v1/dsh/update",
            RemoteUpdateEndpoint.resolve("https://dsh.example.com/?mode=compact"),
        )
        assertEquals(
            "https://dsh.example.com/ui/__dshctl/v1/dsh/update",
            RemoteUpdateEndpoint.resolve("https://dsh.example.com/ui/"),
        )
        assertNull(RemoteUpdateEndpoint.resolve("ftp://dsh.example.com"))
        assertNull(RemoteUpdateEndpoint.resolve("not a url"))
    }

    @Test
    fun oldGatewayHtml404ProtocolMismatchAndUnsupportedAreNotSupported() = runBlocking {
        val cases = listOf(
            StubResponse(404, "<html>not found</html>", "text/html"),
            StubResponse(200, "<!doctype html><html><body>DSH Web</body></html>", "text/html"),
            StubResponse(200, statusJson(protocol = 2)),
            StubResponse(200, statusJson(supported = false, updateAvailable = false)),
        )
        cases.forEach { response ->
            responder = { response }
            val result = client().fetch(baseUrl, "t")
            assertTrue("$response should be Unsupported but was $result", result is RemoteUpdateFetchResult.Unsupported)
        }
    }

    @Test
    fun malformedJsonOrMissingFieldsAreInvalid() = runBlocking {
        val cases = listOf(
            StubResponse(200, "{not json"),
            StubResponse(200, ""),
            StubResponse(200, "{}"),
            StubResponse(200, "{\"protocol\":1,\"supported\":true}"),
            StubResponse(200, statusJson(job = "{\"id\":\"x\",\"state\":\"bogus\"}")),
            StubResponse(200, "[]"),
        )
        cases.forEach { response ->
            responder = { response }
            val result = client().fetch(baseUrl, "t")
            assertTrue("$response should be Invalid but was $result", result is RemoteUpdateFetchResult.Invalid)
        }
    }

    @Test
    fun unauthorizedAndServerErrorsAreClassified() = runBlocking {
        responder = { StubResponse(401, "{\"error\":\"unauthorized\"}") }
        assertEquals(RemoteUpdateFetchResult.Unauthorized, client().fetch(baseUrl, "revoked"))
        responder = { StubResponse(500, "oops", "text/plain") }
        assertEquals(RemoteUpdateFetchResult.HttpError(500), client().fetch(baseUrl, "t"))
        responder = { StubResponse(403, "forbidden", "text/plain") }
        assertEquals(RemoteUpdateFetchResult.HttpError(403), client().fetch(baseUrl, "t"))
    }

    @Test
    fun readTimeoutIsClassifiedAsTimeoutNetwork() = runBlocking {
        responder = {
            Thread.sleep(800)
            StubResponse(200, statusJson())
        }
        val result = client(readTimeoutMs = 150).fetch(baseUrl, "t")
        assertEquals(
            RemoteUpdateFetchResult.NetworkError(RemoteUpdateNetworkFailure.TIMEOUT),
            result,
        )
    }

    @Test
    fun connectionRefusedIsClassifiedAsNetwork() = runBlocking {
        val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = socket.localPort
        socket.close()
        val result = client().fetch("http://127.0.0.1:$port", "t")
        assertEquals(
            RemoteUpdateFetchResult.NetworkError(RemoteUpdateNetworkFailure.NETWORK),
            result,
        )
    }

    @Test
    fun postSendsEmptyJsonObjectAndParsesAcceptedJob() = runBlocking {
        responder = {
            StubResponse(
                202,
                """{"accepted":true,"job":{"id":"job-9","state":"queued","target":"0.3.0-rc.4",""" +
                    """"previous":"0.3.0-rc.3","updated":false,"restarted":false,"error":null,""" +
                    """"startedAt":1766000002,"finishedAt":null}}""",
            )
        }
        val result = client().start("$baseUrl/", "device-token-123")
        assertTrue(result is RemoteUpdateStartResult.Accepted)
        val job = (result as RemoteUpdateStartResult.Accepted).job!!
        assertEquals("job-9", job.id)
        assertEquals("queued", job.state)
        val request = requests.single()
        assertEquals("POST", request.method)
        assertEquals("/__dshctl/v1/dsh/update", request.uri)
        assertEquals("{}", request.body)
        assertEquals(listOf("Bearer device-token-123"), request.authorization)
        assertTrue(request.contentType.orEmpty().startsWith("application/json"))
        assertNull(request.cookie)
    }

    @Test
    fun postMapsUpToDateConflictAuthAndUnsupported() = runBlocking {
        responder = {
            StubResponse(
                200,
                """{"accepted":false,"reason":"up_to_date","current":"0.3.0-rc.4","latest":"0.3.0-rc.4"}""",
            )
        }
        val upToDate = client().start(baseUrl, "t")
        assertTrue(upToDate is RemoteUpdateStartResult.UpToDate)
        assertEquals("0.3.0-rc.4", (upToDate as RemoteUpdateStartResult.UpToDate).current)

        responder = {
            StubResponse(
                409,
                """{"accepted":false,"job":{"id":"job-other","state":"switching","target":"0.3.0-rc.4",""" +
                    """"previous":"0.3.0-rc.3","updated":false,"restarted":false,"error":null,""" +
                    """"startedAt":1766000002,"finishedAt":null},"error":"update already running"}""",
            )
        }
        val conflict = client().start(baseUrl, "t")
        assertTrue(conflict is RemoteUpdateStartResult.Conflict)
        conflict as RemoteUpdateStartResult.Conflict
        assertEquals("job-other", conflict.job!!.id)
        assertEquals("switching", conflict.job!!.state)
        assertEquals("update already running", conflict.error)

        responder = { StubResponse(409, """{"accepted":false,"job":null,"error":"lock held"}""") }
        val lockConflict = client().start(baseUrl, "t") as RemoteUpdateStartResult.Conflict
        assertNull(lockConflict.job)
        assertEquals("lock held", lockConflict.error)

        responder = { StubResponse(401, "") }
        assertEquals(RemoteUpdateStartResult.Unauthorized, client().start(baseUrl, "t"))
        responder = { StubResponse(404, "") }
        assertEquals(RemoteUpdateStartResult.Unsupported, client().start(baseUrl, "t"))
        responder = { StubResponse(400, """{"accepted":false,"reason":"unsupported","error":"custom dsh"}""") }
        assertEquals(RemoteUpdateStartResult.Unsupported, client().start(baseUrl, "t"))
        responder = { StubResponse(500, """{"accepted":false,"job":null,"error":"boom"}""") }
        assertEquals(RemoteUpdateStartResult.HttpError(500, "boom"), client().start(baseUrl, "t"))
        responder = { StubResponse(202, "not json") }
        assertEquals(RemoteUpdateStartResult.Invalid, client().start(baseUrl, "t"))
    }

    @Test
    fun neverFollowsRedirectsAndRejectsContradictoryPostResponses() = runBlocking {
        responder = { StubResponse(307, location = "$baseUrl/other") }
        assertEquals(RemoteUpdateFetchResult.HttpError(307), client().fetch(baseUrl, "test"))
        assertEquals(RemoteUpdateStartResult.HttpError(307), client().start(baseUrl, "test"))
        assertEquals(2, requests.size)
        listOf(
            StubResponse(200, "{}"),
            StubResponse(200, """{"accepted":false,"reason":"unsupported"}"""),
            StubResponse(202, """{"accepted":true}"""),
            StubResponse(409, """{"accepted":true}"""),
        ).forEach { reply ->
            responder = { reply }
            assertEquals(RemoteUpdateStartResult.Invalid, client().start(baseUrl, "test"))
        }
        responder = { StubResponse(200, """{"accepted":true,"job":{"id":"job","state":"queued"}}""") }
        assertTrue(client().start(baseUrl, "test") is RemoteUpdateStartResult.Accepted)
    }

    @Test
    fun postTimeoutIsClassifiedAsTimeoutNetwork() = runBlocking {
        responder = {
            Thread.sleep(800)
            StubResponse(202, "{}")
        }
        val result = client(readTimeoutMs = 150).start(baseUrl, "t")
        assertEquals(
            RemoteUpdateStartResult.NetworkError(RemoteUpdateNetworkFailure.TIMEOUT),
            result,
        )
    }
}

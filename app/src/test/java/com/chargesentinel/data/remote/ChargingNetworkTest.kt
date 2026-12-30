package com.chargesentinel.data.remote

import com.chargesentinel.data.remote.ChargingException.Kind
import com.chargesentinel.data.repository.ChargingRepository
import com.chargesentinel.domain.model.StationSnapshot
import com.chargesentinel.domain.monitor.MonitorConfig
import com.chargesentinel.domain.monitor.MonitorEnd
import com.chargesentinel.domain.monitor.MonitorEngine
import com.chargesentinel.domain.monitor.MonitorQueryResult.Failure
import com.chargesentinel.domain.monitor.MonitorQueryResult.Failure.Reason
import com.chargesentinel.domain.monitor.MonitorUpdate
import com.chargesentinel.domain.monitor.MonitorRetry
import java.io.ByteArrayOutputStream
import java.net.Proxy
import java.net.SocketException
import java.net.UnknownHostException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ChargingNetworkTest {
    @get:Rule
    val server = MockWebServer()

    private val queryUrl = "https://charger-user.confong.cn/user/devices?latitude=37.80&longitude=112.60"

    @Test
    fun normalizedAuthorizationRoundTripsQuotedHeaders() {
        val request = ChargingRequest.fromCurl("curl '$queryUrl' -H \"Cookie: token=it's-a-test\" -H 'Host: ignore.example'")
        val restored = ChargingRequest.fromCurl(request.normalizedText())
        assertEquals(request.url, restored.url)
        assertEquals("token=it's-a-test", restored.headers["Cookie"])
        assertNull(restored.headers["Host"])
    }
    private val fetchedAt = Instant.parse("2026-01-01T00:00:00Z")
    private val validRow = """{
        "qrNo":"012345678", "stationName":" 海南岛 ", "distance":"177.5",
        "onlineStatus":1, "deviceStatus":1,
        "itemStatusNum":{"totalNum":10,"useNum":7,"disableNum":1}
    }"""

    @Test
    fun importsCurlAndQueriesWithOriginalParametersAndHeaders() {
        val curl = """
            curl '$queryUrl' \
              -X GET -H 'XY_open_id: fake-user' -b 'session=placeholder' \
              -A 'Fake agent' -e 'https://example.invalid/' \
              -H 'Host: ignored.invalid' -H 'accept-encoding: br' \
              -H 'proxy-authorization: ignored' --compressed
        """.trimIndent()
        val config = ChargingRequest.fromCurl("\uFEFF" + curl.replace("\n", "\r\n"))
        assertEquals(queryUrl, config.url.toString())
        assertFalse(config.toString().contains("placeholder"))
        respond(validRow)

        val station = runBlocking { repository().fetchStations(config) }.single()
        assertEquals("012345678", station.qrNo)
        assertEquals("海南岛", station.stationName)
        assertEquals(177.5, station.distanceMeters, 0.0)
        assertEquals(7, station.used)
        assertEquals(2, station.free)
        assertEquals(fetchedAt, station.fetchedAt)

        val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("GET", request.method)
        assertEquals("/user/devices?latitude=37.80&longitude=112.60", request.path)
        assertEquals("session=placeholder", request.getHeader("Cookie"))
        assertEquals("fake-user", request.getHeader("XY_open_id"))
        assertEquals("Fake agent", request.getHeader("User-Agent"))
        assertEquals("https://example.invalid/", request.getHeader("Referer"))
        assertEquals("gzip", request.getHeader("Accept-Encoding"))
        assertEquals(server.url("/").host, request.requestUrl?.host)
        assertNull(request.getHeader("Proxy-Authorization"))
    }

    @Test
    fun rejectsUnsupportedAddressesAndCommandsWithoutLeakingArguments() {
        val commands = listOf(
            "curl '$queryUrl' -X POST", "curl '$queryUrl' -L", "curl '$queryUrl' -b 'cookies.txt'",
            "curl '$queryUrl' -H 'Cookie: bad\nheader'", "curl '$queryUrl' -H 'Cookie: unterminated",
            "curl '$queryUrl' -H 'Cookie: fake' ^\r\n --compressed",
            "curl '${queryUrl.replace("https://", "http://")}'", "curl '$queryUrl#fragment'",
            "curl '${queryUrl.replace("//charger", "//user@charger")}'",
            "curl '${queryUrl.replace(".cn/", ".cn:444/")}'",
            "curl '${queryUrl.replace("/user/", "/other/../user/")}'",
            "curl '${queryUrl.replace(".cn", ".cn.example.invalid")}'",
            "curl '${queryUrl.replace("longitude", "latitude")}'", "curl '$queryUrl&extra=1'",
            "curl '${queryUrl.replace("37.80", "91")}'", "curl '${queryUrl.replace("112.60", "NaN")}'",
        )
        for (command in commands) {
            val error = assertThrows(ChargingException::class.java) { ChargingRequest.fromCurl(command) }
            assertEquals(Kind.INVALID_REQUEST, error.kind)
            assertFalse(error.message.orEmpty().contains(queryUrl))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun handlesAuthorizationErrorsRateLimitsAndOtherHttpErrors() {
        val cases = mapOf(
            302 to Kind.AUTHORIZATION, 401 to Kind.AUTHORIZATION, 403 to Kind.AUTHORIZATION,
            404 to Kind.REQUEST_REJECTED, 429 to Kind.RATE_LIMITED,
            500 to Kind.SERVICE_UNAVAILABLE, 503 to Kind.SERVICE_UNAVAILABLE,
        )
        for ((code, kind) in cases) {
            server.enqueue(MockResponse().setResponseCode(code)
                .setHeader("Location", server.url("/redirect"))
                .setHeader("Retry-After", "0"))
            val error = expectFailure(kind)
            assertEquals(code, error.httpStatus)
        }
        assertEquals(cases.size, server.requestCount)
    }

    @Test
    fun handlesEmptyNonJsonAndFailedBusinessResponses() {
        val bodies = listOf(
            "", "  \n", "<html>fake session</html>", "{", """{"code":403}""", """{"code":"200"}""",
            payload(validRow).replace("\"code\":200", "\"code\":+200"),
            payload(validRow).replace("\"deviceStatus\":1", "\"deviceStatus\":01"),
        )
        for (body in bodies) {
            server.enqueue(MockResponse().setBody(body))
            assertFalse(expectFailure(Kind.AUTHORIZATION).message.orEmpty().contains("fake session"))
        }
    }

    @Test
    fun rejectsEmptyOrInvalidDeviceLists() {
        for (data in listOf("null", "{}", "[]", "[{}]")) {
            server.enqueue(MockResponse().setBody("""{"code":200,"data":$data}"""))
            expectFailure(Kind.INVALID_RESPONSE)
        }
    }

    @Test
    fun skipsMalformedRowsAndKeepsUnknownAvailabilityNullable() {
        val unknown = validRow.replace("012345678", "100000007").replace("\"deviceStatus\":1", "\"deviceStatus\":0")
        val missingStatus = validRow.replace("012345678", "100000008").replace("\"deviceStatus\":1,", "")
        respond(
            "null", "{}", validRow.replace("\" 海南岛 \"", "null"),
            validRow.replace("\"useNum\":7", "\"useNum\":11"),
            validRow.replace("\"useNum\":7", "\"useNum\":7.0"),
            validRow.replace("\"useNum\":7", "\"useNum\":\"7\""),
            validRow.replace("\"useNum\":7", "\"useNum\":true"),
            validRow.replace("\"useNum\":7", "\"useNum\":-1"),
            validRow.replace("\"totalNum\":10", "\"totalNum\":2147483647")
                .replace("\"useNum\":7", "\"useNum\":2147483647"),
            validRow.replace("\"distance\":\"177.5\"", "\"distance\":\"NaN\""),
            validRow, unknown, missingStatus,
        )
        val stations = runBlocking { repository().fetchStations(config()) }
        assertEquals(listOf("012345678", "100000007", "100000008"), stations.map { it.qrNo })
        assertEquals(listOf(2, null, null), stations.map { it.free })
        assertEquals(StationSnapshot.Status.UNKNOWN, stations.last().status)
    }

    @Test
    fun distinguishesAFullStationFromAnUnknownStatus() {
        val full = validRow.replace("\"useNum\":7", "\"useNum\":9")
        val unknown = full.replace("012345678", "100000007").replace("\"onlineStatus\":1", "\"onlineStatus\":true")
        respond(full, unknown)
        val stations = runBlocking { repository().fetchStations(config()) }
        assertEquals(listOf(0, null), stations.map { it.free })
    }

    @Test
    fun deduplicatesMatchingRowsAndFailsOnConflictingRows() {
        respond(validRow, validRow.replace(" 海南岛 ", "海南岛").replace("\"177.5\"", "177.5"))
        assertEquals(1, runBlocking { repository().fetchStations(config()) }.size)
        respond(validRow, validRow.replace("\"useNum\":7", "\"useNum\":8"))
        expectFailure(Kind.INVALID_RESPONSE)
    }

    @Test
    fun decodesGzipAndLimitsCompressedAndDecompressedBodies() {
        server.enqueue(gzipResponse(payload(validRow)))
        assertEquals(2, runBlocking { repository().fetchStations(config()) }.single().free)
        server.enqueue(gzipResponse(" ".repeat(2 * 1024 * 1024 + 1)))
        expectFailure(Kind.INVALID_RESPONSE)
        server.enqueue(MockResponse().setHeader("Content-Encoding", "gzip")
            .setBody(Buffer().write(ByteArray(2 * 1024 * 1024 + 1))))
        expectFailure(Kind.INVALID_RESPONSE)
    }

    @Test
    fun reportsTimeoutAndCancelsInFlightRequests() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val shortTimeout = HttpClient.instance.newBuilder().callTimeout(500, TimeUnit.MILLISECONDS).build()
        expectFailure(Kind.TIMEOUT, repository(shortTimeout))
        requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))

        val cancelled = CountDownLatch(1)
        val listener = object : EventListener() {
            override fun canceled(call: Call) { cancelled.countDown() }
        }
        val client = HttpClient.instance.newBuilder().eventListener(listener).build()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(start = CoroutineStart.UNDISPATCHED) { repository(client).fetchStations(config()) }
        requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertTrue(cancelled.await(1, TimeUnit.SECONDS))
    }

    @Test
    fun separatesDnsConnectionAndTlsFailuresWithoutShowingLowLevelDetails() {
        val cases = listOf(
            UnknownHostException("private example") to "无法解析充电服务地址，请检查网络连接",
            SocketException("private example") to "查询连接中断，请稍后重试",
            SSLHandshakeException("private example") to "HTTPS 安全连接失败",
            SSLPeerUnverifiedException("private example") to "HTTPS 对端身份验证失败",
        )
        for ((cause, message) in cases) {
            val client = HttpClient.instance.newBuilder().addInterceptor { throw cause }.build()
            val error = expectFailure(Kind.NETWORK, repository(client))
            assertEquals(message, error.message)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun retriesRespectThe429DeadlineFormatsAndIgnoreAbsentOrInvalidHeaders() = runBlocking {
        val future = fetchedAt.plusSeconds(125)
        val httpDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(future.atZone(ZoneOffset.UTC))
        val cases = listOf(
            "120" to fetchedAt.plusSeconds(120), httpDate to future, null to null, "-1" to null,
            "0" to null, "invalid" to null, "9223372036854775807" to null,
        )
        val repository = repository()
        for ((header, expected) in cases) {
            val response = MockResponse().setResponseCode(429)
            if (header != null) response.setHeader("Retry-After", header)
            server.enqueue(response)
            val error = repository.fetchForMonitor(config()) as Failure
            assertEquals(Reason.RATE_LIMITED, error.reason)
            assertEquals(header, expected, error.retryNotBefore)
        }
        assertEquals(cases.size, server.requestCount)
    }

    @Test
    fun actual401And403ResponsesStopMonitoringWithoutPublishingTheResponseAsAvailability() = runBlocking {
        val repository = repository()
        for (status in listOf(401, 403)) {
            server.enqueue(MockResponse().setResponseCode(status).setBody(payload(validRow)))
            val updates = mutableListOf<MonitorUpdate>()
            val retry = MonitorRetry()
            val finish = MonitorEngine().run(MonitorConfig(60, 1), { repository.fetchForMonitor(config()) }, {
                updates.add(it)
                if (it is MonitorUpdate.Failed) retry.request()
            }, retry = retry) as MonitorEnd.Rejected
            assertEquals(Reason.AUTHORIZATION, finish.error.reason)
            assertEquals(listOf(MonitorUpdate.Querying, MonitorUpdate.Failed(finish.error, null)), updates)
        }
        assertEquals(2, server.requestCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun transportAndServerFailuresKeepTheBaselineThroughRecoveryAndTheNextIncrease() = runTest {
        val repository = repository()
        server.enqueue(MockResponse().setHeader("Connection", "close").setBody(payload(validRow)))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(MockResponse().setResponseCode(500))
        respond("{}")
        respond(validRow)
        respond(validRow.replace("\"useNum\":7", "\"useNum\":6"))
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "90"))
        val outcomes = ArrayDeque(List(7) { repository.fetchForMonitor(config()) })
        val updates = mutableListOf<MonitorUpdate>()
        val finish = MonitorEngine { currentTime }.run(MonitorConfig(60, 120), { outcomes.removeFirst() }, updates::add)
        val failures = updates.filterIsInstance<MonitorUpdate.Failed>()
        assertEquals(listOf(Reason.NETWORK, Reason.SERVICE, Reason.INVALID_DATA, Reason.RATE_LIMITED), failures.map { it.error.reason })
        assertEquals(listOf(120, 240, 480, null), failures.map { it.retryInSeconds })
        val snapshots = updates.filterIsInstance<MonitorUpdate.Refreshed>()
        assertEquals(listOf(listOf(2), emptyList<Int>(), listOf(3)), snapshots.map { update -> update.changes.map { it.currentFree } })
        assertEquals(2, snapshots.last().changes.single().previousFree)
        assertEquals(MonitorEnd.Rejected(failures.last().error), finish)
        assertEquals(fetchedAt.plusSeconds(90), failures.last().error.retryNotBefore)
    }

    private fun repository(client: OkHttpClient = HttpClient.instance): ChargingRepository {
        val localClient = client.newBuilder().proxy(Proxy.NO_PROXY).addInterceptor { chain ->
            val request = chain.request()
            val localUrl = server.url(request.url.encodedPath).newBuilder()
                .encodedQuery(request.url.encodedQuery).build()
            chain.proceed(request.newBuilder().url(localUrl).build())
        }.build()
        return ChargingRepository(ChargingApi(localClient), Clock.fixed(fetchedAt, ZoneOffset.UTC))
    }

    private fun config() = ChargingRequest.fromCurl("curl '$queryUrl'")

    private fun payload(vararg rows: String) = """{"code":200,"data":[${rows.joinToString(",")}]}"""

    private fun respond(vararg rows: String) {
        server.enqueue(MockResponse().setBody(payload(*rows)))
    }

    private fun expectFailure(kind: Kind, repository: ChargingRepository = repository()): ChargingException {
        val error = assertThrows(ChargingException::class.java) {
            runBlocking { repository.fetchStations(config()) }
        }
        assertEquals(kind, error.kind)
        return error
    }

    private fun gzipResponse(text: String): MockResponse {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(text.toByteArray()) }
        return MockResponse().setHeader("Content-Encoding", "gzip")
            .setBody(Buffer().write(bytes.toByteArray()))
    }
}

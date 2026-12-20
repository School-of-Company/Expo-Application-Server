package team.startup.application

import com.sun.net.httpserver.HttpServer
import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext
import io.micrometer.tracing.otel.bridge.OtelPropagator
import io.micrometer.tracing.otel.bridge.OtelTracer
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.trace.SdkTracerProvider
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import team.startup.application.domain.application.service.impl.Downstream
import team.startup.application.domain.application.service.impl.DownstreamCircuits
import team.startup.application.domain.application.service.impl.PreregisterSessionGateway
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** 하위 서비스별 회로 차단기와 제한적 재시도가 정해진 규칙대로 동작하는지 확인한다. */
class DownstreamCircuitsTests {
    private lateinit var server: HttpServer
    private val hits = AtomicInteger()

    @Volatile private var code = 500

    @Volatile private var seen: Map<String, List<String>> = emptyMap()

    @Volatile private var seenBody = ""
    private val circuits = DownstreamCircuits()
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            hits.incrementAndGet()
            seen = exchange.requestHeaders.mapKeys { it.key.lowercase() } + ("method" to listOf(exchange.requestMethod))
            seenBody = exchange.requestBody.readAllBytes().decodeToString()
            exchange.sendResponseHeaders(code, -1)
            exchange.close()
        }
        server.start()
    }

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    private fun uri() = URI.create("http://127.0.0.1:${server.address.port}/x")

    private fun get() = HttpRequest.newBuilder(uri()).GET().build()

    private fun post() = HttpRequest.newBuilder(uri()).POST(HttpRequest.BodyPublishers.ofString("{}")).build()

    private fun call(
        service: String,
        request: HttpRequest,
    ) = circuits.send(service, client, request, HttpResponse.BodyHandlers.discarding())

    @Test
    fun `5xx가 계속되면 회로가 열려 하위 서비스를 부르지 않고 바로 실패한다`() {
        repeat(10) { assertEquals(500, call(Downstream.USER, get()).statusCode()) }
        assertEquals(CircuitBreaker.State.OPEN, circuits.breaker(Downstream.USER).state)

        val before = hits.get()
        assertThrows(java.io.IOException::class.java) { call(Downstream.USER, get()) }
        assertEquals(before, hits.get())
    }

    @Test
    fun `한 서비스의 회로가 열려도 다른 서비스 호출은 막히지 않는다`() {
        repeat(10) { call(Downstream.USER, get()) }
        assertEquals(CircuitBreaker.State.OPEN, circuits.breaker(Downstream.USER).state)

        code = 200
        assertEquals(200, call(Downstream.EXPO, get()).statusCode())
        assertEquals(CircuitBreaker.State.CLOSED, circuits.breaker(Downstream.EXPO).state)
    }

    @Test
    fun `404 409 401 같은 4xx는 아무리 반복해도 회로를 열지 않는다`() {
        for (status in listOf(404, 409, 401, 400, 422)) {
            code = status
            repeat(30) { assertEquals(status, call(Downstream.EXPO, get()).statusCode()) }
        }
        assertEquals(CircuitBreaker.State.CLOSED, circuits.breaker(Downstream.EXPO).state)
        assertEquals(0, circuits.breaker(Downstream.EXPO).metrics.numberOfFailedCalls)
    }

    @Test
    fun `5xx 응답은 재시도하지 않고 쓰기 요청도 연결 실패를 재시도하지 않는다`() {
        call(Downstream.EXPO, get())
        assertEquals(1, hits.get())

        val dead = HttpRequest.newBuilder(URI.create("http://127.0.0.1:1/x"))
        assertThrows(
            java.io.IOException::class.java,
        ) { call(Downstream.ATTENDANCE, dead.POST(HttpRequest.BodyPublishers.ofString("{}")).build()) }
        assertEquals(1, circuits.breaker(Downstream.ATTENDANCE).metrics.numberOfFailedCalls)
        assertThrows(java.io.IOException::class.java) { call(Downstream.ATTENDANCE, dead.DELETE().build()) }
        assertEquals(2, circuits.breaker(Downstream.ATTENDANCE).metrics.numberOfFailedCalls)
    }

    @Test
    fun `GET은 연결 실패에 한해 한 번만 다시 시도하고 요청 한 건으로 센다`() {
        val dead = HttpRequest.newBuilder(URI.create("http://127.0.0.1:1/x")).GET().build()
        assertThrows(java.io.IOException::class.java) { call(Downstream.FORM, dead) }
        assertEquals(1, circuits.breaker(Downstream.FORM).metrics.numberOfFailedCalls)
        assertEquals(1, circuits.breaker(Downstream.FORM).metrics.numberOfBufferedCalls)
    }

    @Test
    fun `연결 거부 GET 사용자 요청은 아홉 번째까지 닫혀 있고 열 번째에 열린다`() {
        val dead = HttpRequest.newBuilder(URI.create("http://127.0.0.1:1/x")).GET().build()
        repeat(9) {
            assertThrows(java.io.IOException::class.java) { call(Downstream.EXPO, dead) }
            assertEquals(CircuitBreaker.State.CLOSED, circuits.breaker(Downstream.EXPO).state)
        }
        assertThrows(java.io.IOException::class.java) { call(Downstream.EXPO, dead) }
        assertEquals(CircuitBreaker.State.OPEN, circuits.breaker(Downstream.EXPO).state)
    }

    @Test
    fun `타임아웃은 장애로 세지만 다시 시도하지 않는다`() {
        server.removeContext("/")
        server.createContext("/") { exchange ->
            hits.incrementAndGet()
            Thread.sleep(600)
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        val slow =
            HttpRequest
                .newBuilder(uri())
                .timeout(Duration.ofMillis(100))
                .GET()
                .build()
        assertThrows(java.io.IOException::class.java) { call(Downstream.NOTIFICATION, slow) }
        assertEquals(1, circuits.breaker(Downstream.NOTIFICATION).metrics.numberOfFailedCalls)
        Thread.sleep(700)
        assertEquals(1, hits.get())
    }

    @Test
    fun `게이트웨이는 회로가 열리면 기존 장애와 같은 503으로 실패하고 정상 거절은 그대로 돌려준다`() {
        val gateway = PreregisterSessionGateway(jacksonObjectMapper(), "http://127.0.0.1:${server.address.port}", "t", circuits)
        val expo = UUID.randomUUID()

        code = 404
        repeat(30) { assertEquals(null, gateway.find(expo, 7)) }
        code = 409
        repeat(
            30,
        ) { assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException::class.java) { gateway.find(expo, 7) }.statusCode) }
        assertEquals(CircuitBreaker.State.CLOSED, circuits.breaker(Downstream.EXPO).state)

        code = 500
        repeat(10) {
            assertEquals(
                HttpStatus.SERVICE_UNAVAILABLE,
                assertThrows(ResponseStatusException::class.java) { gateway.find(expo, 7) }.statusCode,
            )
        }
        assertEquals(CircuitBreaker.State.OPEN, circuits.breaker(Downstream.EXPO).state)

        val before = hits.get()
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException::class.java) { gateway.find(expo, 7) }.statusCode)
        assertEquals(before, hits.get())
    }

    private val otel =
        OpenTelemetrySdk
            .builder()
            .setTracerProvider(SdkTracerProvider.builder().build())
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build()
    private val tracer = OtelTracer(otel.getTracer("test"), OtelCurrentTraceContext()) { }
    private val traced = DownstreamCircuits(tracer, OtelPropagator(otel.propagators, otel.getTracer("test")))

    private fun <T> inSpan(block: (String) -> T): T {
        val span = tracer.nextSpan().start()
        try {
            tracer.withSpan(span).use { return block(span.context().traceId()) }
        } finally {
            span.end()
        }
    }

    @Test
    fun `현재 trace를 traceparent로 싣고 메서드 본문 헤더는 그대로 보낸다`() {
        code = 200
        val request =
            HttpRequest
                .newBuilder(uri())
                .header("X-Internal-Token", "t")
                .POST(HttpRequest.BodyPublishers.ofString("{\"a\":1}"))
                .build()

        val traceId =
            inSpan {
                traced.send(Downstream.EXPO, client, request, HttpResponse.BodyHandlers.discarding())
                it
            }

        val traceparent = seen.getValue("traceparent").single()
        assertEquals(traceId, traceparent.split("-")[1])
        assertEquals(listOf("POST"), seen["method"])
        assertEquals(listOf("t"), seen["x-internal-token"])
        assertEquals("{\"a\":1}", seenBody)
    }

    @Test
    fun `이미 traceparent가 있으면 그대로 두고 하나만 보낸다`() {
        code = 200
        val feign = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"
        val request =
            HttpRequest
                .newBuilder(uri())
                .header("traceparent", feign)
                .GET()
                .build()

        inSpan { traced.send(Downstream.EXPO, client, request, HttpResponse.BodyHandlers.discarding()) }

        assertEquals(listOf(feign), seen["traceparent"])
    }

    @Test
    fun `trace가 없으면 traceparent를 싣지 않는다`() {
        code = 200
        traced.send(Downstream.EXPO, client, get(), HttpResponse.BodyHandlers.discarding())

        assertEquals(null, seen["traceparent"])
    }

    @Test
    fun `trace를 실은 요청도 원래 타임아웃을 지킨다`() {
        server.removeContext("/")
        server.createContext("/") { exchange ->
            Thread.sleep(600)
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        val slow =
            HttpRequest
                .newBuilder(uri())
                .timeout(Duration.ofMillis(100))
                .GET()
                .build()

        assertThrows(java.net.http.HttpTimeoutException::class.java) {
            inSpan { traced.send(Downstream.NOTIFICATION, client, slow, HttpResponse.BodyHandlers.discarding()) }
        }
    }
}

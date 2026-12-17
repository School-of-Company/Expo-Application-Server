---
paths:
  - "src/main/kotlin/team/startup/application/global/logging/**"
  - "src/main/resources/logback*.xml"
  - "src/main/resources/application*.yaml"
---

# Logging

The Expo log standard, shared by every Expo service (Spring and Nest alike) so the shared Loki in Expo-Monitoring can label them the same way:

- Every line written to stdout is one JSON object (`logback-spring.xml`, `LogstashEncoder`) with at least `@timestamp` (ISO-8601/RFC3339), `level` (uppercase `TRACE`/`DEBUG`/`INFO`/`WARN`/`ERROR`), `service` (the Eureka app name, `spring.application.name`), `module` and `message`. Other keys (MDC values, `logger_name`, `stack_trace`) may follow. Nothing else goes to stdout: the Spring banner is off and Logback status warnings must not appear.
- The log pipeline reads only these key names and has no per-service fallback. When a service's logs do not show up or the fields do not match, fix the service's log output, never add parsing fallbacks to the pipeline.
- Tracing: Micrometer Tracing with the OpenTelemetry bridge (`spring-boot-micrometer-tracing-opentelemetry`, no span exporter) continues an incoming W3C `traceparent` or starts a new trace, and puts `traceId`/`spanId` into MDC, so log lines inside a request carry them. Feign calls forward `traceparent` (`feign-micrometer`). JDK `HttpClient` calls forward it only when they go through `DownstreamCircuits.send`, which adds the current trace unless the request already has `traceparent`; send every new downstream call through it. `traceId` is the cross-service key for Loki queries, the same key the Nest services write; do not rename it or add a custom trace header or filter. Work handed to another thread pool loses the trace unless the executor is wrapped (`ContextExecutorService.wrap`).
- `module` is derived from the logger name by `ModuleNameConverter`, never set at the call site: for `team.startup.application.{domain|global}.<x>...` it is `<x>`, otherwise the logger name's parent package. Nest services reuse the per-class logger context (`nestjs-pino` `renameContext: 'module'`).
- `HttpAccessLogFilter` (`global/logging`) writes one access line per request with module `HttpAccess`: `<METHOD> <path> status: <code> (<ms>ms)` (e.g. `POST /application/{expoId} status: 201 (12ms)`), where path is the matched route template or else the raw URI without query or path parameters (max 200 chars). INFO below 400, WARN for 4xx, ERROR for 5xx and client aborts (499, once). It runs outside Spring Security so 401/403 are logged, logs async/SSE requests when they complete, and skips `/actuator/**` and API docs. Never add query strings, headers, cookies or bodies to it. `LOGGING_HTTP_ACCESS_ENABLED=false` (`logging.http-access.enabled`, default true) turns it off.
- With the `local` profile the same JSON is also written to `${EXPO_LOG_DIR:-~/.expo/logs}/<service>/app.log` for the local Loki file tail. Production writes stdout only (pm2 captures it); add no log file settings there.

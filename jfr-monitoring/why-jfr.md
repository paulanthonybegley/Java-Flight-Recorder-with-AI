# Why JFR? — Benefits, Hindrances, and the Path Taken

This file exists for future me (and anyone else who picks up this project) to understand *why* this approach was chosen, what tradeoffs were made, and what alternatives exist.

---

## Table of Contents

1. [The Problem We're Solving](#1-the-problem-were-solving)
2. [Why Not the Usual Suspects?](#2-why-not-the-usual-suspects)
3. [Benefits of JFR for This Use Case](#3-benefits-of-jfr-for-this-use-case)
4. [Hindrances and Sharp Edges](#4-hindrances-and-sharp-edges)
5. [Why Not Prometheus / OpenTelemetry / Micrometer?](#5-why-not-prometheus--opentelemetry--micrometer)
6. [The Path Taken and Why](#6-the-path-taken-and-why)
7. [Lessons Learned](#7-lessons-learned)
8. [When JFR Is the Wrong Choice](#8-when-jfr-is-the-wrong-choice)

---

## 1. The Problem We're Solving

Production Java applications generate enormous amounts of runtime data. The traditional approach is **reactive**:

1. Something breaks
2. Someone notices
3. They dump a JFR recording
4. They load it into JDK Mission Control
5. They manually hunt for the cause

This project aims to make monitoring **proactive**: stream JFR data continuously, analyze it with AI in real time, and let the system adjust its own configuration without human intervention. The loop is: **capture → store → aggregate → analyze → act**.

The educational goal is to understand *all* the pieces — not just how to use JFR, but how to wire it to an AI, how to control a remote JVM via JMX, and how to package it all in Docker.

---

## 2. Why Not the Usual Suspects?

Before building this, I considered every observability tool in the Java ecosystem. Here's why none of them fit the educational goal:

| Tool | What it does well | Why it wasn't right here |
|------|-------------------|--------------------------|
| **JDK Mission Control** | Best-in-class JFR viewer, flame graphs, event timelines | GUI-only, no API, no automation — you sit and stare at charts |
| **Prometheus + Grafana** | Industry standard for metrics, alerting, dashboards | Pull model (scrapes endpoints), no built-in AI, no corrective action |
| **Micrometer** | Vendor-neutral metrics facade | You have to *choose* what to measure — JFR captures *everything* automatically |
| **OpenTelemetry** | Traces, metrics, logs in one SDK | Heavy agent, complex configuration, requires a collector backend |
| **JMX polling** | Simple, built-in | Only exposes what you explicitly register — JFR captures 100+ event types you didn't think to register |

JFR was chosen because it was the only technology that gives us **full JVM observability with zero configuration** — just `--add-modules jdk.jfr` and you get CPU, GC, threads, I/O, and more. That's the educational sweet spot: maximum insight, minimum setup.

---

## 3. Benefits of JFR for This Use Case

### 3.1 Always-On, <1% Overhead

JFR is designed to run in production continuously. The overhead is typically below 1% — you don't need a "recording on/off" toggle. This is in stark contrast to profilers like YourKit or async-profiler, which are designed for short bursts.

```java
// Start recording once — it runs forever with negligible cost
var rs = new RecordingStream();
rs.setMaxAge(Duration.ofMinutes(5));  // keep last 5 minutes
rs.start();                           // non-blocking daemon thread
```

### 3.2 100+ Event Types, No Configuration

The JDK ships with over 100 predefined event types. You don't register or configure them — they fire automatically:

- `jdk.CPULoad`, `jdk.GCUsage`, `jdk.ThreadCount` (used in this project)
- `jdk.FileWrite`, `jdk.SocketRead`, `jdk.SocketWrite` (I/O bottlenecks)
- `jdk.JavaMonitorBlocked`, `jdk.JavaMonitorEnter` (thread contention)
- `jdk.GCHeapSummary`, `jdk.GCConfiguration` (heap analysis)
- `jdk.ExecutionSample`, `jdk.NativeMethodSample` (CPU profiling)

Compare this to Micrometer, where every metric you want requires explicit code:

```java
// Prometheus/Micrometer: you write this for EVERY metric you want
Counter.builder("jfr.gc.usage").register(meterRegistry);
Gauge.builder("jfr.thread.count", threadPool, ThreadPoolExecutor::getActiveCount).register(meterRegistry);

// JFR: these fire automatically — you just consume them
rs.onEvent("jdk.GCUsage", event -> { /* already have the data */ });
```

### 3.3 Streaming API (JDK 14+, JEP 349)

The Streaming API was the key enabler for this project. Before JDK 14, consuming JFR events required:

1. Dump a recording file to disk
2. Parse it with `RecordingFile`
3. Notice the file is from 5 minutes ago

With the Streaming API, events arrive in real time via `RecordingStream` — a push-based consumer that runs as a daemon thread:

```java
// Pre-JDK 14: file-based
try (var file = new RecordingFile(Path.of("recording.jfr"))) {
    while (file.hasMoreEvents()) {
        var event = file.readEvent();
        // process event — already stale
    }
}

// JDK 14+: streaming
var rs = new RecordingStream();
rs.onEvent("jdk.CPULoad", event -> {
    // process in real time — microseconds after the JVM recorded it
});
rs.start();
```

### 3.4 Built Into Every JDK

No agents to install, no dependencies to add, no additional services to run. Every JVM since JDK 7 (for recordings) / JDK 14 (for streaming) has JFR baked in. This means:

- Zero external dependencies for data capture
- Works on unmodified JVMs in CI/CD pipelines
- No vendor lock-in to a particular APM provider

### 3.5 Event Metadata Is Rich

JFR events carry structured data — timestamps, durations, thread IDs, stack traces, and typed fields — not just a number with labels:

```java
// Prometheus counter: just a number with labels
counter.increment();  // 42 {service="order-service", type="gc"}

// JFR event: structured data with context
var event = new jdk.GCUsage();
event.setHeapUsed(850 * 1024 * 1024);
event.setHeapCommitted(2048 * 1024 * 1024);
event.commit();
// Captures: timestamp, duration, thread, stack trace, AND the structured fields
```

This richness is what makes AI analysis useful — the LLM gets context, not just aggregates.

---

## 4. Hindrances and Sharp Edges

### 4.1 JVM-Only

JFR captures only JVM events. It cannot see:
- Application-level metrics (request latency, error rates, business KPIs)
- Infrastructure metrics (CPU, memory, disk, network at the OS level)
- Database query performance (requires JDBC tracing or DB monitoring)

This means JFR alone is not sufficient for full observability. You need Prometheus/Micrometer for business metrics and node_exporter for infrastructure metrics alongside JFR.

**Our compromise:** The project simulates application events (CPU, GC) via a `JfrSimulatorService` that generates fake JFR-format data. This keeps the educational scope focused on the AI/JMX loop while acknowledging the gap.

### 4.2 Module System Complexity

The `jdk.jfr` module is not on the default module path for application code. You must explicitly add it:

```xml
<compilerArgs>
    <arg>--add-modules</arg>
    <arg>jdk.jfr</arg>
</compilerArgs>
```

This trips up every first-time JFR developer. The error is confusing:
```
Symbol nicht gefunden — Symbol: Klasse RecordingStream — Ort: Package jdk.jfr
```

The fix is two-part: correct import (`jdk.jfr.consumer.RecordingStream`, not `jdk.jfr.RecordingStream`) AND the compiler arg.

### 4.3 API Split Across Packages

The JFR API is spread across two packages with no intuitive boundary:

| Package | Contains | Purpose |
|---------|----------|---------|
| `jdk.jfr` | `Recording`, `Event`, `FlightRecorder` | Control API — start/stop recordings, define custom events |
| `jdk.jfr.consumer` | `RecordingStream`, `RecordedEvent`, `RecordedObject` | Streaming API — consume events in real time |

Newcomers always import from the wrong package (I did too — see fix 7.3).

### 4.4 Event Data Is Ephemeral by Default

JFR records into an in-memory ring buffer. If you don't dump it or stream it, the data is lost when the JVM exits. The buffer size and age are configurable but finite:

```java
rs.setMaxSize(100 * 1024 * 1024);  // 100 MB ring buffer
rs.setMaxAge(Duration.ofMinutes(5)); // discard events older than 5 minutes
```

This is by design — JFR is meant for continuous monitoring, not long-term storage. If you need historical data, you must forward events to an external store (which is exactly what this project does — events are POSTed to the monitoring service and stored in an in-memory ring buffer).

### 4.5 Limited Tooling Outside JDK Mission Control

The JFR ecosystem is sparse:
- **JDK Mission Control** — excellent GUI, but GUI-only
- **Async-profiler** — can output JFR files, but different API
- **Grafana JFR plugin** — exists but niche, requires additional infrastructure
- **JMC agent** — experimental, not widely adopted

There is no "JFR exporter" for Prometheus, no built-in JFR forwarder for OpenTelemetry. This project had to implement its own event forwarding (the `JfrAgent` sends events via HTTP POST), which is brittle compared to the mature ecosystem around Prometheus metrics.

### 4.6 Large Model Size for AI Analysis

The llama3.1:8b model is 4.9 GB. On first Docker startup, pulling this model takes 5-10 minutes depending on bandwidth. During this time, the monitoring service falls back to simulated (regex-based) analysis. This is a significant cold-start problem for meetup demos or CI/CD pipelines.

**Mitigation:** The model is cached in a Docker volume. Subsequent restarts are instant. For CI/CD, either pre-pull the model or accept simulated analysis.

---

## 5. Why Not Prometheus / OpenTelemetry / Micrometer?

This is the most common question I expect from future readers. Here is the honest comparison:

### Prometheus + Micrometer

**What it does well:**
- Mature, battle-tested, huge ecosystem
- Pull-based scraping is simple and reliable
- Grafana dashboards are beautiful and shareable
- Alerting via Alertmanager is production-grade

**Why not for this project:**
- **No built-in AI.** Prometheus can alert (CPU > 90%), but it cannot *analyze* (GC patterns suggest a memory leak). Adding AI requires a separate service to query PromQL, which adds complexity.
- **No corrective action.** Prometheus alerts → PagerDuty → human responds. There is no actuator in the loop.
- **You choose what to measure.** Micrometer requires explicit metric registration. JFR gives you everything for free — including events you didn't know existed.

### OpenTelemetry

**What it does well:**
- Unified traces, metrics, and logs
- Vendor-neutral — switch between backends without code changes
- Automatic instrumentation for many frameworks

**Why not for this project:**
- **Complex deployment.** OTel collector as sidecar, exporters, backends — many moving parts.
- **Overkill for the educational goal.** The point is to understand the AI/JMX loop, not to deploy an observability pipeline.
- **No streaming JFR support.** OTel does not natively ingest JFR events. You'd need a custom exporter.

### When You Should Use Those Instead of JFR

| Use case | Recommended tool |
|----------|-----------------|
| Business metrics (requests, errors, latency) | Micrometer + Prometheus |
| Distributed tracing | OpenTelemetry |
| Infrastructure monitoring | Prometheus + node_exporter |
| Long-term metric storage (months/years) | Prometheus + Thanos / VictoriaMetrics |
| Real-time alerting | Prometheus + Alertmanager |
| **JVM-internal insight + AI + auto-remediation** | **JFR (this project)** |

---

## 6. The Path Taken and Why

### Why a Simulator AND an Agent?

The project has two event sources:

1. **`JfrSimulatorService`** — Generates fake JFR events on a `@Scheduled` timer (every 15s). No JFR required, no special JVM flags. Works immediately after `mvn install`.

2. **`JfrAgent`** — A real Java Agent using `RecordingStream` to capture live JVM events. Requires `--add-modules jdk.jfr` and the agent JAR.

**Why both:** The simulator makes the system demonstrable and testable without JFR prerequisites. The agent shows the production path. They produce the same `JfrEventRecord` type — interchangeable at the event store boundary.

### Why Ollama Instead of OpenAI / ChatGPT?

| Provider | Pros | Cons |
|----------|------|------|
| **Ollama (this project)** | Free, no API key, runs locally, private | Large model download (4.9 GB), slower inference, requires Docker |
| **OpenAI / GPT-4** | Most capable model, fast, no setup | Costs money, requires internet, sends data to third party |
| **Anthropic / Claude** | Excellent at structured output | Same as OpenAI — cost, privacy, latency |

**Why local AI matters for an educational project:** No API keys, no credit card, no internet required. The demo works on a plane, in a meetup without WiFi, or in an air-gapped environment. The fallback to simulated analysis means the demo never breaks — it just becomes less intelligent.

### Why Spring Boot 4.0.0 (pre-GA / milestone)?

Spring Boot 4.0.0 existed in the local Maven repository and was chosen to experiment with the latest framework version. This caused several issues (ObjectMapper not auto-configured, RestTemplate -> RestClient deprecation) that are documented in EDUCATION.md section 7. These are not bugs in Spring Boot — they are intentional API changes that reward explicit configuration over magic.

For a production project, Spring Boot 3.x would be the safer choice. The 4.0.0 choice was educational: to experience first-hand how framework upgrades break assumptions.

### Why Embedded AI (Not a Separate Microservice)?

The video talk this project is based on shows AI as a standalone microservice:

```
Monitoring → HTTP POST /analyze → AI Service → AnomalyDecision
```

This project embeds `AiAnalysisService` directly in the monitoring module. The reason is purely educational:
- No inter-service serialization: events stay in the same JVM heap
- Single deployable: one `java -jar` instead of two
- Tighter feedback loop: the full capture→store→aggregate→analyze→act cycle stays within one request

Extracting the AI into a separate service (see EDUCATION.md section 6) is the natural next step for production.

---

## 7. Lessons Learned

### 7.1 Docker Compose Dependency Chains Are Brittle

The original `depends_on: ollama` used a healthcheck that ran `ollama pull llama3`. This blocked the monitoring service from starting until the 4.9 GB model finished downloading — often timing out after 120s and leaving the model half-downloaded.

**Lesson:** Healthchecks should test *readiness*, not perform *work*. Model pulling belongs in a startup script or init container, not in a healthcheck. Using `condition: service_started` instead of `condition: service_healthy` decouples container startup from model availability, and the retry logic handles the transition.

### 7.2 Exponential Backoff Everywhere

The first version of `AiAnalysisService` had no retry logic. If Ollama was still loading the model (which takes 10-20s for 4.9 GB), the anomaly cycle would fail permanently until the next cycle 30s later.

**Lesson:** Any system that depends on an external service (Ollama, database, another microservice) should implement retry with backoff. The pattern is simple and prevents flaky behavior:

```java
for (int i = 0; i < maxRetries; i++) {
    try { return doWork(); }
    catch (Exception e) {
        if (i == maxRetries - 1) throw e;
        Thread.sleep(baseDelay * (long) Math.pow(2, i));
    }
}
```

### 7.3 Jackson + RestTemplate in Spring Boot 4

In Spring Boot 4, `RestTemplate.postForEntity(url, body, JsonNode.class)` fails because the `HttpMessageConverter` cannot deserialize into `JsonNode` directly. The fix (receive `String`, then `mapper.readTree()`) is simple but took an hour to debug.

**Lesson:** When a Spring abstraction fails at runtime, step down one level. `String` is always safe; parsing is your responsibility. This applies to `RestTemplate`, `WebClient`, and HTTP message converters in general.

### 7.4 The Model Name Must Be Consistent Everywhere

Changing the model from `llama3` to `llama3.1:8b` required editing 24 occurrences across 7 files. Missing one would cause a mismatch between what `docker-compose.yml` pulls and what `AiAnalysisService.java` requests.

**Lesson:** Configuration values that appear in multiple files should be centralized (environment variable in `.env` file, or a single constant). The remaining scattered values are a debt to be paid on the next model change.

### 7.5 Makefile Tests Must Fail Fast

The original `docker-test` silently continued after health checks failed, producing the cryptic `000make: *** [docker-test] Error 52`. The fix was to abort with diagnostic commands (`docker ps`, `docker logs`) so the developer knows exactly what to check.

**Lesson:** A test that fails without explaining *why* is worse than no test at all. Every failure path should print actionable diagnostic instructions.

---

## 8. When JFR Is the Wrong Choice

It's important to know when *not* to use JFR:

- **You need business metrics** (request latency, error rates, revenue per user). JFR doesn't know about your application domain. Use Micrometer.
- **You need distributed tracing.** JFR is per-JVM. It cannot correlate a request across service A → B → C. Use OpenTelemetry.
- **You need long-term storage** (months/years of metrics). JFR ring buffers are designed for minutes to hours. Forward to Prometheus/Thanos.
- **You need OS-level metrics** (disk I/O, network packets, CPU temperature). JFR sees only JVM-internal views of these. Use node_exporter.
- **Your JVM is older than JDK 14.** The Streaming API requires JDK 14+. Use `RecordingFile` (file-based) for older JVMs, but you lose real-time capability.

JFR excels in its niche: **deep, automatic, zero-config JVM observability with real-time streaming.** Combined with AI for analysis and JMX for action, it creates a closed loop that no other single tool provides.

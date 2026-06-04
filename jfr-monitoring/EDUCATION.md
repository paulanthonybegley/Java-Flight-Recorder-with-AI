# Educational Guide: JFR Intelligent Monitoring

## Table of Contents

1.  [Philosophy](#1-philosophy)
2.  [Architecture Overview](#2-architecture-overview)
3.  [Syntax Guide](#3-syntax-guide)
4.  [Semantics: How It All Fits Together](#4-semantics-how-it-all-fits-together)
5.  [Walking Through a Detection Cycle](#5-walking-through-a-detection-cycle)
6.  [Extending the Project](#6-extending-the-project)
7.  [Fixes & Pitfalls Encountered](#7-fixes--pitfalls-encountered)
    - 7.1 [Missing repackage goal](#71-missing-repackage-goal)
    - 7.2 [Duplicate MBean registration](#72-duplicate-mbean-registration)
    - 7.3 [Wrong RecordingStream package](#73-wrong-recordingstream-package)
    - 7.4 [Missing --add-modules jdk.jfr](#74-missing---add-modules-jdkjfr)
    - 7.5 [Plugin version warnings](#75-plugin-version-warnings)
    - 7.6 [Hardcoded JMX URL](#76-hardcoded-jmx-url)
    - 7.7 [No GET endpoint](#77-no-get-endpoint)
    - 7.8 [Docker Health Check Timeout in Tests](#78-docker-health-check-timeout-in-tests)
    - 7.9 [Ollama Startup Blocks the Whole Stack](#79-ollama-startup-blocks-the-whole-stack)
    - 7.10 [ObjectMapper Not Auto-Configured in Spring Boot 4](#710-objectmapper-not-auto-configured-in-spring-boot-4)
    - 7.11 [Jackson JsonNode Deserialization with RestTemplate](#711-jackson-jsonnode-deserialization-with-resttemplate)
    - 7.12 [Exponential Backoff Retry for LLM Calls](#712-exponential-backoff-retry-for-llm-calls)
    - 7.13 [Model Name Change: llama3 → llama3.1:8b](#713-model-name-change-llama3---llama318b)
    - 7.14 [docker-test Abort on Health Check Failure](#714-docker-test-abort-on-health-check-failure)

---

## 1. Philosophy

### 1.1 The Problem

Production Java applications generate enormous amounts of runtime data. JDK Flight Recorder (JFR) captures over 100+ event types — CPU load, garbage collection, thread contention, file I/O, socket reads, and more. The traditional approach is:

1.  Capture a recording file
2.  Dump it to disk
3.  Load it into JDK Mission Control
4.  Manually inspect flame graphs and event timelines

This is **reactive** — you only look after something breaks.

### 1.2 The Shift: Observability → Autonomy

This project embodies a philosophical shift from **observability** (looking at data) to **autonomy** (letting software act on data). The core idea from the talk:

> *"Stream live JFR data into an AI system to enhance monitoring, accelerate troubleshooting, and even help prevent issues before they occur."*

Three principles drive the design:

**Principle 1 — Closed-loop monitoring**

```
┌──────────┐   observe   ┌──────────┐   decide   ┌──────────┐   act   ┌──────────┐
│ JVM/JFR  │ ──────────▶ │  Store   │ ──────────▶ │   AI     │ ──────▶ │   JMX    │ ──────▶ back to JVM
└──────────┘             └──────────┘             └──────────┘          └──────────┘
```

Data flows in a cycle: **capture → store → aggregate → analyze → decide → act**. The system observes itself and adjusts its own configuration without human intervention.

**Principle 2 — AI as a colleague, not a oracle**

The AI is treated as a **junior performance analyst** — it gets context (system prompt), data (user prompt), and a constrained set of actions it may take. It does not have free rein; it works within guardrails. This is the "human in the loop" philosophy applied to ML: let the AI suggest and execute limited actions, escalate the rest.

**Principle 3 — Unified data plane**

Instead of every microservice having its own monitoring dashboard, JFR events from all services flow into a single event store. This enables **cross-service correlation**: a CPU spike in service A that correlates with a GC pause in service B becomes visible in one place.

### 1.3 Why These Technologies?

| Technology | Why it fits the philosophy |
|---|---|
| **JDK Flight Recorder** | Built into the JVM, <1% overhead, designed to be always-on — perfect for continuous observability |
| **JFR Streaming API** | Enables real-time event consumption without file dumps — makes the "closed loop" possible |
| **Spring Boot** | Convention-over-configuration lets us focus on the monitoring logic, not boilerplate |
| **Ollama** | Local LLM server — runs llama3.1:8b on CPU/GPU, no cloud dependency, no API keys needed |
| **JMX** | Old but stable — every JVM has it, zero additional infrastructure needed for remote control |
| **Java Records** | Immutable, concise DTOs — ideal for event-driven data that should not be mutated after creation |

---

## 2. Architecture Overview

```
                           ┌─────────────────────────────────────┐
                           │        MONITORING SERVICE           │
                           │          (port 8081)                 │
                           │                                     │
      POST /api/events     │  ┌──────────┐   ┌────────────────┐  │
   ┌───────────────────────┼─▶│  Event   │──▶│ Aggregation    │  │
   │                       │  │  Store   │   │ Service        │  │
   │                       │  │ (ring buf)│  └───────┬────────┘  │
   │                       │  └──────────┘           │           │
   │  ┌─────────────────┐  │                         ▼           │
   │  │  Microservice   │  │                  ┌────────────────┐  │
   │  │  (port 8080)    │  │                  │   AI Analysis  │  │
   │  │                 │  │                  │   Service      │  │
   │  │  ┌───────────┐  │  │                  └───────┬────────┘  │
   │  │  │ MBean     │◀─┼──── JMX ─────────────────────┘           │
   │  │  │ BatchProc │  │  │                        │              │
   │  │  └───────────┘  │  │                  ┌──────▼─────────┐   │
   │  │  ┌───────────┐  │  │                  │  JMX Action    │   │
   │  │  │ JFR Gen   │──┼─────────────────────│  Service       │   │
   │  │  └───────────┘  │  │                  └────────────────┘   │
   │  └─────────────────┘  │                                     │
   │                       │                        ┌──────────┐  │
   │                       │         HTTP /api/chat  │  Ollama  │  │
   │                       │◀────────────────────────│ (port    │  │
   │                       │────────────────────────▶│  11434)  │  │
   │                       │    POST /api/chat        │  llama3.1:8b  │  │
   │                       │    (if AI_PROVIDER=      └──────────┘  │
   │                       │     ollama)                            │
   └───────────────────────┘  └─────────────────────────────────────┘
```

### Module Responsibilities

| Module | Responsibility | What it contains |
|---|---|---|
| `common` | Shared vocabulary | Records that all modules agree on: `JfrEventRecord`, `JfrEventBatch`, `AnomalyDecision`, `AvailableAction` |
| `jfr-agent` | Real JFR capture | Java Agent using `RecordingStream` API — attaches to any JVM and streams events |
| `microservice` | Simulated target | MBeans for remote control + `@Scheduled` task that generates fake JFR events |
| `monitoring` | Central brain | Event ingestion, aggregation, AI analysis, JMX execution |

### Design Decision: Why a simulator AND an agent?

The `microservice` module contains `JfrSimulatorService` because real JFR events require a real JVM with specific flags (`-XX:StartFlightRecording`). To make the system **demonstrable and testable** without those prerequisites, the simulator generates realistic event data on a timer. The `jfr-agent` module shows the **production path** using the real JFR Streaming API. Both produce the same `JfrEventRecord` type — they are interchangeable at the event store boundary.

### Design Decision: AI service embedded (not separate)

In the video talk, the AI analysis runs as its **own standalone microservice** with a dedicated REST API:

```
Monitoring → HTTP POST /analyze → AI Service → AnomalyDecision
```

This project embeds `AiAnalysisService` directly inside the monitoring module as a `@Service`. The reason is purely **educational simplification** — a separate AI service would require:
- Another Spring Boot application with its own lifecycle, port, and deployment
- Serializing the full event summary over HTTP instead of a direct method call
- Handling network failures, timeouts, and service discovery between monitoring and AI

The embedded approach keeps the feedback loop tight (same JVM, same heap, zero serialization) so you can trace the full **capture → store → aggregate → analyze → act** cycle without crossing process boundaries. Extracting it into a standalone service (section 6 under "Medium: LangChain4j Integration") is the natural next step for production.

---

## 3. Syntax Guide

This section explains every Java syntax construct used in the project, in order of appearance.

### 3.1 Java Records (`common/`)

```java
public record JfrEventRecord(
    String serviceName,   // which service emitted this event
    String eventType,     // "jdk.CPULoad", "jdk.GCUsage", etc.
    Instant timestamp,    // when the event was captured
    double value,         // the numeric measurement
    String unit           // "percent", "mb", "threads"
) {}
```

**What it is:** A `record` is a concise class that bundles immutable data. The compiler automatically generates: constructor, `equals()`, `hashCode()`, `toString()`, and accessor methods (`serviceName()`, `eventType()`, etc.).

**Why records here:** Event data must never change after creation — mutating a measurement after it was recorded would corrupt the analysis. Records enforce immutability at the language level.

**Traditional alternative:**
```java
// equivalent without records — ~30 lines vs 5
public class JfrEventRecord {
    private final String serviceName;
    private final String eventType;
    // constructor, getters, equals, hashCode, toString...
}
```

The same pattern applies to `JfrEventBatch`, `AnomalyDecision`, and `AvailableAction`.

### 3.2 Spring `@Service` with Constructor Injection

```java
@Service
public class JfrSimulatorService {

    private final RestTemplate restTemplate;
    private final String monitoringUrl;
    private final String serviceName;

    public JfrSimulatorService(
            RestTemplate restTemplate,
            @Value("${monitoring.url:http://localhost:8081}") String monitoringUrl,
            @Value("${spring.application.name:microservice}") String serviceName) {
        this.restTemplate = restTemplate;
        this.monitoringUrl = monitoringUrl;
        this.serviceName = serviceName;
    }
```

**What it is:** `@Service` marks this class as a Spring-managed bean. The constructor asks for its dependencies explicitly — this is **constructor injection**.

**Why this pattern:** It makes testing trivial — you can create `new JfrSimulatorService(mockRestTemplate, "url", "name")` without Spring. Field injection (using `@Autowired` on fields) hides dependencies and breaks testing.

**The `@Value` annotation** reads from `application.yml`:
```yaml
monitoring:
  url: http://localhost:8081
```
The `:http://localhost:8081` part is a default — if the property is not set, it falls back to that value.

### 3.3 `@Scheduled` — Timer-Based Execution

```java
@Scheduled(fixedRate = 15_000)
public void simulateJfrEvents() {
```

**What it does:** Calls `simulateJfrEvents()` every 15 seconds, regardless of when the previous invocation finished. The underscore in `15_000` is a Java 7+ numeric literal separator — it's just 15000, but more readable.

**`fixedRate` vs `fixedDelay`:**
- `fixedRate` — starts a new execution every N ms, even if the previous one is still running (use with caution)
- `fixedDelay` — waits N ms after the *previous* execution finishes before starting the next (used in `AnomalyDetectionService`)

### 3.4 Anonymous `List.of()` — Convenient Collection Creation

```java
var events = List.of(
    new JfrEventRecord(serviceName, "jdk.CPULoad", Instant.now(),
        15.0 + random.nextDouble() * 30, "percent"),
    new JfrEventRecord(serviceName, "jdk.GCUsage", Instant.now(),
        200 + random.nextDouble() * 800, "mb"),
    ...
);
```

**What it is:** `List.of(...)` creates an *immutable* list. You cannot add, remove, or replace elements after creation.

**Why immutability matters:** The `JfrEventBatch` record wraps this list. If the list were mutable, any code holding a reference could modify events after the batch was created, violating the contract of the record.

### 3.5 `var` — Local Variable Type Inference

```java
var batch = new com.example.jfr.common.JfrEventBatch(serviceName, events);
```

**What it does:** The compiler infers the type of `batch` as `JfrEventBatch`. The bytecode is identical to writing `JfrEventBatch batch = ...`.

**Where to use `var`:**
- ✅ When the right-hand side makes the type obvious: `var list = new ArrayList<String>()`
- ❌ When the type is not obvious: `var result = service.doSomething()` — what is `result`?

### 3.6 `try-with-resources` — Automatic Cleanup

```java
try (var rs = new RecordingStream()) {
    rs.onEvent("jdk.CPULoad", event -> { ... });
    rs.start();
} catch (Exception e) {
    System.err.println("JFR Agent error: " + e.getMessage());
}
```

**What it does:** `RecordingStream` implements `AutoCloseable`. When the `try` block exits (normally or via exception), Java automatically calls `rs.close()`. No `finally` block needed.

**What happens without it:**
```java
RecordingStream rs = null;
try {
    rs = new RecordingStream();
    // ...
} finally {
    if (rs != null) rs.close();  // you have to remember this
}
```

### 3.7 Lambda Expressions and Event Streaming

```java
rs.onEvent("jdk.CPULoad", event -> {
    var record = new JfrEventRecord(serviceName, "jdk.CPULoad", Instant.now(),
        event.getDouble("machineTotal") * 100, "percent");
    sendEvent(targetUrl, record);
});
```

**What it is:** A lambda `event -> { ... }` is shorthand for an anonymous function. The JFR streaming API calls this function every time a `jdk.CPULoad` event is recorded by the JVM.

**Desugared (what the compiler really generates):**
```java
rs.onEvent("jdk.CPULoad", new Consumer<RecordedEvent>() {
    @Override
    public void accept(RecordedEvent event) {
        // ...
    }
});
```

### 3.8 `@ManagedResource` and `@ManagedAttribute` — JMX MBeans

```java
@Component
@ManagedResource(
    objectName = "com.example.jfr.microservice:type=BatchProcessing,name=batchProcessing",
    description = "Controls batch processing in the microservice"
)
public class BatchProcessing implements BatchProcessingMBean {

    private volatile boolean batchEnabled = false;

    @Override
    @ManagedAttribute(description = "Whether batch processing is enabled")
    public boolean isBatchEnabled() {
        return batchEnabled;
    }

    @Override
    @ManagedAttribute(description = "Enable or disable batch processing")
    public void setBatchEnabled(boolean enabled) {
        this.batchEnabled = enabled;
    }
}
```

**What JMX is:** The Java Management Extensions (JMX) is a technology built into every JVM since Java 5. It lets you expose "MBeans" (Managed Beans) that can be read and modified remotely. It is the JVM's native control plane.

**Key concepts:**

| JMX term | Java equivalent |
|---|---|
| `ObjectName` | A unique address: `domain:type=Category,name=Instance` |
| `MBeanServer` | A registry where MBeans live, accessible via `ManagementFactory.getPlatformMBeanServer()` |
| `Attribute` | A readable/writable property mapped to getter/setter methods |
| `Operation` | An invocable method |
| `JMXConnector` | A network connection to a remote MBeanServer |

**The `volatile` keyword:** Since `batchEnabled` is read and written by different threads (the AI analysis thread on the monitoring side triggers the JMX call, which is handled by the JMX server thread in the microservice), `volatile` ensures writes by one thread are visible to reads by another. Without it, the change might be cached in a CPU register and never become visible.

### 3.9 Text Blocks for Prompt Engineering

```java
return """
    You are a JFR Performance Analyst for continuous monitoring.
    Analyze JFR metrics and detect anomalies. Track trends over time.
    Available actions you can take:
    %s
    Always respond with raw JSON only, no markdown or explanation:
    {"serviceName": "...", "action": "...", "reason": "..."}
    If everything is normal, return action: "none".
    """.formatted(formatActions(actions));
```

**What it is:** A **text block** (Java 15+) — a multi-line string literal delimited by `"""`. The leading whitespace is automatically stripped based on the leftmost non-whitespace character.

**Why it matters for AI prompts:** LLMs are sensitive to prompt structure. Text blocks let you write prompts that mirror their logical structure — role, context, actions, output format — without string concatenation noise.

**Without text blocks:**
```java
String prompt = "You are a JFR Performance Analyst for continuous monitoring.\n" +
    "Analyze JFR metrics and detect anomalies.\n" +
    "Available actions: " + formatActions(actions) + "\n" +
    "Respond with JSON.\n";
```

### 3.10 `@Scheduled(fixedDelayString = "${...}")` — Configurable Scheduling

```java
@Scheduled(fixedDelayString = "${app.anomaly.schedule:30000}")
public void detectAnomalies() {
```

**What it does:** Reads the delay from `application.yml` property `app.anomaly.schedule` at runtime. The `:30000` means "default to 30000ms if the property is not set."

**Why configurable:** During development you might want faster cycles (5000ms). In production you might run analysis every 5 minutes. Configurable scheduling avoids hard-coded magic numbers.

### 3.11 `javax.management.remote.JMXConnectorFactory` — Remote JMX

```java
var serviceUrl = new JMXServiceURL("service:jmx:rmi:///jndi/rmi://localhost:1099/order-service");
try (var connector = JMXConnectorFactory.connect(serviceUrl)) {
    var connection = connector.getMBeanServerConnection();
    connection.setAttribute(objectName, new Attribute("BatchEnabled", value));
```

**What it does:** Connects to a remote JVM via JMX RMI, finds the MBean by its `ObjectName`, and sets an attribute — exactly as if using JConsole.

**The URL format:**
`service:jmx:rmi:///jndi/rmi://host:port/name`
- First RMI: the RMI transport for JMX
- Second RMI + jndi: how to look up the remote MBeanServer

### 3.12 `Collectors.groupingBy` — Stream Aggregation

```java
var byType = events.stream()
    .collect(Collectors.groupingBy(JfrEventRecord::eventType));
```

**What it does:** Groups all events by their `eventType` field, producing a `Map<String, List<JfrEventRecord>>`. Each CPU event goes under key `"jdk.CPULoad"`, each GC event under `"jdk.GCUsage"`, etc.

**The method reference `JfrEventRecord::eventType`** is shorthand for `record -> record.eventType()`. It works because `JfrEventRecord` is a record, so `eventType()` is an automatically generated accessor.

---

## 4. Semantics: How It All Fits Together

Semantics is about *meaning* — not what each piece of syntax does, but how the pieces interact to create behavior.

### 4.1 The Event Lifecycle

```
Time ──────────────────────────────────────────────────────────────▶

                   Microservice                          Monitoring Service
                   ────────────                          ─────────────────

  t=0             @Scheduled fires
  t=0+10ms        Creates 4 JfrEventRecord instances     ─ ─ ─ ─ ─ ─ ─ ─ ─
                   (CPU, GC, Threads, ActiveRecording)
  t=0+15ms        Bundles them into JfrEventBatch
  t=0+20ms        HTTP POST to /api/events ──────────────▶  JfrEventController
                                                            stores in JfrEventStore
                                                            (ConcurrentLinkedQueue)

  t=15s           2nd batch ...                            ring buffer now has
                                                            ~8 events per service

  t=30s                                                   @Scheduled fires
                                                          AnomalyDetectionService
                                                          1. Gets all events from store
                                                          2. Calls aggregationService
                                                          3. Calls aiService.analyze()
                                                          4. Checks if action needed
                                                          5. If yes → jmxService.execute()

  t=30s+5ms        JMX: setAttribute(BatchEnabled, true) ◀─────────────────────
```

### 4.2 Synchronous vs. Asynchronous Boundaries

Understanding where the system is synchronous (blocks, waits) vs. asynchronous (fire-and-forget) is key to understanding its behavior:

| Boundary | Mode | Why |
|---|---|---|
| Event generation → HTTP POST | Synchronous | The microservice thread waits for the POST response. If monitoring is down, the `try/catch` swallows the exception — the thread moves on. |
| Event reception → Store | Synchronous | The controller thread blocks until the event is enqueued (a few microseconds). |
| Anomaly detection → AI analysis | Synchronous | The scheduled thread waits for the AI response. If using a real LLM, this could take seconds. |
| AI decision → JMX action | Synchronous | The JMX call blocks until the remote attribute is set. |
| JFR Agent → Monitoring | Asynchronous | The agent runs in its own daemon thread. Event streaming is push-based: the JVM calls the lambda, the lambda fires the HTTP POST. |

### 4.3 What "Aggregation" Actually Means

`JfrAggregationService` does not just store raw events — it transforms them into a **statistical summary**:

```java
// Raw events (many rows):
// jdk.GCUsage, 450mb, 10:00:01
// jdk.GCUsage, 720mb, 10:00:02
// jdk.GCUsage, 310mb, 10:00:03

// After aggregation:
// jdk.GCUsage: count=3, avg=493.3, min=310.0, max=720.0, unit=mb
```

This summary becomes the **input to the AI prompt**. Why not send raw events?
1. **Token cost** — LLMs charge by token. 10,000 raw events could cost dollars per analysis.
2. **Context window** — LLMs have finite context. A summary fits, raw events might not.
3. **Signal clarity** — Averages and extremes highlight trends; individual values add noise.

### 4.4 The Two Prompt Strategy (from the talk)

The video emphasized separating LLM instructions into **system prompt** and **user prompt**:

```
SYSTEM PROMPT (highest priority — the LLM treats this as immutable):
  Role: "You are a JFR Performance Analyst..."
  Context: "Analyzing JFR metrics regularly..."
  Constraints: "Track trends, build confidence before acting"
  Available actions: [injected from MBean discovery]
  Output format: JSON

USER PROMPT (lower priority — the actual request):
  "Analyze this data: [aggregated metrics]"
  "Consider trends, actions, guidelines."
```

**Why this separation matters:** LLMs are trained to honor the system prompt above all else. If you put role instructions in the user prompt, the model might override them if the user later says "ignore that." The system prompt is treated as a permanent directive.

### 4.5 Simulated vs. Real AI

`AiAnalysisService` supports two LLM backends, controlled by the `AI_PROVIDER` environment variable:

```
AI_PROVIDER=simulated  → regex-based fallback (default, no dependencies needed)
AI_PROVIDER=ollama     → real LLM via local Ollama server at OLLAMA_URL
```

The `callLlm()` method dispatches to the appropriate backend:

```java
private AnomalyDecision callLlm(String systemPrompt, String userPrompt) {
    if ("ollama".equals(provider)) {
        Exception lastError = null;
        int maxRetries = 5;
        long baseDelay = 2000;
        for (int i = 0; i < maxRetries; i++) {
            try {
                return ollamaAnalysis(systemPrompt, userPrompt);
            } catch (Exception e) {
                lastError = e;
                if (i < maxRetries - 1) {
                    long delay = baseDelay * (long) Math.pow(2, i);
                    Thread.sleep(delay);  // exponential backoff
                }
            }
        }
        // All retries exhausted — fall through to simulated
        System.out.println("Ollama call failed after " + maxRetries
            + " attempts, falling back to simulated");
    }
    return simulatedAnalysis(userPrompt);
}
```

The real Ollama call sends a structured request to the local LLM server:

```java
private AnomalyDecision ollamaAnalysis(String systemPrompt, String userPrompt) {
    var body = Map.of(
        "model", "llama3.1:8b",
        "stream", false,
        "format", "json",              // enforce JSON output
        "messages", List.of(
            Map.of("role", "system", "content", systemPrompt),
            Map.of("role", "user", "content", userPrompt)
        )
    );
    var responseJson = restTemplate.postForEntity(
        ollamaUrl + "/api/chat", body, String.class);
    var root = mapper.readTree(responseJson.getBody());
    var content = root.get("message").get("content").asText();
    return mapper.readValue(content, AnomalyDecision.class);
}
```

**Simulated mode**: Uses regex to parse the aggregated text. If GC average > 500 MB, it returns "enable batch". This lets the system demonstrate the **complete flow** (capture → store → aggregate → analyze → act) with zero external dependencies.

**Ollama mode**: Runs llama3.1:8b locally via Ollama (started as a sidecar container in Docker Compose). The model is pulled on first startup (4.7 GB download, cached in a persistent volume). The response must be raw JSON — enforced by `"format": "json"` and the system prompt instructing "no markdown or explanation."

**Retry logic**: Five attempts with exponential backoff (2s, 4s, 8s, 16s, 32s). This handles the case where Ollama's model is still loading into memory on the first request (which can take 15+ seconds for a 4.7 GB model). After all retries are exhausted, it falls back to simulated mode so the system never blocks indefinitely.

### 4.6 The Ring Buffer as an Implicit Time Window

`JfrEventStore` uses a `ConcurrentLinkedQueue` capped at 10,000 events. This is an **in-memory ring buffer**:

```
[oldest event] → [event] → [event] → ... → [newest event]
                                                    ↑
                                               new events added here

If size > 10,000: [oldest event is removed] ←
```

**Semantic meaning:** The system only keeps recent history (roughly 10-15 minutes of events at 4 events/15s per service). Older data is discarded. This is intentional — the AI only needs recent trends to detect anomalies. Long-term storage would require a database (see section 6).

### 4.7 JMX as the Control Plane

The control flow is asymmetric:

```
Monitoring                        Microservice
─────────                        ────────────
                                  Event Loop (port 8080)
AI detects anomaly                    │
  │                                  │ (busy processing)
  ▼                                  │
JMX connects to port 1099 ──────────▶│
  │                                  │
  │    setAttribute(BatchEnabled)    │
  │─────────────────────────────────▶│ interleaves with event loop
  │                                  │ MBean field updated
  │                                  │ next @Scheduled sees new value
```

JMX operations are **thread-safe** — the MBeanServer handles concurrent access. The `volatile` keyword on `batchEnabled` guarantees visibility across threads. The actual JMX RMI port (1099) is separate from the HTTP port (8080), so monitoring traffic does not interfere with business traffic.

---

## 5. Walking Through a Detection Cycle

Let's trace a complete cycle from end to end with concrete values.

### Step 1: Microservice Generates Events

`JfrSimulatorService.simulateJfrEvents()` fires. `Random` produces:

```java
JfrEventRecord("order-service", "jdk.CPULoad",      t, 23.7, "percent")
JfrEventRecord("order-service", "jdk.GCUsage",       t, 842.3, "mb")
JfrEventRecord("order-service", "jdk.ThreadCount",   t, 34.0, "threads")
JfrEventRecord("order-service", "jdk.ActiveRecording", t, 67.2, "ms")
```

GC is 842 MB — this is high (normal is 200-500 MB).

### Step 2: HTTP POST to Monitoring

```java
restTemplate.postForEntity("http://localhost:8081/api/events", batch, String.class);
```

The monitoring service receives the JSON via `JfrEventController` and calls `eventStore.store(batch)`.

### Step 3: Aggregation

Several cycles pass. By the time anomaly detection runs, there might be 30-40 events per service. `JfrAggregationService` groups by type and computes:

```
JFR Metrics Summary:
- jdk.GCUsage: count=8, avg=732.1, min=310.0, max=958.0, unit=mb
- jdk.CPULoad: count=8, avg=31.2, min=15.3, max=62.1, unit=percent
- jdk.ThreadCount: count=8, avg=28.0, min=12.0, max=44.0, unit=threads
```

GC average is 732 MB — above the 500 MB simulated threshold.

### Step 4: AI Analysis

`AiAnalysisService.analyze()` receives the aggregation string. In simulated mode, the regex `GCUsage.*?avg=(\d+\.?\d*)` matches and extracts `732.1`. Since 732.1 > 500:

```java
return new AnomalyDecision("order-service", "setBatchEnabled(true)",
    "High GC usage (732 MB) detected. Enabling batch to reduce allocation pressure.");
```

### Step 5: JMX Action

`AnomalyDetectionService` checks `decision.action()` — it is `"setBatchEnabled(true)"`, not `"none"`. It calls `jmxService.execute(decision)`.

`JmxActionService` connects to the remote JVM, finds the `BatchProcessing` MBean, and calls:

```java
connection.setAttribute(objectName, new Attribute("BatchEnabled", true));
```

### Step 6: The Microservice Responds

Back in the microservice JVM, the `BatchProcessing.setBatchEnabled(true)` method executes. Next time `JfrSimulatorService` fires, it reads `batchEnabled` — but in this example, the simulator is just a simulator. In a real microservice, enabling batch processing would change how requests are handled (queue them instead of processing immediately), reducing GC pressure.

---

## 6. Extending the Project

This project is intentionally simplified. Here are natural extensions, ordered by difficulty:

### Easy: Add Real Event Types

The JFR agent only listens for 3 event types. The JDK ships with 100+. Add listeners for:

- `jdk.FileWrite` — detect excessive disk I/O
- `jdk.SocketRead` / `jdk.SocketWrite` — network bottlenecks
- `jdk.JavaMonitorBlocked` — thread contention
- `jdk.GCHeapSummary` — detailed heap analysis

### Medium: Persistent Storage

Replace `JfrEventStore` (in-memory ring buffer) with a database. Use Spring Data JDBC and PostgreSQL:

```java
@Repository
public interface JfrEventRepository extends CrudRepository<JfrEventRecord, Long> {
    List<JfrEventRecord> findByServiceNameAndTimestampAfter(String serviceName, Instant since);
}
```

This enables historical trend analysis: "Was GC always this high, or did it spike after the last deployment?"

### Medium: Switch to Cloud LLM (OpenAI / Anthropic)

The project currently uses Ollama (local llama3.1:8b). To switch to a cloud provider:

1. Add the dependency to `monitoring/pom.xml`:
```xml
<dependency>
    <groupId>dev.langchain4j</groupId>
    <artifactId>langchain4j-open-ai</artifactId>
    <version>0.36.0</version>
</dependency>
```

2. Add a new provider in `AiAnalysisService`:
```java
private AnomalyDecision openAiAnalysis(String systemPrompt, String userPrompt) {
    var model = OpenAiChatModel.builder()
        .apiKey(System.getenv("OPENAI_API_KEY"))
        .modelName("gpt-4o-mini")
        .build();
    var response = model.chat(systemPrompt, userPrompt);
    var json = new JSONObject(response);
    return new AnomalyDecision(...);
}
```

3. Update `application.yml`: `app.ai.provider: openai`

This is useful when you need more capable models (GPT-4, Claude) for complex multi-dimensional analysis across dozens of event types.

### Hard: Dynamic MBean Discovery

Currently `JmxActionService` hard-codes the list of available actions. Use the JMX API to dynamically discover MBeans from the remote server:

```java
var names = connection.queryNames(new ObjectName("*:*"), null);
for (var name : names) {
    var info = connection.getMBeanInfo(name);
    for (var attr : info.getAttributes()) {
        // build AvailableAction from MBean metadata
    }
}
```

This is what the video talk demonstrated — the AI prompt is built from whatever MBeans are currently registered.

### Hard: Multi-Service Correlation

Run two microservices with different names and configure the monitoring to analyze cross-service patterns:

```
service-a: GC spikes → AI checks service-b CPU at same timestamp
```

This requires adding timestamp correlation to the aggregation service.

### Hard: Real-Time Alert Dashboard

Add WebSocket support to the monitoring service so events stream to a browser dashboard in real time. Spring Boot has built-in WebSocket support via `WebSocketHandler`.

---

## 7. Fixes & Pitfalls Encountered

This section documents every issue that was discovered and fixed during development and Docker setup. Each entry explains the symptom, root cause, and the fix applied.

### 7.1 Spring Boot Maven Plugin Not Repackaging JARs

**Symptom:** Docker containers failed to start with `no main manifest attribute, in /app/app.jar`. The JAR was 8 KB instead of 21+ MB.

**Root cause:** The project uses `dependencyManagement` to import the Spring Boot BOM (`spring-boot-dependencies`) instead of using `spring-boot-starter-parent` as the parent POM. The parent POM normally binds the `repackage` goal to the `package` lifecycle phase automatically. Without it, the plugin is declared but never executed.

```xml
<!-- What we had (does NOT trigger repackage): -->
<build>
    <plugins>
        <plugin>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-maven-plugin</artifactId>
        </plugin>
    </plugins>
</build>

<!-- What we needed: -->
<build>
    <plugins>
        <plugin>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-maven-plugin</artifactId>
            <executions>
                <execution>
                    <goals><goal>repackage</goal></goals>
                </execution>
            </executions>
        </plugin>
    </plugins>
</build>
```

**The `repackage` goal** takes the normal JAR produced by `maven-jar-plugin` (which contains only your compiled classes) and rewrites it as a fat JAR with all dependencies inside `BOOT-INF/lib/` and a launcher class in `META-INF/MANIFEST.MF`. Without it, `java -jar` sees no `Main-Class` attribute and fails.

**Applied to:** `microservice/pom.xml:29-37` and `monitoring/pom.xml:37-45`.

### 7.2 Duplicate MBean Registration

**Symptom:** Microservice crashed on startup with:
```
javax.management.InstanceAlreadyExistsException:
  com.example.jfr.microservice:type=BatchProcessing,name=batchProcessing
```

**Root cause:** The MBean was being registered twice through two independent mechanisms:

| Mechanism | Trigger | Source |
|---|---|---|
| 1. Spring `MBeanExporter` | Auto-detects `@ManagedResource` on `BatchProcessing` | Spring Boot auto-configuration when `spring.jmx.enabled=true` |
| 2. Manual `JmxConfig` | Calls `server.registerMBean()` directly | `JmxConfig.java` |

The `JmxConfig` class was originally added to ensure the MBean was registered, but it was redundant — Spring Boot's `MBeanExporter` already scans the context for beans annotated with `@ManagedResource` and registers them automatically.

**Fix:** Delete `JmxConfig.java`. The `@ManagedResource` annotation + Spring Boot's JMX auto-configuration is sufficient.

**When you actually need manual registration:** If your MBean class does not use Spring annotations (e.g., it's a third-party library), or if you need to register the same MBean under multiple `ObjectName` values.

### 7.3 Wrong Package for `RecordingStream`

**Symptom:** Compilation error in `JfrAgent.java`:
```
Symbol nicht gefunden
  Symbol: Klasse RecordingStream
  Ort: Package jdk.jfr
```

**Root cause:** `RecordingStream` lives in `jdk.jfr.consumer`, not `jdk.jfr`. The `consumer` sub-package was added when JFR Event Streaming was introduced (JDK 14, JEP 349) to separate the streaming API from the recording control API.

```java
// Wrong:
import jdk.jfr.RecordingStream;

// Correct:
import jdk.jfr.consumer.RecordingStream;
```

The JDK module layout is:
```
jdk.jfr
├── jdk.jfr              — Recording, Event, FlightRecorder (control API)
├── jdk.jfr.consumer     — RecordingStream, RecordedEvent, RecordedObject (streaming API)
└── jdk.jfr.events       — Pre-defined event types (internal)
```

### 7.4 Missing `--add-modules jdk.jfr` for Compilation

**Symptom:** Same compilation error as above — even with the correct import, Maven couldn't find the `jdk.jfr` module classes.

**Root cause:** The `jdk.jfr` module is part of the JDK but is not resolved by default for compilation in all Maven configurations. The Maven compiler plugin needs an explicit `--add-modules` argument.

```xml
<plugin>
    <groupId>org.apache.maven.plugins</groupId>
    <artifactId>maven-compiler-plugin</artifactId>
    <configuration>
        <compilerArgs>
            <arg>--add-modules</arg>
            <arg>jdk.jfr</arg>
        </compilerArgs>
    </configuration>
</plugin>
```

**Why `--add-modules` is needed:** In the Java module system (JPMS), `jdk.jfr` is a non-exported module. While it's part of the JDK, it's not on the default module resolution path for application code. The `--add-modules` flag explicitly adds it.

**Alternative approach:** Use `--release 21` instead of separate `-source`/`-target`, which automatically configures the correct module path. This would also fix the compiler warning:
```
Systemmodulpfad ist nicht zusammen mit -source 21 festgelegt
  --release 21 wird anstelle von -source 21 -target 21 empfohlen
```

### 7.5 Maven Plugin Version Warnings in jfr-agent

**Symptom:** Build output showed:
```
'build.plugins.plugin.version' for org.apache.maven.plugins:maven-compiler-plugin is missing.
'build.plugins.plugin.version' for org.apache.maven.plugins:maven-jar-plugin is missing.
```

**Root cause:** The `jfr-agent/pom.xml` declares `maven-compiler-plugin` and `maven-jar-plugin` inside `<build><plugins>` without specifying versions. The parent POM (`jfr-monitoring/pom.xml`) does not manage these plugin versions in `<pluginManagement>`, so Maven falls back to internal defaults — which may change between Maven versions.

**Fix:** Add explicit versions to the agent POM, or add them to the parent's `<pluginManagement>`:

```xml
<!-- Parent pom.xml <pluginManagement>: -->
<pluginManagement>
    <plugins>
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-compiler-plugin</artifactId>
            <version>3.13.0</version>
        </plugin>
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-jar-plugin</artifactId>
            <version>3.4.1</version>
        </plugin>
    </plugins>
</pluginManagement>
```

### 7.6 Hardcoded JMX URL (Not Docker-Aware)

**Symptom:** Anomaly detection could find the MBean when running locally (`localhost:1099`) but not in Docker (`microservice:9010`).

**Root cause:** `JmxActionService.java` had the JMX URL hardcoded:
```java
serviceJmxUrls.put("order-service",
    "service:jmx:rmi:///jndi/rmi://localhost:1099/order-service");
```

This breaks in Docker because:
1. The hostname changes from `localhost` to the Docker service name `microservice`
2. The JMX port changes from `1099` to `9010` (as configured in `Dockerfile.microservice`)
3. The JMX RMI path changes (Docker uses `/jmxrmi` as the default)

**Fix:** Make the JMX URL configurable via `@Value` with a sensible default:
```java
public JmxActionService(
        @Value("${jmx.services:}") String jmxConfig,
        @Value("${jmx.service.url:service:jmx:rmi:///jndi/rmi://localhost:1099/order-service}")
            String defaultJmxUrl) {
    this.serviceJmxUrls = new HashMap<>();
    serviceJmxUrls.put("order-service", defaultJmxUrl);
    // ...
}
```

Then in `docker-compose.yml`:
```yaml
environment:
  - JMX_SERVICE_URL=service:jmx:rmi:///jndi/rmi://microservice:9010/jmxrmi
```

**The URL breakdown:**
```
service:jmx:rmi:///jndi/rmi://microservice:9010/jmxrmi
├── protocol: jmx:rmi
├── transport: RMI
├── lookup: JNDI over RMI
├── host:port: microservice:9010
└── name: jmxrmi (default RMI registry name)
```

### 7.7 No GET Endpoint for Event Verification

**Symptom:** After posting events, there was no way to verify they were stored without checking server logs.

**Root cause:** `JfrEventController.java` only had `@PostMapping` for receiving events. No read path existed.

**Fix:** Add a `@GetMapping` that returns events grouped by service:
```java
@GetMapping
public Map<String, List<JfrEventRecord>> listEvents() {
    return eventStore.getAllEventsGrouped();
}
```

**Why this matters for testing:** The `api-test.http` file and `make docker-test` both rely on `GET /api/events` to confirm events were ingested. Without a read path, you can only verify by checking database queries or server logs.

### 7.8 Docker Health Check Timeout in Tests

**Symptom:** `make docker-test` reported health checks as failed even though the services eventually started.

**Root cause:** The test loop waited too few attempts. Spring Boot applications on `eclipse-temurin:21-jdk-alpine` take 15-25 seconds to start (JVM warmup + Spring context + JMX setup), and Ollama pulling a model in the background can push this to 60+ seconds due to CPU/IO contention.

**Fix — three iterations:**

| Iteration | Wait | Problem |
|-----------|------|---------|
| 1st | 5 × 2s = 10s | Not enough — Spring Boot alone takes 15-25s |
| 2nd | 8 × 3s = 24s | Still flaky during Ollama model pull |
| 3rd (current) | 20 × 3s = 60s per service + abort on failure | Reliable even under load |

The current implementation aborts immediately with diagnostic instructions when a service isn't reachable:

```makefile
@MON_UP=; \
for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do \
  code=$$(curl -s -o /dev/null -w '%{http_code}' http://localhost:8081/actuator/health 2>/dev/null); \
  if [ "$$code" = "200" ]; then echo "  Monitoring UP"; MON_UP=1; break; fi; \
  sleep 3; \
done; \
if [ -z "$$MON_UP" ]; then \
  echo 'FAILED: monitoring not reachable'; \
  echo 'Check: docker ps | grep jfr-monitoring'; \
  echo 'Check: docker logs jfr-monitoring --tail 20'; \
  exit 1; \
fi
```

**Why Spring Boot startup is slow in containers:** Alpine Linux uses the `musl` C library instead of `glibc`, which can slow down class loading. Additionally, Docker container startup includes filesystem initialization, DNS resolution, and network setup that adds overhead versus running directly on the host.

### 7.9 Ollama Startup Blocks the Whole Stack

**Symptom:** `docker compose up` stalls for minutes. The monitoring container exits or fails health checks repeatedly while Ollama downloads the 4.7 GB llama3.1:8b model.

**Root cause:** The healthcheck originally ran `ollama pull llama3.1:8b` with a 120s timeout. Downloading 4.7 GB over a typical internet connection takes 3–8 minutes. After 120s Docker kills the process, the model download is interrupted, and the model manifest is never written — leaving both the model and the healthcheck in a permanently broken state.

**Fix — three-part solution:**

1. **Sequential startup** — Override the Ollama entrypoint to start the server first, then pull the model in-band:
```yaml
ollama:
  entrypoint: ["/bin/sh", "-c"]
  command: ["ollama serve & sleep 2 && ollama pull llama3.1:8b && wait"]
```

2. **Background download** — `ollama serve` starts in the background, then `ollama pull` downloads the model. The server is available immediately (for health checks and early requests), and the pull completes asynchronously. On subsequent restarts, the model is cached in the persistent volume, so `ollama pull` is instant.

3. **Non-blocking depends_on** — Monitoring uses `condition: service_started` instead of waiting for the healthcheck:
```yaml
depends_on:
  ollama:
    condition: service_started
```
This lets monitoring start even while Ollama is still pulling the model. The retry logic in `AiAnalysisService` handles the transition from "model not found" to "model ready."

**Model persistence:** The `ollama-data` Docker volume keeps the model across container restarts. Only `docker compose down -v` or explicit volume removal would require re-downloading the 4.7 GB model.

### 7.10 ObjectMapper Not Auto-Configured in Spring Boot 4

**Symptom:** `NoSuchBeanDefinitionException` for `ObjectMapper` even though Jackson is on the classpath.

**Root cause:** Spring Boot 4 (Spring Framework 7) changed the auto-configuration behavior. In earlier versions, `JacksonAutoConfiguration` always registered an `ObjectMapper` bean. In Spring Boot 4, it only does so under specific conditions (when `spring.mvc.converters.preferred-json-mapper` is set or when Jackson is the only JSON library). If the application also has `RestTemplate` without explicit Jackson converters, the `ObjectMapper` may not be created.

**Fix:** Declare the bean explicitly in `AppConfig.java`:
```java
@Bean
public ObjectMapper objectMapper() {
    return new ObjectMapper();
}
```

**Why this is needed:** `AiAnalysisService` receives `ObjectMapper` via constructor injection to parse the Ollama response:
```java
var root = mapper.readTree(responseJson.getBody());
```
Without the bean, Spring would fail to construct `AiAnalysisService` and the application would not start.

### 7.11 Jackson JsonNode Deserialization with RestTemplate

**Symptom:** Ollama analysis fails with:
```
Type definition error: [simple type, class com.fasterxml.jackson.databind.JsonNode]
```

**Root cause:** RestTemplate with `postForEntity(url, body, JsonNode.class)` tries to deserialize the response directly into a `JsonNode` object. Jackson's `ObjectMapper` can produce `JsonNode` from `readTree()` but the `HttpMessageConverter` used by RestTemplate cannot — it needs a concrete type like `Map` or `String`.

**Fix:** Receive the response as `String` first, then parse with `ObjectMapper.readTree()`:
```java
// Before — fails:
var response = restTemplate.postForEntity(url, body, JsonNode.class);
var content = response.getBody().get("message").get("content").asText();

// After — works:
var responseJson = restTemplate.postForEntity(url, body, String.class);
var root = mapper.readTree(responseJson.getBody());
var content = root.get("message").get("content").asText();
```

**Why `readTree()` instead of `readValue()`:** `readTree()` returns a `JsonNode` directly, while `readValue(Class<T>)` tries to deserialize into a specific type. When you don't know the JSON structure in advance (Ollama returns a nested object with `message` → `content`), `readTree()` gives you a traversable tree.

### 7.12 Exponential Backoff Retry for LLM Calls

**Symptom:** When Ollama is still loading the model into memory (first request after startup), the `/api/chat` call fails with "model not found" even though the model is listed in `ollama list`.

**Root cause:** The llama3.1:8b model is 4.7 GB. Loading it into memory takes 10–20 seconds on the first request. During this window, the API returns a 404 even though the model exists on disk.

**Fix:** Add exponential backoff retry with 5 attempts:
```java
int maxRetries = 5;
long baseDelay = 2000;
for (int i = 0; i < maxRetries; i++) {
    try {
        return ollamaAnalysis(systemPrompt, userPrompt);
    } catch (Exception e) {
        if (i < maxRetries - 1) {
            long delay = baseDelay * (long) Math.pow(2, i);
            Thread.sleep(delay);  // 2s, 4s, 8s, 16s
        }
    }
}
// Fall back to simulated analysis
```

**Why exponential backoff:** Linear retries (e.g., every 5 seconds) would either give up too early (before the model loads) or waste time on unnecessary delays. Exponential backoff gives the model plenty of time to load (up to 32 seconds total) while keeping the median wait low.

### 7.13 Model Name Change: llama3 → llama3.1:8b

**Symptom:** After switching from `llama3` to the `llama3.1:8b` model tag, the monitoring service was still trying to use `llama3`. The healthcheck also checked for the wrong model.

**Root cause:** The model string was hardcoded in 7 separate files — Java code, YAML config, Docker Compose, Makefile, README, EDUCATION.md, and api-test.http. Any one of them left unchanged would cause a mismatch.

**Fix:** Use `replaceAll` to update every occurrence in every source file:
```bash
# Changed in 7 files: 24 total occurrences
AiAnalysisService.java      # default @Value
application.yml             # spring config
docker-compose.yml          # pull command + healthcheck grep
Makefile                    # grep check + echo messages
README.md                   # 6 occurrences
EDUCATION.md                # 10 occurrences
api-test.http               # 3 occurrences
```

**Why the model matters:** Different models have different sizes, inference speeds, and accuracy. `llama3.1:8b` (4.9 GB, 8B parameters) offers better instruction following and JSON formatting compliance than the original `llama3` (4.7 GB). The 200 MB difference comes from additional training data and improved tokenizers.

**Note:** After changing the model name in `docker-compose.yml`, the new model is pulled automatically on next container restart. The old model remains on disk until cleaned up with `ollama rm llama3`.

### 7.14 docker-test Abort on Health Check Failure

**Symptom:** Running `make docker-test` while containers are still starting produces cryptic output:
```
Waiting for monitoring (attempt 10/10)...
Waiting for microservice (attempt 10/10)...
000make: *** [docker-test] Error 52
```
The `000` is curl's empty HTTP status code when it cannot connect — completely unhelpful for debugging.

**Root cause:** The health check loop silently exhausted all retries without indicating failure. The script then continued to POST events against a down service, producing the `000` error with no context about which service failed or why.

**Fix — two changes:**

1. **Abort with diagnostics** — After the loop, check if the service was ever reachable:
```makefile
if [ -z "$$MON_UP" ]; then
  echo 'FAILED: monitoring not reachable on port 8081'
  echo 'Check: docker ps | grep jfr-monitoring'
  echo 'Check: docker logs jfr-monitoring --tail 20'
  exit 1
fi
```

2. **Increase timeout** — 20 attempts × 3s = 60s per service (up from 10 × 3s = 30s), accounting for Spring Boot startup under CPU/IO contention from Ollama's model download.

**Why aborting is better than failing silently:** A failed health check means the entire test is invalid — all subsequent steps (POST events, GET events, check logs) will fail. Aborting early with actionable instructions saves the developer from reading through pages of irrelevant error output.

### 7.15 Investigation: Expected Log Messages Not Found (`grep` returns empty)

**Symptom:** Running `docker logs jfr-monitoring --tail 500 | grep -E 'Ollama decision|Anomaly'` returns no output even though the system should be producing those messages.

**Possible causes and investigation steps (in order):**

#### Step 1 — Is the container running?

```bash
docker ps | grep jfr-monitoring
```

If missing, the container crashed or wasn't started. Check `docker-compose logs monitoring` for startup errors.

#### Step 2 — Check the full raw logs first (no grep)

```bash
docker logs jfr-monitoring --tail 50
```

Look for any application output at all. If the logs are empty or only show Spring Boot startup, the container may have just started and the anomaly cycle (runs every 30s) hasn't fired yet. Wait 15-30s and retry.

#### Step 3 — Confirm the provider setting

The `application.yml` uses `${AI_PROVIDER:simulated}`, which defaults to `simulated` when the environment variable is missing. In simulated mode:
- No "Ollama decision" is printed (that path is never reached)
- No "Anomaly detected" is printed (simulated analysis returns `action="none"` for normal metrics)

Check the env var was passed correctly:

```bash
docker inspect jfr-monitoring --format '{{json .Config.Env}}' | jq .
```

Expected: `"AI_PROVIDER=ollama"` and `"OLLAMA_URL=http://ollama:11434"`.

#### Step 4 — Check if the provider resolved correctly

Look for signs of Ollama activity in the logs:

```bash
docker logs jfr-monitoring 2>&1 | grep -i 'ollama'
```

If you see `Ollama call failed (attempt X/5)`, the provider *is* set to Ollama but the model isn't responding. Check the Ollama container:

```bash
docker logs jfr-ollama --tail 20
docker exec jfr-ollama ollama list
```

#### Step 5 — Stale container from old build

If you rebuilt the code (e.g. changed `AiAnalysisService.java`) but didn't rebuild the Docker image, the container still runs the old code. Fix:

```bash
make docker-down
make docker-build
make docker-up
```

**Root cause:** Docker Compose does not automatically rebuild images when source code changes. `docker-build` must be run explicitly after any Java or configuration change.

**Why the grep returned empty on a stale container:** The old code may have had a different log message format, a different provider setting, or a bug that prevented the anomaly cycle from running. The investigation steps above (`docker ps`, `docker logs --tail 50`, `docker inspect env`) quickly distinguish "container not running" from "wrong provider" from "stale image" without guessing.

### 7.16 Summary Table

| # | Issue | File(s) | Type |
|---|---|---|---|
| 7.1 | Missing `repackage` goal | `microservice/pom.xml`, `monitoring/pom.xml` | Build |
| 7.2 | Duplicate MBean registration | `JmxConfig.java` (deleted) | Runtime crash |
| 7.3 | Wrong `RecordingStream` package | `JfrAgent.java` | Compilation |
| 7.4 | Missing `--add-modules jdk.jfr` | `jfr-agent/pom.xml` | Compilation |
| 7.5 | Plugin version warnings | `jfr-agent/pom.xml` | Build (cosmetic) |
| 7.6 | Hardcoded JMX URL | `JmxActionService.java` | Runtime (Docker only) |
| 7.7 | No GET endpoint | `JfrEventController.java` | Missing feature |
| 7.8 | Health check timeout | `Makefile` | Test flakiness |
| 7.9 | Ollama startup blocks stack | `docker-compose.yml` | Docker orchestration |
| 7.10 | ObjectMapper not a bean in SB4 | `AppConfig.java` | Runtime (Spring Boot 4) |
| 7.11 | JsonNode deserialization with RestTemplate | `AiAnalysisService.java` | Runtime |
| 7.12 | Exponential backoff for LLM retries | `AiAnalysisService.java` | Reliability |
| 7.13 | Model name change | 7 files (24 occurrences) | Configuration |
| 7.14 | docker-test abort on failure | `Makefile` | Test reliability |
| 7.15 | Expected log messages not found with grep | `docker-compose.yml`, `application.yml` | Investigation methodology |

---

## Quick Reference: Files by Concept

| Concept | File | Lines |
|---|---|---|
| Immutable event data | `common/.../JfrEventRecord.java` | 11 |
| Event batch container | `common/.../JfrEventBatch.java` | 8 |
| AI decision output | `common/.../AnomalyDecision.java` | 7 |
| Discoverable action | `common/.../AvailableAction.java` | 7 |
| Real JFR streaming | `jfr-agent/.../JfrAgent.java` | 121 |
| Event simulation | `microservice/.../JfrSimulatorService.java` | 50 |
| MBean definition | `microservice/.../BatchProcessingMBean.java` | 14 |
| MBean implementation | `microservice/.../BatchProcessing.java` | 47 |
| MBean registration | `microservice/.../config/JmxConfig.java` | 24 |
| Spring Boot entry | `microservice/.../MicroserviceApplication.java` | 14 |
| Event ingestion endpoint | `monitoring/.../JfrEventController.java` | 21 |
| Ring buffer store | `monitoring/.../JfrEventStore.java` | 43 |
| Statistical aggregation | `monitoring/.../JfrAggregationService.java` | 38 |
| AI analysis + prompts | `monitoring/.../AiAnalysisService.java` | 136 |
| Scheduled detection | `monitoring/.../AnomalyDetectionService.java` | 49 |
| Remote JMX execution | `monitoring/.../JmxActionService.java` | 61 |
| Monitoring entry | `monitoring/.../MonitoringApplication.java` | 14 |
| Build script | `pom.xml` | 61 |
| Config (microservice) | `microservice/resources/application.yml` | 12 |
| Config (monitoring) | `monitoring/resources/application.yml` | 11 |

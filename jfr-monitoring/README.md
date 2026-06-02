# JFR Intelligent Monitoring

Educational implementation of intelligent JVM monitoring combining JDK Flight Recorder with AI, inspired by the talk "Intelligent JVM Monitoring: Combining JDK Flight Recorder with AI" (Java YouTube channel).

## Architecture

```
┌──────────────────────┐     JFR Events      ┌──────────────────────────┐
│   Microservice       │ ──────────────────▶  │   Monitoring Service    │
│   (order-service)    │     (HTTP POST)      │   (port 8081)           │
│                      │                      │                         │
│  ┌────────────────┐  │                      │  ┌───────────────────┐  │
│  │  JFR Recording  │  │                      │  │  JFR Event Store  │  │
│  │  (Agent/Sim)    │──┤                      │  │  (in-memory)      │  │
│  └────────────────┘  │                      │  └────────┬──────────┘  │
│                      │                      │           │              │
│  ┌────────────────┐  │                      │  ┌────────▼──────────┐  │
│  │  MBean          │  │  ◀──── JMX ────────│  │  Anomaly          │  │
│  │  (BatchControl) │──┤                     │  │  Detection        │  │
│  └────────────────┘  │                      │  │  (Scheduled)      │  │
│                      │                      │  └────────┬──────────┘  │
└──────────────────────┘                      │           │              │
                                              │  ┌────────▼──────────┐  │
                                              │  │  AI Analysis      │  │
                                              │  │  (LangChain4j)    │  │
                                              │  └────────┬──────────┘  │
                                              │           │              │
                                              │  ┌────────▼──────────┐  │
                                              │  │  JMX Action       │  │
                                              │  │  Executor         │  │
                                              │  └───────────────────┘  │
                                              └──────────────────────────┘
```

## Modules

| Module | Description |
|--------|-------------|
| `common` | Shared DTOs (JfrEventRecord, AnomalyDecision, AvailableAction) |
| `jfr-agent` | Java Agent using JFR Streaming API to capture real JVM events |
| `microservice` | Simulated microservice with JFR event generation and MBeans |
| `monitoring` | Central monitoring with AI-based anomaly detection and JMX control |

## Key Concepts (from the video)

1. **JFR Streaming API** — Stream live JVM events in real time instead of dumping files
2. **Java Agent** — Attach to any microservice to start JFR recording automatically
3. **AI Integration** — Use LangChain4j to analyze aggregated JFR metrics
4. **System/User Prompts** — Separate instructions (role, actions, restrictions) from data
5. **JMX Control** — Expose MBeans with actions that AI can invoke remotely
6. **Prompt Engineering** — Give LLM context about available actions, metric units, and trends

## Build

```bash
mvn clean install
```

## Run

### 1. Start the Monitoring Service

```bash
java -jar monitoring/target/monitoring-1.0.0.jar
```

### 2. Start the Microservice (with simulated JFR events)

```bash
java -jar microservice/target/microservice-1.0.0.jar
```

### 3. Or start with the real JFR Agent

```bash
java -javaagent:jfr-agent/target/jfr-agent-1.0.0.jar=serviceName=my-app,targetUrl=http://localhost:8081/api/events \
     -jar microservice/target/microservice-1.0.0.jar
```

## How Anomaly Detection Works

1. Microservice generates JFR events every 15 seconds and POSTs them to `/api/events`
2. Monitoring service stores events in-memory ring buffer (max 10K)
3. Every 30 seconds, scheduled task aggregates events and runs AI analysis
4. AI (simulated or real via LangChain4j) checks for anomalies
   - Simulated: detects high GC usage (>500MB) and enables batch processing
   - Real: set `AI_API_KEY` env var for LangChain4j OpenAI integration
5. If anomaly detected, JMX client invokes action on the microservice MBean

## Configuration

- `monitoring.url` — Where microservice sends JFR events (default: `http://localhost:8081`)
- `app.anomaly.schedule` — AI analysis interval in ms (default: `30000`)
- `AI_API_KEY` — OpenAI API key for real LLM analysis

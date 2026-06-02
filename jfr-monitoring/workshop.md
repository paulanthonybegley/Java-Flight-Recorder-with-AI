# Workshop: JFR Intelligent Monitoring — Meetup Reproduction Guide

## Overview

This guide walks through building and demonstrating the JFR Intelligent Monitoring system in a meetup or workshop setting (~60–90 minutes). The goal is to reproduce the closed loop: **capture → store → aggregate → analyze → act**.

## Prerequisites (Before the Meetup)

- Docker Desktop 4.25+ with Compose v2
- At least 8 GB free disk space (llama3.1:8b is 4.9 GB)
- At least 4 GB RAM allocated to Docker
- JDK 21+ (for local builds, optional if using pre-built images)
- Maven 3.9+ (optional if using pre-built images)
- Internet connection (first run only — model download)

### Pre-Pull the Model (Recommended)

Before the meetup, pull the model once so it's cached:

```bash
docker run --rm -v ollama-data:/root/.ollama ollama/ollama pull llama3.1:8b
```

This saves 5-10 minutes during the demo.

## Agenda

| Segment | Time | Activity |
|---------|------|----------|
| 1 | 10 min | Intro: JFR, closed-loop monitoring, architecture |
| 2 | 10 min | Build & start the stack |
| 3 | 15 min | Walk through each service |
| 4 | 15 min | Show anomaly detection + AI analysis |
| 5 | 10 min | Trigger corrective action via JMX |
| 6 | 10 min | Docker Compose + Ollama deep dive |
| 7 | 10 min | Q&A / free exploration |

## Segment 1: Intro

### Key Concepts to Cover

1. **JFR (JDK Flight Recorder)** — built-in JVM event system, 100+ event types, <1% overhead
2. **Closed-loop monitoring** — not just observing, but acting: capture → store → aggregate → analyze → act
3. **AI in the loop** — Ollama + llama3.1:8b analyzes event patterns, decides if action is needed
4. **JMX as actuator** — change logging level, trigger GC, adjust thread pool via `JmxActionService`

### Architecture Diagram (Whiteboard)

```
┌──────────────┐     JFR events      ┌──────────────────┐
│              │ ──────────────────►  │                  │
│  JfrAgent    │    HTTP POST        │   Monitoring     │
│  (Java Agent)│                     │   Service         │
│              │                     │                   │
│              │     ┌───────────────┤   ┌────────────┐  │
│              │     │ Event Store    │   │ Aggregation│  │
│              │     │ (Ring Buffer)  │   │ Service    │  │
└──────────────┘     └───────────────┤   └────────────┘  │
                                     │         │          │
                                     │         ▼          │
                                     │   ┌────────────┐  │
                                     │   │ AI Analysis │──┼──► Ollama
                                     │   │ Service    │  │    (llama3.1:8b)
                                     │   └──────┬─────┘  │
                                     │          │         │
                                     │          ▼         │
                                     │   ┌────────────┐  │
                                     │   │ Anomaly    │  │
                                     │   │ Detection  │  │
                                     │   └──────┬─────┘  │
                                     │          │         │
                                     └──────────┼─────────┘
                                                │
                                                ▼
                                     ┌──────────────────┐
                                     │  JmxActionService │──► JMX → Microservice
                                     │  (corrective     │
                                     │   action)        │
                                     └──────────────────┘
```

## Segment 2: Build & Start

### Step 2.1 — Build the Project

```bash
cd jfr-monitoring
make build
```

This runs `mvn clean package -DskipTests`. After building, you should see:

```
monitoring/target/monitoring-1.0.0.jar
microservice/target/microservice-1.0.0.jar
jfr-agent/target/jfr-agent-1.0.0.jar
```

### Step 2.2 — Start Docker Stack

```bash
make docker-build
make docker-up
```

First start takes 5-10 minutes (Ollama downloads the model). Subsequent starts are instant.

### Step 2.3 — Verify

```bash
make docker-ps
make docker-ollama-status
```

Expected: 3 containers running (`jfr-monitoring-monitoring-1`, `jfr-monitoring-microservice-1`, `jfr-monitoring-ollama-1`).

## Segment 3: Walk Through Each Service

### 3.1 Microservice (port 8080)

```bash
make docker-logs-microsrv
```

Shows `@Scheduled` event generation: every 15 seconds it creates fake JFR events (CPU, GC, thread count).

Key class: `microservice/src/main/java/com/example/microservice/service/JfrSimulatorService.java`

### 3.2 Monitoring Service (port 8081)

```bash
make docker-logs-monitoring
```

Shows the anomaly detection cycle running every 30 seconds. Look for:

```
INFO --- [scheduling-1] c.e.m.s.AnomalyDetectionService : Anomaly cycle complete: decision=NO_ACTION
```

Key classes:
- `AnomalyDetectionService.java` — orchestrates the cycle
- `JfrAggregationService.java` — computes mean/min/max/stddev
- `AiAnalysisService.java` — calls Ollama, falls back to regex
- `JmxActionService.java` — sends JMX commands

### 3.3 Ollama (port 11434)

```bash
make docker-ollama-status
make docker-logs-ollama
```

Tests that Ollama is responding. On first start, you'll see the model being pulled.

## Segment 4: Anomaly Detection + AI Analysis

### 4.1 Normal Operation

Show the monitoring logs — cycles complete with `NO_ACTION` because events look normal.

### 4.2 Inject Anomaly via HTTP

```bash
curl -X POST http://localhost:8081/api/monitoring/anomaly?highCpu=true
```

This triggers immediate analysis. Watch the monitoring logs:

```
INFO --- [nio-8081-exec-1] c.e.m.s.AnomalyDetectionService : Anomaly evaluation over 30 events... highCpu=true
INFO --- [nio-8081-exec-1] c.e.m.service.AiAnalysisService : AiAnalysisService — anomaly detected
```

### 4.3 Check Anomaly History

```bash
curl http://localhost:8081/api/monitoring/history
```

Returns JSON array of past anomalies with decisions.

### 4.4 AI Analysis Details

When Ollama is available, the AI receives:

```
System: You are a JVM monitoring assistant...
User: CPU load is 0.85, GC time is 12%, thread count is 150...
```

The AI responds with JSON: `{"hasAnomaly": true, "confidence": 0.85, "action": "CHANGE_LOG_LEVEL", "reason": "..."}`

When Ollama is unavailable, the regex fallback uses thresholds:
- CPU > 0.8 → high CPU
- GC time > 20% → GC storm
- Thread count > 300 → thread leak

## Segment 5: Corrective Action via JMX

### 5.1 View Available Actions

```bash
curl http://localhost:8081/api/monitoring/actions
```

Returns: `["CHANGE_LOG_LEVEL", "TRIGGER_GC", "ADJUST_THREAD_POOL"]`

### 5.2 Trigger Action Manually

```bash
curl -X POST "http://localhost:8081/api/monitoring/action?action=TRIGGER_GC"
```

Check microservice logs:

```
INFO --- [JMX Client] c.e.microservice.jmx.MicroserviceMBean : Triggering GC...
```

### 5.3 Verify JMX Connection

```bash
curl http://localhost:8081/api/monitoring/jmx-status
```

## Segment 6: Docker Compose Deep Dive

### 6.1 docker-compose.yml

Show the 3 services:

```yaml
services:
  ollama:
    image: ollama/ollama
    entrypoint: ["/bin/sh", "-c"]
    command: ["ollama serve & sleep 2 && ollama pull llama3.1:8b && wait"]
    volumes:
      - ollama-data:/root/.ollama

  monitoring:
    depends_on:
      ollama:
        condition: service_started
    environment:
      OLLAMA_URL: http://ollama:11434
      JMX_URL: service:jmx:rmi:///jndi/rmi://microservice:9010/jmxrmi
```

Key design decisions to explain:
- `condition: service_started` instead of healthy — Ollama serves first, pulls in background
- Custom entrypoint — sequential `serve + pull` to avoid blocking
- Docker volume for model cache (`ollama-data`)

### 6.2 Network Topology

```bash
docker network inspect jfr-net
```

Show that all 3 containers are on the same bridge network with DNS resolution.

## Segment 7: Q&A / Free Exploration

### Common Questions

**Q: Can I use a different model?**
A: Yes — change `OLLAMA_MODEL` in `docker-compose.yml` and the model constant in `AiAnalysisService.java`. Update 24 occurrences across 7 files (documented in fix 7.13).

**Q: Can I run without Docker?**
A: Yes — `make scenario-normal` runs monitoring + microservice locally. Ollama runs separately or is replaced by simulated analysis.

**Q: How do I add a new event type?**
A: Add to `JfrEventRecord.java`, update the simulator/agent to emit it, and adjust aggregation.

**Q: Can I extract the AI into a separate microservice?**
A: Yes — see EDUCATION.md section 6 for the extraction guide.

### Troubleshooting

| Symptom | Likely Cause | Fix |
|---------|-------------|-----|
| `Connection refused` for Ollama | Model still loading | Wait 30s, try again |
| All anomalies show `NO_ACTION` | AI fallback active | Check `docker logs ollama` |
| JMX actions fail | Wrong JMX URL | Check `JMX_URL` env var |
| Docker build slow | Maven downloading deps | Already cached on second build |

## Post-Meetup Cleanup

```bash
make docker-down
make docker-clean     # removes images + volumes (except model cache)
make docker-reset     # everything including model cache
```

## Appendix: Full API Reference

### Monitoring Service (port 8081)

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/api/monitoring/health` | GET | Health check |
| `/api/monitoring/events` | GET | Recent events (last 100) |
| `/api/monitoring/history` | GET | Anomaly history |
| `/api/monitoring/actions` | GET | Available corrective actions |
| `/api/monitoring/jmx-status` | GET | JMX connection status |
| `/api/monitoring/action?action=TRIGGER_GC` | POST | Execute JMX action |
| `/api/monitoring/anomaly?highCpu=true` | POST | Trigger anomaly detection |

### Microservice (port 8080)

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/api/microservice/health` | GET | Health check |
| `/api/microservice/stats` | GET | Current stats (CPU, GC, threads) |
| `/api/microservice/events` | GET | Generated events |

### Ollama (port 11434)

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/api/chat` | POST | LLM chat (used by monitoring) |
| `/api/tags` | GET | Available models |

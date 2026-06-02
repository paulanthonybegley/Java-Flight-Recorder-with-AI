# JFR Intelligent Monitoring

Intelligent JVM monitoring combining JDK Flight Recorder with a local LLM (Ollama/llama3.1:8b). Capture → store → aggregate → analyze → act — all in Docker.

## Quick Start

```bash
make docker-build     # build JARs + Docker images (first time only)
make docker-up        # start all services
make docker-logs      # watch the pipeline in action
```

Open `http://localhost:8081/api/events` to see events flowing. Anomaly detection runs every 30s — if GC usage exceeds thresholds, the system automatically adjusts batch processing via JMX.

## Services

| Service | Container | Port | Purpose |
|---------|-----------|------|---------|
| Monitoring | `jfr-monitoring` | 8081 | Event ingestion, AI analysis, JMX control |
| Microservice | `jfr-microservice` | 8080, 9010 | Simulated target with MBeans |
| Ollama | `jfr-ollama` | 11434 | Local LLM (llama3.1:8b, 4.7 GB pulled on first run) |

## Architecture

```
Microservice ──POST /api/events──▶ Monitoring ──POST /api/chat──▶ Ollama
  │                                  │                             │
  │  ◀───────────JMX─────────────────┘                             │
  │  setBatchEnabled(true)                                         │
  │                                                                │
  └── Auto-generates JFR events every 15s                          │
                                                                   └── llama3.1:8b model
```

## Docker Commands

### Build & Start

```bash
make docker-build   # mvn install + docker compose build
make docker-up      # docker compose up -d (all 3 containers)
make docker-restart # down + up (quick restart, preserves data)
make docker-reset   # clean + build + up (full reset)
```

### Monitoring

```bash
make docker-logs              # tail all containers
make docker-logs-monitoring   # monitoring service only
make docker-logs-microsrv     # microservice only
make docker-logs-ollama       # Ollama pull progress
make docker-ollama-status     # check available models
make docker-ps                # container status
```

### Stop & Clean

```bash
make docker-down    # stop containers (preserves Ollama model volume)
make docker-clean   # down + remove images
```

### Run Tests

```bash
make docker-test    # health checks → inject events → verify detection
```

## Testing with api-test.http

The `api-test.http` file contains 9 requests for VS Code REST Client or JetBrains HTTP Client.

### Prerequisites

- Containers must be running (`make docker-up`)
- VS Code with REST Client extension, or IntelliJ/GoLand HTTP Client

### Test Flow (run in order)

**1–2. Health checks** — verify both services are up:
```
GET http://localhost:8081/actuator/health
GET http://localhost:8080/actuator/health
```

**3–4. Normal events** — send realistic metrics (CPU ~30%, GC ~350 MB):
```
POST http://localhost:8081/api/events
{"serviceName":"order-service","events":[{...normal metrics...}]}
```
Expected: `200 OK`. The microservice also auto-generates events every 15s.

**5–6. Anomaly trigger** — inject high-GC events (GC > 800 MB, CPU > 85%):
```
POST http://localhost:8081/api/events
{"serviceName":"order-service","events":[{...high GC/CPU...}]}
```
Expected: `200 OK`. The events are stored, and the next detection cycle (runs every 30s) will analyze them.

**7. Verify stored events** — see all accumulated events grouped by service:
```
GET http://localhost:8081/api/events
```

**8. JMX verification** — after anomaly detection fires, confirm the action:
```bash
# Check monitoring logs for "Ollama decision" or "Anomaly detected"
docker logs jfr-monitoring --tail 20 | grep -E 'Ollama decision|Anomaly'

# Or use jconsole to inspect the MBean directly:
jconsole localhost:9010
# → MBeans tab → com.example.jfr.microservice → BatchProcessing → Attributes
# → BatchEnabled should be "true"
```

**9. Auto-generated events** — the microservice produces events every 15s without manual input:
```
GET http://localhost:8081/api/events
```

### Expected Results

After injecting high-GC events and waiting ~30s for the detection cycle:

1. **Monitoring logs** show:
   ```
   Ollama decision: AnomalyDecision[serviceName=order-service, action=setBatchEnabled(true), ...]
   Anomaly detected: ...
   Set BatchEnabled=true on order-service
   ```

2. **Or** (if Ollama model is still loading/first run):
   ```
   Ollama call failed (attempt X/5), retrying...
   Ollama call failed after 5 attempts, falling back to simulated
   Anomaly detected: ...High GC usage...
   ```

3. **JMX confirms**: `BatchEnabled` attribute on the microservice is now `true`.

## How It Works

1. Microservice generates JFR-like events every 15s and POSTs to `/api/events`
2. Monitoring stores events in an in-memory ring buffer (max 10K)
3. Every 30s, anomaly detection aggregates events and calls the AI
4. If `AI_PROVIDER=ollama` (Docker default), it queries llama3.1:8b via Ollama API
5. If Ollama is unavailable or the model isn't ready, it falls back to regex-based analysis
6. If an anomaly is found, `JmxActionService` calls `setBatchEnabled(true)` on the microservice MBean

## AI Providers

| Provider | Env Var | Behavior |
|----------|---------|----------|
| `simulated` (default local) | `AI_PROVIDER=simulated` | Regex: GC avg > 500 MB → enable batch |
| `ollama` (Docker default) | `AI_PROVIDER=ollama` | llama3.1:8b via `OLLAMA_URL` (default: `http://ollama:11434`) |

**Fallback chain:** Ollama (5 retries with exponential backoff: 2s, 4s, 8s, 16s, 32s) → simulated analysis. The system never blocks indefinitely.

## Configuration

| Property | Env Variable | Default | Description |
|----------|-------------|---------|-------------|
| `app.ai.provider` | `AI_PROVIDER` | `simulated` | AI backend: `simulated` or `ollama` |
| `app.ai.ollama-url` | `OLLAMA_URL` | `http://localhost:11434` | Ollama server URL |
| `app.ai.model` | — | `llama3.1:8b` | Ollama model name |
| `app.anomaly.schedule` | — | `30000` | Detection interval (ms) |
| — | `JMX_SERVICE_URL` | `service:jmx:rmi:///jndi/rmi://localhost:1099/jmxrmi` | Remote JMX URL |

## Makefile Reference

```bash
make build              # compile all modules
make clean              # remove build artifacts
make docker-build       # build JARs + Docker images
make docker-up          # start all services
make docker-down        # stop containers (preserves volumes)
make docker-restart     # down + up
make docker-reset       # clean + build + up
make docker-logs        # tail all container logs
make docker-test        # run test suite
make docker-ollama-status  # check Ollama models
make docker-ps          # container status
make status             # check local services (non-Docker)
```

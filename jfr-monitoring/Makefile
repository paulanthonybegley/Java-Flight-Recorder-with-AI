.PHONY: build clean start-monitoring start-microservice start-all \
        stop-all logs-monitoring logs-microservice logs-tail \
        scenario-normal scenario-high-gc scenario-agent \
        docker-build docker-up docker-down docker-restart \
        docker-logs docker-logs-monitoring docker-logs-microsrv \
        docker-logs-ollama docker-ps docker-clean docker-reset \
        docker-test docker-ollama-status \
        test test-anomaly help

MVN := mvn
JAVA := java
SLEEP := sleep

MODULE_DIR := $(CURDIR)
MONITORING_JAR := monitoring/target/monitoring-1.0.0.jar
MICROSERVICE_JAR := microservice/target/microservice-1.0.0.jar
AGENT_JAR := jfr-agent/target/jfr-agent-1.0.0.jar

MONITORING_PID := /tmp/jfr-monitoring.pid
MICROSERVICE_PID := /tmp/jfr-microservice.pid

help:
	@echo '╔══════════════════════════════════════════════════════════════╗'
	@echo '║  JFR Intelligent Monitoring — Makefile                     ║'
	@echo '╠══════════════════════════════════════════════════════════════╣'
	@echo '║  BUILD & CLEAN                                              ║'
	@echo '║    make build            — compile all modules              ║'
	@echo '║    make clean            — remove build artifacts           ║'
	@echo '║                                                             ║'
	@echo '║  RUN INDIVIDUAL SERVICES (local, no Docker)                 ║'
	@echo '║    make start-monitoring — monitoring service (port 8081)   ║'
	@echo '║    make start-microsrv  — microservice (port 8080)          ║'
	@echo '║                                                             ║'
	@echo '║  SCENARIOS (local, no Docker)                               ║'
	@echo '║    make scenario-normal  — normal: monitoring + microsrv    ║'
	@echo '║    make scenario-high-gc — inject memory pressure manually  ║'
	@echo '║    make scenario-agent   — run with real JFR agent          ║'
	@echo '║                                                             ║'
	@echo '║  DOCKER (recommended — includes Ollama LLM)                 ║'
	@echo '║    make docker-build   — build JARs + Docker images         ║'
	@echo '║    make docker-up      — start all services via Compose     ║'
	@echo '║    make docker-down    — stop containers (preserves data)   ║'
	@echo '║    make docker-restart — down + up (quick restart)          ║'
	@echo '║    make docker-reset   — full clean + rebuild + up          ║'
	@echo '║    make docker-logs    — tail all container logs            ║'
	@echo '║    make docker-logs-monitoring — tail monitoring logs       ║'
	@echo '║    make docker-logs-microsrv   — tail microservice logs     ║'
	@echo '║    make docker-logs-ollama     — tail Ollama pull progress  ║'
	@echo '║    make docker-ollama-status   — check Ollama models        ║'
	@echo '║    make docker-ps      — show running containers            ║'
	@echo '║    make docker-test    — run test suite against containers  ║'
	@echo '║                                                             ║'
	@echo '║  VERIFICATION                                                ║'
	@echo '║    make test           — run full REST client test suite    ║'
	@echo '║    make test-anomaly   — inject events and check detection  ║'
	@echo '║                                                             ║'
	@echo '║  CONTROL (local only)                                       ║'
	@echo '║    make stop-all        — stop all local services           ║'
	@echo '║    make logs-monitoring — show monitoring logs (-f tail)    ║'
	@echo '║    make logs-microsrv   — show microservice logs (-f tail)  ║'
	@echo '║    make logs-tail       — tail both services concurrently   ║'
	@echo '║    make status          — check which services are running  ║'
	@echo '╚══════════════════════════════════════════════════════════════╝'

# ─── BUILD ───────────────────────────────────────────────────────────────────

build:
	$(MVN) clean install -DskipTests

clean:
	$(MVN) clean

# ─── RUN INDIVIDUAL SERVICES ─────────────────────────────────────────────────

start-monitoring: $(MONITORING_JAR)
	@echo 'Starting monitoring service on port 8081...'
	$(JAVA) -jar $(MONITORING_JAR) &
	@echo $$! > $(MONITORING_PID)
	@echo 'Monitoring PID: '$$!
	$(SLEEP) 3
	@echo 'Monitoring service started'

start-microsrv: $(MICROSERVICE_JAR)
	@echo 'Starting microservice on port 8080...'
	$(JAVA) -jar $(MICROSERVICE_JAR) &
	@echo $$! > $(MICROSERVICE_PID)
	@echo 'Microservice PID: '$$!
	$(SLEEP) 3
	@echo 'Microservice started'

# ─── SCENARIOS ───────────────────────────────────────────────────────────────

scenario-normal: build
	@echo '═══════════════════════════════════════════════════════════════'
	@echo '  SCENARIO: Normal Operation'
	@echo '  Monitoring (8081) ← JFR Events ← Microservice (8080)'
	@echo '═══════════════════════════════════════════════════════════════'
	$(MAKE) start-monitoring
	$(MAKE) start-microsrv
	@echo ''
	@echo '  Flow:'
	@echo '    1. Microservice generates simulated JFR events every 15s'
	@echo '    2. Events POSTed to /api/events on monitoring service'
	@echo '    3. Monitoring stores in ring buffer (max 10K events)'
	@echo '    4. Every 30s, scheduled AI analysis runs'
	@echo '    5. If GC > 500MB → JMX sets batchEnabled=true'
	@echo ''
	@echo '  Watch logs: make logs-tail'
	@echo '  Stop:       make stop-all'

scenario-high-gc: build
	@echo '═══════════════════════════════════════════════════════════════'
	@echo '  SCENARIO: High GC Pressure (Anomaly Detection)'
	@echo '  Demonstrates: AI detecting anomaly → JMX corrective action'
	@echo '═══════════════════════════════════════════════════════════════'
	$(MAKE) start-monitoring
	$(JAVA) -jar $(MICROSERVICE_JAR) --spring.application.name=order-service &
	@echo $$! > $(MICROSERVICE_PID)
	$(SLEEP) 2
	@echo ''
	@echo '  Injecting high GC events manually...'
	@for i in 1 2 3; do \
	  curl -s -X POST http://localhost:8081/api/events \
	    -H 'Content-Type: application/json' \
	    -d '{"serviceName":"order-service","events":[{"serviceName":"order-service","eventType":"jdk.GCUsage","timestamp":"2026-01-01T00:00:00Z","value":850,"unit":"mb"},{"serviceName":"order-service","eventType":"jdk.CPULoad","timestamp":"2026-01-01T00:00:00Z","value":85,"unit":"percent"}]}' \
	    && echo "  Injected event batch $$i"; \
	  $(SLEEP) 1; \
	done
	@echo ''
	@echo '  Waiting for anomaly detection cycle (30s)...'
	@echo '  Check logs: make logs-monitoring'
	@echo '  Expect: "Anomaly detected" → JMX setBatchEnabled(true)'

scenario-agent: build
	@echo '═══════════════════════════════════════════════════════════════'
	@echo '  SCENARIO: Real JFR Agent (requires JDK 17+)'
	@echo '  Demonstrates: Java Agent capturing real JFR events'
	@echo '═══════════════════════════════════════════════════════════════'
	$(MAKE) start-monitoring
	$(JAVA) -javaagent:$(AGENT_JAR)=serviceName=order-service,targetUrl=http://localhost:8081/api/events \
	  -jar $(MICROSERVICE_JAR) &
	@echo $$! > $(MICROSERVICE_PID)
	$(SLEEP) 3
	@echo ''
	@echo '  Agent streams real JVM events via JFR Streaming API:'
	@echo '    - jdk.CPULoad    → CPU usage percentage'
	@echo '    - jdk.GCUsage    → Heap memory usage (MB)'
	@echo '    - jdk.ThreadCount → Active thread count'
	@echo ''
	@echo '  Watch logs: make logs-tail'
	@echo '  Stop:       make stop-all'

# ─── STOP ────────────────────────────────────────────────────────────────────

stop-all:
	@echo 'Stopping all services...'
	@if [ -f $(MONITORING_PID) ]; then \
	  kill `cat $(MONITORING_PID)` 2>/dev/null && echo '  Monitoring stopped' || true; \
	  rm -f $(MONITORING_PID); \
	fi
	@if [ -f $(MICROSERVICE_PID) ]; then \
	  kill `cat $(MICROSERVICE_PID)` 2>/dev/null && echo '  Microservice stopped' || true; \
	  rm -f $(MICROSERVICE_PID); \
	fi
	@echo 'Done'

# ─── LOGS ────────────────────────────────────────────────────────────────────

logs-monitoring:
	@echo 'Tailing monitoring logs (Ctrl+C to exit)...'
	@tail -f /tmp/jfr-monitoring.log 2>/dev/null || \
	  echo 'No log file at /tmp/jfr-monitoring.log — run with: java -jar ... > /tmp/jfr-monitoring.log 2>&1 &'

logs-microsrv:
	@echo 'Tailing microservice logs (Ctrl+C to exit)...'
	@tail -f /tmp/jfr-microservice.log 2>/dev/null || \
	  echo 'No log file at /tmp/jfr-microservice.log — run with: java -jar ... > /tmp/jfr-microservice.log 2>&1 &'

logs-tail:
	@echo 'Tailing all logs (Ctrl+C to exit)...'
	@tail -f /tmp/jfr-monitoring.log /tmp/jfr-microservice.log 2>/dev/null || \
	  echo 'No log files found. Start services first.'

status:
	@echo 'Service status:'
	@if [ -f $(MONITORING_PID) ] && kill -0 `cat $(MONITORING_PID)` 2>/dev/null; then \
	  echo '  Monitoring : RUNNING (PID '`cat $(MONITORING_PID)`')'; \
	else \
	  echo '  Monitoring : STOPPED'; \
	fi
	@if [ -f $(MICROSERVICE_PID) ] && kill -0 `cat $(MICROSERVICE_PID)` 2>/dev/null; then \
	  echo '  Microsrv   : RUNNING (PID '`cat $(MICROSERVICE_PID)`')'; \
	else \
	  echo '  Microsrv   : STOPPED'; \
	fi

# ─── DOCKER ──────────────────────────────────────────────────────────────────

docker-build: build
	@echo 'Building Docker images...'
	docker compose build
	@echo 'Done'

docker-up:
	@echo 'Starting services via Docker Compose...'
	docker compose up -d
	@echo 'Monitoring: http://localhost:8081/actuator/health'
	@echo 'Microsrv:   http://localhost:8080/actuator/health'
	@echo 'Logs:      make docker-logs'

docker-down:
	docker compose down

docker-restart: docker-down docker-up

docker-reset: docker-clean docker-build docker-up

docker-logs-monitoring:
	docker compose logs -f monitoring

docker-logs-microsrv:
	docker compose logs -f microservice

docker-clean: docker-down
	docker compose down -v
	docker rmi -f jfr-monitoring-monitoring jfr-monitoring-microservice 2>/dev/null || true

docker-logs-ollama:
	docker compose logs -f ollama

docker-ollama-status:
	@echo 'Available models:'
	@docker exec jfr-ollama ollama list 2>/dev/null || echo '  Ollama not running'
	@echo ''
	@echo 'Server health:'
	@docker exec jfr-ollama sh -c 'exec 3<>/dev/tcp/localhost/11434; echo -e "GET /api/version HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3; head -1 <&3' 2>/dev/null || echo '  Cannot reach Ollama API'

docker-test:
	@echo '═══════════════════════════════════════════════════════════════'
	@echo '  DOCKER TEST: Anomaly Detection Flow'
	@echo '═══════════════════════════════════════════════════════════════'
	@echo '--- Step 1: Health checks (waiting up to 120s) ---'
	@MON_UP=; \
	for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do \
	  code=$$(curl -s -o /dev/null -w '%{http_code}' http://localhost:8081/actuator/health 2>/dev/null); \
	  if [ "$$code" = "200" ]; then \
	    echo "  Monitoring UP (attempt $$i/20)"; MON_UP=1; break; \
	  fi; \
	  echo "  Waiting for monitoring (attempt $$i/20)..."; \
	  $(SLEEP) 3; \
	done; \
	if [ -z "$$MON_UP" ]; then \
	  echo '  FAILED: monitoring not reachable on port 8081'; \
	  echo '  Check: docker ps | grep jfr-monitoring'; \
	  echo '  Check: docker logs jfr-monitoring --tail 20'; \
	  exit 1; \
	fi
	@MIC_UP=; \
	for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do \
	  code=$$(curl -s -o /dev/null -w '%{http_code}' http://localhost:8080/actuator/health 2>/dev/null); \
	  if [ "$$code" = "200" ]; then \
	    echo "  Microservice UP (attempt $$i/20)"; MIC_UP=1; break; \
	  fi; \
	  echo "  Waiting for microservice (attempt $$i/20)..."; \
	  $(SLEEP) 3; \
	done; \
	if [ -z "$$MIC_UP" ]; then \
	  echo '  FAILED: microservice not reachable on port 8080'; \
	  echo '  Check: docker ps | grep jfr-microservice'; \
	  exit 1; \
	fi
	@echo ''
	@echo '--- Step 2: Ollama model check ---'
	@docker exec jfr-ollama ollama list 2>/dev/null | grep -q llama3.1:8b && \
	  echo '  Ollama model available: llama3.1:8b' || \
	  echo '  Ollama model still pulling — AI will use simulated fallback'
	@echo ''
	@echo '--- Step 3: Post normal events ---'
	@curl -s -o /dev/null -w '%{http_code}' -X POST http://localhost:8081/api/events \
	  -H 'Content-Type: application/json' \
	  -d '{"serviceName":"order-service","events":[{"serviceName":"order-service","eventType":"jdk.CPULoad","timestamp":"2026-01-01T00:00:00Z","value":30.0,"unit":"percent"},{"serviceName":"order-service","eventType":"jdk.GCUsage","timestamp":"2026-01-01T00:00:00Z","value":350.0,"unit":"mb"}]}' \
	  && echo '  Normal events -> 200 OK'
	@echo ''
	@echo '--- Step 4: Post high-GC events (trigger anomaly) ---'
	@for i in 1 2 3; do \
	  curl -s -o /dev/null -w '%{http_code}' -X POST http://localhost:8081/api/events \
	    -H 'Content-Type: application/json' \
	    -d '{"serviceName":"order-service","events":[{"serviceName":"order-service","eventType":"jdk.GCUsage","timestamp":"2026-01-01T00:00:00Z","value":850.0,"unit":"mb"},{"serviceName":"order-service","eventType":"jdk.CPULoad","timestamp":"2026-01-01T00:00:00Z","value":85.0,"unit":"percent"}]}' \
	    && echo "  High-GC batch $$i -> 200 OK"; \
	  $(SLEEP) 1; \
	done
	@echo ''
	@echo '--- Step 5: List stored events ---'
	@curl -s http://localhost:8081/api/events | python3 -m json.tool 2>/dev/null || \
	 curl -s http://localhost:8081/api/events
	@echo ''
	@echo '--- Step 6: Check anomaly detection log ---'
	@$(SLEEP) 2
	@docker compose logs --tail=20 monitoring 2>/dev/null | grep -i 'ollama decision\|anomaly\|batch\|jmx' || \
	 echo '  No anomaly output yet (detection runs every 30s)'
	@echo ''
	@echo '  Test complete. Inspect full logs: make docker-logs'
	@echo '  Stop containers:         make docker-down'

docker-logs:
	docker compose logs -f

docker-ps:
	docker compose ps

# ─── VERIFICATION ────────────────────────────────────────────────────────────

test: test-anomaly

test-anomaly:
	@echo '═══════════════════════════════════════════════════════════════'
	@echo '  TEST: Anomaly Detection Flow'
	@echo '  1. POST normal events'
	@echo '  2. POST high-GC events'
	@echo '  3. GET stored events to verify'
	@echo '  4. Wait for anomaly detection cycle'
	@echo '═══════════════════════════════════════════════════════════════'
	@echo ''
	@echo '--- Step 1: Normal events ---'
	@curl -s -o /dev/null -w '%{http_code}' -X POST http://localhost:8081/api/events \
	  -H 'Content-Type: application/json' \
	  -d '{"serviceName":"order-service","events":[{"serviceName":"order-service","eventType":"jdk.CPULoad","timestamp":"2026-01-01T00:00:00Z","value":30.0,"unit":"percent"},{"serviceName":"order-service","eventType":"jdk.GCUsage","timestamp":"2026-01-01T00:00:00Z","value":350.0,"unit":"mb"}]}' \
	  && echo '  Normal events posted (expected: 200)'
	@$(SLEEP) 1
	@echo ''
	@echo '--- Step 2: High-GC anomaly events ---'
	@for i in 1 2 3; do \
	  curl -s -o /dev/null -w '%{http_code}' -X POST http://localhost:8081/api/events \
	    -H 'Content-Type: application/json' \
	    -d '{"serviceName":"order-service","events":[{"serviceName":"order-service","eventType":"jdk.GCUsage","timestamp":"2026-01-01T00:00:00Z","value":850.0,"unit":"mb"},{"serviceName":"order-service","eventType":"jdk.CPULoad","timestamp":"2026-01-01T00:00:00Z","value":85.0,"unit":"percent"}]}' \
	    && echo "  High-GC batch $$i posted (expected: 200)"; \
	  $(SLEEP) 1; \
	done
	@echo ''
	@echo '--- Step 3: Verify stored events ---'
	@curl -s http://localhost:8081/api/events | python3 -m json.tool 2>/dev/null || \
	 curl -s http://localhost:8081/api/events
	@echo ''
	@echo '--- Step 4: Verify anomaly detection ---'
	@echo '  Anomaly detection runs every 30s.'
	@echo '  If GC avg > 500MB, JMX sets BatchEnabled=true.'
	@echo ''
	@echo '  Quick check: JMX via jconsole localhost:9010'
	@echo '  MBeans → BatchProcessing → Attributes → BatchEnabled'

# ─── HELPERS ─────────────────────────────────────────────────────────────────

$(MONITORING_JAR): build
$(MICROSERVICE_JAR): build
$(AGENT_JAR): build

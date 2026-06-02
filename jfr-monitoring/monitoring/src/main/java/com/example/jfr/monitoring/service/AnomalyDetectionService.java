package com.example.jfr.monitoring.service;

import com.example.jfr.monitoring.repository.JfrEventStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
public class AnomalyDetectionService {

    private final JfrEventStore eventStore;
    private final JfrAggregationService aggregationService;
    private final AiAnalysisService aiService;
    private final JmxActionService jmxService;
    private final long scheduleMs;

    public AnomalyDetectionService(
            JfrEventStore eventStore,
            JfrAggregationService aggregationService,
            AiAnalysisService aiService,
            JmxActionService jmxService,
            @Value("${app.anomaly.schedule:30000}") long scheduleMs) {
        this.eventStore = eventStore;
        this.aggregationService = aggregationService;
        this.aiService = aiService;
        this.jmxService = jmxService;
        this.scheduleMs = scheduleMs;
    }

    @Scheduled(fixedDelayString = "${app.anomaly.schedule:30000}")
    public void detectAnomalies() {
        var grouped = eventStore.getAllEventsGrouped();

        for (var entry : grouped.entrySet()) {
            var events = entry.getValue();
            if (events.isEmpty()) continue;

            var aggregated = aggregationService.aggregate(events);
            var decision = aiService.analyze(jmxService.discoverActions(), aggregated);

            if (!"none".equals(decision.action())) {
                System.out.println("Anomaly detected: " + decision);
                jmxService.execute(decision);
            }
        }
    }
}

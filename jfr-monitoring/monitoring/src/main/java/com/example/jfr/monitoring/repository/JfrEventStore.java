package com.example.jfr.monitoring.repository;

import com.example.jfr.common.JfrEventBatch;
import com.example.jfr.common.JfrEventRecord;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Collectors;

@Repository
public class JfrEventStore {

    private final Queue<JfrEventRecord> events = new ConcurrentLinkedQueue<>();
    private static final int MAX_EVENTS = 10_000;

    public void store(JfrEventBatch batch) {
        for (var event : batch.events()) {
            events.add(event);
        }
        while (events.size() > MAX_EVENTS) {
            events.poll();
        }
    }

    public List<JfrEventRecord> getRecentEvents(Instant since) {
        return events.stream()
            .filter(e -> e.timestamp().isAfter(since))
            .collect(Collectors.toList());
    }

    public List<JfrEventRecord> getEventsByService(String serviceName) {
        return events.stream()
            .filter(e -> e.serviceName().equals(serviceName))
            .collect(Collectors.toList());
    }

    public Map<String, List<JfrEventRecord>> getAllEventsGrouped() {
        return events.stream()
            .collect(Collectors.groupingBy(JfrEventRecord::serviceName));
    }
}

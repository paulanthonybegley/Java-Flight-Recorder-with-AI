package com.example.jfr.monitoring.service;

import com.example.jfr.common.JfrEventRecord;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class JfrAggregationService {

    public String aggregate(List<JfrEventRecord> events) {
        var byType = events.stream()
            .collect(Collectors.groupingBy(JfrEventRecord::eventType));

        var summary = new StringBuilder();
        summary.append("JFR Metrics Summary:\n");

        for (var entry : byType.entrySet()) {
            var type = entry.getKey();
            var values = entry.getValue().stream()
                .mapToDouble(JfrEventRecord::value)
                .toArray();

            if (values.length == 0) continue;

            var stats = new DoubleSummaryStatistics();
            for (var v : values) stats.accept(v);

            var unit = entry.getValue().getFirst().unit();
            summary.append("- %s: count=%d, avg=%.1f, min=%.1f, max=%.1f, unit=%s\n"
                .formatted(type, stats.getCount(), stats.getAverage(), stats.getMin(), stats.getMax(), unit));
        }

        return summary.toString();
    }
}
